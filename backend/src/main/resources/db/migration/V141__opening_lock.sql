-- V5-3 (K2, egasi 09.12.2026): boshlangʻich qoldiqni filial boʻyicha «Yakunlash» (faqat Direktor, opening.lock).
-- Yakunlangandan keyin shu filialning boshlangʻich qoldiq hujjatlari (tovar — opening_balance, pul — opening_finance) va ularning
-- qatorlari yaratilmaydi, oʻzgartirilmaydi, oʻtkazilmaydi va bekor qilinmaydi — bazada trigger bilan. Tuzatish — faqat inventarizatsiya.
-- Qulf yozuvi oʻzi ham oʻzgarmaydi va oʻchirilmaydi (kim/qachon izi saqlanadi).

CREATE TABLE opening_lock (
    branch_id  BIGINT      PRIMARY KEY REFERENCES branch (id),
    locked_by  BIGINT      NOT NULL REFERENCES employee (id),
    locked_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE FUNCTION yuzplus_opening_lock_immutable() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    RAISE EXCEPTION 'Boshlangʻich qoldiq qulfi oʻzgartirilmaydi' USING ERRCODE = 'restrict_violation';
END;
$$;

CREATE TRIGGER opening_lock_immutable
    BEFORE UPDATE OR DELETE ON opening_lock
    FOR EACH ROW EXECUTE FUNCTION yuzplus_opening_lock_immutable();

CREATE FUNCTION yuzplus_opening_locked_guard() RETURNS trigger
    LANGUAGE plpgsql AS
$$
DECLARE
    b BIGINT;
    rec RECORD;
BEGIN
    rec := CASE WHEN TG_OP = 'DELETE' THEN OLD ELSE NEW END;
    IF TG_TABLE_NAME = 'opening_balance' OR TG_TABLE_NAME = 'opening_finance' THEN
        b := rec.branch_id;
    ELSIF TG_TABLE_NAME = 'opening_balance_line' THEN
        SELECT d.branch_id INTO b FROM opening_balance d WHERE d.id = rec.opening_id;
    ELSE
        SELECT d.branch_id INTO b FROM opening_finance d WHERE d.id = rec.opening_id;
    END IF;
    IF EXISTS (SELECT 1 FROM opening_lock l WHERE l.branch_id = b) THEN
        RAISE EXCEPTION 'Boshlangʻich qoldiq yakunlangan (filial %): oʻzgartirib boʻlmaydi — inventarizatsiya hujjatidan foydalaning', b
            USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN rec;
END;
$$;

CREATE TRIGGER opening_balance_locked_guard BEFORE INSERT OR UPDATE OR DELETE ON opening_balance
    FOR EACH ROW EXECUTE FUNCTION yuzplus_opening_locked_guard();
CREATE TRIGGER opening_balance_line_locked_guard BEFORE INSERT OR UPDATE OR DELETE ON opening_balance_line
    FOR EACH ROW EXECUTE FUNCTION yuzplus_opening_locked_guard();
CREATE TRIGGER opening_finance_locked_guard BEFORE INSERT OR UPDATE OR DELETE ON opening_finance
    FOR EACH ROW EXECUTE FUNCTION yuzplus_opening_locked_guard();
CREATE TRIGGER opening_finance_line_locked_guard BEFORE INSERT OR UPDATE OR DELETE ON opening_finance_line
    FOR EACH ROW EXECUTE FUNCTION yuzplus_opening_locked_guard();

INSERT INTO permission (key, module, description, grp, kind, page, lock_kind) VALUES
    ('opening.lock', 'opening', 'Boshlangʻich qoldiq: yakunlash (qulflash)', 'wh', 'approve', 'opening', 'dir');
INSERT INTO role_permission (role_id, permission_key)
SELECT r.id, 'opening.lock' FROM role r WHERE r.code = 'DIRECTOR'
ON CONFLICT DO NOTHING;
INSERT INTO role_permission_default (role_id, permission_key)
SELECT r.id, 'opening.lock' FROM role r WHERE r.system AND r.code = 'DIRECTOR'
ON CONFLICT DO NOTHING;
