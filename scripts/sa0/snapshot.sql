-- Reliz kuni va production nusxasidagi mashq: 1-kompaniya (public) maʼlumotining «barmoq izi» (FAQAT OʻQIYDI).
-- Reliz oldidan va keyin ishga tushiriladi, natijalar `diff` bilan solishtiriladi (docs/v2/reliz-2027-01-01.md → «Mashq»).
-- Ishlatish: psql "$DATABASE_URL" -X -At -v ON_ERROR_STOP=1 -f scripts/sa0/snapshot.sql > oldin.txt  (keyin > keyin.txt)
--            diff oldin.txt keyin.txt
-- Natija fayllarida haqiqiy raqamlar bor — ularni repoga YOZMANG (repo ochiq).
--
-- Uch boʻlim:
--  1) «jadval <nom> <qatorlar> <md5>» — har jadval: qatorlar soni va nazorat yigʻindisi (qator md5 lari tartiblanib,
--     ulanib yana md5 — 1 GB satr chegarasi ~30 mln qatorli jadvalgacha yetmaydi). V158+ migratsiyalari mavjud
--     jadvallarga QOʻSHGAN ustunlar (pastdagi roʻyxat) hisobga olinmaydi — eski qatorlar oʻzgarmagan boʻlsa, satr AYNAN
--     teng chiqadi. Yangi jadvallar faqat «keyin» da paydo boʻladi («>» satrlar — qonuniy).
--  2) «qator <jadval> …» — migratsiyalar faqat QATOR QOʻSHADIGAN sozlama jadvallari (ruxsatlar, sozlamalar, kalitlar):
--     qator boʻyicha; diff’da faqat «>» (qoʻshilgan) satrlar boʻlishi kerak, «<» (yoʻqolgan/oʻzgargan) — FARQ.
--  3) «nazorat …» — pul, qarz, qoldiq, kassa yigʻindilari (hisob/filial/ombor boʻyicha) — AYNAN teng boʻlishi kerak.
\set QUIET 1
SET client_min_messages = warning;
-- matn koʻrinishi sessiya sozlamalariga bogʻliq boʻlmasin (oldin/keyin har xil ulanishda ham satr AYNAN teng chiqsin)
SET TimeZone = 'UTC';
SET DateStyle = 'ISO, YMD';
SET IntervalStyle = 'postgres';
SET extra_float_digits = 1;
SET bytea_output = 'hex';
SET lc_monetary = 'C';
SET lc_numeric = 'C';
-- PGOPTIONS='-c default_transaction_read_only=on' bilan ochilgan ulanishda ham ishlasin: CREATE TEMP TABLE oʻsha rejimda rad etiladi.
-- Himoya pastdagi READ ONLY tranzaksiyada — doimiy jadvallarga yozilmaydi.
SET default_transaction_read_only = off;
-- vaqtinchalik jadval — faqat shu ulanishda; soʻng tranzaksiya READ ONLY (doimiy jadvallarga yozish server tomonidan rad etiladi)
CREATE TEMP TABLE sa0_snapshot (line text);
BEGIN TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY;
DO $$
DECLARE
    r record;
    cols text;
    -- V158+ mavjud jadvallarga qoʻshgan ustunlar (qiymati yangi — solishtirishda hisobga olinmaydi).
    -- Yangi migratsiya MAVJUD jadvalga ustun qoʻshsa — shu roʻyxatga qoʻshing.
    skip_cols constant text[] := ARRAY[
        'employee.account_id',                                                     -- V158 (+ ishga tushishda toʻldiriladi)
        'counterparty.district_id', 'counterparty.geo_lat', 'counterparty.geo_lng', 'counterparty.geo_source',
        'counterparty.geo_at',                                                     -- V165
        'customer_return.recall_id',                                               -- V169
        'company.term', 'company.max_warehouses',                                  -- V180, V185
        'unit.scale',                                                              -- V181
        'order_invoice_edit_row.qty_scale',                                        -- V184
        'counterparty.manager_employee_id', 'sales_order.manager_employee_id',     -- V188
        'price.below_cost_approved_cost', 'batch_price.below_cost_approved_cost',
        'sales_order.below_cost_reason', 'sales_order.below_cost_note',
        'sales_order.approval_level_other',                                        -- V198
        'money_transfer.approved_by', 'money_transfer.approved_at',                -- V205
        'batch.number_key', 'batch_recall.series_key',                             -- V207 (hisoblanadigan kalit; raqam va seriya matni solishtiriladi)
        'role.perm_version'                                                        -- har yangi ruxsat migratsiyasida +1
    ];
    -- texnik (sessiya, kirish urinishlari, migratsiya tarixi) — maʼlumot emas
    skip_tables constant text[] := ARRAY['flyway_schema_history', 'spring_session', 'spring_session_attributes', 'login_throttle'];
    -- faqat qator qoʻshiladigan sozlama jadvallari — 2-boʻlimda qator boʻyicha
    row_tables constant text[] := ARRAY['app_setting', 'permission', 'role_permission', 'role_permission_default', 'company_feature'];
BEGIN
    FOR r IN SELECT c.relname FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
             WHERE n.nspname = 'public' AND c.relkind = 'r'
               AND NOT (c.relname = ANY (skip_tables)) AND NOT (c.relname = ANY (row_tables))
             ORDER BY c.relname LOOP
        SELECT string_agg(quote_ident(attname), ', ' ORDER BY attnum) INTO cols
        FROM pg_attribute WHERE attrelid = ('public.' || quote_ident(r.relname))::regclass AND attnum > 0 AND NOT attisdropped
          AND NOT ((r.relname || '.' || attname) = ANY (skip_cols));
        EXECUTE format('INSERT INTO sa0_snapshot SELECT %L || '' '' || count(*) || '' '' '
                       '|| md5(coalesce(string_agg(md5(x::text), %L ORDER BY md5(x::text)), %L)) FROM (SELECT %s FROM public.%I) x',
                       'jadval ' || r.relname, '', '', cols, r.relname);
    END LOOP;
    -- 2) qator boʻyicha (diff’da faqat «>» boʻlishi kerak)
    INSERT INTO sa0_snapshot SELECT 'qator app_setting ' || key || '=' || value FROM public.app_setting;
    INSERT INTO sa0_snapshot SELECT 'qator permission ' || p.key || ' ' || md5(p::text) FROM public.permission p;
    INSERT INTO sa0_snapshot SELECT 'qator role_permission ' || role_id || ' ' || permission_key FROM public.role_permission;
    INSERT INTO sa0_snapshot SELECT 'qator role_permission_default ' || role_id || ' ' || permission_key
        FROM public.role_permission_default;
    -- company_feature — V157 dan (27.12 relizi)
    IF to_regclass('public.company_feature') IS NOT NULL THEN
        EXECUTE 'INSERT INTO sa0_snapshot SELECT ''qator company_feature '' || key || ''='' || enabled FROM public.company_feature';
    END IF;
END
$$;
-- 3) pul, qarz, qoldiq, kassa (AYNAN teng boʻlishi kerak)
INSERT INTO sa0_snapshot SELECT 'nazorat kassa_hisob ' || id || ' qoldiq=' || balance || ' faol=' || active FROM public.money_account;
INSERT INTO sa0_snapshot SELECT 'nazorat kassa_harakat ' || account_id || ' ' || count(*) || ' ' || sum(amount)
    FROM public.money_move GROUP BY account_id;
INSERT INTO sa0_snapshot SELECT 'nazorat kassa_yopish ' || status || ' ' || count(*) || ' ' || coalesce(sum(diff), 0)
    FROM public.cash_day_close GROUP BY status;
INSERT INTO sa0_snapshot SELECT 'nazorat qarz ' || side || ' filial=' || branch_id || ' ' || count(*) || ' ' || sum(amount)
    FROM public.party_ledger GROUP BY side, branch_id;
INSERT INTO sa0_snapshot SELECT 'nazorat qarz_ochiq ' || side || ' ' || count(*) || ' ' || coalesce(sum(open_amount), 0)
    FROM public.party_doc_balance GROUP BY side;
INSERT INTO sa0_snapshot SELECT 'nazorat filiallar_qarzi ' || count(*) || ' ' || coalesce(sum(amount), 0) FROM public.branch_ledger;
INSERT INTO sa0_snapshot SELECT 'nazorat bonus ' || count(*) || ' ' || coalesce(sum(amount), 0) FROM public.supplier_bonus_ledger;
INSERT INTO sa0_snapshot SELECT 'nazorat kamomad ' || count(*) || ' ' || coalesce(sum(balance), 0)
    FROM public.employee_shortage_balance;
INSERT INTO sa0_snapshot SELECT 'nazorat qoldiq ombor=' || warehouse_id || ' ' || count(*) || ' ' || sum(qty)
    FROM public.stock_balance GROUP BY warehouse_id;
INSERT INTO sa0_snapshot SELECT 'nazorat qoldiq_jurnal ombor=' || warehouse_id || ' ' || count(*) || ' ' || sum(qty)
    FROM public.stock_move GROUP BY warehouse_id;
-- jurnal (stock_move) va qoldiq jadvali (stock_balance) zona × partiya boʻyicha mos kelmagan juftlar soni
INSERT INTO sa0_snapshot SELECT 'nazorat qoldiq_jurnal_farq ' || count(*) FROM (
    SELECT coalesce(m.zone_id, b.zone_id) FROM
        (SELECT zone_id, batch_id, sum(qty) AS q FROM public.stock_move GROUP BY zone_id, batch_id) m
        FULL JOIN (SELECT zone_id, batch_id, sum(qty) AS q FROM public.stock_balance GROUP BY zone_id, batch_id) b
            ON b.zone_id = m.zone_id AND b.batch_id = m.batch_id
    WHERE coalesce(m.q, 0) <> coalesce(b.q, 0)) d;
SELECT line FROM sa0_snapshot ORDER BY line COLLATE "C";
COMMIT;
