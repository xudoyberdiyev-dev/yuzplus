-- NQ (egasi 04.12.2026 18:05): buyurtma navbati tartibi.
-- 1) Qatʼiy navbat: Yigʻuvchi «Keyingisini olish» — eng eski (shoshilinch oldinda); tanlov roʻyxati yoʻq.
-- 2) «Navbatsiz berish» — Ombor mudiri (buyurtma + yigʻuvchi + sabab, audit).
-- 3) «Shoshilinch» — Filial rahbari / Direktor (navbat boshiga, sabab, audit).
-- 4) Kutish chegaralari (sariq/qizil, soat) — filial boʻyicha; standart 24 / 48.
-- 5) Toʻxtatish sababi (Tovar yoʻq / Mijoz soʻradi / Boshqa) — toʻxtatilgan buyurtma navbatdan chiqmaydi, lekin berilmaydi.
-- 6) 48 soat+ eskalatsiyasi — bir marta (queue_escalated_at).
ALTER TABLE sales_order
    ADD COLUMN urgent             BOOLEAN       NOT NULL DEFAULT false,
    ADD COLUMN urgent_by          BIGINT        REFERENCES employee (id),
    ADD COLUMN urgent_at          TIMESTAMPTZ,
    ADD COLUMN urgent_reason      VARCHAR(300),
    ADD COLUMN assigned_picker_id BIGINT        REFERENCES employee (id),
    ADD COLUMN assigned_by        BIGINT        REFERENCES employee (id),
    ADD COLUMN assigned_at        TIMESTAMPTZ,
    ADD COLUMN assigned_reason    VARCHAR(300),
    ADD COLUMN hold_reason        VARCHAR(16)   CHECK (hold_reason IN ('NO_STOCK', 'CUSTOMER_ASKED', 'OTHER')),
    ADD COLUMN hold_note          VARCHAR(300),
    ADD COLUMN hold_by            BIGINT        REFERENCES employee (id),
    ADD COLUMN hold_at            TIMESTAMPTZ,
    ADD COLUMN approval_debt      BOOLEAN       NOT NULL DEFAULT false,
    ADD COLUMN queue_escalated_at TIMESTAMPTZ,
    ADD CONSTRAINT sales_order_hold_note_chk CHECK (hold_reason IS DISTINCT FROM 'OTHER' OR (hold_note IS NOT NULL AND btrim(hold_note) <> '')),
    ADD CONSTRAINT sales_order_urgent_chk CHECK (NOT urgent OR (urgent_by IS NOT NULL AND urgent_reason IS NOT NULL)),
    ADD CONSTRAINT sales_order_assigned_chk CHECK (assigned_picker_id IS NULL OR (assigned_by IS NOT NULL AND assigned_reason IS NOT NULL));
COMMENT ON COLUMN sales_order.approval_debt IS 'NQ: tasdiqqa qarz limiti / muddati oʻtgan qarz sababli tushgan (toʻxtatish sababi «Qarz limiti oshgan»)';

-- Mavjud tasdiqdagi buyurtmalar: sabab matnidan (limit/qarz) — taxminiy
UPDATE sales_order SET approval_debt = true
WHERE status = 'PENDING_APPROVAL' AND approval_reasons IS NOT NULL
  AND (approval_reasons ILIKE '%limit%' OR approval_reasons ILIKE '%qarz%' OR approval_reasons ILIKE '%долг%' OR approval_reasons ILIKE '%лимит%');

-- «Keyingisini olish» uchun: navbatdagi (vaqt berilgan) buyurtmalar
CREATE INDEX sales_order_pick_queue_idx ON sales_order (branch_id, urgent DESC, queued_at, id)
    WHERE status = 'QUEUED' AND pick_minutes IS NOT NULL;

CREATE TABLE branch_queue_sla (
    branch_id   BIGINT       PRIMARY KEY REFERENCES branch (id),
    warn_hours  INT          NOT NULL CHECK (warn_hours BETWEEN 1 AND 720),
    alert_hours INT          NOT NULL CHECK (alert_hours BETWEEN 1 AND 720),
    updated_by  BIGINT       NOT NULL REFERENCES employee (id),
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CHECK (alert_hours > warn_hours)
);

INSERT INTO permission (key, module, description, grp, kind, page) VALUES
    ('orders.urgent', 'orders', 'Buyurtmalar: «Shoshilinch» belgisi (navbat boshiga)', 'sales', 'special', 'orders'),
    ('orders.outOfQueue', 'orders', 'Buyurtmalar: navbatsiz yigʻuvchiga berish (sabab bilan)', 'sales', 'special', 'orders'),
    ('orders.hold', 'orders', 'Buyurtmalar: toʻxtatish va davom ettirish (sabab bilan)', 'sales', 'special', 'orders'),
    ('orders.queueSla', 'orders', 'Buyurtmalar: kutish chegaralari (filial sozlamasi)', 'sales', 'special', 'orders');

INSERT INTO role_permission (role_id, permission_key)
SELECT r.id, p.key FROM role r
JOIN (VALUES ('DIRECTOR', 'orders.urgent'), ('BRANCH_MANAGER', 'orders.urgent'),
             ('WAREHOUSE_MANAGER', 'orders.outOfQueue'),
             ('WAREHOUSE_MANAGER', 'orders.hold'), ('PICKER', 'orders.hold'), ('OPERATOR', 'orders.hold'),
             ('DIRECTOR', 'orders.hold'), ('BRANCH_MANAGER', 'orders.hold'),
             ('DIRECTOR', 'orders.queueSla'), ('BRANCH_MANAGER', 'orders.queueSla')) AS p (code, key) ON p.code = r.code
ON CONFLICT DO NOTHING;
INSERT INTO role_permission_default (role_id, permission_key)
SELECT r.id, p.key FROM role r
JOIN (VALUES ('DIRECTOR', 'orders.urgent'), ('BRANCH_MANAGER', 'orders.urgent'),
             ('WAREHOUSE_MANAGER', 'orders.outOfQueue'),
             ('WAREHOUSE_MANAGER', 'orders.hold'), ('PICKER', 'orders.hold'), ('OPERATOR', 'orders.hold'),
             ('DIRECTOR', 'orders.hold'), ('BRANCH_MANAGER', 'orders.hold'),
             ('DIRECTOR', 'orders.queueSla'), ('BRANCH_MANAGER', 'orders.queueSla')) AS p (code, key) ON p.code = r.code AND r.system
ON CONFLICT DO NOTHING;
