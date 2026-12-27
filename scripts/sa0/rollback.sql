-- 1.01.2027 katta relizini (SA0-2…SA6, P1–P25, V158–V205) orqaga qaytarish. Tartib: yangi backend TOʻXTATILADI → platforma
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
--      «integer out of range», butun skript bekor boʻladi (hech narsa oʻzgarmaydi);
--   6) 27.12 kodi bilmaydigan ikki HOLAT NOMI (pul, qarz, qoldiq summalariga tegmaydi; faqat «Yangi imkoniyatlar» yoqilib
--      ishlatilgan boʻlsa bunday qator bor, aks holda 0 qator):
--        money_transfer PENDING / REJECTED (V205) → CANCELLED, sababi yoziladi — bu ikkisida pul harakati YOʻQ (pul faqat
--        tasdiqda koʻchadi). Tasdiq kutayotgan koʻchirma kerak boʻlsa, 27.12 dasturida qayta kiritiladi;
--        customer_return_line.reason RECALL (V169) → OTHER (rekolkatsiya belgisi customer_return.recall_id da qoladi).
--      Aks holda bitta shunday qator butun roʻyxat sahifasini xatoga tushiradi.
-- V204 (savollar jurnali, ai_assistant kaliti) — 27.12 kodi oʻqimaydi, tegilmaydi; P25 — platforma sxemasi bilan oʻchadi.
-- Qolgan V158+ jadval va ustunlar QOLADI — hammasi NULL boʻlishi mumkin yoki standart qiymatli, 27.12 kodi ularni bilmaydi.
-- Qayta reliz qilinsa — YANGI backend ishga tushishidan OLDIN scripts/sa0/rollforward.sql.
-- ⚠️ PLATFORMA MAʼLUMOTI YOʻQOLADI (hisoblar, aʼzoliklar, tariflar, billing, murojaatlar, platforma auditi, eʼlonlar,
--    hujjat versiyalari). Shuning uchun AVVAL nusxa (repoga EMAS, egasi xavfsiz joyda saqlaydi):
--      pg_dump "$DATABASE_URL" -n platform -Fc -f platform-oldin.dump && pg_restore -l platform-oldin.dump > /dev/null
-- Ishlatish: psql "$DATABASE_URL" -X -v ON_ERROR_STOP=1 -f scripts/sa0/rollback.sql
BEGIN;
-- backend toʻxtatilmagan boʻlsa cheksiz kutmasin: 30 soniyada xato, hech narsa oʻzgarmaydi
SET LOCAL lock_timeout = '30s';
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
ALTER TABLE public.money_transfer DISABLE TRIGGER money_transfer_locked;
UPDATE public.money_transfer SET status = 'CANCELLED', cancelled_at = coalesce(cancelled_at, now()), version = version + 1,
    cancel_reason = CASE status WHEN 'PENDING' THEN 'Versiya qaytarildi: tasdiq kutayotgan edi, pul koʻchmagan'
                                ELSE left('Rad etilgan, pul koʻchmagan: ' || cancel_reason, 300) END
WHERE status IN ('PENDING', 'REJECTED');
ALTER TABLE public.money_transfer ENABLE TRIGGER money_transfer_locked;
ALTER TABLE public.customer_return_line DISABLE TRIGGER customer_return_line_append_only;
UPDATE public.customer_return_line SET reason = 'OTHER' WHERE reason = 'RECALL';
ALTER TABLE public.customer_return_line ENABLE TRIGGER customer_return_line_append_only;
DROP SCHEMA IF EXISTS ext;
COMMIT;
