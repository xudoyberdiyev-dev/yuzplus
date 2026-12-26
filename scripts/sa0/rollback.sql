-- 1.01.2027 katta relizini (SA0-2…SA6, P1–P24, V158+) orqaga qaytarish — FAQAT kod 27.12 relizi (V157) versiyasiga
-- qaytarilgandan keyin (docs/v2/reliz-2027-01-01.md → «Qaytarish rejasi»). Avval production NUSXASIDA mashq qilinadi.
-- 1-kompaniya maʼlumotiga (pul, qarz, qoldiq, hujjatlar) tegmaydi:
--   1) platforma sxemasi oʻchiriladi (hisoblar, aʼzoliklar, tariflar, murojaatlar — faqat yangi reliz yaratgan maʼlumot);
--   2) pg_trgm public ga qaytadi, bazaning search_path standartga qaytadi;
--   3) xodim → platforma sinxroni triggerlari (V159/V163/V191/V195) OʻCHIRIB qoʻyiladi (DISABLE — oʻchirilmaydi):
--      platforma yoʻq paytda xodim parolini oʻzgartirish / bloklash xato bermasin (mahalliy sinovda topilgan);
--   4) employee.account_id (V158, yangi ustun) tozalanadi — qayta relizda hisoblar yangidan bogʻlanadi.
-- V158+ qoʻshgan jadval va ustunlar QOLADI — hammasi NULL boʻlishi mumkin yoki standart qiymatli, 27.12 kodi ularni bilmaydi.
-- Qayta reliz qilinsa — YANGI backend ishga tushishidan OLDIN scripts/sa0/rollforward.sql.
-- ⚠️ PLATFORMA MAʼLUMOTI YOʻQOLADI (hisoblar, aʼzoliklar, tariflar, billing, murojaatlar, platforma auditi, eʼlonlar,
--    hujjat versiyalari). Shuning uchun AVVAL nusxa (repoga EMAS, egasi xavfsiz joyda saqlaydi):
--      pg_dump "$DATABASE_URL" -n platform -Fc -f platform-oldin.dump && pg_restore -l platform-oldin.dump > /dev/null
-- Ishlatish: psql "$DATABASE_URL" -X -v ON_ERROR_STOP=1 -f scripts/sa0/rollback.sql
BEGIN;
DROP SCHEMA IF EXISTS platform CASCADE;
DO $$
DECLARE
    t record;
BEGIN
    IF (SELECT extnamespace::regnamespace::text FROM pg_extension WHERE extname = 'pg_trgm') = 'ext' THEN
        ALTER EXTENSION pg_trgm SET SCHEMA public;
    END IF;
    EXECUTE format('ALTER DATABASE %I RESET search_path', current_database());
    FOR t IN SELECT c.relname, g.tgname FROM pg_trigger g JOIN pg_class c ON c.oid = g.tgrelid
             JOIN pg_namespace n ON n.oid = c.relnamespace
             WHERE n.nspname = 'public' AND NOT g.tgisinternal
               AND g.tgname IN ('employee_account_ins', 'employee_account_upd', 'employee_account_link_guard',
                                'mobile_device_token_route', 'employee_telegram_route') LOOP
        EXECUTE format('ALTER TABLE public.%I DISABLE TRIGGER %I', t.relname, t.tgname);
    END LOOP;
    IF EXISTS (SELECT 1 FROM pg_attribute WHERE attrelid = 'public.employee'::regclass AND attname = 'account_id'
               AND NOT attisdropped) THEN
        UPDATE public.employee SET account_id = NULL WHERE account_id IS NOT NULL;
    END IF;
END
$$;
DROP SCHEMA IF EXISTS ext;
COMMIT;
