-- Xodim hisobi shu kompaniyadan boshqa kompaniyada ham aʼzomi (kompaniya baza rolida ham ishlaydi).
CREATE OR REPLACE FUNCTION yuzplus_account_shared(aid bigint) RETURNS boolean LANGUAGE plpgsql STABLE SECURITY DEFINER AS $$
DECLARE
    cid bigint := yuzplus_platform_company(current_schema());
BEGIN
    IF cid IS NULL OR aid IS NULL THEN
        RETURN false;
    END IF;
    RETURN EXISTS (SELECT 1 FROM platform.membership m WHERE m.account_id = aid AND m.company_id <> cid);
END
$$;
