-- SA0 reliz kuni: 1-kompaniya (public) jadvallarining qatorlar soni va nazorat yigʻindisi (reja 3-boʻlim, 1- va 3-qadam).
-- Reliz oldidan va keyin ishga tushiriladi; natijalar AYNAN teng boʻlishi kerak (V157/V158 qoʻshgan ustun/jadvaldan tashqari:
-- employee — account_id ustunisiz yigʻindi).
-- Ishlatish: psql "$DATABASE_URL" -At -f scripts/sa0/snapshot.sql > oldin.txt  (keyin > keyin.txt; diff oldin.txt keyin.txt)
CREATE TEMP TABLE sa0_snapshot (tbl text PRIMARY KEY, n bigint, md5 text);
DO $$
DECLARE
    r record;
    cols text;
BEGIN
    FOR r IN SELECT c.relname FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
             WHERE n.nspname = 'public' AND c.relkind = 'r' AND c.relname NOT IN ('flyway_schema_history', 'company_feature',
                   'spring_session', 'spring_session_attributes', 'login_throttle')
             ORDER BY c.relname LOOP
        SELECT string_agg(quote_ident(attname), ', ' ORDER BY attnum) INTO cols
        FROM pg_attribute WHERE attrelid = ('public.' || quote_ident(r.relname))::regclass AND attnum > 0 AND NOT attisdropped
          AND NOT (r.relname = 'employee' AND attname = 'account_id');
        EXECUTE format('INSERT INTO sa0_snapshot SELECT %L, count(*), md5(coalesce(string_agg(x::text, %L ORDER BY x::text), %L)) '
                       'FROM (SELECT %s FROM public.%I) x', r.relname, E'\n', '', cols, r.relname);
    END LOOP;
END
$$;
SELECT tbl || ' ' || n || ' ' || md5 FROM sa0_snapshot ORDER BY tbl;
