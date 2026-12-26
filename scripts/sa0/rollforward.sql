-- rollback.sql dan keyin katta relizni QAYTA chiqarish: rollback oʻchirib qoʻygan xodim → platforma sinxroni triggerlarini
-- qayta yoqadi. YANGI backend ishga tushishidan OLDIN (u P-migratsiyalarni va 1-kompaniya sinxronini oʻzi qayta bajaradi).
-- Maʼlumotga tegmaydi. Takror ishlatilsa ham xavfsiz.
-- Ishlatish: psql "$DATABASE_URL" -X -v ON_ERROR_STOP=1 -f scripts/sa0/rollforward.sql
BEGIN;
DO $$
DECLARE
    t record;
BEGIN
    FOR t IN SELECT c.relname, g.tgname FROM pg_trigger g JOIN pg_class c ON c.oid = g.tgrelid
             JOIN pg_namespace n ON n.oid = c.relnamespace
             WHERE n.nspname = 'public' AND NOT g.tgisinternal AND g.tgenabled = 'D'
               AND g.tgname IN ('employee_account_ins', 'employee_account_upd', 'employee_account_link_guard',
                                'mobile_device_token_route', 'employee_telegram_route') LOOP
        EXECUTE format('ALTER TABLE public.%I ENABLE TRIGGER %I', t.relname, t.tgname);
    END LOOP;
END
$$;
COMMIT;
