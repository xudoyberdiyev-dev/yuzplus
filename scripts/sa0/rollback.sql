-- 1.01.2027 katta relizini (SA0-2…SA6, P1–P27, V158–V207) orqaga qaytarish. Tartib: yangi backend TOʻXTATILADI → platforma
-- nusxasi → shu skript → 27.12 (V157) kodi ishga tushiriladi (docs/v2/reliz-2027-01-01.md → «Qaytarish rejasi»).
-- Avval production NUSXASIDA mashq qilinadi.
-- 1-kompaniya maʼlumotiga (pul, qarz, qoldiq, hujjatlar) tegmaydi:
--   1) platforma sxemasi oʻchiriladi (hisoblar, aʼzoliklar, tariflar, murojaatlar — faqat yangi reliz yaratgan maʼlumot);
--   2) pg_trgm public ga qaytadi, bazaning search_path standartga qaytadi;
--   3) xodim → platforma sinxroni triggerlari (V159/V163/V191/V195) OʻCHIRIB qoʻyiladi (DISABLE — oʻchirilmaydi):
--      platforma yoʻq paytda xodim parolini oʻzgartirish / bloklash xato bermasin (mahalliy sinovda topilgan);
--   4) employee.account_id (V158, yangi ustun) tozalanadi — qayta relizda hisoblar yangidan bogʻlanadi;
--   5) 27.12 kodi (Integer) oʻqiy olmaydigan 6 ta ustun turi BIGINT → INTEGER (V182 ning shu qismi; qiymat oʻzgarmaydi).
--      Aks holda 27.12 kodida mahsulotlar roʻyxati, inventarizatsiya, filiallararo savdo, omborlararo koʻchirish va
--      oʻrtacha savdo hisoboti xato beradi (27.12.2026 mahalliy sinovda topilgan). Qiymat 2 147 483 647 dan katta boʻlsa —
--      skript boshidagi tekshiruv jadval nomi bilan toʻxtatadi (hech narsa oʻzgarmaydi);
--   6) 27.12 kodi bilmaydigan ikki HOLAT NOMI (pul, qarz, qoldiq summalariga tegmaydi; faqat «Yangi imkoniyatlar» yoqilib
--      ishlatilgan boʻlsa bunday qator bor, aks holda 0 qator):
--        money_transfer PENDING / REJECTED (V205) → CANCELLED, sababi va audit_log yoziladi — bu ikkisida pul harakati YOʻQ (pul faqat
--        tasdiqda koʻchadi). Tasdiq kutayotgan koʻchirma kerak boʻlsa, 27.12 dasturida qayta kiritiladi;
--        customer_return_line.reason RECALL (V169) → OTHER (rekolkatsiya belgisi customer_return.recall_id da qoladi; audit_log yoziladi).
--      Aks holda bitta shunday qator butun roʻyxat sahifasini xatoga tushiradi.
--   TOʻXTASH: birligi kasr aniqlikli (unit.scale > 0, V181) mahsulot boʻlsa skript xato bilan toʻxtaydi — 27.12 kodi aniqlikni
--      bilmaydi, 1,5 kg ni 1 500 dona deb hisoblaydi (qoldiq va summa buziladi). Bunda yagona yoʻl — PITR.
-- Yarim yoʻlda toʻxtagan migratsiyada (V158…V207 orasida) ham ishlaydi.
-- V204 (savollar jurnali, ai_assistant kaliti), V206 (sertifikatlar) — 27.12 kodi oʻqimaydi, tegilmaydi; P25–P27 — platforma sxemasi bilan oʻchadi.
-- V207 (partiya kaliti: batch.number_key, batch_recall.series_key — baza oʻzi hisoblaydi) — tegilmaydi, 27.12 kodi yozaveradi. Takror
-- boshlangʻich qoldiq himoyasi (trigger opening_balance_goods_unique) ham ataylab QOLADI: 27.12 kodida bunday hujjat umumiy xato beradi,
-- qoldiq ikki baravar boʻlmaydi.
-- Qolgan V158+ jadval va ustunlar QOLADI — hammasi NULL boʻlishi mumkin yoki standart qiymatli, 27.12 kodi ularni bilmaydi.
-- Qayta reliz qilinsa — YANGI backend ishga tushishidan OLDIN scripts/sa0/rollforward.sql.
-- ⚠️ PLATFORMA MAʼLUMOTI YOʻQOLADI (hisoblar, aʼzoliklar, tariflar, billing, murojaatlar, platforma auditi, eʼlonlar,
--    hujjat versiyalari). Shuning uchun AVVAL nusxa (repoga EMAS, egasi xavfsiz joyda saqlaydi):
--      pg_dump "$DATABASE_URL" -n platform -Fc -f platform-oldin.dump && pg_restore -l platform-oldin.dump > /dev/null
-- Ishlatish: psql "$DATABASE_URL" -X -v ON_ERROR_STOP=1 -f scripts/sa0/rollback.sql
-- JONLI BAZA HIMOYASI: bazaga boshqa mijoz ulanishi bor boʻlsa (yangi backend toʻxtatilmagan, pgAdmin/DBeaver ochiq…) — skript
--   ulanishlar roʻyxati (application_name, client_addr) bilan toʻxtaydi, hech narsa oʻzgarmaydi. Ulanish oʻzimizniki
--   ekaniga ishonch boʻlsa (masalan, platformaning oʻz monitoring ulanishi) — bazaning ANIQ nomi bilan tasdiqlanadi:
--      psql "$DATABASE_URL" -X -v ON_ERROR_STOP=1 -v tasdiq=<baza nomi> -f scripts/sa0/rollback.sql
--   (nom current_database() ga teng boʻlmasa — baribir toʻxtaydi). Faqat mijoz ulanishlari sanaladi (backend_type =
--   'client backend', oʻz ulanishimiz hisobga olinmaydi; autovacuum, replikatsiya, fon jarayonlari — yoʻq). Skript superuser /
--   pg_read_all_stats boʻlmagan rol bilan ishlasa, BOSHQA rollar ulanishining backend_type, application_name, manzili NULL
--   koʻrinadi — ular ham sanaladi («huquq yetmay koʻrinmaydi»). usesysid IS NULL (autovacuum, checkpointer… — foydalanuvchisiz
--   fon jarayonlari) sanalmaydi; oʻz rolimizning fon jarayonlari backend_type bilan koʻrinadi va 'client backend' emas.
\if :{?tasdiq}
\else
\set tasdiq ''
\endif
BEGIN;
SELECT set_config('yuzplus.rollback_tasdiq', :'tasdiq', true) IS NULL AS tasdiq_bosh \gset
DO $$
DECLARE
    n bigint;
    r text;
BEGIN
    SELECT count(*), string_agg(CASE WHEN backend_type IS NULL
                                     THEN format('pid %s, huquq yetmay koʻrinmaydi (rol oid %s)', pid, usesysid)
                                     ELSE format('pid %s, %s, %s', pid, coalesce(nullif(application_name, ''), '?'),
                                                 coalesce(host(client_addr), 'soket')) END, '; ' ORDER BY pid)
      INTO n, r
      FROM pg_stat_activity
     WHERE datname = current_database() AND pid <> pg_backend_pid()
       AND (backend_type = 'client backend' OR (backend_type IS NULL AND usesysid IS NOT NULL));
    IF n > 0 AND current_setting('yuzplus.rollback_tasdiq') IS DISTINCT FROM current_database() THEN
        RAISE EXCEPTION 'Rollback mumkin emas: % bazasiga yana % ta mijoz ulangan (%). Yangi backend va boshqa ulanishlarni toʻxtating; oʻzimizniki ekaniga ishonch boʻlsa — -v tasdiq=% bilan. Hech narsa oʻzgarmadi.',
            current_database(), n, r, current_database();
    END IF;
END
$$;
-- backend toʻxtatilmagan boʻlsa cheksiz kutmasin: 30 soniyada xato, hech narsa oʻzgarmaydi
SET LOCAL lock_timeout = '30s';
-- 0) Boshida tekshiruv: 27.12 kodi toʻgʻri ishlata olmaydigan maʼlumot boʻlsa — toʻxtash (hech narsa oʻzgarmaydi)
DO $$
DECLARE
    n bigint;
    c record;
BEGIN
    IF EXISTS (SELECT 1 FROM pg_attribute WHERE attrelid = 'public.unit'::regclass AND attname = 'scale' AND NOT attisdropped) THEN
        EXECUTE 'SELECT count(*) FROM public.product p JOIN public.unit u ON u.id = p.unit_id WHERE u.scale > 0' INTO n;
        IF n > 0 THEN
            RAISE EXCEPTION 'Rollback mumkin emas: % ta mahsulot kasr miqdorli birlikda (unit.scale > 0) — 27.12 kodi miqdorni notoʻgʻri hisoblaydi. PITR yoʻlini tanlang.', n;
        END IF;
    END IF;
    FOR c IN SELECT * FROM (VALUES ('product', 'min_qty'), ('product', 'max_qty'), ('inventory_count_line', 'counted_qty'),
                                   ('branch_sale_line', 'received_qty'), ('warehouse_transfer_line', 'received_qty'),
                                   ('product_daily_sales', 'closing_stock')) v(tab, col) LOOP
        EXECUTE format('SELECT count(*) FROM public.%I WHERE %I NOT BETWEEN -2147483648 AND 2147483647', c.tab, c.col) INTO n;
        IF n > 0 THEN
            RAISE EXCEPTION 'Rollback mumkin emas: %.% da % ta qiymat INTEGER chegarasidan katta', c.tab, c.col, n;
        END IF;
    END LOOP;
END
$$;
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
-- 5) 27.12 kodi Integer deb oʻqiydigan ustunlar (roʻyxat rollforward.sql bilan bir xil)
ALTER TABLE public.product ALTER COLUMN min_qty TYPE INTEGER, ALTER COLUMN max_qty TYPE INTEGER;
ALTER TABLE public.inventory_count_line ALTER COLUMN counted_qty TYPE INTEGER;
ALTER TABLE public.branch_sale_line ALTER COLUMN received_qty TYPE INTEGER;
ALTER TABLE public.warehouse_transfer_line ALTER COLUMN received_qty TYPE INTEGER;
ALTER TABLE public.product_daily_sales ALTER COLUMN closing_stock TYPE INTEGER;
-- 6) 27.12 kodi bilmaydigan holat nomlari (himoya triggeri faqat shu tranzaksiya ichida oʻchiriladi)
-- Har oʻzgargan hujjat audit_log da: eski va yangi holat, asl sabab toʻliq
INSERT INTO public.audit_log (branch_id, action, entity_type, entity_id, old_value, new_value, reason)
SELECT branch_id, 'cash.transfer.cancel', 'money_transfer', id::text, jsonb_build_object('status', status, 'reason', cancel_reason),
       jsonb_build_object('status', 'CANCELLED'), 'Versiya qaytarildi (rollback.sql)'
FROM public.money_transfer WHERE status IN ('PENDING', 'REJECTED');
INSERT INTO public.audit_log (branch_id, action, entity_type, entity_id, old_value, new_value, reason)
SELECT r.branch_id, 'release.rollback', 'customer_return', r.id::text, jsonb_build_object('reason', 'RECALL'),
       jsonb_build_object('reason', 'OTHER'), 'Versiya qaytarildi (rollback.sql)'
FROM public.customer_return r WHERE EXISTS (SELECT 1 FROM public.customer_return_line l WHERE l.customer_return_id = r.id AND l.reason = 'RECALL');
ALTER TABLE public.money_transfer DISABLE TRIGGER money_transfer_locked;
UPDATE public.money_transfer SET status = 'CANCELLED', cancelled_at = coalesce(cancelled_at, now()), version = version + 1,
    cancel_reason = CASE status WHEN 'PENDING' THEN 'Versiya qaytarildi: tasdiq kutayotgan edi, pul koʻchmagan'
                                -- rad sababi kesilmaydi: ustunga (300) sigʻmasa — oʻzgarmay qoladi (holat audit_log da)
                                ELSE CASE WHEN length(cancel_reason) <= 270 THEN 'Rad etilgan, pul koʻchmagan: ' || cancel_reason
                                          ELSE cancel_reason END END
WHERE status IN ('PENDING', 'REJECTED');
ALTER TABLE public.money_transfer ENABLE TRIGGER money_transfer_locked;
ALTER TABLE public.customer_return_line DISABLE TRIGGER customer_return_line_append_only;
UPDATE public.customer_return_line SET reason = 'OTHER' WHERE reason = 'RECALL';
ALTER TABLE public.customer_return_line ENABLE TRIGGER customer_return_line_append_only;
DROP SCHEMA IF EXISTS ext;
COMMIT;
