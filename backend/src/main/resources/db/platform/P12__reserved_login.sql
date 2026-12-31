-- Platforma uchun ajratilgan loginlar: sozlamadagi Egasi logini (ishga tushishda yoziladi). Bunday login bilan 1-kompaniyadan
-- boshqa kompaniyada xodim yaratilmaydi, hech qayerda xodim loginini unga oʻzgartirib boʻlmaydi.
CREATE TABLE platform.reserved_login (
    login      VARCHAR(64) PRIMARY KEY CHECK (login = lower(login)),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Super admin 2FA: oxirgi qabul qilingan kod qadami (bir kodni ikki marta ishlatib boʻlmaydi).
ALTER TABLE platform.account ADD COLUMN totp_last_step BIGINT;

-- Hisobning barcha kompaniyalardagi faol mobil tokenlari bekor qilinadi (parol almashganda — parol hamma kompaniyada bitta).
CREATE FUNCTION platform.revoke_account_tokens(aid bigint, reason text) RETURNS integer LANGUAGE plpgsql SECURITY DEFINER AS $$
DECLARE
    m record;
    n integer := 0;
    k integer;
BEGIN
    FOR m IN SELECT c.schema_name, ms.employee_id FROM platform.membership ms JOIN platform.company c ON c.id = ms.company_id
             WHERE ms.account_id = aid LOOP
        IF to_regclass(quote_ident(m.schema_name) || '.mobile_device_token') IS NOT NULL THEN
            EXECUTE format('UPDATE %I.mobile_device_token SET revoked_at = now(), revoke_reason = $1 '
                           'WHERE employee_id = $2 AND revoked_at IS NULL', m.schema_name)
                USING reason, m.employee_id;
            GET DIAGNOSTICS k = ROW_COUNT;
            n := n + k;
        END IF;
    END LOOP;
    RETURN n;
END
$$;
