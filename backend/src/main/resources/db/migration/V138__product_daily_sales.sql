-- T8-4 (egasi 08.12.2026): «Oʻrtacha sotuv» va buyurtma tavsiyasi. Tezlik uchun kunlik yigʻma jadval:
-- mahsulot × filial × kun — sotilgan (oʻtkazilgan sotuv qatorlari), qaytarilgan (mijoz qaytarishlari), kun oxiri qoldigʻi.
-- Hujjatlar bilan BITTA tranzaksiyada triggerlar yangilaydi (sotuv / qaytarish qatori, bekor qilish, ombor harakati);
-- hisob shu jadvaldan — sotuv jurnali har safar qayta sanalmaydi. Mavjud maʼlumot shu migratsiyada toʻldiriladi.
CREATE TABLE product_daily_sales (
    product_id     BIGINT   NOT NULL REFERENCES product (id),
    branch_id      BIGINT   NOT NULL REFERENCES branch (id),
    day            DATE     NOT NULL,
    sold           INTEGER  NOT NULL DEFAULT 0,
    returned       INTEGER  NOT NULL DEFAULT 0,
    -- Kun oxiridagi filial qoldigʻi (barcha omborlar). NULL — shu kuni ombor harakati boʻlmagan: oldingi kunniki amal qiladi.
    closing_stock  INTEGER,
    PRIMARY KEY (product_id, branch_id, day)
);
CREATE INDEX product_daily_sales_branch_day_idx ON product_daily_sales (branch_id, day);
COMMENT ON TABLE product_daily_sales IS 'T8-4: kunlik sotuv yigʻmasi (triggerlar bilan, hujjat tranzaksiyasida). ProductDailySalesIT jurnal bilan tengligini tekshiradi';

-- Taʼminotchidan yetkazish muddati, kun (filial sharti). NULL — 5 kun hisoblanadi.
ALTER TABLE counterparty_branch_terms
    ADD COLUMN supplier_lead_days INTEGER CHECK (supplier_lead_days >= 0 AND supplier_lead_days <= 365);

CREATE FUNCTION yuzplus_pds_add(p_product BIGINT, p_branch BIGINT, p_day DATE, p_sold INTEGER, p_returned INTEGER)
    RETURNS void LANGUAGE plpgsql AS
$$
BEGIN
    INSERT INTO product_daily_sales (product_id, branch_id, day, sold, returned)
    VALUES (p_product, p_branch, p_day, p_sold, p_returned)
    ON CONFLICT (product_id, branch_id, day) DO UPDATE
        SET sold = product_daily_sales.sold + excluded.sold, returned = product_daily_sales.returned + excluded.returned;
END
$$;

-- Sotuv qatori: sotuv oʻtkazilgan holda yoziladi (sale.status = POSTED), sana — sale_date.
CREATE FUNCTION yuzplus_pds_sale_line() RETURNS trigger LANGUAGE plpgsql AS
$$
DECLARE
    s sale%ROWTYPE;
BEGIN
    SELECT * INTO s FROM sale WHERE id = NEW.sale_id;
    IF s.status = 'POSTED' THEN
        PERFORM yuzplus_pds_add(NEW.product_id, s.branch_id, s.sale_date, NEW.qty, 0);
    END IF;
    RETURN NULL;
END
$$;
CREATE TRIGGER sale_line_pds AFTER INSERT ON sale_line FOR EACH ROW EXECUTE FUNCTION yuzplus_pds_sale_line();

-- Sotuv bekor qilinsa (POSTED → CANCELLED) — sotilgan ayiriladi; qayta oʻtkazilsa — qoʻshiladi.
CREATE FUNCTION yuzplus_pds_sale_status() RETURNS trigger LANGUAGE plpgsql AS
$$
DECLARE
    k INTEGER;
    l RECORD;
BEGIN
    IF OLD.status = NEW.status THEN
        RETURN NULL;
    END IF;
    k := CASE WHEN NEW.status = 'POSTED' THEN 1 WHEN OLD.status = 'POSTED' THEN -1 ELSE 0 END;
    IF k <> 0 THEN
        FOR l IN SELECT product_id, sum(qty) AS q FROM sale_line WHERE sale_id = NEW.id GROUP BY product_id LOOP
            PERFORM yuzplus_pds_add(l.product_id, NEW.branch_id, NEW.sale_date, k * l.q::INTEGER, 0);
        END LOOP;
    END IF;
    RETURN NULL;
END
$$;
CREATE TRIGGER sale_status_pds AFTER UPDATE OF status ON sale FOR EACH ROW EXECUTE FUNCTION yuzplus_pds_sale_status();

-- Mijoz qaytarishi qatori (bekor qilinmagan qaytarish), sana — return_date.
CREATE FUNCTION yuzplus_pds_return_line() RETURNS trigger LANGUAGE plpgsql AS
$$
DECLARE
    r sales_return%ROWTYPE;
BEGIN
    SELECT * INTO r FROM sales_return WHERE id = NEW.return_id;
    IF r.cancelled_at IS NULL THEN
        PERFORM yuzplus_pds_add(NEW.product_id, r.branch_id, r.return_date, 0, NEW.qty);
    END IF;
    RETURN NULL;
END
$$;
CREATE TRIGGER sales_return_line_pds AFTER INSERT ON sales_return_line FOR EACH ROW EXECUTE FUNCTION yuzplus_pds_return_line();

CREATE FUNCTION yuzplus_pds_return_cancel() RETURNS trigger LANGUAGE plpgsql AS
$$
DECLARE
    k INTEGER;
    l RECORD;
BEGIN
    k := CASE WHEN OLD.cancelled_at IS NULL AND NEW.cancelled_at IS NOT NULL THEN -1
              WHEN OLD.cancelled_at IS NOT NULL AND NEW.cancelled_at IS NULL THEN 1 ELSE 0 END;
    IF k <> 0 THEN
        FOR l IN SELECT product_id, sum(qty) AS q FROM sales_return_line WHERE return_id = NEW.id GROUP BY product_id LOOP
            PERFORM yuzplus_pds_add(l.product_id, NEW.branch_id, NEW.return_date, 0, k * l.q::INTEGER);
        END LOOP;
    END IF;
    RETURN NULL;
END
$$;
CREATE TRIGGER sales_return_cancel_pds AFTER UPDATE OF cancelled_at ON sales_return FOR EACH ROW
    EXECUTE FUNCTION yuzplus_pds_return_cancel();

-- Ombor harakati: shu kun qoldigʻi (yoʻq boʻlsa — oldingi maʼlum qoldiq asosida) va keyingi kunlar (orqa sana bilan yozilsa) oʻzgaradi.
CREATE FUNCTION yuzplus_pds_stock_move() RETURNS trigger LANGUAGE plpgsql AS
$$
DECLARE
    d DATE := (NEW.occurred_at AT TIME ZONE 'Asia/Tashkent')::DATE;
    prev INTEGER;
BEGIN
    SELECT closing_stock INTO prev FROM product_daily_sales
    WHERE product_id = NEW.product_id AND branch_id = NEW.branch_id AND day < d AND closing_stock IS NOT NULL
    ORDER BY day DESC LIMIT 1;
    INSERT INTO product_daily_sales (product_id, branch_id, day, closing_stock)
    VALUES (NEW.product_id, NEW.branch_id, d, coalesce(prev, 0) + NEW.qty)
    ON CONFLICT (product_id, branch_id, day) DO UPDATE
        SET closing_stock = coalesce(product_daily_sales.closing_stock, coalesce(prev, 0)) + NEW.qty;
    UPDATE product_daily_sales SET closing_stock = closing_stock + NEW.qty
    WHERE product_id = NEW.product_id AND branch_id = NEW.branch_id AND day > d AND closing_stock IS NOT NULL;
    RETURN NULL;
END
$$;
CREATE TRIGGER stock_move_pds AFTER INSERT ON stock_move FOR EACH ROW EXECUTE FUNCTION yuzplus_pds_stock_move();

-- Birinchi toʻldirish: mavjud sotuv, qaytarish va ombor harakatlaridan.
INSERT INTO product_daily_sales (product_id, branch_id, day, sold, returned, closing_stock)
WITH s AS (
    SELECT l.product_id, s.branch_id, s.sale_date AS day, sum(l.qty)::INTEGER AS q
    FROM sale_line l JOIN sale s ON s.id = l.sale_id
    WHERE s.status = 'POSTED'
    GROUP BY 1, 2, 3
), r AS (
    SELECT l.product_id, r.branch_id, r.return_date AS day, sum(l.qty)::INTEGER AS q
    FROM sales_return_line l JOIN sales_return r ON r.id = l.return_id
    WHERE r.cancelled_at IS NULL
    GROUP BY 1, 2, 3
), m AS (
    SELECT product_id, branch_id, day,
           (sum(q) OVER (PARTITION BY product_id, branch_id ORDER BY day))::INTEGER AS closing
    FROM (SELECT product_id, branch_id, (occurred_at AT TIME ZONE 'Asia/Tashkent')::DATE AS day, sum(qty) AS q
          FROM stock_move GROUP BY 1, 2, 3) x
), k AS (
    SELECT product_id, branch_id, day FROM s
    UNION SELECT product_id, branch_id, day FROM r
    UNION SELECT product_id, branch_id, day FROM m
)
SELECT k.product_id, k.branch_id, k.day, coalesce(s.q, 0), coalesce(r.q, 0), m.closing
FROM k
LEFT JOIN s ON s.product_id = k.product_id AND s.branch_id = k.branch_id AND s.day = k.day
LEFT JOIN r ON r.product_id = k.product_id AND r.branch_id = k.branch_id AND r.day = k.day
LEFT JOIN m ON m.product_id = k.product_id AND m.branch_id = k.branch_id AND m.day = k.day;

-- Sahifa ruxsati: Xarid, Direktor, Bosh admin, Filial rahbari (oʻz filiali — serverda filtr).
INSERT INTO permission (key, module, description, grp, kind, page) VALUES
    ('avgsales.view', 'avgsales', 'Oʻrtacha sotuv va buyurtma tavsiyasi: koʻrish', 'wh', 'view', 'avg-sales');
INSERT INTO role_permission (role_id, permission_key)
SELECT r.id, 'avgsales.view' FROM role r WHERE r.code IN ('PURCHASER', 'DIRECTOR', 'ADMIN', 'BRANCH_MANAGER')
ON CONFLICT DO NOTHING;
INSERT INTO role_permission_default (role_id, permission_key)
SELECT r.id, 'avgsales.view' FROM role r WHERE r.system AND r.code IN ('PURCHASER', 'DIRECTOR', 'ADMIN', 'BRANCH_MANAGER')
ON CONFLICT DO NOTHING;
