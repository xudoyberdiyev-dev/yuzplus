-- SA6-6: hujjat versiyalari (dizayn «Sozlamalar 12b» F–J2; Qoidalar «Hujjat versiyalari»; docs/v2/SA6-reja.md).
-- Hujjat turlari: ommaviy oferta, maxfiylik siyosati, shaxsiy maʼlumotlarga ishlov berish shartlari. Matnni super admin (Egasi) oʻzi
-- kiritadi — migratsiyada hech qanday versiya yoʻq (standartda hech kim bloklanmaydi).
-- Qoidalar: yangi versiya kuchga kirishidan kamida 30 kun oldin eʼlon qilinadi (CHECK); eʼlon qilingan versiya oʻzgarmaydi va
-- oʻchirilmaydi (trigger); qabul yozuvi faqat qoʻshiladi (trigger). Har eʼlon va qabul platform_audit ga (SA6-1 zanjiri).
-- Holat (amaldagi / rejalashtirilgan / arxiv) — sanadan hisoblanadi, saqlanmaydi.
-- Yangi jadvallar — eski kod ularga tegmaydi (orqaga mos).

CREATE TABLE platform.legal_document (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    kind         VARCHAR(20)   NOT NULL CHECK (kind IN ('OFFER', 'PRIVACY', 'PERSONAL_DATA')),
    version      VARCHAR(20)   NOT NULL CHECK (version ~ '^[0-9]{1,4}(\.[0-9]{1,4}){0,2}$'),
    -- «Oʻzgarishlar qisqacha» — kompaniyalarga koʻrsatiladi (har qator — bitta band); oʻzbekcha majburiy, ruscha ixtiyoriy
    summary_latn VARCHAR(2000) NOT NULL CHECK (btrim(summary_latn) <> ''),
    summary_ru   VARCHAR(2000) CHECK (btrim(summary_ru) <> ''),
    body_latn    TEXT          NOT NULL CHECK (btrim(body_latn) <> '' AND length(body_latn) <= 200000),
    body_ru      TEXT          CHECK (btrim(body_ru) <> '' AND length(body_ru) <= 200000),
    -- Kuchga kirish sanasi (Toshkent vaqti bilan shu kun boshidan)
    effective_on DATE          NOT NULL,
    published_at TIMESTAMPTZ   NOT NULL DEFAULT now(),
    published_by BIGINT        NOT NULL REFERENCES platform.account (id),
    UNIQUE (kind, version),
    UNIQUE (kind, effective_on),
    CHECK (effective_on >= (published_at AT TIME ZONE 'Asia/Tashkent')::date + 30)
);
CREATE INDEX legal_document_kind_idx ON platform.legal_document (kind, effective_on DESC);
COMMENT ON TABLE platform.legal_document IS 'SA6-6: oferta / maxfiylik siyosati versiyalari (eʼlon qilingan — oʻzgarmaydi)';

CREATE TABLE platform.legal_acceptance (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    document_id BIGINT       NOT NULL REFERENCES platform.legal_document (id),
    -- Kompaniya oʻchirilsa ham yozuv qoladi (yuridik dalil) — shuning uchun tashqi kalit yoʻq
    company_id  BIGINT       NOT NULL,
    employee_id BIGINT       NOT NULL,
    full_name   VARCHAR(200) NOT NULL,
    accepted_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    ip          VARCHAR(64),
    user_agent  VARCHAR(300),
    -- Kompaniya bir versiyani bir marta qabul qiladi (istalgan administratori)
    UNIQUE (document_id, company_id)
);
CREATE INDEX legal_acceptance_company_idx ON platform.legal_acceptance (company_id);
COMMENT ON TABLE platform.legal_acceptance IS 'SA6-6: kompaniya administratorining hujjat versiyasini qabul qilgani (faqat qoʻshiladi)';

CREATE FUNCTION platform.legal_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% faqat qoʻshiladi: yozuvni oʻzgartirib yoki oʻchirib boʻlmaydi', TG_TABLE_NAME
        USING ERRCODE = 'insufficient_privilege';
END $$;

CREATE TRIGGER legal_document_immutable BEFORE UPDATE OR DELETE ON platform.legal_document
    FOR EACH ROW EXECUTE FUNCTION platform.legal_immutable();
CREATE TRIGGER legal_document_no_truncate BEFORE TRUNCATE ON platform.legal_document
    FOR EACH STATEMENT EXECUTE FUNCTION platform.legal_immutable();
CREATE TRIGGER legal_acceptance_immutable BEFORE UPDATE OR DELETE ON platform.legal_acceptance
    FOR EACH ROW EXECUTE FUNCTION platform.legal_immutable();
CREATE TRIGGER legal_acceptance_no_truncate BEFORE TRUNCATE ON platform.legal_acceptance
    FOR EACH STATEMENT EXECUTE FUNCTION platform.legal_immutable();
