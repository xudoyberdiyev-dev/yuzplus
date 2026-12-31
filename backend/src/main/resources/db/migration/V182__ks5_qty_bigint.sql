-- KS5-2: miqdor ustunlari INTEGER → BIGINT. KS5 da miqdor «kichik birlik»da saqlanadi (1 kg = 1000, scale 3) — 2,1 mlrd
-- chegara tor. Maʼlumot oʻzgarmaydi (butun son butunligicha), CHECK/indeks/trigger saqlanadi. Dona va qadoq soni
-- (product.pack_qty, per_pack), qator raqamlari, joylar — miqdor emas, oʻzgarmaydi.

ALTER TABLE batch_recall_release
    ALTER COLUMN qty TYPE BIGINT;
ALTER TABLE branch_sale
    ALTER COLUMN shortage_qty TYPE BIGINT;
ALTER TABLE branch_sale_line
    ALTER COLUMN qty TYPE BIGINT,
    ALTER COLUMN received_qty TYPE BIGINT;
ALTER TABLE branch_sale_resolution
    ALTER COLUMN qty TYPE BIGINT;
ALTER TABLE custody_goods_entry
    ALTER COLUMN qty TYPE BIGINT;
ALTER TABLE customer_return_line
    ALTER COLUMN qty TYPE BIGINT;
ALTER TABLE expected_receipt_line
    ALTER COLUMN qty TYPE BIGINT,
    ALTER COLUMN received_qty TYPE BIGINT,
    ALTER COLUMN written_off_qty TYPE BIGINT;
ALTER TABLE inventory_count
    ALTER COLUMN shortage_qty TYPE BIGINT,
    ALTER COLUMN surplus_qty TYPE BIGINT;
ALTER TABLE inventory_count_line
    ALTER COLUMN book_qty TYPE BIGINT,
    ALTER COLUMN counted_qty TYPE BIGINT;
ALTER TABLE opening_balance_line
    ALTER COLUMN qty TYPE BIGINT;
ALTER TABLE order_invoice_edit_row
    ALTER COLUMN qty TYPE BIGINT;
ALTER TABLE product
    ALTER COLUMN max_qty TYPE BIGINT,
    ALTER COLUMN min_qty TYPE BIGINT;
ALTER TABLE receipt_line
    ALTER COLUMN bonus_qty TYPE BIGINT,
    ALTER COLUMN damaged_qty TYPE BIGINT,
    ALTER COLUMN qty TYPE BIGINT,
    ALTER COLUMN received_qty TYPE BIGINT;
ALTER TABLE sale_line
    ALTER COLUMN qty TYPE BIGINT;
ALTER TABLE sales_order_line
    ALTER COLUMN qty TYPE BIGINT;
ALTER TABLE sales_order_pick
    ALTER COLUMN qty TYPE BIGINT;
ALTER TABLE sales_order_pick_return
    ALTER COLUMN qty TYPE BIGINT;
ALTER TABLE sales_return_line
    ALTER COLUMN qty TYPE BIGINT;
ALTER TABLE sales_return_pending
    ALTER COLUMN qty TYPE BIGINT,
    ALTER COLUMN received_qty TYPE BIGINT;
ALTER TABLE stock_balance
    ALTER COLUMN qty TYPE BIGINT;
ALTER TABLE stock_move
    ALTER COLUMN qty TYPE BIGINT;
ALTER TABLE stock_reservation
    ALTER COLUMN qty TYPE BIGINT;
ALTER TABLE supplier_return_line
    ALTER COLUMN qty TYPE BIGINT;
ALTER TABLE warehouse_transfer
    ALTER COLUMN shortage_qty TYPE BIGINT;
ALTER TABLE warehouse_transfer_line
    ALTER COLUMN damaged_qty TYPE BIGINT,
    ALTER COLUMN qty TYPE BIGINT,
    ALTER COLUMN received_qty TYPE BIGINT;
ALTER TABLE warehouse_transfer_resolution
    ALTER COLUMN qty TYPE BIGINT;
ALTER TABLE write_off_line
    ALTER COLUMN qty TYPE BIGINT;
ALTER TABLE zone_transfer_line
    ALTER COLUMN qty TYPE BIGINT;
ALTER TABLE product_daily_sales
    ALTER COLUMN sold TYPE BIGINT,
    ALTER COLUMN returned TYPE BIGINT,
    ALTER COLUMN closing_stock TYPE BIGINT;

-- Kunlik savdo jamlamasi (V138): funksiya parametrlari va oʻzgaruvchilar ham BIGINT (aks holda BIGINT argument bilan chaqiruv topilmaydi).
DROP FUNCTION yuzplus_pds_add(BIGINT, BIGINT, DATE, INTEGER, INTEGER);
CREATE FUNCTION yuzplus_pds_add(p_product BIGINT, p_branch BIGINT, p_day DATE, p_sold BIGINT, p_returned BIGINT)
    RETURNS void LANGUAGE plpgsql AS
$$
BEGIN
    INSERT INTO product_daily_sales (product_id, branch_id, day, sold, returned)
    VALUES (p_product, p_branch, p_day, p_sold, p_returned)
    ON CONFLICT (product_id, branch_id, day) DO UPDATE
        SET sold = product_daily_sales.sold + excluded.sold, returned = product_daily_sales.returned + excluded.returned;
END
$$;

CREATE OR REPLACE FUNCTION yuzplus_pds_sale_status() RETURNS trigger LANGUAGE plpgsql AS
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
            PERFORM yuzplus_pds_add(l.product_id, NEW.branch_id, NEW.sale_date, k * l.q::BIGINT, 0);
        END LOOP;
    END IF;
    RETURN NULL;
END
$$;

CREATE OR REPLACE FUNCTION yuzplus_pds_return_cancel() RETURNS trigger LANGUAGE plpgsql AS
$$
DECLARE
    k INTEGER;
    l RECORD;
BEGIN
    k := CASE WHEN OLD.cancelled_at IS NULL AND NEW.cancelled_at IS NOT NULL THEN -1
              WHEN OLD.cancelled_at IS NOT NULL AND NEW.cancelled_at IS NULL THEN 1 ELSE 0 END;
    IF k <> 0 THEN
        FOR l IN SELECT product_id, sum(qty) AS q FROM sales_return_line WHERE return_id = NEW.id GROUP BY product_id LOOP
            PERFORM yuzplus_pds_add(l.product_id, NEW.branch_id, NEW.return_date, 0, k * l.q::BIGINT);
        END LOOP;
    END IF;
    RETURN NULL;
END
$$;

CREATE OR REPLACE FUNCTION yuzplus_pds_stock_move() RETURNS trigger LANGUAGE plpgsql AS
$$
DECLARE
    d DATE := (NEW.occurred_at AT TIME ZONE 'Asia/Tashkent')::DATE;
    prev BIGINT;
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
