-- KOʻCH-2 (V2): koʻchish ustasi — koʻchirish ishga tushirishlari (run) va `migration.run` ruxsati. Kompaniya sxemasida.
-- Orqaga mos: faqat yangi jadvallar va yangi ruxsat qatori; eski kod ularga murojaat qilmaydi.
-- Fayl matni saqlanmaydi (maxfiylik) — faqat nomi, hajmi, SHA-256 va boʻlimlar jami (reja 2.2).

CREATE TABLE migration_run (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    source       VARCHAR(16) NOT NULL CHECK (source IN ('SMARTUP', 'ONE_C', 'TEMPLATE')),
    opening_date DATE        NOT NULL,
    status       VARCHAR(16) NOT NULL DEFAULT 'CHECKED' CHECK (status IN ('CHECKED', 'APPLIED', 'POSTED', 'FAILED')),
    summary      JSONB       NOT NULL,
    created_by   BIGINT      NOT NULL REFERENCES employee (id),
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    applied_at   TIMESTAMPTZ,
    version      INT         NOT NULL DEFAULT 0
);

CREATE INDEX migration_run_created_idx ON migration_run (created_at DESC);

COMMENT ON TABLE migration_run IS 'KOʻCH: koʻchish ustasining bitta ishga tushirilishi (tekshirish → qoʻllash → solishtirish)';
COMMENT ON COLUMN migration_run.summary IS 'Varaqlar turi va boʻlimlar jami (qatorlar, dona, summa — satr); fayl matni emas';

CREATE TABLE migration_run_file (
    run_id BIGINT       NOT NULL REFERENCES migration_run (id) ON DELETE CASCADE,
    seq    INT          NOT NULL,
    name   VARCHAR(255) NOT NULL,
    size   BIGINT       NOT NULL CHECK (size >= 0),
    sha256 CHAR(64)     NOT NULL CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    PRIMARY KEY (run_id, seq)
);

-- «Bu fayl allaqachon koʻchirilgan» ogohlantirishi uchun (reja 2.3, idempotentlik)
CREATE INDEX migration_run_file_sha_idx ON migration_run_file (sha256);

-- Run → u yaratgan boshlangʻich qoldiq hujjatlari (KOʻCH-3 qoʻllash, KOʻCH-5 solishtirish)
CREATE TABLE migration_run_doc (
    run_id BIGINT      NOT NULL REFERENCES migration_run (id) ON DELETE CASCADE,
    kind   VARCHAR(16) NOT NULL CHECK (kind IN ('GOODS', 'CUSTOMER_DEBT', 'SUPPLIER_DEBT', 'MONEY')),
    doc_id BIGINT      NOT NULL,
    PRIMARY KEY (run_id, kind, doc_id)
);

-- Ruxsat: standart — Direktor va Bosh administrator (reja 6-boʻlim, 4-savol tavsiyasi). Qoʻllashda mavjud ruxsatlar ham tekshiriladi.
INSERT INTO permission (key, module, description, grp, kind, page) VALUES
    ('migration.run', 'opening', 'Koʻchish ustasi: SmartUp / 1C / Excel’dan koʻchirish', 'admin', 'special', 'opening');

INSERT INTO role_permission (role_id, permission_key)
SELECT r.id, 'migration.run' FROM role r WHERE r.code IN ('DIRECTOR', 'ADMIN')
ON CONFLICT DO NOTHING;
INSERT INTO role_permission_default (role_id, permission_key)
SELECT r.id, 'migration.run' FROM role r WHERE r.code IN ('DIRECTOR', 'ADMIN')
ON CONFLICT DO NOTHING;

UPDATE role SET perm_version = perm_version + 1
WHERE id IN (SELECT role_id FROM role_permission WHERE permission_key = 'migration.run');
