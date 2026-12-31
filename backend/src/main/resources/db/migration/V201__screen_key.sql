-- TVM-1: televizor ekranlari uchun «ekran kaliti» — faqat koʻrish huquqli maxsus token (ombor yoki rahbar ekrani).
-- Bazada token emas, faqat SHA-256 xeshi saqlanadi (token yaratilganda bir marta koʻrsatiladi). Kalit faqat
-- /api/screen/** ekran endpointlariga kiradi; bekor qilingani darhol ishlamaydi. Yaratish/bekor qilish/ishlatish — auditda.
CREATE TABLE screen_key (
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name          VARCHAR(100) NOT NULL CHECK (btrim(name) <> ''),
    kind          VARCHAR(16)  NOT NULL CHECK (kind IN ('WAREHOUSE', 'MANAGER')),
    -- NULL — butun kompaniya (faqat barcha filiallarni koʻradigan xodim yaratadi)
    branch_id     BIGINT       REFERENCES branch (id),
    token_hash    CHAR(64)     NOT NULL UNIQUE,
    created_by    BIGINT       NOT NULL REFERENCES employee (id),
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    last_used_at  TIMESTAMPTZ,
    revoked_at    TIMESTAMPTZ,
    revoked_by    BIGINT       REFERENCES employee (id),
    CHECK ((revoked_at IS NULL) = (revoked_by IS NULL))
);
CREATE INDEX screen_key_branch_idx ON screen_key (branch_id, created_at DESC);

-- Bekor qilingan kalit qayta tiklanmaydi va kalit maʼlumoti (tur, filial, xesh) oʻzgartirilmaydi
CREATE FUNCTION screen_key_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'screen_key: oʻchirib boʻlmaydi';
    END IF;
    IF OLD.revoked_at IS NOT NULL AND (NEW.revoked_at IS DISTINCT FROM OLD.revoked_at OR NEW.revoked_by IS DISTINCT FROM OLD.revoked_by) THEN
        RAISE EXCEPTION 'screen_key: bekor qilingan kalit qayta tiklanmaydi';
    END IF;
    IF NEW.kind <> OLD.kind OR NEW.branch_id IS DISTINCT FROM OLD.branch_id OR NEW.token_hash <> OLD.token_hash
            OR NEW.created_by <> OLD.created_by OR NEW.created_at <> OLD.created_at THEN
        RAISE EXCEPTION 'screen_key: kalit maʼlumoti oʻzgarmaydi';
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER screen_key_guard
    BEFORE UPDATE OR DELETE ON screen_key
    FOR EACH ROW EXECUTE FUNCTION screen_key_guard();
