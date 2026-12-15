-- V1Y-5 K6: hisobotlar — foydalanuvchining sevimlilari va saqlangan filtrlari (shaxsiy sozlama, filialga bogʻlanmaydi).
CREATE TABLE user_report_favorite (
    employee_id BIGINT       NOT NULL REFERENCES employee (id) ON DELETE CASCADE,
    report_key  VARCHAR(60)  NOT NULL CHECK (report_key ~ '^[a-z][a-z0-9-]*(/[a-z][a-z0-9-]*)?$'),
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (employee_id, report_key)
);

CREATE TABLE user_report_filter (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    employee_id BIGINT       NOT NULL REFERENCES employee (id) ON DELETE CASCADE,
    report_key  VARCHAR(60)  NOT NULL CHECK (report_key ~ '^[a-z][a-z0-9-]*(/[a-z][a-z0-9-]*)?$'),
    name        VARCHAR(60)  NOT NULL CHECK (btrim(name) <> ''),
    params      JSONB        NOT NULL DEFAULT '{}'::jsonb
        CHECK (jsonb_typeof(params) = 'object' AND octet_length(params::text) <= 4096),
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX ux_user_report_filter_name ON user_report_filter (employee_id, report_key, lower(name));
