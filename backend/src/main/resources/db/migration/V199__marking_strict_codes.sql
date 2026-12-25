-- MK2 (egasi 23.12.2026 13:57): qatʼiy rejim — «Kirimda yoʻq kod markirovkadan oʻtmaydi» (markingStrictCodes).
-- 0 — oʻchiq (standart): MK1 ogohlantirish rejimi oʻzgarmaydi; 1 — reyestrda yoʻq kod faqat «kodsiz qoldiq» tugaganda rad etiladi
-- boshqa filial / ombor / holatdagi kod va quti kodi rad etiladi, yakunlashda qayta tekshiriladi. Faqat «Yangi imkoniyatlar» kaliti bilan.
INSERT INTO app_setting (key, value) VALUES ('markingStrictCodes', 0) ON CONFLICT (key) DO NOTHING;

-- MK2: inventarizatsiya kod boʻyicha — «Sanoq» holatida skanerlangan markirovka kodlari (faqat qoʻshiladi, qoldiqqa tegmaydi).
-- result: MATCH — reyestrda, shu filialda «Omborda»/«Zaxirada»; FOREIGN — reyestrda, lekin boshqa filial, shu filialning boshqa ombori yoki boshqa holat
-- (chiqib ketgan, qaytgan); UNKNOWN — reyestrda yoʻq (kodsiz qoldiq yoki kirimga kiritilmagan kod).
CREATE TABLE inventory_count_code (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    count_id    BIGINT       NOT NULL REFERENCES inventory_count (id),
    gtin        CHAR(14)     NOT NULL CHECK (gtin ~ '^[0-9]{14}$'),
    serial      VARCHAR(64)  NOT NULL CHECK (btrim(serial) <> ''),
    raw         VARCHAR(300) NOT NULL,
    product_id  BIGINT       REFERENCES product (id),
    code_id     BIGINT       REFERENCES marking_code (id),
    result      VARCHAR(8)   NOT NULL CHECK (result IN ('MATCH', 'FOREIGN', 'UNKNOWN')),
    scanned_by  BIGINT       NOT NULL REFERENCES employee (id),
    scanned_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    UNIQUE (count_id, gtin, serial)
);
CREATE INDEX inventory_count_code_count_idx ON inventory_count_code (count_id, id);

-- Faqat qoʻshiladi; kartalarni birlashtirishda (DP2) — faqat product_id oʻzgaradi
CREATE TRIGGER inventory_count_code_append_only BEFORE DELETE OR UPDATE ON inventory_count_code
    FOR EACH ROW WHEN (NOT yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_forbid_modification();
CREATE TRIGGER inventory_count_code_merge_guard BEFORE DELETE OR UPDATE ON inventory_count_code
    FOR EACH ROW WHEN (yuzplus_product_merging()) EXECUTE FUNCTION yuzplus_merge_only_product_id();
CREATE TRIGGER inventory_count_code_merged_product BEFORE INSERT OR UPDATE OF product_id ON inventory_count_code
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_merged_product();
