-- rollback.sql dan keyin katta relizni QAYTA chiqarish: rollback oʻchirib qoʻygan xodim → platforma sinxroni triggerlarini
-- qayta yoqadi. YANGI backend ishga tushishidan OLDIN (u P-migratsiyalarni va 1-kompaniya sinxronini oʻzi qayta bajaradi).
-- Rollback INTEGER ga qaytargan 6 ustunni yana BIGINT qiladi (V182 holati; Flyway V182 ni qayta bajarmaydi) va rekolkatsiya
-- qaytarishlarining sababini tiklaydi (audit_log ga yoziladi, rollback.sql dagi kabi). Rollback bekor qilgan koʻchirmalar (tasdiq kutayotgan / rad etilgan) CANCELLED boʻlib qoladi.
-- Yarim yoʻlda toʻxtagan migratsiyadan (V158…V206 orasida) keyin ham ishlaydi.
-- ⚠️ 27.12 kodi ishlagan oraliqda javobgarlik va markirovka kodlari jurnali yozilmagan — scripts/sa0/oraliq-tekshiruv.sql.
-- Pul, qarz, qoldiqqa tegmaydi. Takror ishlatilsa ham xavfsiz (yangi backend ishga tushguncha).
-- Faqat rollback.sql dan keyingi bazada ishlaydi (boshidagi tekshiruv): 27.12 (V157) bazasida va platform sxemasi bor bazada
-- xato bilan toʻxtaydi, hech narsa oʻzgarmaydi.
-- Ishlatish: psql "$DATABASE_URL" -X -v ON_ERROR_STOP=1 -f scripts/sa0/rollforward.sql
BEGIN;
-- backend toʻxtatilmagan boʻlsa cheksiz kutmasin: 30 soniyada xato, hech narsa oʻzgarmaydi
SET LOCAL lock_timeout = '30s';
-- 0) Notoʻgʻri baza himoyasi (hech narsa oʻzgarmaydi): faqat rollback.sql dan keyingi holatda —
--    V158+ kamida bittasi muvaffaqiyatli qoʻllangan (yangi reliz bir marta ishga tushgan) VA platform sxemasi yoʻq
--    (rollback.sql uni oʻchirgan; yangi backend uni birinchi boʻlib yaratadi). 27.12 (V157) bazasida 6 ustunni BIGINT
--    qilish 27.12 kodini buzadi; yangi backend ishlab turgan bazada (platform bor) skript kerak emas.
DO $$
BEGIN
    IF to_regclass('public.flyway_schema_history') IS NULL THEN
        RAISE EXCEPTION 'rollforward.sql: public.flyway_schema_history yoʻq — bu 100+ bazasi emas. Hech narsa oʻzgarmadi.';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM public.flyway_schema_history
                   WHERE success AND CASE WHEN version ~ '^[0-9]+$' THEN version::int END >= 158) THEN
        RAISE EXCEPTION 'rollforward.sql: V158+ migratsiyasi qoʻllanmagan (27.12 / V157 bazasi) — rollforward kerak emas, yangi backend V158 dan oʻzi boshlaydi. Hech narsa oʻzgarmadi.';
    END IF;
    IF to_regnamespace('platform') IS NOT NULL THEN
        RAISE EXCEPTION 'rollforward.sql: platform sxemasi bor — rollback.sql bajarilmagan yoki yangi backend allaqachon ishga tushgan. Hech narsa oʻzgarmadi.';
    END IF;
END
$$;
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
ALTER TABLE public.product ALTER COLUMN min_qty TYPE BIGINT, ALTER COLUMN max_qty TYPE BIGINT;
ALTER TABLE public.inventory_count_line ALTER COLUMN counted_qty TYPE BIGINT;
ALTER TABLE public.branch_sale_line ALTER COLUMN received_qty TYPE BIGINT;
ALTER TABLE public.warehouse_transfer_line ALTER COLUMN received_qty TYPE BIGINT;
ALTER TABLE public.product_daily_sales ALTER COLUMN closing_stock TYPE BIGINT;
-- recall_id — V169; migratsiya undan oldin toʻxtagan boʻlsa ustun yoʻq
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_attribute WHERE attrelid = 'public.customer_return'::regclass AND attname = 'recall_id' AND NOT attisdropped) THEN
        -- rollback.sql dagi yozuv bilan bir xil shakl (teskari yoʻnalish); takror ishga tushirilsa — 0 qator (sabab RECALL boʻlgan)
        EXECUTE 'INSERT INTO public.audit_log (branch_id, action, entity_type, entity_id, old_value, new_value, reason) '
             || 'SELECT r.branch_id, ''release.rollforward'', ''customer_return'', r.id::text, jsonb_build_object(''reason'', ''OTHER''), '
             || 'jsonb_build_object(''reason'', ''RECALL''), ''Versiya qayta chiqarildi (rollforward.sql)'' '
             || 'FROM public.customer_return r WHERE r.recall_id IS NOT NULL AND EXISTS (SELECT 1 FROM public.customer_return_line l '
             || 'WHERE l.customer_return_id = r.id AND l.reason = ''OTHER'')';
        ALTER TABLE public.customer_return_line DISABLE TRIGGER customer_return_line_append_only;
        EXECUTE 'UPDATE public.customer_return_line l SET reason = ''RECALL'' FROM public.customer_return r '
             || 'WHERE r.id = l.customer_return_id AND r.recall_id IS NOT NULL AND l.reason = ''OTHER''';
        ALTER TABLE public.customer_return_line ENABLE TRIGGER customer_return_line_append_only;
    END IF;
END
$$;
COMMIT;
