-- SA0-2: kengaytmalar uchun umumiy sxema (hamma kompaniya sxemalari ishlatadi, jadval yoʻq).
-- pg_trgm public dan ext ga koʻchadi: indekslar OID boʻyicha bogʻlangan — oʻz-oʻzidan ishlayveradi.
-- Bazaning standart search_path i «public, ext» — 1-reliz (SA0-1) kodi ham, ulanish oʻrovchisisiz vositalar ham ishlaydi.
-- Yangi bazada (CI) — kengaytma shu yerning oʻzida ext ga yaratiladi (V6 dagi IF NOT EXISTS keyin hech narsa qilmaydi).
CREATE SCHEMA IF NOT EXISTS ext;

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'pg_trgm') THEN
        IF (SELECT extnamespace::regnamespace::text FROM pg_extension WHERE extname = 'pg_trgm') <> 'ext' THEN
            ALTER EXTENSION pg_trgm SET SCHEMA ext;
        END IF;
    ELSE
        CREATE EXTENSION pg_trgm SCHEMA ext;
    END IF;
    EXECUTE format('ALTER DATABASE %I SET search_path = public, ext', current_database());
END
$$;
