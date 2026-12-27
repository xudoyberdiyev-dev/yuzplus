-- SERT (egasi 27.12.2026 10:38 tasdiqladi): dori partiyalarining sertifikatlari. Bitta sertifikat — koʻp partiya; partiyada bitta
-- amaldagi sertifikat, yangisi qoʻyilsa eskisi tarixda qoladi. Sertifikat va fayl oʻzgartirilmaydi va oʻchirilmaydi.
-- Savdo, pul va qoldiqqa taʼsiri yoʻq (faqat belgi). Orqaga mos: mavjud jadvallar oʻzgarmaydi.
CREATE TABLE product_certificate (
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    product_id    BIGINT        NOT NULL REFERENCES product (id),
    number        VARCHAR(64)   NOT NULL CHECK (btrim(number) <> ''),
    issuer        VARCHAR(200)  NOT NULL CHECK (btrim(issuer) <> ''),
    issued_on     DATE          NOT NULL,
    valid_until   DATE          NOT NULL,
    file_name     VARCHAR(200)  NOT NULL CHECK (btrim(file_name) <> ''),
    content_type  VARCHAR(40)   NOT NULL CHECK (content_type IN ('application/pdf', 'image/jpeg', 'image/png')),
    size_bytes    INTEGER       NOT NULL CHECK (size_bytes > 0 AND size_bytes <= 10485760),
    sha256        CHAR(64)      NOT NULL,
    data          BYTEA         NOT NULL,
    created_by    BIGINT        NOT NULL REFERENCES employee (id),
    created_at    TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CHECK (valid_until >= issued_on),
    CHECK (octet_length(data) = size_bytes)
);
CREATE INDEX product_certificate_product_idx ON product_certificate (product_id, id DESC);

CREATE TRIGGER product_certificate_append_only BEFORE UPDATE OR DELETE ON product_certificate
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_modification();

CREATE TABLE batch_certificate (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    batch_id        BIGINT       NOT NULL REFERENCES batch (id),
    certificate_id  BIGINT       NOT NULL REFERENCES product_certificate (id),
    created_by      BIGINT       NOT NULL REFERENCES employee (id),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    -- NULL — amalda; aks holda oʻrniga yangisi qoʻyilgan (tarix)
    replaced_at     TIMESTAMPTZ,
    replaced_by     BIGINT       REFERENCES employee (id),
    CHECK ((replaced_at IS NULL) = (replaced_by IS NULL))
);
-- Partiyada bir vaqtda bitta amaldagi sertifikat (parallel almashtirishda ham)
CREATE UNIQUE INDEX batch_certificate_current_uq ON batch_certificate (batch_id) WHERE replaced_at IS NULL;
CREATE INDEX batch_certificate_batch_idx ON batch_certificate (batch_id, id DESC);
CREATE INDEX batch_certificate_cert_idx ON batch_certificate (certificate_id);

-- Bogʻlanish oʻchirilmaydi; faqat bir marta «almashtirildi» deb belgilanadi
CREATE FUNCTION yuzplus_batch_certificate_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'batch_certificate: oʻchirib boʻlmaydi' USING ERRCODE = 'check_violation';
    END IF;
    IF OLD.replaced_at IS NOT NULL OR NEW.replaced_at IS NULL OR NEW.id <> OLD.id OR NEW.batch_id <> OLD.batch_id
            OR NEW.certificate_id <> OLD.certificate_id OR NEW.created_by <> OLD.created_by OR NEW.created_at <> OLD.created_at THEN
        RAISE EXCEPTION 'batch_certificate: tarix oʻzgartirilmaydi' USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER batch_certificate_guard BEFORE UPDATE OR DELETE ON batch_certificate
    FOR EACH ROW EXECUTE FUNCTION yuzplus_batch_certificate_guard();

-- Ruxsat: yuklash va almashtirish — Ombor mudiri, Bosh administrator, Direktor (koʻrish — stock.view)
INSERT INTO permission (key, module, description, grp, kind, page) VALUES
    ('certificates.manage', 'expiry', 'Sertifikatlar: yuklash va almashtirish', 'wh', 'special', 'expiry');

INSERT INTO role_permission (role_id, permission_key)
SELECT id, 'certificates.manage' FROM role WHERE code IN ('DIRECTOR', 'ADMIN', 'WAREHOUSE_MANAGER') ON CONFLICT DO NOTHING;
INSERT INTO role_permission_default (role_id, permission_key)
SELECT id, 'certificates.manage' FROM role WHERE code IN ('DIRECTOR', 'ADMIN', 'WAREHOUSE_MANAGER') ON CONFLICT DO NOTHING;

UPDATE role SET perm_version = perm_version + 1
WHERE id IN (SELECT role_id FROM role_permission WHERE permission_key = 'certificates.manage');
