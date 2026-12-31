-- SA0-2: platforma (barcha kompaniyalar uchun umumiy) — kompaniyalar roʻyxati, «100+ ID» hisoblar, aʼzoliklar,
-- super admin va platforma auditi. Kompaniya ichki maʼlumoti bu yerda YOʻQ (u oʻz sxemasida).

CREATE TABLE platform.company (
    id          BIGINT       PRIMARY KEY CHECK (id > 0),
    name        VARCHAR(200) NOT NULL CHECK (btrim(name) <> ''),
    tin         VARCHAR(14)  CHECK (tin ~ '^[0-9]{9,14}$'),
    industry    VARCHAR(16)  NOT NULL DEFAULT 'PHARMA' CHECK (industry IN ('PHARMA', 'FMCG', 'HOUSEHOLD', 'BUILDING', 'OTHER')),
    schema_name VARCHAR(32)  NOT NULL UNIQUE CHECK (schema_name ~ '^(public|c_[0-9]{4,9})$'),
    status      VARCHAR(16)  NOT NULL DEFAULT 'TRIAL' CHECK (status IN ('TRIAL', 'ACTIVE', 'SUSPENDED')),
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    created_by  BIGINT,
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    version     BIGINT       NOT NULL DEFAULT 0,
    CHECK ((id = 1) = (schema_name = 'public'))
);
CREATE SEQUENCE platform.company_id_seq START WITH 2 OWNED BY platform.company.id;

CREATE TABLE platform.account (
    id                    BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    login                 VARCHAR(64)  NOT NULL CHECK (login ~ '^[a-z0-9._-]{3,64}$'),
    phone                 VARCHAR(32),
    password_hash         VARCHAR(255) NOT NULL,
    must_change_password  BOOLEAN      NOT NULL DEFAULT true,
    status                VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'BLOCKED')),
    failed_login_count    INTEGER      NOT NULL DEFAULT 0 CHECK (failed_login_count >= 0),
    last_login_at         TIMESTAMPTZ,
    totp_secret           VARCHAR(255),
    created_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
    version               BIGINT       NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX account_login_uq ON platform.account (login);
COMMENT ON TABLE platform.account IS '«100+ ID»: login global noyob; SA0-3 gacha manba — 1-kompaniya employee (ishga tushishda sinxronlanadi)';
COMMENT ON COLUMN platform.account.totp_secret IS 'Super admin 2FA (shifrlangan); SA0-5';

CREATE TABLE platform.membership (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    account_id   BIGINT      NOT NULL REFERENCES platform.account (id),
    company_id   BIGINT      NOT NULL REFERENCES platform.company (id),
    employee_id  BIGINT      NOT NULL,
    kind         VARCHAR(16) NOT NULL DEFAULT 'EMPLOYEE' CHECK (kind IN ('EMPLOYEE')),
    status       VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'BLOCKED')),
    last_used_at TIMESTAMPTZ,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (account_id, company_id),
    UNIQUE (company_id, employee_id)
);
CREATE INDEX membership_account_idx ON platform.membership (account_id, last_used_at DESC NULLS LAST);

CREATE TABLE platform.platform_admin (
    account_id  BIGINT      PRIMARY KEY REFERENCES platform.account (id),
    role        VARCHAR(16) NOT NULL DEFAULT 'OWNER' CHECK (role IN ('OWNER')),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE platform.platform_audit (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    occurred_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    account_id  BIGINT,
    action      VARCHAR(64)  NOT NULL,
    company_id  BIGINT,
    details     JSONB        NOT NULL DEFAULT '{}'::jsonb,
    ip          VARCHAR(64)
);
CREATE INDEX platform_audit_time_idx ON platform.platform_audit (occurred_at DESC);

-- Platforma auditi — faqat qoʻshiladi
CREATE FUNCTION platform.append_only() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'platform_audit faqat qoʻshiladi';
END
$$;
CREATE TRIGGER platform_audit_append_only BEFORE UPDATE OR DELETE ON platform.platform_audit
    FOR EACH ROW EXECUTE FUNCTION platform.append_only();
