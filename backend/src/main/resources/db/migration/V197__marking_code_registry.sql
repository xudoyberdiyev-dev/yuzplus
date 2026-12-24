-- MK1 (egasi 23.12.2026): kirimdagi markirovka kodlari reyestri — ogohlantirish rejimi.
-- Kod taʼminotchi faylidan yoki skanerdan kirim hujjatiga qoʻshiladi; reyestr qoldiq jurnali EMAS (stock_move/stock_balance ga
-- tegmaydi) — tasdiqlangan kirimga ham qoʻshish mumkin. Markirovkada kod reyestrda boʻlmasa — faqat ogohlantirish.
-- Holat: IN_STOCK (omborda) → RESERVED (zaxirada) → SHIPPED_CUSTOMER (mijozga) / SHIPPED_RESERVE (zaxira kodlarga) → RETURNED.
-- VOID — bekor qilingan (kirim bekor qilindi yoki kod sabab bilan olib tashlandi): yozuv tarixda qoladi, kod qayta kiritiladi.
-- Kod faqat qabul qilingan (ACCEPTED) yoki oʻtkazilgan (POSTED) kirimga qoʻshiladi — qoralama qatorlari hali oʻzgaradi.
-- Har holat oʻzgarishi marking_code_event ga yoziladi (faqat qoʻshiladi).

CREATE TABLE marking_code (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    gtin         CHAR(14)     NOT NULL CHECK (gtin ~ '^[0-9]{14}$'),
    serial       VARCHAR(64)  NOT NULL CHECK (btrim(serial) <> ''),
    raw          VARCHAR(300) NOT NULL,
    product_id   BIGINT       NOT NULL REFERENCES product (id),
    batch_id     BIGINT       REFERENCES batch (id),
    branch_id    BIGINT       NOT NULL REFERENCES branch (id),
    receipt_id   BIGINT       NOT NULL REFERENCES receipt (id),
    source       VARCHAR(8)   NOT NULL CHECK (source IN ('SCAN', 'FILE')),
    status       VARCHAR(20)  NOT NULL DEFAULT 'IN_STOCK'
        CHECK (status IN ('IN_STOCK', 'RESERVED', 'SHIPPED_CUSTOMER', 'SHIPPED_RESERVE', 'RETURNED', 'VOID')),
    order_id     BIGINT       REFERENCES sales_order (id),
    created_by   BIGINT       NOT NULL REFERENCES employee (id),
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    version      INTEGER      NOT NULL DEFAULT 0
);
-- Kompaniya ichida (sxema) noyob: bir kod (GTIN + seriya) faqat bir marta kiritiladi (bekor qilinganlari — hisobga olinmaydi).
CREATE UNIQUE INDEX marking_code_uq ON marking_code (gtin, serial) WHERE status <> 'VOID';
CREATE INDEX marking_code_receipt_idx ON marking_code (receipt_id, id);
CREATE INDEX marking_code_stock_idx ON marking_code (branch_id, product_id, status);

COMMENT ON TABLE marking_code IS 'MK1: kirimdagi markirovka kodlari reyestri (qoldiq jurnali emas)';

-- Holat oʻzgarishlari jurnali (faqat qoʻshiladi)
CREATE TABLE marking_code_event (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    code_id      BIGINT       NOT NULL REFERENCES marking_code (id),
    from_status  VARCHAR(20),
    to_status    VARCHAR(20)  NOT NULL,
    doc_type     VARCHAR(32)  NOT NULL,
    doc_id       BIGINT       NOT NULL,
    doc_number   VARCHAR(40),
    reason       VARCHAR(500),
    employee_id  BIGINT       NOT NULL REFERENCES employee (id),
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX marking_code_event_code_idx ON marking_code_event (code_id, id);

CREATE TRIGGER marking_code_event_append_only BEFORE DELETE OR UPDATE ON marking_code_event
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_modification();

-- Kod yozuvi oʻchirilmaydi; kod, kirim va filial maydonlari oʻzgarmaydi (faqat holat, buyurtma, partiya bogʻlamasi).
-- Mahsulot bogʻlamasi faqat kartalarni birlashtirishda (DP2) oʻzgaradi.
CREATE FUNCTION yuzplus_marking_code_guard() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'Markirovka kodi reyestridan oʻchirilmaydi' USING ERRCODE = 'restrict_violation';
    END IF;
    IF OLD.status = 'VOID' AND NOT yuzplus_product_merging() THEN
        RAISE EXCEPTION 'Bekor qilingan markirovka kodi oʻzgarmaydi' USING ERRCODE = 'restrict_violation';
    END IF;
    IF NEW.gtin <> OLD.gtin OR NEW.serial <> OLD.serial OR NEW.raw <> OLD.raw OR NEW.receipt_id <> OLD.receipt_id
        OR NEW.branch_id <> OLD.branch_id OR NEW.source <> OLD.source OR NEW.created_by <> OLD.created_by
        OR NEW.created_at <> OLD.created_at
        OR (NEW.product_id <> OLD.product_id AND NOT yuzplus_product_merging()) THEN
        RAISE EXCEPTION 'Markirovka kodi maydonlari oʻzgarmaydi' USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER marking_code_guard BEFORE UPDATE OR DELETE ON marking_code
    FOR EACH ROW EXECUTE FUNCTION yuzplus_marking_code_guard();
