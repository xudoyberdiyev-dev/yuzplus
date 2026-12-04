-- O26 (egasi 04.12.2026): markirovka kodlari egasi DORI QATORI bo'yicha («Mijozga» / «Zaxiraga»), markirovkachi tanlaydi.
-- Qator tanlovi bo'lmasa — buyurtma tanlovi (sales_order.codes_owner, O10b), u ham bo'lmasa — to'lov turidan.
-- sales_order_line qoralamadan keyin qulflangan (trigger), shuning uchun tanlov alohida jadvalda; har o'zgarish audit jurnalida.
CREATE TABLE sales_order_line_owner (
    line_id   BIGINT       PRIMARY KEY REFERENCES sales_order_line (id),
    order_id  BIGINT       NOT NULL REFERENCES sales_order (id),
    owner     VARCHAR(10)  NOT NULL CHECK (owner IN ('CUSTOMER', 'RESERVE')),
    set_by    BIGINT       NOT NULL REFERENCES employee (id),
    set_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX sales_order_line_owner_order_idx ON sales_order_line_owner (order_id);

-- «Zaxira kodlar»: buyurtma to'liq zaxiraga ketganmi yoki qisman (ayrim qatorlari) — filtr uchun; eski yozuvlar butun buyurtma bo'yicha edi.
ALTER TABLE reserve_code ADD COLUMN coverage VARCHAR(8) NOT NULL DEFAULT 'FULL' CHECK (coverage IN ('PARTIAL', 'FULL'));
COMMENT ON COLUMN reserve_code.coverage IS 'O26: FULL — buyurtmaning barcha markirovkali qatorlari zaxiraga; PARTIAL — ayrimlari';
