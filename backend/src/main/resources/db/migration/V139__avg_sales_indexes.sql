-- T8-4: taʼminotchi yetkazish muddati allaqachon bor (counterparty_branch_terms.supplier_delivery_days, V70) — V138 dagi
-- takroriy ustun olib tashlanadi. «Oʻrtacha sotuv» batafsil oynasi (< 300 ms) uchun mahsulot boʻyicha indekslar.
ALTER TABLE counterparty_branch_terms DROP COLUMN supplier_lead_days;

CREATE INDEX IF NOT EXISTS sale_line_product_idx ON sale_line (product_id);
CREATE INDEX IF NOT EXISTS sales_return_line_product_idx ON sales_return_line (product_id);
CREATE INDEX IF NOT EXISTS receipt_line_product_idx ON receipt_line (product_id);
