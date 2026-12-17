-- SA0-2 (2-reliz) ni orqaga qaytarish — FAQAT kod 1-reliz (SA0-1) versiyasiga qaytarilgandan keyin (reja 3-boʻlim, 4-qadam).
-- 1-kompaniya maʼlumotiga tegmaydi: faqat platforma sxemasi oʻchiriladi va pg_trgm public ga qaytadi.
-- employee.account_id ustuni (V158) va company_feature (V157) qoladi — 1-reliz kodi ular bilan ishlaydi.
-- Ishlatish: psql "$DATABASE_URL" -v ON_ERROR_STOP=1 -f scripts/sa0/rollback.sql
BEGIN;
DROP SCHEMA IF EXISTS platform CASCADE;
DO $$
BEGIN
    IF (SELECT extnamespace::regnamespace::text FROM pg_extension WHERE extname = 'pg_trgm') = 'ext' THEN
        ALTER EXTENSION pg_trgm SET SCHEMA public;
    END IF;
    EXECUTE format('ALTER DATABASE %I RESET search_path', current_database());
END
$$;
DROP SCHEMA IF EXISTS ext;
COMMIT;
