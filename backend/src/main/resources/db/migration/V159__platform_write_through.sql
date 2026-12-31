-- SA0-3: kompaniya maʼlumoti → platforma (yozishda darhol). Xodim ↔ «100+ ID» hisobi va aʼzolik, mobil token va Telegram
-- yoʻnaltirishlari. Har kod yoʻli (yaratish, parol, bloklash, login oʻzgarishi, token, Telegram) avtomatik qamraladi.
-- Orqaga mos: platforma sxemasi yoʻq boʻlsa (orqaga qaytarilgan / eski baza) yoki kompaniya roʻyxatda boʻlmasa —
-- triggerlar hech narsa qilmaydi, 1-reliz kodi oʻzgarishsiz ishlaydi.

CREATE FUNCTION yuzplus_platform_company(sch text) RETURNS bigint LANGUAGE plpgsql STABLE AS $$
DECLARE
    cid bigint;
BEGIN
    IF to_regclass('platform.company') IS NULL THEN
        RETURN NULL;
    END IF;
    EXECUTE 'SELECT id FROM platform.company WHERE schema_name = $1' INTO cid USING sch;
    RETURN cid;
END
$$;

-- Yangi xodim → hisob + aʼzolik. Login global noyob: boshqa kompaniyada band boʻlsa — «login band» (unique_violation).
CREATE FUNCTION yuzplus_employee_account_ins() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    cid bigint := yuzplus_platform_company(TG_TABLE_SCHEMA);
    aid bigint;
BEGIN
    IF cid IS NULL OR NEW.account_id IS NOT NULL THEN
        RETURN NEW;
    END IF;
    EXECUTE 'SELECT a.id FROM platform.account a WHERE a.login = $1' INTO aid USING NEW.login;
    IF aid IS NOT NULL THEN
        -- faqat shu kompaniyaga (yoki hech qayerga) bogʻlangan hisob qayta ishlatiladi
        IF EXISTS (SELECT 1 FROM platform.membership m WHERE m.account_id = aid AND m.company_id <> cid) THEN
            RAISE EXCEPTION USING ERRCODE = 'unique_violation', CONSTRAINT = 'employee_login_uq',
                MESSAGE = 'login band (boshqa kompaniyada): ' || NEW.login;
        END IF;
        UPDATE platform.account SET password_hash = NEW.password_hash, must_change_password = NEW.must_change_password,
            status = NEW.status, phone = NEW.phone, updated_at = now() WHERE id = aid;
    ELSE
        INSERT INTO platform.account (login, phone, password_hash, must_change_password, status)
        VALUES (NEW.login, NEW.phone, NEW.password_hash, NEW.must_change_password, NEW.status) RETURNING id INTO aid;
    END IF;
    NEW.account_id := aid;
    INSERT INTO platform.membership (account_id, company_id, employee_id, status) VALUES (aid, cid, NEW.id, NEW.status)
    ON CONFLICT (account_id, company_id) DO UPDATE SET employee_id = EXCLUDED.employee_id, status = EXCLUDED.status;
    RETURN NEW;
END
$$;

CREATE TRIGGER employee_account_ins BEFORE INSERT ON employee
    FOR EACH ROW EXECUTE FUNCTION yuzplus_employee_account_ins();

-- Xodim oʻzgarishi → hisob (parol, holat, telefon, login) va aʼzolik holati
CREATE FUNCTION yuzplus_employee_account_upd() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    cid bigint := yuzplus_platform_company(TG_TABLE_SCHEMA);
BEGIN
    IF cid IS NULL OR NEW.account_id IS NULL THEN
        RETURN NEW;
    END IF;
    IF NEW.login IS DISTINCT FROM OLD.login
            AND EXISTS (SELECT 1 FROM platform.account a WHERE a.login = NEW.login AND a.id <> NEW.account_id) THEN
        RAISE EXCEPTION USING ERRCODE = 'unique_violation', CONSTRAINT = 'employee_login_uq',
            MESSAGE = 'login band (boshqa kompaniyada): ' || NEW.login;
    END IF;
    UPDATE platform.account SET login = NEW.login, password_hash = NEW.password_hash,
        must_change_password = NEW.must_change_password, status = NEW.status, phone = NEW.phone, updated_at = now()
    WHERE id = NEW.account_id
      AND (login, password_hash, must_change_password, status, COALESCE(phone, ''))
          IS DISTINCT FROM (NEW.login, NEW.password_hash, NEW.must_change_password, NEW.status, COALESCE(NEW.phone, ''));
    UPDATE platform.membership SET status = NEW.status
    WHERE account_id = NEW.account_id AND company_id = cid AND status IS DISTINCT FROM NEW.status;
    RETURN NEW;
END
$$;

CREATE TRIGGER employee_account_upd AFTER UPDATE OF login, password_hash, must_change_password, status, phone ON employee
    FOR EACH ROW EXECUTE FUNCTION yuzplus_employee_account_upd();

-- Mobil token → kompaniya (token boʻyicha qaysi «xona»ga kirish kirishdan oldin aniqlanadi)
CREATE FUNCTION yuzplus_device_route() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    cid bigint := yuzplus_platform_company(TG_TABLE_SCHEMA);
BEGIN
    IF cid IS NULL THEN
        RETURN NULL;
    END IF;
    IF NEW.revoked_at IS NULL THEN
        INSERT INTO platform.device_route (token_hash, company_id) VALUES (NEW.token_hash, cid) ON CONFLICT (token_hash) DO NOTHING;
    ELSE
        DELETE FROM platform.device_route WHERE token_hash = NEW.token_hash AND company_id = cid;
    END IF;
    RETURN NULL;
END
$$;

CREATE TRIGGER mobile_device_token_route AFTER INSERT OR UPDATE OF revoked_at ON mobile_device_token
    FOR EACH ROW EXECUTE FUNCTION yuzplus_device_route();

-- Telegram chat → kompaniya + xodim
CREATE FUNCTION yuzplus_telegram_route() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    cid bigint := yuzplus_platform_company(TG_TABLE_SCHEMA);
BEGIN
    IF cid IS NULL THEN
        RETURN NULL;
    END IF;
    IF TG_OP IN ('UPDATE', 'DELETE') THEN
        DELETE FROM platform.telegram_route WHERE chat_id = OLD.chat_id AND company_id = cid;
    END IF;
    IF TG_OP IN ('INSERT', 'UPDATE') THEN
        INSERT INTO platform.telegram_route (chat_id, company_id, employee_id) VALUES (NEW.chat_id, cid, NEW.employee_id)
        ON CONFLICT (chat_id, company_id) DO UPDATE SET employee_id = EXCLUDED.employee_id;
    END IF;
    RETURN NULL;
END
$$;

CREATE TRIGGER employee_telegram_route AFTER INSERT OR UPDATE OR DELETE ON employee_telegram
    FOR EACH ROW EXECUTE FUNCTION yuzplus_telegram_route();
