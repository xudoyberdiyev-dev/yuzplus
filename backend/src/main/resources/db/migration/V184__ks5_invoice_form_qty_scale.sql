-- KS5-5: tahrirlangan hisob-faktura shakli qatorlarida miqdor aniqligi (qty — kichik birlikda, haqiqiy × 10^qty_scale).
-- Mavjud qatorlar — 0 (dona), natija oʻzgarmaydi.
ALTER TABLE order_invoice_edit_row
    ADD COLUMN qty_scale SMALLINT NOT NULL DEFAULT 0 CHECK (qty_scale BETWEEN 0 AND 3);
