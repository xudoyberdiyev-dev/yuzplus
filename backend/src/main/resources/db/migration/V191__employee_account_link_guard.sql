-- Xodim ↔ «100+ ID» hisobi bogʻlanishi kuchaytirildi (V160 funksiyasi almashtiriladi, V160 oʻzgarmaydi).
-- Yangi xodim faqat yangi hisob oladi yoki shu kompaniyadagi aʼzoligi bor hisobga ulanadi; mavjud hisob maʼlumoti
-- (parol, telefon) yangi xodim yozuvidan hech qachon ustidan yozilmaydi — xodim hisobdagi qiymatni oladi.

-- Login yangi xodim uchun yopiqmi: hisob bor, lekin shu kompaniyada aʼzoligi yoʻq (platforma xodimi, boshqa kompaniya, bogʻlanmagan).
CREATE OR REPLACE FUNCTION yuzplus_account_login_reserved(l text) RETURNS boolean LANGUAGE plpgsql STABLE SECURITY DEFINER AS $$
DECLARE
    cid bigint := yuzplus_platform_company(current_schema());
BEGIN
    IF cid IS NULL THEN
        RETURN false;
    END IF;
    -- platformaga ajratilgan login — faqat 1-kompaniyada (Egasining kompaniyasi) xodim boʻla oladi
    IF cid <> 1 AND EXISTS (SELECT 1 FROM platform.reserved_login r WHERE r.login = l) THEN
        RETURN true;
    END IF;
    RETURN EXISTS (SELECT 1 FROM platform.account a WHERE a.login = l
        AND NOT EXISTS (SELECT 1 FROM platform.membership m WHERE m.account_id = a.id AND m.company_id = cid));
END
$$;

CREATE OR REPLACE FUNCTION yuzplus_employee_account_ins() RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER AS $$
DECLARE
    cid bigint := yuzplus_platform_company(TG_TABLE_SCHEMA);
    aid bigint;
    ahash text;
    amust boolean;
    aphone text;
BEGIN
    IF cid IS NULL OR NEW.account_id IS NOT NULL THEN
        RETURN NEW;
    END IF;
    IF cid <> 1 AND EXISTS (SELECT 1 FROM platform.reserved_login r WHERE r.login = NEW.login) THEN
        RAISE EXCEPTION USING ERRCODE = 'unique_violation', CONSTRAINT = 'employee_login_uq',
            MESSAGE = 'login band: ' || NEW.login;
    END IF;
    EXECUTE 'SELECT a.id, a.password_hash, a.must_change_password, a.phone FROM platform.account a WHERE a.login = $1'
        INTO aid, ahash, amust, aphone USING NEW.login;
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

-- Xodim paroli oʻzgarsa (hisobga koʻchadi) — shu hisobning ochiq platforma seanslari ham tugaydi.
CREATE OR REPLACE FUNCTION yuzplus_employee_account_upd() RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER AS $$
DECLARE
    cid bigint := yuzplus_platform_company(TG_TABLE_SCHEMA);
BEGIN
    IF cid IS NULL OR NEW.account_id IS NULL THEN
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

-- Hisob platforma xodimiga tegishlimi yoki login platformaga ajratilganmi (kompaniya baza rolida ham ishlaydi).
CREATE OR REPLACE FUNCTION yuzplus_account_is_platform(aid bigint, l text) RETURNS boolean LANGUAGE plpgsql STABLE SECURITY DEFINER AS $$
BEGIN
    IF to_regclass('platform.reserved_login') IS NULL THEN
        RETURN false;
    END IF;
    RETURN EXISTS (SELECT 1 FROM platform.platform_admin p WHERE p.account_id = aid)
        OR EXISTS (SELECT 1 FROM platform.reserved_login r WHERE r.login = l);
END
$$;

-- Tekshiruv (maʼlumot oʻzgartirilmaydi): platforma xodimi hisobi 1-kompaniyadan boshqa kompaniyada aʼzo boʻlsa — ogohlantirish
-- (egasi koʻrib chiqadi). Faqat 1-kompaniya sxemasida bir marta.
DO $$
DECLARE
    n bigint;
BEGIN
    IF yuzplus_platform_company(current_schema()) IS DISTINCT FROM 1 THEN
        RETURN;
    END IF;
    SELECT count(DISTINCT p.account_id) INTO n FROM platform.platform_admin p
    JOIN platform.membership m ON m.account_id = p.account_id AND m.company_id <> 1;
    IF n > 0 THEN
        RAISE WARNING 'Platforma xodimi hisoblari boshqa kompaniyada ham aʼzo: % ta — koʻrib chiqing (platform.membership)', n;
    END IF;
END
$$;
