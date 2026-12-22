-- INT-1 (V2): Asl Belgisi — buyurtma markirovka kodlarini tekshirish natijasi va «qatʼiy rejim» sozlamasi.
-- Faqat oʻqish usullari (POST /public/api/cod/public/codes); davlat tizimida hech narsa oʻzgartirilmaydi.
-- Orqaga mos: yangi jadval va standart qiymatli yangi ustun.

-- Qatʼiy rejim (filial × provayder): yoqilgan boʻlsa markirovkani yakunlashdan oldin joriy kodlar boʻyicha tekshiruv boʻlishi va
-- unda aniq muammo boʻlmasligi shart. Standart — oʻchiq (ogohlantirish rejimi: buyurtma toʻxtamaydi).
ALTER TABLE integration_connection ADD COLUMN strict_codes BOOLEAN NOT NULL DEFAULT false;
COMMENT ON COLUMN integration_connection.strict_codes IS 'INT-1: qatʼiy rejim — aniq muammoli kod boʻlsa markirovkani yakunlab boʻlmaydi (xizmat ishlamasa — toʻxtatmaydi)';

-- Har tekshiruv — yangi qator (tarix; oxirgisi koʻrsatiladi). Kalit bu yerda yoʻq.
CREATE TABLE integration_code_check (
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    order_id      BIGINT       NOT NULL REFERENCES sales_order (id),
    branch_id     BIGINT       NOT NULL REFERENCES branch (id),
    checked_by    BIGINT       NOT NULL REFERENCES employee (id),
    checked_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    total         INT          NOT NULL CHECK (total >= 0),
    ok            INT          NOT NULL CHECK (ok >= 0),
    problems      INT          NOT NULL CHECK (problems >= 0),
    unverified    INT          NOT NULL CHECK (unverified >= 0),
    -- tekshirilgan faol kodlar (id) toʻplamining SHA-256 si: kodlar oʻzgarsa natija «eskirgan»
    fingerprint   CHAR(64)     NOT NULL,
    -- xizmat xatosi (i18n kaliti), masalan integration.providerTimeout; boʻlmasa NULL
    service_error VARCHAR(100),
    -- faqat muammoli / tekshirib boʻlmagan kodlar: [{markId, code, product, issue, status}] (koʻpi bilan 2 000 ta)
    items         JSONB        NOT NULL DEFAULT '[]'::jsonb,
    CHECK (ok + problems + unverified = total)
);
CREATE INDEX integration_code_check_order_idx ON integration_code_check (order_id, id DESC);

COMMENT ON TABLE integration_code_check IS 'INT-1: Asl Belgisi kod tekshiruvi natijasi (buyurtma boʻyicha tarix)';
