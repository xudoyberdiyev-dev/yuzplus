-- SA0-3: xodim holati (bloklash) faqat oʻsha kompaniyadagi aʼzolikka taʼsir qiladi; «100+ ID» hisobi holati — alohida
-- (hisob bloklansa — hech qayerga; SA0-5 super admin). V159 funksiyalari almashtiriladi (V159 oʻzgarmaydi).
CREATE OR REPLACE FUNCTION yuzplus_employee_account_ins() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    cid bigint := yuzplus_platform_company(TG_TABLE_SCHEMA);
    aid bigint;
BEGIN
    IF cid IS NULL OR NEW.account_id IS NOT NULL THEN
        RETURN NEW;
    END IF;
    EXECUTE 'SELECT a.id FROM platform.account a WHERE a.login = $1' INTO aid USING NEW.login;
    IF aid IS NOT NULL THEN
        IF EXISTS (SELECT 1 FROM platform.membership m WHERE m.account_id = aid AND m.company_id <> cid) THEN
            RAISE EXCEPTION USING ERRCODE = 'unique_violation', CONSTRAINT = 'employee_login_uq',
                MESSAGE = 'login band (boshqa kompaniyada): ' || NEW.login;
        END IF;
        UPDATE platform.account SET password_hash = NEW.password_hash, must_change_password = NEW.must_change_password,
            phone = NEW.phone, updated_at = now() WHERE id = aid;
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

CREATE OR REPLACE FUNCTION yuzplus_employee_account_upd() RETURNS trigger LANGUAGE plpgsql AS $$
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
        must_change_password = NEW.must_change_password, phone = NEW.phone, updated_at = now()
    WHERE id = NEW.account_id
      AND (login, password_hash, must_change_password, COALESCE(phone, ''))
          IS DISTINCT FROM (NEW.login, NEW.password_hash, NEW.must_change_password, COALESCE(NEW.phone, ''));
    UPDATE platform.membership SET status = NEW.status
    WHERE account_id = NEW.account_id AND company_id = cid AND status IS DISTINCT FROM NEW.status;
    RETURN NEW;
END
$$;
