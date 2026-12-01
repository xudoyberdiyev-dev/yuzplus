-- ET (egasi 01.12.2026): quti etiketkalari — ombor mudiri, termoetiketka 57,5 × 60 mm, har qutiga bitta («JAMI/N»).
-- Joylar tarkibi: jami joy (tekshiruvdagi sales_order.places) = original + sbor + xalta; raqamlash shu tartibda.
CREATE TABLE order_box_split (
    order_id    BIGINT      PRIMARY KEY REFERENCES sales_order (id),
    original    INTEGER     NOT NULL CHECK (original >= 0),
    sbor        INTEGER     NOT NULL CHECK (sbor >= 0),
    bag         INTEGER     NOT NULL CHECK (bag >= 0),
    updated_by  BIGINT      NOT NULL REFERENCES employee (id),
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK (original + sbor + bag > 0)
);
COMMENT ON TABLE order_box_split IS 'ET: buyurtma joylari tarkibi (original / sbor / xalta) — etiketka uchun';

-- Chop etish jurnali (kim, qachon, qaysi qutilar) — faqat qo'shiladi
CREATE TABLE box_label_print (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    order_id    BIGINT      NOT NULL REFERENCES sales_order (id),
    branch_id   BIGINT      NOT NULL REFERENCES branch (id),
    total       INTEGER     NOT NULL CHECK (total > 0),
    boxes       INTEGER[]   NOT NULL CHECK (cardinality(boxes) > 0),
    reprint     BOOLEAN     NOT NULL,
    printed_by  BIGINT      NOT NULL REFERENCES employee (id),
    printed_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX box_label_print_order_idx ON box_label_print (order_id, printed_at DESC);
CREATE INDEX box_label_print_branch_idx ON box_label_print (branch_id, printed_at DESC);
CREATE TRIGGER box_label_print_append_only BEFORE UPDATE OR DELETE ON box_label_print
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_modification();

-- Ruxsat: Ombor mudiri (Direktor, Admin — to'liq huquqli)
INSERT INTO permission (key, module, description, grp, kind, page) VALUES
    ('labels.print', 'shipments', 'Quti etiketkalari: chop etish va joylar tarkibi', 'sales', 'special', 'shipments');
INSERT INTO role_permission (role_id, permission_key)
SELECT r.id, 'labels.print' FROM role r WHERE r.code IN ('DIRECTOR', 'ADMIN', 'WAREHOUSE_MANAGER');
INSERT INTO role_permission_default (role_id, permission_key)
SELECT r.id, 'labels.print' FROM role r WHERE r.system AND r.code IN ('DIRECTOR', 'ADMIN', 'WAREHOUSE_MANAGER');
