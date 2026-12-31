-- SA6-6b: hujjat versiyasi qoralamasi (dizayn «Sozlamalar 12b» — «Qoralama» holati, «2.2 qoralamasidan» eʼlon qilish; docs/v2/SA6-reja.md).
-- Qoralama — alohida jadval: platform.legal_document ga (ERP qabul oynasi, «Qabul qilmaganlar», sanoq) umuman tushmaydi, shuning uchun
-- hech kimga koʻrinmaydi va hech kimni bloklamaydi. Eʼlon qilinmaguncha tahrirlanadi va oʻchiriladi; eʼlon qilinganda legal_document ga
-- (P24 qoidalari: ≥ 30 kun, oʻzgarmaydi) yoziladi va qoralama shu versiyaga bogʻlanib qotadi (trigger — oʻzgartirib ham, oʻchirib ham
-- boʻlmaydi). Har tur uchun bittagina ochiq qoralama. Maydonlar qoralamada ixtiyoriy (toʻliq tekshiruv — eʼlon paytida).
-- Yangi jadval — eski kod unga tegmaydi (orqaga mos).

CREATE TABLE platform.legal_draft (
    id                    BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    kind                  VARCHAR(20)   NOT NULL CHECK (kind IN ('OFFER', 'PRIVACY', 'PERSONAL_DATA')),
    version               VARCHAR(20)   CHECK (version ~ '^[0-9]{1,4}(\.[0-9]{1,4}){0,2}$'),
    summary_latn          VARCHAR(2000) CHECK (btrim(summary_latn) <> ''),
    summary_ru            VARCHAR(2000) CHECK (btrim(summary_ru) <> ''),
    body_latn             TEXT          CHECK (btrim(body_latn) <> '' AND length(body_latn) <= 200000),
    body_ru               TEXT          CHECK (btrim(body_ru) <> '' AND length(body_ru) <= 200000),
    effective_on          DATE,
    created_at            TIMESTAMPTZ   NOT NULL DEFAULT now(),
    created_by            BIGINT        NOT NULL REFERENCES platform.account (id),
    updated_at            TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_by            BIGINT        NOT NULL REFERENCES platform.account (id),
    -- optimistik qulf (ikki oynada bir vaqtda tahrirlash)
    row_version           BIGINT        NOT NULL DEFAULT 0,
    published_document_id BIGINT        UNIQUE REFERENCES platform.legal_document (id),
    published_at          TIMESTAMPTZ,
    CHECK ((published_document_id IS NULL) = (published_at IS NULL))
);
CREATE UNIQUE INDEX legal_draft_open_uq ON platform.legal_draft (kind) WHERE published_document_id IS NULL;
COMMENT ON TABLE platform.legal_draft IS 'SA6-6b: hujjat versiyasi qoralamasi (eʼlon qilinmaguncha tahrirlanadi, hech kimga koʻrinmaydi)';

CREATE FUNCTION platform.legal_draft_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.published_document_id IS NOT NULL THEN
        RAISE EXCEPTION 'legal_draft: eʼlon qilingan qoralamani oʻzgartirib yoki oʻchirib boʻlmaydi'
            USING ERRCODE = 'insufficient_privilege';
    END IF;
    IF TG_OP = 'DELETE' THEN
        RETURN OLD;
    END IF;
    -- eʼlon: bogʻlanish bir marta qoʻyiladi, tur oʻzgarmaydi
    IF NEW.kind <> OLD.kind THEN
        RAISE EXCEPTION 'legal_draft: qoralama turini oʻzgartirib boʻlmaydi' USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER legal_draft_guard BEFORE UPDATE OR DELETE ON platform.legal_draft
    FOR EACH ROW EXECUTE FUNCTION platform.legal_draft_guard();
CREATE TRIGGER legal_draft_no_truncate BEFORE TRUNCATE ON platform.legal_draft
    FOR EACH STATEMENT EXECUTE FUNCTION platform.legal_immutable();
