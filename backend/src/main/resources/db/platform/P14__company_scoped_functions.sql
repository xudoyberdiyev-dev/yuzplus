-- Kompaniya doirasidagi platforma funksiyalari: seanslar va mobil tokenlar faqat joriy kompaniya boʻyicha.
-- Chaqiruvchi kompaniyasi — ulanishdagi kompaniya baza roli (yz_<sxema>, TenantRoles). Rol yoʻq ('none' — imtiyozli blok yoki
-- ikkinchi qavat oʻchiq) — cheklovsiz (avvalgidek).

-- Chaqiruvchi kompaniya roli → kompaniya id si; rol yoʻq — NULL; nomaʼlum rol — -1 (hech narsaga mos kelmaydi).
CREATE FUNCTION platform.caller_company() RETURNS bigint LANGUAGE plpgsql STABLE SECURITY DEFINER
    SET search_path = pg_catalog, platform, pg_temp AS $$
DECLARE
    r text := current_setting('role');
    cid bigint;
BEGIN
    IF r IS NULL OR r = '' OR r = 'none' THEN
        RETURN NULL;
    END IF;
    SELECT c.id INTO cid FROM platform.company c WHERE 'yz_' || c.schema_name = r;
    RETURN COALESCE(cid, -1);
END
$$;

-- Hisobning shu kompaniyadagi veb-seanslari: sanash yoki tugatish (p_keep — qoldiriladigan joriy seans).
-- Seans kompaniyasi — kirishda yoziladigan «YUZPLUS_COMPANY» atributi (Long, Java serializatsiyasi); atributsiz eski seanslar —
-- 1-kompaniya (TenantFilter qoidasi).
-- Taqqoslash baytlar boʻyicha: Spring Session JDBC atributni standart ObjectOutputStream bilan yozadi (DefaultSerializer);
-- java.lang.Long qiymati uchun oqim har doim bir xil: sarlavha (aced0005) + Long/Number klass tavsifi (serialVersionUID
-- bilan — JDK versiyalari orasida oʻzgarmaydi) + 8 baytli big-endian qiymat (int8send ham big-endian). Atribut Long emas
-- (masalan, Integer) yozilsa — mos kelmaydi va seans hech bir kompaniyaga sanalmaydi (xavfsiz tomonga); TenantFilter
-- AuthController atributni faqat Long (companyId) qilib yozadi (TenantRolesIT — haqiqiy ObjectOutputStream baytlari bilan).
CREATE FUNCTION platform.company_sessions(p_login text, p_company bigint, p_keep text, p_delete boolean) RETURNS integer
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, platform, pg_temp AS $$
DECLARE
    caller bigint := platform.caller_company();
    attr bytea;
    n integer;
BEGIN
    IF p_login IS NULL OR p_company IS NULL THEN
        RETURN 0;
    END IF;
    IF caller IS NOT NULL AND caller <> p_company THEN
        RAISE EXCEPTION 'company_sessions: boshqa kompaniya' USING ERRCODE = '42501';
    END IF;
    attr := decode('aced00057372000e6a6176612e6c616e672e4c6f6e673b8be490cc8f23df0200014a000576616c7565787200106a6176612e6c616e672e4e756d62657286ac951d0b94e08b0200007870', 'hex')
            || int8send(p_company);
    IF p_delete THEN
        DELETE FROM platform.spring_session s
        WHERE s.principal_name = p_login AND (p_keep IS NULL OR s.session_id <> p_keep)
          AND (EXISTS (SELECT 1 FROM platform.spring_session_attributes a WHERE a.session_primary_id = s.primary_id
                       AND a.attribute_name = 'YUZPLUS_COMPANY' AND a.attribute_bytes = attr)
               OR (p_company = 1 AND NOT EXISTS (SELECT 1 FROM platform.spring_session_attributes a
                       WHERE a.session_primary_id = s.primary_id AND a.attribute_name = 'YUZPLUS_COMPANY')));
        GET DIAGNOSTICS n = ROW_COUNT;
    ELSE
        SELECT count(*) INTO n FROM platform.spring_session s
        WHERE s.principal_name = p_login AND (p_keep IS NULL OR s.session_id <> p_keep)
          AND (EXISTS (SELECT 1 FROM platform.spring_session_attributes a WHERE a.session_primary_id = s.primary_id
                       AND a.attribute_name = 'YUZPLUS_COMPANY' AND a.attribute_bytes = attr)
               OR (p_company = 1 AND NOT EXISTS (SELECT 1 FROM platform.spring_session_attributes a
                       WHERE a.session_primary_id = s.primary_id AND a.attribute_name = 'YUZPLUS_COMPANY')));
    END IF;
    RETURN n;
END
$$;

-- P12 funksiyasi (P12 oʻzgarmaydi): kompaniya rolida — faqat shu kompaniyadagi tokenlar va faqat shu kompaniya aʼzosi hisobi.
CREATE OR REPLACE FUNCTION platform.revoke_account_tokens(aid bigint, reason text) RETURNS integer LANGUAGE plpgsql SECURITY DEFINER AS $$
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

-- Platforma sxemasidagi barcha SECURITY DEFINER funksiyalar: qatʼiy search_path, PUBLIC dan EXECUTE olinadi
-- (kompaniya rollariga — TenantRoles, ulanish foydalanuvchisi — egasi).
DO $$
DECLARE
    f record;
BEGIN
    FOR f IN SELECT p.oid::regprocedure AS sig FROM pg_proc p
             WHERE p.pronamespace = 'platform'::regnamespace AND p.prosecdef LOOP
        EXECUTE format('ALTER FUNCTION %s SET search_path = pg_catalog, platform, pg_temp', f.sig);
        EXECUTE format('REVOKE EXECUTE ON FUNCTION %s FROM PUBLIC', f.sig);
    END LOOP;
END
$$;
