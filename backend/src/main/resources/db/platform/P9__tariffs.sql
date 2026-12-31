-- SA2-1: tariflar (Qoidalar.dc.html «Tariflar va limitlar») va kompaniyaning tarifi/sinov muddati.
-- Narx — NUMERIC(18,2). Modullar — CompanyModule kalitlari (umumiy yadro — katalog, ombor, kirim, … — doim bor, tarifga kirmaydi).
CREATE TABLE platform.tariff (
    id                 BIGINT        PRIMARY KEY CHECK (id > 0),
    code               VARCHAR(16)   NOT NULL UNIQUE CHECK (code ~ '^[A-Z_]{2,16}$'),
    name               VARCHAR(100)  NOT NULL CHECK (btrim(name) <> ''),
    price              NUMERIC(18,2) NOT NULL CHECK (price >= 0),
    max_branches       INTEGER       NOT NULL CHECK (max_branches > 0),
    max_users          INTEGER       NOT NULL CHECK (max_users > 0),
    max_warehouses     INTEGER       NOT NULL CHECK (max_warehouses > 0),
    extra_branch_price NUMERIC(18,2) NOT NULL CHECK (extra_branch_price >= 0),
    extra_user_price   NUMERIC(18,2) NOT NULL CHECK (extra_user_price >= 0),
    modules            TEXT[]        NOT NULL DEFAULT '{}',
    status             VARCHAR(16)   NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'ARCHIVED')),
    sort_order         INTEGER       NOT NULL DEFAULT 0,
    created_at         TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at         TIMESTAMPTZ   NOT NULL DEFAULT now(),
    version            BIGINT        NOT NULL DEFAULT 0
);
COMMENT ON TABLE platform.tariff IS 'SA2: tariflar; narx/limit oʻzgarishi (30 kun oldin eʼlon) — SA3';

INSERT INTO platform.tariff (id, code, name, price, max_branches, max_users, max_warehouses, extra_branch_price, extra_user_price, modules, sort_order)
VALUES
    (1, 'START', 'Start', 750000.00, 1, 10, 1, 250000.00, 150000.00,
        ARRAY['mod_batch_expiry', 'mod_pharma', 'mod_fractional_qty', 'mod_tara'], 1),
    (2, 'BUSINESS', 'Biznes', 1200000.00, 3, 25, 3, 250000.00, 150000.00,
        ARRAY['mod_batch_expiry', 'mod_marking', 'mod_driver_app', 'mod_pharma', 'mod_fractional_qty', 'mod_tara'], 2),
    (3, 'CORPORATE', 'Korporativ', 2500000.00, 10, 100, 10, 250000.00, 150000.00,
        ARRAY['mod_batch_expiry', 'mod_marking', 'mod_driver_app', 'mod_pharma', 'mod_fractional_qty', 'mod_tara'], 3);

-- mavjud kompaniyalar (1-kompaniya — pilot) → Korporativ; yangilari ustada tanlanadi (DEFAULT — eski chaqiruvlar uchun)
ALTER TABLE platform.company ADD COLUMN tariff_id BIGINT NOT NULL DEFAULT 3 REFERENCES platform.tariff (id);
ALTER TABLE platform.company ADD COLUMN trial_ends_at TIMESTAMPTZ;
COMMENT ON COLUMN platform.company.trial_ends_at IS 'SA2: sinov tugashi (TRIAL holatida); yaratishdan jami ≤ 30 kun';
UPDATE platform.company SET trial_ends_at = created_at + INTERVAL '14 days' WHERE status = 'TRIAL' AND trial_ends_at IS NULL;
CREATE INDEX company_tin_idx ON platform.company (tin) WHERE tin IS NOT NULL;
