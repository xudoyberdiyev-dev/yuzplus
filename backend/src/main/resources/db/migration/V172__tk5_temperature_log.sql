-- TK-5 (egasi 21.12.2026 00:10 tasdiqladi): Harorat jurnali (GDP) — omborlardagi sovutkich va xonalar (nuqtalar), kuniga 2 marta
-- oʻlchov; meʼyordan chiqsa sabab va chora majburiy, Direktor va Ombor mudiriga xabar. Jurnal tekshiruv uchun — faqat qoʻshiladi.
CREATE TABLE temp_point (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    warehouse_id BIGINT       NOT NULL REFERENCES warehouse (id),
    name         VARCHAR(80)  NOT NULL CHECK (btrim(name) <> ''),
    min_c        NUMERIC(4, 1) NOT NULL CHECK (min_c BETWEEN -40 AND 60),
    max_c        NUMERIC(4, 1) NOT NULL CHECK (max_c BETWEEN -40 AND 60),
    active       BOOLEAN      NOT NULL DEFAULT true,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CHECK (min_c < max_c)
);
CREATE UNIQUE INDEX temp_point_name_uq ON temp_point (warehouse_id, lower(btrim(name)));

-- Oʻlchov: oraliq oʻlchov paytidagi holatda saqlanadi (keyin nuqta oraligʻi oʻzgarsa ham jurnal oʻzgarmaydi).
CREATE TABLE temp_reading (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    point_id     BIGINT        NOT NULL REFERENCES temp_point (id),
    value_c      NUMERIC(4, 1) NOT NULL CHECK (value_c BETWEEN -40 AND 60),
    min_c        NUMERIC(4, 1) NOT NULL,
    max_c        NUMERIC(4, 1) NOT NULL,
    out_of_range BOOLEAN       NOT NULL,
    reason       VARCHAR(300)  CHECK (reason IS NULL OR btrim(reason) <> ''),
    action       VARCHAR(300)  CHECK (action IS NULL OR btrim(action) <> ''),
    employee_id  BIGINT        NOT NULL REFERENCES employee (id),
    measured_at  TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CHECK (out_of_range = (value_c < min_c OR value_c > max_c)),
    CHECK (NOT out_of_range OR (reason IS NOT NULL AND action IS NOT NULL))
);
CREATE INDEX temp_reading_point_idx ON temp_reading (point_id, measured_at DESC);

CREATE FUNCTION yuzplus_temp_reading_append_only() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'temp_reading: faqat qoʻshiladi' USING ERRCODE = 'check_violation';
END;
$$;
CREATE TRIGGER temp_reading_append_only BEFORE UPDATE OR DELETE ON temp_reading
    FOR EACH ROW EXECUTE FUNCTION yuzplus_temp_reading_append_only();

-- Ruxsatlar: oʻlchov yozish va jurnal; nuqtalarni sozlash — Ombor mudiri, Filial rahbari, Direktor, Bosh administrator.
INSERT INTO permission (key, module, description, grp, kind, page) VALUES
    ('temp.log', 'temperature', 'Harorat jurnali: oʻlchov yozish va koʻrish', 'wh', 'create', 'temperature'),
    ('temp.manage', 'temperature', 'Harorat jurnali: nuqtalar (sovutkich, xona) va meʼyorlarini sozlash', 'wh', 'special', 'temperature');

INSERT INTO role_permission (role_id, permission_key)
SELECT r.id, k FROM role r CROSS JOIN (VALUES ('temp.log'), ('temp.manage')) AS p (k)
WHERE r.code IN ('WAREHOUSE_MANAGER', 'BRANCH_MANAGER', 'DIRECTOR', 'ADMIN') ON CONFLICT DO NOTHING;
INSERT INTO role_permission_default (role_id, permission_key)
SELECT r.id, k FROM role r CROSS JOIN (VALUES ('temp.log'), ('temp.manage')) AS p (k)
WHERE r.code IN ('WAREHOUSE_MANAGER', 'BRANCH_MANAGER', 'DIRECTOR', 'ADMIN') ON CONFLICT DO NOTHING;

UPDATE role SET perm_version = perm_version + 1
WHERE id IN (SELECT role_id FROM role_permission WHERE permission_key = 'temp.log');
