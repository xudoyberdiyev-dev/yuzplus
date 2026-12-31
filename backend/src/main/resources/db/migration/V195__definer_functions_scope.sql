-- Kompaniya sxemasidagi SECURITY DEFINER funksiyalar (V159/V163/V191/V192): hisob id si shu kompaniya xodimiga tegishli
-- boʻlishi tekshiriladi; search_path qatʼiy (oʻz sxemasi, keyin pg_catalog); PUBLIC dan EXECUTE olinadi (kompaniya roliga —
-- TenantRoles, ulanish foydalanuvchisi — egasi). Avvalgi migratsiyalar oʻzgarmaydi.

-- Hisob shu kompaniyadan boshqa kompaniyada ham aʼzomi — faqat shu kompaniya xodimining hisobi uchun.
CREATE OR REPLACE FUNCTION yuzplus_account_shared(aid bigint) RETURNS boolean LANGUAGE plpgsql STABLE SECURITY DEFINER AS $$
DECLARE
    cid bigint := yuzplus_platform_company(current_schema());
BEGIN
    IF cid IS NULL OR aid IS NULL OR NOT EXISTS (SELECT 1 FROM employee e WHERE e.account_id = aid) THEN
        RETURN false;
    END IF;
    RETURN EXISTS (SELECT 1 FROM platform.membership m WHERE m.account_id = aid AND m.company_id <> cid);
END
$$;

-- Hisob platforma xodimiga tegishlimi (faqat shu kompaniya xodimining hisobi) yoki login platformaga ajratilganmi.
CREATE OR REPLACE FUNCTION yuzplus_account_is_platform(aid bigint, l text) RETURNS boolean LANGUAGE plpgsql STABLE SECURITY DEFINER AS $$
BEGIN
    IF to_regclass('platform.reserved_login') IS NULL THEN
        RETURN false;
    END IF;
    RETURN (aid IS NOT NULL AND EXISTS (SELECT 1 FROM employee e WHERE e.account_id = aid)
            AND EXISTS (SELECT 1 FROM platform.platform_admin p WHERE p.account_id = aid))
        OR EXISTS (SELECT 1 FROM platform.reserved_login r WHERE r.login = l);
END
$$;


-- Xodim yozuvidagi hisob bogʻlanishi: kompaniya xodimi faqat shu kompaniyadagi (shu xodimga tegishli) aʼzolik orqali hisobga
-- ulanadi; hisob ustuni keyin oʻzgarmaydi (bir martalik bogʻlash — faqat yangi, hech qayerda aʼzo boʻlmagan hisob, shu login bilan).
CREATE OR REPLACE FUNCTION yuzplus_employee_account_ins() RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER AS $$
DECLARE
    cid bigint := yuzplus_platform_company(TG_TABLE_SCHEMA);
    aid bigint;
    ahash text;
    amust boolean;
    aphone text;
BEGIN
    IF cid IS NULL THEN
        RETURN NEW;
    END IF;
    IF NEW.account_id IS NOT NULL THEN
        IF NOT EXISTS (SELECT 1 FROM platform.membership m
                       WHERE m.account_id = NEW.account_id AND m.company_id = cid AND m.employee_id = NEW.id) THEN
            RAISE EXCEPTION USING ERRCODE = 'insufficient_privilege', MESSAGE = 'hisob bu kompaniya xodimiga tegishli emas';
        END IF;
        RETURN NEW;
    END IF;
    IF cid <> 1 AND EXISTS (SELECT 1 FROM platform.reserved_login r WHERE r.login = NEW.login) THEN
        RAISE EXCEPTION USING ERRCODE = 'unique_violation', CONSTRAINT = 'employee_login_uq',
            MESSAGE = 'login band: ' || NEW.login;
    END IF;
    SELECT a.id, a.password_hash, a.must_change_password, a.phone INTO aid, ahash, amust, aphone
    FROM platform.account a WHERE a.login = NEW.login;
    IF aid IS NOT NULL THEN
        IF NOT EXISTS (SELECT 1 FROM platform.membership m WHERE m.account_id = aid AND m.company_id = cid) THEN
            RAISE EXCEPTION USING ERRCODE = 'unique_violation', CONSTRAINT = 'employee_login_uq',
                MESSAGE = 'login band: ' || NEW.login;
        END IF;
        -- hisob — manba: xodim yozuvi hisobdagi parolni oladi (hisob oʻzgarmaydi)
        NEW.password_hash := ahash;
        NEW.must_change_password := amust;
        NEW.phone := COALESCE(NEW.phone, aphone);
    ELSE
        INSERT INTO platform.account (login, phone, password_hash, must_change_password)
        VALUES (NEW.login, NEW.phone, NEW.password_hash, NEW.must_change_password) RETURNING id INTO aid;
    END IF;
    NEW.account_id := aid;
    INSERT INTO platform.membership (account_id, company_id, employee_id, status) VALUES (aid, cid, NEW.id, NEW.status)
    ON CONFLICT (account_id, company_id) DO UPDATE SET employee_id = EXCLUDED.employee_id, status = EXCLUDED.status;
    RETURN NEW;
END
$$;

-- Hisob ustunini oʻzgartirish: faqat boʻsh → hisob (1-kompaniya sinxroni), hisob shu login bilan va boshqa hech qayerda aʼzo
-- boʻlmasa; aks holda rad.
CREATE OR REPLACE FUNCTION yuzplus_employee_account_link_guard() RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER AS $$
DECLARE
    cid bigint := yuzplus_platform_company(TG_TABLE_SCHEMA);
BEGIN
    IF cid IS NULL OR NEW.account_id IS NOT DISTINCT FROM OLD.account_id THEN
        RETURN NEW;
    END IF;
    IF OLD.account_id IS NULL AND NEW.account_id IS NOT NULL
            AND EXISTS (SELECT 1 FROM platform.account a WHERE a.id = NEW.account_id AND a.login = NEW.login AND a.login = OLD.login)
            AND NOT EXISTS (SELECT 1 FROM platform.membership m WHERE m.account_id = NEW.account_id
                            AND (m.company_id <> cid OR m.employee_id IS DISTINCT FROM NEW.id)) THEN
        RETURN NEW;
    END IF;
    RAISE EXCEPTION USING ERRCODE = 'insufficient_privilege', MESSAGE = 'xodim hisobini almashtirib boʻlmaydi';
END
$$;

DROP TRIGGER IF EXISTS employee_account_link_guard ON employee;
CREATE TRIGGER employee_account_link_guard BEFORE UPDATE OF account_id ON employee
    FOR EACH ROW EXECUTE FUNCTION yuzplus_employee_account_link_guard();

-- Xodim maʼlumoti hisobga faqat shu kompaniyada shu xodimga tegishli aʼzolik boʻlsa koʻchadi (aks holda hisobga tegilmaydi).
CREATE OR REPLACE FUNCTION yuzplus_employee_account_upd() RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER AS $$
DECLARE
    cid bigint := yuzplus_platform_company(TG_TABLE_SCHEMA);
BEGIN
    IF cid IS NULL OR NEW.account_id IS NULL OR NOT EXISTS (SELECT 1 FROM platform.membership m
            WHERE m.account_id = NEW.account_id AND m.company_id = cid AND m.employee_id = NEW.id) THEN
        RETURN NEW;
    END IF;
    IF NEW.login IS DISTINCT FROM OLD.login
            AND (EXISTS (SELECT 1 FROM platform.account a WHERE a.login = NEW.login AND a.id <> NEW.account_id)
                 OR EXISTS (SELECT 1 FROM platform.reserved_login r WHERE r.login = NEW.login)) THEN
        RAISE EXCEPTION USING ERRCODE = 'unique_violation', CONSTRAINT = 'employee_login_uq',
            MESSAGE = 'login band (boshqa kompaniyada): ' || NEW.login;
    END IF;
    UPDATE platform.account SET login = NEW.login, password_hash = NEW.password_hash,
        must_change_password = NEW.must_change_password, phone = NEW.phone, updated_at = now()
    WHERE id = NEW.account_id
      AND (login, password_hash, must_change_password, COALESCE(phone, ''))
          IS DISTINCT FROM (NEW.login, NEW.password_hash, NEW.must_change_password, COALESCE(NEW.phone, ''));
    UPDATE platform.membership SET status = NEW.status
    WHERE account_id = NEW.account_id AND company_id = cid AND status IS DISTINCT FROM NEW.status;
    IF NEW.password_hash IS DISTINCT FROM OLD.password_hash AND to_regclass('platform.platform_admin_session') IS NOT NULL THEN
        EXECUTE 'UPDATE platform.platform_admin_session SET ended_at = now(), end_reason = ''ENDED''
                 WHERE account_id = $1 AND ended_at IS NULL' USING NEW.account_id;
    END IF;
    RETURN NEW;
END
$$;

DO $$
DECLARE
    f record;
BEGIN
    FOR f IN SELECT p.oid::regprocedure AS sig FROM pg_proc p
             WHERE p.pronamespace = current_schema()::regnamespace AND p.prosecdef LOOP
        EXECUTE format('ALTER FUNCTION %s SET search_path = %I, pg_catalog, pg_temp', f.sig, current_schema());
        EXECUTE format('REVOKE EXECUTE ON FUNCTION %s FROM PUBLIC', f.sig);
    END LOOP;
END
$$;
