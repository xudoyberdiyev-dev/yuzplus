-- TK-1 (egasi 21.12.2026 00:10 tasdiqladi): «Odatda oladi, lekin bu hafta olmadi» roʻyxati — mijozning odatiy buyurtma
-- oraligʻidan oʻtganlar, operatorga qoʻngʻiroq roʻyxati va «Qoʻngʻiroq qildim» belgisi. Roʻyxat buyurtmalardan hisoblanadi
-- (jadval yoʻq); bu yerda faqat qoʻngʻiroq belgilari (faqat qoʻshiladi) va ruxsat.
CREATE TABLE customer_call (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    branch_id       BIGINT       NOT NULL REFERENCES branch (id),
    counterparty_id BIGINT       NOT NULL REFERENCES counterparty (id),
    employee_id     BIGINT       NOT NULL REFERENCES employee (id),
    outcome         VARCHAR(16)  NOT NULL CHECK (outcome IN ('REACHED', 'NO_ANSWER')),
    note            VARCHAR(300) CHECK (note IS NULL OR btrim(note) <> ''),
    called_at       TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX customer_call_party_idx ON customer_call (counterparty_id, branch_id, called_at DESC);

-- Qoʻngʻiroq belgisi — tarix: oʻzgartirilmaydi va oʻchirilmaydi.
CREATE FUNCTION yuzplus_customer_call_append_only() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'customer_call: faqat qoʻshiladi' USING ERRCODE = 'check_violation';
END;
$$;
CREATE TRIGGER customer_call_append_only BEFORE UPDATE OR DELETE ON customer_call
    FOR EACH ROW EXECUTE FUNCTION yuzplus_customer_call_append_only();

-- Ruxsat: Operator (zona cheklovi bilan), Filial rahbari, Direktor, Bosh administrator.
INSERT INTO permission (key, module, description, grp, kind, page) VALUES
    ('clients.lapsed', 'clients', 'Mijozlar: «bu hafta olmagan» qoʻngʻiroq roʻyxati', 'sales', 'special', 'clients');

INSERT INTO role_permission (role_id, permission_key)
SELECT id, 'clients.lapsed' FROM role WHERE code IN ('OPERATOR', 'BRANCH_MANAGER', 'DIRECTOR', 'ADMIN') ON CONFLICT DO NOTHING;
INSERT INTO role_permission_default (role_id, permission_key)
SELECT id, 'clients.lapsed' FROM role WHERE code IN ('OPERATOR', 'BRANCH_MANAGER', 'DIRECTOR', 'ADMIN') ON CONFLICT DO NOTHING;

UPDATE role SET perm_version = perm_version + 1
WHERE id IN (SELECT role_id FROM role_permission WHERE permission_key = 'clients.lapsed');
