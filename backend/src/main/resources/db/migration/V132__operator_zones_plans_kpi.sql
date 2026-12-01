-- OK (egasi 01.12.2026): operator savdo zonalari, reja va KPI.

-- ===== OK1: zona → operator biriktirish (faqat qoʻshiladigan tarix) =====
-- OWNER — doimiy egasi (valid_from dan; employee_id NULL — biriktirilmagan); TEMP — muddatli vaqtincha (dan–gacha, masalan taʼtil);
-- CANCEL — TEMP yozuvini bekor qilish (cancels_id). Bir sanada zona egasi — bitta operator (sales_zone_operator_on).
CREATE TABLE sales_zone_operator (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    zone_id      BIGINT       NOT NULL REFERENCES sales_zone (id),
    kind         VARCHAR(8)   NOT NULL CHECK (kind IN ('OWNER', 'TEMP', 'CANCEL')),
    employee_id  BIGINT       REFERENCES employee (id),
    valid_from   DATE         NOT NULL,
    valid_to     DATE,
    cancels_id   BIGINT       REFERENCES sales_zone_operator (id),
    note         VARCHAR(300),
    created_by   BIGINT       NOT NULL REFERENCES employee (id),
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CHECK (kind <> 'TEMP' OR (employee_id IS NOT NULL AND valid_to IS NOT NULL AND valid_to >= valid_from)),
    CHECK (kind <> 'CANCEL' OR cancels_id IS NOT NULL),
    CHECK (kind = 'TEMP' OR valid_to IS NULL)
);
CREATE INDEX sales_zone_operator_zone_idx ON sales_zone_operator (zone_id, kind, valid_from);
CREATE INDEX sales_zone_operator_emp_idx ON sales_zone_operator (employee_id);
CREATE TRIGGER sales_zone_operator_append_only
    BEFORE UPDATE OR DELETE ON sales_zone_operator
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_modification();

-- Zona shu sanada kimga tegishli: bekor qilinmagan TEMP (oxirgisi) ustun, aks holda oxirgi OWNER.
CREATE FUNCTION sales_zone_operator_on(z BIGINT, d DATE) RETURNS BIGINT
    LANGUAGE sql STABLE PARALLEL SAFE AS $$
SELECT coalesce(
    (SELECT t.employee_id FROM sales_zone_operator t
     WHERE t.zone_id = z AND t.kind = 'TEMP' AND d BETWEEN t.valid_from AND t.valid_to
       AND NOT EXISTS (SELECT 1 FROM sales_zone_operator c WHERE c.kind = 'CANCEL' AND c.cancels_id = t.id)
     ORDER BY t.id DESC LIMIT 1),
    (SELECT o.employee_id FROM sales_zone_operator o
     WHERE o.zone_id = z AND o.kind = 'OWNER' AND o.valid_from <= d
     ORDER BY o.valid_from DESC, o.id DESC LIMIT 1))
$$;

-- Sotuv qaysi operatorga yozilgani — sotuv paytida qotiriladi (mijoz keyin boshqa zonaga oʻtsa ham oʻzgarmaydi).
CREATE TABLE sale_operator_attr (
    sale_id      BIGINT       PRIMARY KEY REFERENCES sale (id),
    zone_id      BIGINT       REFERENCES sales_zone (id),
    operator_id  BIGINT       REFERENCES employee (id),
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX sale_operator_attr_op_idx ON sale_operator_attr (operator_id);
CREATE TRIGGER sale_operator_attr_append_only
    BEFORE UPDATE OR DELETE ON sale_operator_attr
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_modification();

-- Sotuv → operator: qotirilgani boʻlsa — u; eski sotuvlar (OK dan oldingi) — mijozning shu filialdagi zonasi egasi sotuv sanasida.
CREATE VIEW sale_operator_v AS
SELECT sa.id AS sale_id, sa.number, sa.branch_id, sa.customer_id, sa.sale_date, sa.total, sa.due_date, sa.status,
       CASE WHEN a.sale_id IS NOT NULL THEN a.operator_id
            WHEN t.sales_zone_id IS NOT NULL THEN sales_zone_operator_on(t.sales_zone_id, sa.sale_date) END AS operator_id
FROM sale sa
LEFT JOIN sale_operator_attr a ON a.sale_id = sa.id
LEFT JOIN counterparty_branch_terms t ON t.counterparty_id = sa.customer_id AND t.branch_id = sa.branch_id;

-- ===== OK3: savdo rejasi =====
CREATE TABLE sales_plan (
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    operator_id   BIGINT         NOT NULL REFERENCES employee (id),
    period_kind   VARCHAR(8)     NOT NULL CHECK (period_kind IN ('MONTH', 'WEEK', 'CUSTOM')),
    date_from     DATE           NOT NULL,
    date_to       DATE           NOT NULL CHECK (date_to >= date_from),
    plan_amount   NUMERIC(18, 2) NOT NULL CHECK (plan_amount > 0),
    kpi_pct       NUMERIC(5, 2)  NOT NULL CHECK (kpi_pct >= 0 AND kpi_pct <= 100),
    over_pct      NUMERIC(5, 2)  NOT NULL CHECK (over_pct >= 0 AND over_pct <= 100),
    note          VARCHAR(300),
    active        BOOLEAN        NOT NULL DEFAULT true,
    created_by    BIGINT         NOT NULL REFERENCES employee (id),
    created_at    TIMESTAMPTZ    NOT NULL DEFAULT now(),
    updated_by    BIGINT         REFERENCES employee (id),
    updated_at    TIMESTAMPTZ    NOT NULL DEFAULT now(),
    version       BIGINT         NOT NULL DEFAULT 0
);
CREATE INDEX sales_plan_operator_idx ON sales_plan (operator_id, date_from);

-- ===== Ruxsatlar =====
INSERT INTO permission (key, module, description, grp, kind, page) VALUES
    ('salesZones.assign', 'salesZones', 'Savdo zonalari: operatorga biriktirish (vaqtincha ham)', 'ref', 'special', 'salesZones'),
    ('clients.zoneOnly', 'clients', 'Mijozlar: faqat oʻziga biriktirilgan savdo zonalari (operator cheklovi)', 'sales', 'special', 'clients'),
    ('kpi.view', 'reports', 'Operatorlar KPI: koʻrish va eksport', 'rep', 'view', 'kpi'),
    ('kpi.plan', 'reports', 'Savdo rejalari: yaratish va tahrirlash', 'rep', 'create', 'kpi');

INSERT INTO role_permission (role_id, permission_key)
SELECT r.id, k.key FROM role r CROSS JOIN (VALUES ('salesZones.assign'), ('kpi.view'), ('kpi.plan')) AS k(key) WHERE r.code = 'DIRECTOR';
INSERT INTO role_permission_default (role_id, permission_key)
SELECT r.id, k.key FROM role r CROSS JOIN (VALUES ('salesZones.assign'), ('kpi.view'), ('kpi.plan')) AS k(key) WHERE r.system AND r.code = 'DIRECTOR';
INSERT INTO role_permission (role_id, permission_key) SELECT r.id, 'clients.zoneOnly' FROM role r WHERE r.code = 'OPERATOR';
INSERT INTO role_permission_default (role_id, permission_key) SELECT r.id, 'clients.zoneOnly' FROM role r WHERE r.system AND r.code = 'OPERATOR';

-- KPI foizi standarti (reja formasida oldindan qoʻyiladi; Direktor har reja uchun oʻzgartiradi). Sozlamada.
INSERT INTO app_setting (key, value) VALUES ('kpiDefaultPct', 7.5) ON CONFLICT (key) DO NOTHING;
