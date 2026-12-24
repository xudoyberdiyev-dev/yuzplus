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
