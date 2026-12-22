-- SA1-2: platforma xodimlari (design/superadmin «Xodimlar va rollar»): holat (bloklash sababi bilan), ism/email/telefon,
-- takliflar (havola 48 soat, bir martalik — bazada faqat SHA-256 xeshi) va super admin seanslari (roʻyxat, tugatish).
-- Orqaga mos: mavjud xodimlar — ACTIVE; eski kod yangi ustunlarni oʻqimaydi.

ALTER TABLE platform.platform_admin
    ADD COLUMN status         VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'BLOCKED')),
    ADD COLUMN full_name      VARCHAR(200),
    ADD COLUMN email          VARCHAR(254),
    ADD COLUMN phone          VARCHAR(32),
    ADD COLUMN invited_by     BIGINT REFERENCES platform.account (id),
    ADD COLUMN blocked_at     TIMESTAMPTZ,
    ADD COLUMN blocked_reason VARCHAR(500),
    ADD COLUMN updated_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    ADD CONSTRAINT platform_admin_blocked_check CHECK ((status = 'BLOCKED') = (blocked_at IS NOT NULL));
CREATE UNIQUE INDEX platform_admin_email_uq ON platform.platform_admin (lower(email)) WHERE email IS NOT NULL;

CREATE TABLE platform.platform_invite (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    token_hash  TEXT         NOT NULL UNIQUE,
    email       VARCHAR(254) NOT NULL CHECK (email ~ '^[^@\s]+@[^@\s]+\.[^@\s]+$'),
    full_name   VARCHAR(200) NOT NULL CHECK (btrim(full_name) <> ''),
    phone       VARCHAR(32),
    role        VARCHAR(16)  NOT NULL CHECK (role IN ('OWNER', 'SUPPORT', 'SALES', 'ACCOUNTANT')),
    invited_by  BIGINT       NOT NULL REFERENCES platform.account (id),
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    expires_at  TIMESTAMPTZ  NOT NULL,
    used_at     TIMESTAMPTZ,
    revoked_at  TIMESTAMPTZ,
    CHECK (expires_at > created_at),
    CHECK (used_at IS NULL OR revoked_at IS NULL)
);
-- bitta email — bitta ochiq taklif (eskirgani yangi taklifdan oldin bekor qilinadi)
CREATE UNIQUE INDEX platform_invite_open_uq ON platform.platform_invite (lower(email)) WHERE used_at IS NULL AND revoked_at IS NULL;

CREATE TABLE platform.platform_admin_session (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    session_hash TEXT         NOT NULL UNIQUE,
    account_id   BIGINT       NOT NULL REFERENCES platform.account (id),
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    last_seen_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    ip           VARCHAR(64),
    user_agent   VARCHAR(160),
    ended_at     TIMESTAMPTZ,
    end_reason   VARCHAR(16)  CHECK (end_reason IN ('LOGOUT', 'ENDED', 'BLOCKED', 'TOTP_RESET')),
    CHECK ((ended_at IS NULL) = (end_reason IS NULL))
);
CREATE INDEX platform_admin_session_open_idx ON platform.platform_admin_session (account_id) WHERE ended_at IS NULL;
COMMENT ON TABLE platform.platform_admin_session IS 'SA1-2: super admin seanslari — har soʻrovda tekshiriladi (tugatilgan seans darhol yaroqsiz)';
