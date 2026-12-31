-- Mobil seans himoyasi: hisob tokenlari bekor qilinganda (parol almashishi / tiklanishi) har aʼzolik kompaniyasida
-- mobil kirish tokenlari bilan birga push qurilma tokenlari (device_token) va Telegram bogʻlanishi ham oʻchiriladi.
-- Imzo, qaytariladigan son (bekor qilingan mobil kirish tokenlari) va kompaniya doirasi (P14) oʻzgarmaydi.
-- Telegram bogʻlanishi oʻchirilganda platforma yoʻnaltirishi (telegram_route) V159 triggeri bilan tozalanadi.
-- CREATE OR REPLACE egasini va berilgan huquqlarni (kompaniya rollariga EXECUTE — TenantRoles) saqlaydi.
CREATE OR REPLACE FUNCTION platform.revoke_account_tokens(aid bigint, reason text) RETURNS integer LANGUAGE plpgsql
    SECURITY DEFINER SET search_path = pg_catalog, platform, pg_temp AS $$
DECLARE
    caller bigint := platform.caller_company();
    m record;
    n integer := 0;
    k integer;
BEGIN
    IF aid IS NULL THEN
        RETURN 0;
    END IF;
    FOR m IN SELECT c.schema_name, ms.employee_id FROM platform.membership ms JOIN platform.company c ON c.id = ms.company_id
             WHERE ms.account_id = aid AND (caller IS NULL OR ms.company_id = caller) LOOP
        IF m.employee_id IS NULL THEN
            CONTINUE;
        END IF;
        IF to_regclass(quote_ident(m.schema_name) || '.mobile_device_token') IS NOT NULL THEN
            EXECUTE format('UPDATE %I.mobile_device_token SET revoked_at = now(), revoke_reason = $1 '
                           'WHERE employee_id = $2 AND revoked_at IS NULL', m.schema_name)
                USING reason, m.employee_id;
            GET DIAGNOSTICS k = ROW_COUNT;
            n := n + k;
        END IF;
        IF to_regclass(quote_ident(m.schema_name) || '.device_token') IS NOT NULL THEN
            EXECUTE format('UPDATE %I.device_token SET active = false WHERE employee_id = $1 AND active', m.schema_name)
                USING m.employee_id;
        END IF;
        IF to_regclass(quote_ident(m.schema_name) || '.employee_telegram') IS NOT NULL THEN
            EXECUTE format('DELETE FROM %I.employee_telegram WHERE employee_id = $1', m.schema_name) USING m.employee_id;
        END IF;
        IF to_regclass(quote_ident(m.schema_name) || '.telegram_link_code') IS NOT NULL THEN
            EXECUTE format('DELETE FROM %I.telegram_link_code WHERE employee_id = $1', m.schema_name) USING m.employee_id;
        END IF;
    END LOOP;
    RETURN n;
END
$$;

REVOKE EXECUTE ON FUNCTION platform.revoke_account_tokens(bigint, text) FROM PUBLIC;
