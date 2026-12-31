-- V2-M1 (egasi 23.12.2026 12:34 tasdiqladi): Inventar — korxona mol-mulki (kompyuter, mebel, uskuna). Oddiy roʻyxat: nomi,
-- inventar raqami (kompaniya ichida takrorlanmaydi — har kompaniya oʻz sxemasida), toifa, qiymati, sotib olingan sana, joyi
-- (filial + xona), joriy masʼul xodim, holati. Amortizatsiya yoʻq. Topshirish/qaytarish tarixi — faqat qoʻshiladigan jurnal.
CREATE TABLE asset (
    id                 BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    inv_number         VARCHAR(40)    NOT NULL CHECK (btrim(inv_number) <> ''),
    name               VARCHAR(200)   NOT NULL CHECK (btrim(name) <> ''),
    category           VARCHAR(80)    NOT NULL CHECK (btrim(category) <> ''),
    cost               NUMERIC(18, 2) NOT NULL CHECK (cost >= 0),
    purchased_on       DATE,
    branch_id          BIGINT         NOT NULL REFERENCES branch (id),
    room               VARCHAR(120)   CHECK (room IS NULL OR btrim(room) <> ''),
    holder_id          BIGINT         REFERENCES employee (id),
    status             VARCHAR(16)    NOT NULL DEFAULT 'IN_USE' CHECK (status IN ('IN_USE', 'REPAIR', 'WRITTEN_OFF')),
    note               VARCHAR(500)   CHECK (note IS NULL OR btrim(note) <> ''),
    written_off_reason VARCHAR(300),
    written_off_at     TIMESTAMPTZ,
    created_at         TIMESTAMPTZ    NOT NULL DEFAULT now(),
    updated_at         TIMESTAMPTZ    NOT NULL DEFAULT now(),
    version            BIGINT         NOT NULL DEFAULT 0,
    -- Hisobdan chiqarilgan buyum: sabab va sana majburiy, masʼul yoʻq; boshqa holatda sabab yoʻq
    CHECK ((status = 'WRITTEN_OFF') = (written_off_reason IS NOT NULL AND btrim(written_off_reason) <> '' AND written_off_at IS NOT NULL)),
    CHECK (status <> 'WRITTEN_OFF' OR holder_id IS NULL)
);
CREATE UNIQUE INDEX asset_inv_number_uq ON asset (lower(btrim(inv_number)));
CREATE INDEX asset_branch_idx ON asset (branch_id, status);
CREATE INDEX asset_holder_idx ON asset (holder_id) WHERE holder_id IS NOT NULL;

-- Hisobdan chiqarilgan buyum oʻzgartirilmaydi va hech bir buyum oʻchirilmaydi (tarix saqlanadi).
CREATE FUNCTION yuzplus_asset_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'asset: oʻchirib boʻlmaydi' USING ERRCODE = 'check_violation';
    END IF;
    IF OLD.status = 'WRITTEN_OFF' THEN
        RAISE EXCEPTION 'asset: hisobdan chiqarilgan buyum oʻzgartirilmaydi' USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER asset_guard BEFORE UPDATE OR DELETE ON asset FOR EACH ROW EXECUTE FUNCTION yuzplus_asset_guard();

-- TRUNCATE (qatorlik triggerlarni chetlab oʻtadi) ham taqiqlanadi — buyumlar va tarix yaxlit saqlanadi.
CREATE FUNCTION yuzplus_asset_no_truncate() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '%: tozalab (TRUNCATE) boʻlmaydi', TG_TABLE_NAME USING ERRCODE = 'check_violation';
END;
$$;
CREATE TRIGGER asset_no_truncate BEFORE TRUNCATE ON asset FOR EACH STATEMENT EXECUTE FUNCTION yuzplus_asset_no_truncate();

-- Harakat jurnali: ISSUE — xodimga topshirildi (prev_employee_id — oldingi masʼul, boʻlsa), RETURN — qaytarildi,
-- STATUS — holat oʻzgardi (ishlayapti ↔ taʼmirda), WRITE_OFF — hisobdan chiqarildi. Faqat qoʻshiladi.
CREATE TABLE asset_movement (
    id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    asset_id         BIGINT       NOT NULL REFERENCES asset (id),
    kind             VARCHAR(12)  NOT NULL CHECK (kind IN ('ISSUE', 'RETURN', 'STATUS', 'WRITE_OFF')),
    employee_id      BIGINT       REFERENCES employee (id),
    prev_employee_id BIGINT       REFERENCES employee (id),
    status_from      VARCHAR(16)  CHECK (status_from IN ('IN_USE', 'REPAIR', 'WRITTEN_OFF')),
    status_to        VARCHAR(16)  CHECK (status_to IN ('IN_USE', 'REPAIR', 'WRITTEN_OFF')),
    note             VARCHAR(300) CHECK (note IS NULL OR btrim(note) <> ''),
    by_id            BIGINT       NOT NULL REFERENCES employee (id),
    moved_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CHECK (kind <> 'ISSUE' OR employee_id IS NOT NULL),
    CHECK (kind <> 'RETURN' OR (prev_employee_id IS NOT NULL AND employee_id IS NULL)),
    CHECK (kind NOT IN ('STATUS', 'WRITE_OFF') OR (status_from IS NOT NULL AND status_to IS NOT NULL)),
    CHECK (kind <> 'WRITE_OFF' OR (status_to = 'WRITTEN_OFF' AND note IS NOT NULL))
);
CREATE INDEX asset_movement_asset_idx ON asset_movement (asset_id, moved_at DESC, id DESC);

CREATE FUNCTION yuzplus_asset_movement_append_only() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'asset_movement: faqat qoʻshiladi' USING ERRCODE = 'check_violation';
END;
$$;
CREATE TRIGGER asset_movement_append_only BEFORE UPDATE OR DELETE ON asset_movement
    FOR EACH ROW EXECUTE FUNCTION yuzplus_asset_movement_append_only();
CREATE TRIGGER asset_movement_no_truncate BEFORE TRUNCATE ON asset_movement
    FOR EACH STATEMENT EXECUTE FUNCTION yuzplus_asset_no_truncate();

-- Ruxsatlar: koʻrish va boshqarish — standart faqat Direktor va Bosh administrator (boshqa rolga egasi beradi).
INSERT INTO permission (key, module, description, grp, kind, page) VALUES
    ('assets.view', 'assets', 'Inventar: korxona mol-mulki roʻyxati, kartasi va tarixi', 'ref', 'view', 'assets'),
    ('assets.manage', 'assets', 'Inventar: qoʻshish, tahrirlash, xodimga topshirish/qaytarish, hisobdan chiqarish', 'ref', 'create', 'assets');

INSERT INTO role_permission (role_id, permission_key)
SELECT r.id, k FROM role r CROSS JOIN (VALUES ('assets.view'), ('assets.manage')) AS p (k)
WHERE r.code IN ('DIRECTOR', 'ADMIN') ON CONFLICT DO NOTHING;
INSERT INTO role_permission_default (role_id, permission_key)
SELECT r.id, k FROM role r CROSS JOIN (VALUES ('assets.view'), ('assets.manage')) AS p (k)
WHERE r.code IN ('DIRECTOR', 'ADMIN') ON CONFLICT DO NOTHING;

UPDATE role SET perm_version = perm_version + 1
WHERE id IN (SELECT role_id FROM role_permission WHERE permission_key = 'assets.view');
