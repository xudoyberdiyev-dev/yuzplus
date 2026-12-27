-- SA1 himoya: «Egasi» roliga bir marta ega boʻlgan xodim — doimiy belgi. Bunday hisobning 2FA/parolini boshqa xodim
-- tiklay olmaydi (rol keyin tushirilgan boʻlsa ham); tiklash faqat texnik yordam orqali.
ALTER TABLE platform.platform_admin ADD COLUMN ever_owner BOOLEAN NOT NULL DEFAULT false;

-- Mavjud maʼlumot: hozirgi Egasilar, tarixda «Egasi» roliga oʻtgan/undan tushirilganlar (audit), Egasi taklifini qabul qilganlar.
UPDATE platform.platform_admin p SET ever_owner = true
WHERE p.role = 'OWNER'
   OR EXISTS (SELECT 1 FROM platform.platform_audit x
              WHERE x.action = 'platform.staffRole'
                AND x.details ->> 'account' = CAST(p.account_id AS text)
                AND (x.details ->> 'from' = 'OWNER' OR x.details ->> 'to' = 'OWNER'))
   OR EXISTS (SELECT 1 FROM platform.platform_invite i
              WHERE i.account_id = p.account_id AND i.role = 'OWNER' AND i.used_at IS NOT NULL);

-- Belgi rol bilan bir vaqtda (shu INSERT/UPDATE ichida) qoʻyiladi va hech qachon olib tashlanmaydi.
-- «Egasi» berilganda — shu hisobning ochiq parol tiklash havolalari bekor qilinadi (oldin berilgan havola Egasi hisobini ochmasin).
CREATE FUNCTION platform.platform_admin_ever_owner() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'UPDATE' AND OLD.ever_owner THEN
        NEW.ever_owner := true;
    END IF;
    IF NEW.role = 'OWNER' THEN
        NEW.ever_owner := true;
    END IF;
    IF NEW.ever_owner AND (TG_OP = 'INSERT' OR NOT OLD.ever_owner) THEN
        UPDATE platform.platform_password_reset SET revoked_at = now()
        WHERE account_id = NEW.account_id AND used_at IS NULL AND revoked_at IS NULL;
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER platform_admin_ever_owner BEFORE INSERT OR UPDATE ON platform.platform_admin
    FOR EACH ROW EXECUTE FUNCTION platform.platform_admin_ever_owner();

COMMENT ON COLUMN platform.platform_admin.ever_owner IS
    'Hisob qachondir «Egasi» boʻlgan — 2FA/parolni boshqa xodim tiklay olmaydi (doimiy; faqat texnik yordam)';
