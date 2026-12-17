-- SA0-3: «100+ ID» hisobi — bitta parol hamma kompaniyada. Hisobning paroli / «parolni almashtirish majburiy» / telefon /
-- login oʻzgarsa — shu odamning BARCHA kompaniyalardagi xodim yozuviga koʻchiriladi (kirish har kompaniyada xodim
-- yozuvi bilan tekshiriladi). Xodim triggeri (V159/V160) oʻzgarishsiz yozuvni qayta yozmaydi — aylanib qolmaydi.
-- Holat (bloklash) koʻchirilmaydi: xodim bloklansa — faqat oʻsha kompaniyadagi aʼzolik bloklanadi.
CREATE FUNCTION platform.account_propagate() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    m record;
BEGIN
    FOR m IN SELECT c.schema_name, ms.employee_id FROM platform.membership ms JOIN platform.company c ON c.id = ms.company_id
             WHERE ms.account_id = NEW.id LOOP
        IF to_regclass(quote_ident(m.schema_name) || '.employee') IS NOT NULL THEN
            EXECUTE format('UPDATE %I.employee SET login = $1, password_hash = $2, must_change_password = $3, phone = $4 '
                           'WHERE id = $5 AND (login, password_hash, must_change_password, COALESCE(phone, '''')) '
                           'IS DISTINCT FROM ($1, $2, $3, COALESCE($4, ''''))', m.schema_name)
                USING NEW.login, NEW.password_hash, NEW.must_change_password, NEW.phone, m.employee_id;
        END IF;
    END LOOP;
    RETURN NULL;
END
$$;

CREATE TRIGGER account_propagate AFTER UPDATE OF login, password_hash, must_change_password, phone ON platform.account
    FOR EACH ROW EXECUTE FUNCTION platform.account_propagate();
