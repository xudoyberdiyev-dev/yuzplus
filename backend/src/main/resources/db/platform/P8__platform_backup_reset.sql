-- SA1-3: super admin zaxira kodlari (10 ta, «XXXX-XXXX», bir martalik) — telefon yoʻqolsa kirish uchun.
-- Bazada faqat HMAC-SHA256 (server kaliti bilan) xeshi; ilova ulanganda va qayta yaratilganda bir marta koʻrsatiladi.
CREATE TABLE platform.platform_backup_code (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    account_id BIGINT      NOT NULL REFERENCES platform.account (id),
    code_hash  TEXT        NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    used_at    TIMESTAMPTZ,
    UNIQUE (account_id, code_hash)
);
CREATE INDEX platform_backup_code_open_idx ON platform.platform_backup_code (account_id) WHERE used_at IS NULL;

-- SA1-3: parolni tiklash havolasi (1 soat, bir martalik; bazada faqat SHA-256 xeshi). Pochta xizmati ulanmaguncha
-- havolani Egasi xodim panelidan yaratadi; «Parolni unutdim» soʻrovi auditga yoziladi.
CREATE TABLE platform.platform_password_reset (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    token_hash TEXT        NOT NULL UNIQUE,
    account_id BIGINT      NOT NULL REFERENCES platform.account (id),
    created_by BIGINT      NOT NULL REFERENCES platform.account (id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at TIMESTAMPTZ NOT NULL,
    used_at    TIMESTAMPTZ,
    revoked_at TIMESTAMPTZ,
    CHECK (expires_at > created_at)
);
-- taklif qabul qilinganda yaratilgan hisob (audit uchun)
ALTER TABLE platform.platform_invite ADD COLUMN account_id BIGINT REFERENCES platform.account (id);
