-- V5-1 (DP2, egasi 09.12.2026): dublikat mahsulot kartalarini birlashtirish (ProductMerge).
-- Bitta tranzaksiyada qoʻshiladigan kartaga bogʻliq barcha yozuvlar (product ga FK — 27 jadval, roʻyxat ProductMergeIT tekshiradi)
-- asosiy kartaga koʻchiriladi; mavjud hujjatlar oʻchmaydi. Tasdiqlangan hujjat / append-only qulf triggerlari faqat
-- birlashtirish amalida (SET LOCAL yuzplus.product_merge = 'on') oʻtkazib yuboriladi va oʻrniga «faqat product_id oʻzgaradi,
-- qoʻshish/oʻchirish yoʻq» qoʻriqchisi ishlaydi. Birlashtirilgan karta arxivlanadi (merged_into) va unga yangi yozuv bogʻlanmaydi.

ALTER TABLE product
    ADD COLUMN merged_into BIGINT REFERENCES product (id),
    ADD COLUMN merged_at   TIMESTAMPTZ,
    ADD CONSTRAINT product_merged_ck CHECK (merged_into IS NULL OR (NOT active AND merged_into <> id AND merged_at IS NOT NULL));
COMMENT ON COLUMN product.merged_into IS 'DP2: shu kartaga birlashtirilgan (arxiv); yangi hujjat/harakat bogʻlanmaydi';

CREATE FUNCTION yuzplus_product_merging() RETURNS boolean
    LANGUAGE sql STABLE AS
$$
SELECT coalesce(current_setting('yuzplus.product_merge', true), '') = 'on'
$$;

-- Birlashtirish paytida qulflangan jadvallarda: faqat UPDATE va faqat product_id ustuni
CREATE FUNCTION yuzplus_merge_only_product_id() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    IF TG_OP <> 'UPDATE' OR (to_jsonb(NEW) - 'product_id') IS DISTINCT FROM (to_jsonb(OLD) - 'product_id') THEN
        RAISE EXCEPTION 'Birlashtirishda %: faqat mahsulot bogʻlamasi oʻzgaradi', TG_TABLE_NAME USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN NEW;
END;
$$;

-- Birlashtirilgan (arxiv) kartaga yangi yozuv bogʻlanmaydi; FOR KEY SHARE — parallel birlashtirish tugashini kutadi
CREATE FUNCTION yuzplus_forbid_merged_product() RETURNS trigger
    LANGUAGE plpgsql AS
$$
DECLARE
    m BIGINT;
BEGIN
    SELECT merged_into INTO m FROM product WHERE id = NEW.product_id FOR KEY SHARE;
    IF m IS NOT NULL THEN
        RAISE EXCEPTION 'Mahsulot % birlashtirilgan (asosiy karta: %) — asosiy kartani tanlang', NEW.product_id, m
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

DROP TRIGGER batch_guard ON batch;
CREATE TRIGGER batch_guard BEFORE DELETE OR UPDATE ON batch FOR EACH ROW WHEN (NOT yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_batch_guard();
DROP TRIGGER branch_sale_line_locked ON branch_sale_line;
CREATE TRIGGER branch_sale_line_locked BEFORE INSERT OR DELETE OR UPDATE ON branch_sale_line FOR EACH ROW WHEN (NOT yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_branch_sale_locked();
DROP TRIGGER customer_return_line_append_only ON customer_return_line;
CREATE TRIGGER customer_return_line_append_only BEFORE DELETE OR UPDATE ON customer_return_line FOR EACH ROW WHEN (NOT yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_forbid_modification();
DROP TRIGGER expected_receipt_line_locked ON expected_receipt_line;
CREATE TRIGGER expected_receipt_line_locked BEFORE INSERT OR DELETE OR UPDATE ON expected_receipt_line FOR EACH ROW WHEN (NOT yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_expected_receipt_locked();
DROP TRIGGER inventory_count_line_locked ON inventory_count_line;
CREATE TRIGGER inventory_count_line_locked BEFORE INSERT OR DELETE OR UPDATE ON inventory_count_line FOR EACH ROW WHEN (NOT yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_inventory_count_locked();
DROP TRIGGER inventory_count_product_locked ON inventory_count_product;
CREATE TRIGGER inventory_count_product_locked BEFORE INSERT OR DELETE OR UPDATE ON inventory_count_product FOR EACH ROW WHEN (NOT yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_inventory_scope_locked();
DROP TRIGGER opening_balance_line_locked_guard ON opening_balance_line;
CREATE TRIGGER opening_balance_line_locked_guard BEFORE INSERT OR DELETE OR UPDATE ON opening_balance_line FOR EACH ROW WHEN (NOT yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_opening_locked_guard();
DROP TRIGGER opening_balance_line_locked ON opening_balance_line;
CREATE TRIGGER opening_balance_line_locked BEFORE INSERT OR DELETE OR UPDATE ON opening_balance_line FOR EACH ROW WHEN (NOT yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_opening_balance_locked();
DROP TRIGGER price_append_only ON price;
CREATE TRIGGER price_append_only BEFORE DELETE OR UPDATE ON price FOR EACH ROW WHEN (NOT yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_price_void_only();
DROP TRIGGER price_change_line_locked ON price_change_line;
CREATE TRIGGER price_change_line_locked BEFORE INSERT OR DELETE OR UPDATE ON price_change_line FOR EACH ROW WHEN (NOT yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_price_change_locked();
DROP TRIGGER product_code_history_append_only ON product_code_history;
CREATE TRIGGER product_code_history_append_only BEFORE DELETE OR UPDATE ON product_code_history FOR EACH ROW WHEN (NOT yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_forbid_modification();
DROP TRIGGER receipt_line_locked ON receipt_line;
CREATE TRIGGER receipt_line_locked BEFORE INSERT OR DELETE OR UPDATE ON receipt_line FOR EACH ROW WHEN (NOT yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_receipt_locked();
DROP TRIGGER sale_line_append_only ON sale_line;
CREATE TRIGGER sale_line_append_only BEFORE DELETE OR UPDATE ON sale_line FOR EACH ROW WHEN (NOT yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_forbid_modification();
DROP TRIGGER sales_order_line_locked ON sales_order_line;
CREATE TRIGGER sales_order_line_locked BEFORE INSERT OR DELETE OR UPDATE ON sales_order_line FOR EACH ROW WHEN (NOT yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_sales_order_locked();
DROP TRIGGER sales_return_line_append_only ON sales_return_line;
CREATE TRIGGER sales_return_line_append_only BEFORE DELETE OR UPDATE ON sales_return_line FOR EACH ROW WHEN (NOT yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_forbid_modification();
DROP TRIGGER stock_move_append_only ON stock_move;
CREATE TRIGGER stock_move_append_only BEFORE DELETE OR UPDATE ON stock_move FOR EACH ROW WHEN (NOT yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_forbid_modification();
DROP TRIGGER supplier_return_line_locked ON supplier_return_line;
CREATE TRIGGER supplier_return_line_locked BEFORE INSERT OR DELETE OR UPDATE ON supplier_return_line FOR EACH ROW WHEN (NOT yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_supplier_return_locked();
DROP TRIGGER warehouse_transfer_line_locked ON warehouse_transfer_line;
CREATE TRIGGER warehouse_transfer_line_locked BEFORE INSERT OR DELETE OR UPDATE ON warehouse_transfer_line FOR EACH ROW WHEN (NOT yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_warehouse_transfer_locked();
DROP TRIGGER write_off_line_locked ON write_off_line;
CREATE TRIGGER write_off_line_locked BEFORE INSERT OR DELETE OR UPDATE ON write_off_line FOR EACH ROW WHEN (NOT yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_write_off_locked();
DROP TRIGGER zone_transfer_line_locked ON zone_transfer_line;
CREATE TRIGGER zone_transfer_line_locked BEFORE INSERT OR DELETE OR UPDATE ON zone_transfer_line FOR EACH ROW WHEN (NOT yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_zone_transfer_locked();

CREATE TRIGGER batch_merge_guard BEFORE INSERT OR UPDATE OR DELETE ON batch
    FOR EACH ROW WHEN (yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_merge_only_product_id();
CREATE TRIGGER branch_sale_line_merge_guard BEFORE INSERT OR UPDATE OR DELETE ON branch_sale_line
    FOR EACH ROW WHEN (yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_merge_only_product_id();
CREATE TRIGGER customer_return_line_merge_guard BEFORE INSERT OR UPDATE OR DELETE ON customer_return_line
    FOR EACH ROW WHEN (yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_merge_only_product_id();
CREATE TRIGGER expected_receipt_line_merge_guard BEFORE INSERT OR UPDATE OR DELETE ON expected_receipt_line
    FOR EACH ROW WHEN (yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_merge_only_product_id();
CREATE TRIGGER inventory_count_line_merge_guard BEFORE INSERT OR UPDATE OR DELETE ON inventory_count_line
    FOR EACH ROW WHEN (yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_merge_only_product_id();
CREATE TRIGGER inventory_count_product_merge_guard BEFORE INSERT OR UPDATE OR DELETE ON inventory_count_product
    FOR EACH ROW WHEN (yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_merge_only_product_id();
CREATE TRIGGER opening_balance_line_merge_guard BEFORE INSERT OR UPDATE OR DELETE ON opening_balance_line
    FOR EACH ROW WHEN (yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_merge_only_product_id();
CREATE TRIGGER price_merge_guard BEFORE INSERT OR UPDATE OR DELETE ON price
    FOR EACH ROW WHEN (yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_merge_only_product_id();
CREATE TRIGGER price_change_line_merge_guard BEFORE INSERT OR UPDATE OR DELETE ON price_change_line
    FOR EACH ROW WHEN (yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_merge_only_product_id();
CREATE TRIGGER product_code_history_merge_guard BEFORE INSERT OR UPDATE OR DELETE ON product_code_history
    FOR EACH ROW WHEN (yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_merge_only_product_id();
CREATE TRIGGER receipt_line_merge_guard BEFORE INSERT OR UPDATE OR DELETE ON receipt_line
    FOR EACH ROW WHEN (yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_merge_only_product_id();
CREATE TRIGGER sale_line_merge_guard BEFORE INSERT OR UPDATE OR DELETE ON sale_line
    FOR EACH ROW WHEN (yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_merge_only_product_id();
CREATE TRIGGER sales_order_line_merge_guard BEFORE INSERT OR UPDATE OR DELETE ON sales_order_line
    FOR EACH ROW WHEN (yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_merge_only_product_id();
CREATE TRIGGER sales_return_line_merge_guard BEFORE INSERT OR UPDATE OR DELETE ON sales_return_line
    FOR EACH ROW WHEN (yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_merge_only_product_id();
CREATE TRIGGER stock_move_merge_guard BEFORE INSERT OR UPDATE OR DELETE ON stock_move
    FOR EACH ROW WHEN (yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_merge_only_product_id();
CREATE TRIGGER supplier_return_line_merge_guard BEFORE INSERT OR UPDATE OR DELETE ON supplier_return_line
    FOR EACH ROW WHEN (yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_merge_only_product_id();
CREATE TRIGGER warehouse_transfer_line_merge_guard BEFORE INSERT OR UPDATE OR DELETE ON warehouse_transfer_line
    FOR EACH ROW WHEN (yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_merge_only_product_id();
CREATE TRIGGER write_off_line_merge_guard BEFORE INSERT OR UPDATE OR DELETE ON write_off_line
    FOR EACH ROW WHEN (yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_merge_only_product_id();
CREATE TRIGGER zone_transfer_line_merge_guard BEFORE INSERT OR UPDATE OR DELETE ON zone_transfer_line
    FOR EACH ROW WHEN (yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_merge_only_product_id();

CREATE TRIGGER batch_merged_product BEFORE INSERT OR UPDATE OF product_id ON batch
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_merged_product();
CREATE TRIGGER branch_sale_line_merged_product BEFORE INSERT OR UPDATE OF product_id ON branch_sale_line
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_merged_product();
CREATE TRIGGER customer_return_line_merged_product BEFORE INSERT OR UPDATE OF product_id ON customer_return_line
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_merged_product();
CREATE TRIGGER expected_receipt_line_merged_product BEFORE INSERT OR UPDATE OF product_id ON expected_receipt_line
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_merged_product();
CREATE TRIGGER inventory_count_line_merged_product BEFORE INSERT OR UPDATE OF product_id ON inventory_count_line
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_merged_product();
CREATE TRIGGER inventory_count_product_merged_product BEFORE INSERT OR UPDATE OF product_id ON inventory_count_product
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_merged_product();
CREATE TRIGGER opening_balance_line_merged_product BEFORE INSERT OR UPDATE OF product_id ON opening_balance_line
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_merged_product();
CREATE TRIGGER price_merged_product BEFORE INSERT OR UPDATE OF product_id ON price
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_merged_product();
CREATE TRIGGER price_change_line_merged_product BEFORE INSERT OR UPDATE OF product_id ON price_change_line
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_merged_product();
CREATE TRIGGER product_barcode_merged_product BEFORE INSERT OR UPDATE OF product_id ON product_barcode
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_merged_product();
CREATE TRIGGER product_code_history_merged_product BEFORE INSERT OR UPDATE OF product_id ON product_code_history
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_merged_product();
CREATE TRIGGER product_daily_sales_merged_product BEFORE INSERT OR UPDATE OF product_id ON product_daily_sales
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_merged_product();
CREATE TRIGGER product_location_merged_product BEFORE INSERT OR UPDATE OF product_id ON product_location
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_merged_product();
CREATE TRIGGER receipt_line_merged_product BEFORE INSERT OR UPDATE OF product_id ON receipt_line
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_merged_product();
CREATE TRIGGER reference_compare_line_merged_product BEFORE INSERT OR UPDATE OF product_id ON reference_compare_line
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_merged_product();
CREATE TRIGGER reference_match_merged_product BEFORE INSERT OR UPDATE OF product_id ON reference_match
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_merged_product();
CREATE TRIGGER sale_line_merged_product BEFORE INSERT OR UPDATE OF product_id ON sale_line
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_merged_product();
CREATE TRIGGER sales_order_line_merged_product BEFORE INSERT OR UPDATE OF product_id ON sales_order_line
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_merged_product();
CREATE TRIGGER sales_return_line_merged_product BEFORE INSERT OR UPDATE OF product_id ON sales_return_line
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_merged_product();
CREATE TRIGGER sales_return_pending_merged_product BEFORE INSERT OR UPDATE OF product_id ON sales_return_pending
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_merged_product();
CREATE TRIGGER stock_balance_merged_product BEFORE INSERT OR UPDATE OF product_id ON stock_balance
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_merged_product();
CREATE TRIGGER stock_move_merged_product BEFORE INSERT OR UPDATE OF product_id ON stock_move
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_merged_product();
CREATE TRIGGER stock_reservation_merged_product BEFORE INSERT OR UPDATE OF product_id ON stock_reservation
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_merged_product();
CREATE TRIGGER supplier_return_line_merged_product BEFORE INSERT OR UPDATE OF product_id ON supplier_return_line
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_merged_product();
CREATE TRIGGER warehouse_transfer_line_merged_product BEFORE INSERT OR UPDATE OF product_id ON warehouse_transfer_line
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_merged_product();
CREATE TRIGGER write_off_line_merged_product BEFORE INSERT OR UPDATE OF product_id ON write_off_line
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_merged_product();
CREATE TRIGGER zone_transfer_line_merged_product BEFORE INSERT OR UPDATE OF product_id ON zone_transfer_line
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_merged_product();

INSERT INTO permission (key, module, description, grp, kind, page) VALUES
    ('products.merge', 'products', 'Mahsulotlar: dublikat kartalarni birlashtirish', 'ref', 'special', 'products');
INSERT INTO role_permission (role_id, permission_key)
SELECT r.id, 'products.merge' FROM role r WHERE r.code IN ('DIRECTOR', 'ADMIN')
ON CONFLICT DO NOTHING;
INSERT INTO role_permission_default (role_id, permission_key)
SELECT r.id, 'products.merge' FROM role r WHERE r.system AND r.code IN ('DIRECTOR', 'ADMIN')
ON CONFLICT DO NOTHING;
