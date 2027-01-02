-- ZAXIRA YOʻL (TOP-TOZA START, egasi qarori 28.12.2026 14:10 «hech narsa qolmaydi»): 1-kompaniyani (`public`) 0 ga qaytarish.
-- Asosiy yoʻl — yangi boʻsh baza (docs/v2/reliz-2027-01-01.md → «Top-toza start»). Bu skript faqat 30.12 18:00 dagi SHART
-- yashil boʻlmasa va egasi 2.01 da «tozala» degandan keyin, backend TOʻXTATILIB, qoʻlda zaxira + PITR nuqtasi olingach.
-- Migratsiya EMAS, ilovadan chaqirilmaydi. Avval nusxada mashq: scripts/sa0/tozalash-mashq.sh (mahalliy, soxta baza).
--
-- Natija = boʻsh bazada backend birinchi marta ishga tushgandagi holat (P/V migratsiyalar + bitta CEO hisobi), farqi: qolgan
-- Direktor hisobi — eski paroli bilan (birinchi kirishda sozlash ustasi ochiladi: kompaniya, filial, ombor, kassa, xodim — 0 dan).
--   OʻCHADI (public): kompaniya rekvizitlari (public.company — ustada qayta kiritiladi), filial, ombor, zona, kassa/bank hisoblari,
--     barcha xodimlar (bittadan tashqari), mahsulot, ishlab chiqaruvchi, kategoriya, kontragentlar, narxlar, partiyalar, qoldiq va
--     zahira, barcha hujjatlar va jurnallar (ombor, pul, qarz, avans, bonus), boshlangʻich qoldiq va qulfi, markirovka kodlari, reys,
--     chat, bildirishnoma, rasm/fayllar, sertifikatlar, Telegram/mobil ulanishlar, integratsiya ulanishlari, audit_log, seanslar,
--     hujjat raqamlagichi (raqamlar 000001 dan; jadval id lari ham 1 dan — RESTART IDENTITY, xodim id si bundan mustasno).
--   QOLADI (public): rol va ruxsatlar, sozlamalar (app_setting, company_feature, print_setting), tizim maʼlumotnomalari (davlat,
--     viloyat, tuman, birlik, QQS, narx turlari, xarajat moddalari), Flyway tarixi; xodimlardan — faqat `-v direktor=<login>`.
--     Qolgan jadvallardagi «kim oʻzgartirdi» (updated_by/created_by) oʻchgan xodimga ishora qilsa — NULL.
--   PLATFORMA: sxema va 1-kompaniya bogʻlanishi QOLADI (kompaniya qatori, tariflar, shablonlar, billing, platforma auditi, super
--     admin hisoblari, huquqiy hujjatlar, eʼlonlar). Oʻchadi: oʻchgan xodimlarning «100+ ID» hisobi va aʼzoligi, 1-kompaniyaning
--     mobil/Telegram yoʻnalishlari, murojaatlari (support), eʼlon yopishlari, xabar navbati, kirish qulflari, barcha seanslar.
--     Super admin hisobi (platform_admin) 1-kompaniya xodimi boʻlsa ham hisobi QOLADI (xodim va aʼzoligi — direktor boʻlmasa oʻchadi).
--
-- HIMOYA (biror shart bajarilmasa — xato, hech narsa oʻzgarmaydi, hammasi BITTA tranzaksiyada):
--   * `-v tasdiq=<baza nomi>` majburiy va current_database() ga teng boʻlishi shart;
--   * bazada boshqa mijoz ulanishi boʻlsa (backend, pgAdmin…) — toʻxtaydi (tasdiq bilan ham; rollback.sql dagi kabi sanaladi);
--   * `-v direktor=<login>` — mavjud, ACTIVE, roli DIRECTOR, «100+ ID» ga bogʻlangan xodim;
--   * platformada faqat 1-kompaniya (c_NNNN kompaniyasi bor bazada ishlamaydi) va «100+ ID» hisobi boshqa kompaniyada aʼzo emas;
--   * HAR jadval quyidagi roʻyxatlardan birida: roʻyxatda yoʻq jadval (yangi migratsiya) YOKI roʻyxatdagi, lekin bazada yoʻq
--     jadval — xato (skript yangilanadi, taxmin qilinmaydi);
--   * jurnal / tasdiqlangan hujjat triggerlari (append_only, locked, no_truncate, guard …) faqat shu tranzaksiyada, faqat
--     tozalanadigan jadvallarda oʻchiriladi va oxirida AVVALGI holatiga qaytariladi — tekshiriladi (farq boʻlsa — xato, ROLLBACK);
--   * tashqaridan tozalanadigan jadvalga ishora qiluvchi FK (masalan, employee.branch_id) vaqtincha olinadi va oxirida aynan
--     shu taʼrif bilan qayta qoʻyiladi (VALIDATE) — barcha FK taʼriflari oldin = keyin tekshiriladi.
--   Ikkinchi marta ishga tushirish xavfsiz (natija oʻzgarmaydi).
--
-- Ishlatish (qiymatlar faqat egasi chatida; repoga emas):
--   psql "$DATABASE_URL" -X -v ON_ERROR_STOP=1 -v tasdiq=<baza nomi> -v direktor=<login> -f scripts/sa0/tozalash.sql
\set ON_ERROR_STOP 1
\if :{?tasdiq}
\else
\set tasdiq ''
\endif
\if :{?direktor}
\else
\set direktor ''
\endif
BEGIN;
SELECT set_config('yuzplus.tozalash_tasdiq', :'tasdiq', true) IS NULL AS t1, set_config('yuzplus.tozalash_direktor', :'direktor', true) IS NULL AS t2 \gset
DO $tozalash$
DECLARE
    -- 1-kompaniya jadvallari: hammasi oʻchadi
    ochadi text[] := ARRAY[
        'advance_offset','advance_offset_line','asset','asset_movement','assistant_question','audit_log','bank_reconciliation',
        'bank_reconciliation_move','batch','batch_certificate','batch_edit','batch_price','batch_recall','batch_recall_batch',
        'batch_recall_release','batch_recall_transfer','below_cost_probe','box_label_print','branch','branch_bank_account',
        'branch_ledger','branch_payment','branch_queue_sla','branch_sale','branch_sale_line','branch_sale_resolution',
        'cash_day_close','cash_op','category','company','counterparty','counterparty_branch_terms','counterparty_contact',
        'counterparty_contract','counterparty_license','custody_entry','custody_goods_entry','customer_call','customer_payment',
        'customer_payment_alloc','customer_payment_receipt','customer_return','customer_return_line','debt_confirmation',
        'delivery_photo','device_token','document_sequence','employee_shortage','employee_shortage_balance','employee_telegram',
        'expected_receipt','expected_receipt_file','expected_receipt_line','import_profile','import_profile_field',
        'integration_code_check','integration_connection','inventory_count','inventory_count_code','inventory_count_line',
        'inventory_count_member','inventory_count_product','inventory_count_zone','invoice_form_template','invoice_task',
        'invoice_task_file','login_throttle','manufacturer','mark_scan_error','marking_code','marking_code_event','migration_run',
        'migration_run_doc','migration_run_file','mobile_device_token','money_account','money_alert','money_move','money_transfer',
        'msg_file','msg_mention','msg_message','msg_participant','msg_reminder','msg_task_assignee','msg_thread','notification',
        'opening_balance','opening_balance_line','opening_finance','opening_finance_line','opening_lock','order_box_split',
        'order_invoice_edit','order_invoice_edit_row','party_doc_balance','party_ledger','pickup_handover','pickup_handover_photo',
        'price','price_change','price_change_line','print_log','print_signer','product','product_barcode','product_certificate',
        'product_code_history','product_daily_sales','product_location','receipt','receipt_line','recon_case',
        'reconciliation_act','reference_compare','reference_compare_line','reference_match','reserve_code','sale','sale_line',
        'sale_operator_attr','sales_order','sales_order_contract','sales_order_issue','sales_order_line','sales_order_line_owner',
        'sales_order_mark','sales_order_mark_confirm','sales_order_pick','sales_order_pick_return','sales_plan','sales_return',
        'sales_return_line','sales_return_pending','sales_zone','sales_zone_operator','screen_key','spring_session',
        'spring_session_attributes','stock_balance','stock_move','stock_reservation','supplier_bonus','supplier_bonus_decline',
        'supplier_bonus_ledger','supplier_payment','supplier_payment_alloc','supplier_return','supplier_return_line',
        'system_error','telegram_approval_message','telegram_cash_close_message','telegram_link_code','telegram_morning_sent',
        'telegram_report_recipient','telegram_report_sent','temp_point','temp_reading','trip','trip_advance','trip_cash_accept',
        'trip_debt_request','trip_expense','trip_expense_photo','trip_online_payment','trip_point','trip_stop',
        'user_report_favorite','user_report_filter','vehicle','warehouse','warehouse_transfer','warehouse_transfer_line',
        'warehouse_transfer_resolution','write_off','write_off_line','zone','zone_transfer','zone_transfer_line'];
    -- 1-kompaniya: qoladi (rol/ruxsat, sozlamalar, maʼlumotnomalar); employee — faqat direktor
    qoladi text[] := ARRAY[
        'app_setting','company_feature','country','district','employee','expense_item','flyway_schema_history','permission',
        'price_type','print_setting','region','role','role_permission','role_permission_default','unit','vat_rate'];
    -- platforma: hammasi oʻchadi / faqat 1-kompaniya qatorlari oʻchadi / qoladi (account, membership — oʻchgan xodimlarniki oʻchadi)
    p_hammasi text[] := ARRAY['login_throttle','spring_session','spring_session_attributes',
        'system_error'];
    p_kompaniya text[] := ARRAY['announcement_dismissal','device_route','message_outbox','support_access_grant','support_message',
        'support_session','support_ticket','telegram_route'];
    p_qoladi text[] := ARRAY[
        'account','announcement','announcement_company','billing_allocation','billing_auto_suspend','billing_invoice',
        'billing_invoice_cancel','billing_invoice_line','billing_ledger','billing_number','billing_payment','billing_refund',
        'company','flyway_history','legal_acceptance','legal_document','legal_draft','maintenance','membership','message_log',
        'message_template','message_template_text','platform_admin','platform_admin_session','platform_audit',
        'platform_audit_head','platform_backup_code','platform_invite','platform_password_reset','reserved_login','tariff'];
    royxat text[];
    tasdiq text := current_setting('yuzplus.tozalash_tasdiq');
    direktor text := lower(btrim(current_setting('yuzplus.tozalash_direktor')));
    dir_id bigint;
    dir_acc bigint;
    n bigint;
    r text;
    f record;
BEGIN
    -- 1) tasdiq va jonli ulanishlar
    IF tasdiq IS DISTINCT FROM current_database() THEN
        RAISE EXCEPTION 'Tasdiq yoʻq yoki notoʻgʻri: -v tasdiq=% bering (bazaning aniq nomi). Hech narsa oʻzgarmadi.', current_database();
    END IF;
    SELECT count(*), string_agg(CASE WHEN backend_type IS NULL
                                     THEN format('pid %s, huquq yetmay koʻrinmaydi (rol oid %s)', pid, usesysid)
                                     ELSE format('pid %s, %s, %s', pid, coalesce(nullif(application_name, ''), '?'),
                                                 coalesce(host(client_addr), 'soket')) END, '; ' ORDER BY pid)
      INTO n, r
      FROM pg_stat_activity
     WHERE datname = current_database() AND pid <> pg_backend_pid()
       AND (backend_type = 'client backend' OR (backend_type IS NULL AND usesysid IS NOT NULL));
    IF n > 0 THEN
        RAISE EXCEPTION 'Bazaga yana % ta mijoz ulangan (%): backend toʻxtatilsin, boshqa dasturlar yopilsin. Hech narsa oʻzgarmadi.', n, r;
    END IF;

    -- 2) har jadval roʻyxatda (ikki tomonlama)
    royxat := ARRAY(SELECT 'public.' || x FROM unnest(ochadi || qoladi) x)
           || ARRAY(SELECT 'platform.' || x FROM unnest(p_hammasi || p_kompaniya || p_qoladi) x);
    IF cardinality(royxat) <> (SELECT count(DISTINCT x) FROM unnest(royxat) x) THEN
        RAISE EXCEPTION 'Skript xatosi: jadval ikki roʻyxatda';
    END IF;
    SELECT string_agg(format('%I.%I', n2.nspname, c.relname), ', ' ORDER BY 1) INTO r
      FROM pg_class c JOIN pg_namespace n2 ON n2.oid = c.relnamespace
     WHERE c.relkind IN ('r', 'p') AND NOT c.relispartition
       AND n2.nspname NOT IN ('pg_catalog', 'information_schema', 'pg_toast') AND n2.nspname NOT LIKE 'pg_temp%'
       AND n2.nspname NOT LIKE 'pg_toast_temp%'
       AND (n2.nspname || '.' || c.relname) <> ALL (royxat);
    IF r IS NOT NULL THEN
        RAISE EXCEPTION 'Roʻyxatda yoʻq jadval: % — scripts/sa0/tozalash.sql ga «oʻchadi» yoki «qoladi» deb yozing. Hech narsa oʻzgarmadi.', r;
    END IF;
    SELECT string_agg(x, ', ') INTO r FROM unnest(royxat) x WHERE to_regclass(x) IS NULL;
    IF r IS NOT NULL THEN
        RAISE EXCEPTION 'Roʻyxatdagi jadval bazada yoʻq: % — baza notoʻgʻri (1.01 relizi qoʻllanmagan?) yoki skript eskirgan. Hech narsa oʻzgarmadi.', r;
    END IF;

    -- 3) faqat 1-kompaniya; direktor
    IF (SELECT count(*) FROM platform.company) <> 1 OR NOT EXISTS (SELECT 1 FROM platform.company WHERE id = 1 AND schema_name = 'public') THEN
        RAISE EXCEPTION 'Platformada 1-kompaniyadan boshqa kompaniya bor — bu skript faqat bitta kompaniyali bazaga. Hech narsa oʻzgarmadi.';
    END IF;
    IF EXISTS (SELECT 1 FROM platform.membership WHERE company_id <> 1) THEN
        RAISE EXCEPTION 'Boshqa kompaniya aʼzoligi bor. Hech narsa oʻzgarmadi.';
    END IF;
    IF direktor = '' THEN
        RAISE EXCEPTION 'Qoladigan Direktor koʻrsatilmagan: -v direktor=<login>. Hech narsa oʻzgarmadi.';
    END IF;
    SELECT e.id, e.account_id INTO dir_id, dir_acc FROM employee e JOIN role ro ON ro.id = e.role_id
     WHERE e.login = direktor AND e.status = 'ACTIVE' AND ro.code = 'DIRECTOR';
    IF dir_id IS NULL OR dir_acc IS NULL THEN
        RAISE EXCEPTION 'Direktor «%» topilmadi (login, holati ACTIVE, roli DIRECTOR, «100+ ID» ga bogʻlangan boʻlsin). Hech narsa oʻzgarmadi.', direktor;
    END IF;

    -- 4) oldingi holat: triggerlar va FK taʼriflari
    CREATE TEMP TABLE tz_trigger ON COMMIT DROP AS
        SELECT tgrelid::regclass::text AS tbl, tgname::text AS nom, tgenabled FROM pg_trigger WHERE NOT tgisinternal;
    CREATE TEMP TABLE tz_fk ON COMMIT DROP AS
        SELECT conrelid::regclass::text AS tbl, conname::text AS nom, pg_get_constraintdef(oid) AS def, convalidated
          FROM pg_constraint WHERE contype = 'f';
    CREATE TEMP TABLE tz_jadval ON COMMIT DROP AS
        SELECT to_regclass('public.' || x) AS rel FROM unnest(ochadi) x
        UNION ALL SELECT to_regclass('platform.' || x) FROM unnest(p_hammasi || p_kompaniya) x;

    -- 5) triggerlar (faqat USER — FK tekshiruvi ishlayveradi) faqat tozalanadigan jadvallarda
    FOR f IN SELECT rel FROM tz_jadval LOOP
        EXECUTE format('ALTER TABLE %s DISABLE TRIGGER USER', f.rel);
    END LOOP;

    -- 6) qoladigan jadvallardan tozalanadiganlarga ishora: qiymat NULL, FK vaqtincha olinadi (TRUNCATE uchun)
    FOR f IN SELECT c.oid, c.conrelid::regclass AS tbl, c.conname, a.attname, a.attnotnull
               FROM pg_constraint c JOIN pg_attribute a ON a.attrelid = c.conrelid AND a.attnum = c.conkey[1]
              WHERE c.contype = 'f' AND c.confrelid IN (SELECT rel FROM tz_jadval) AND c.conrelid NOT IN (SELECT rel FROM tz_jadval)
    LOOP
        IF (SELECT cardinality(conkey) FROM pg_constraint WHERE oid = f.oid) <> 1 THEN
            RAISE EXCEPTION 'Skript xatosi: koʻp ustunli FK % (%)', f.conname, f.tbl;
        END IF;
        EXECUTE format('SELECT count(*) FROM %s WHERE %I IS NOT NULL', f.tbl, f.attname) INTO n;
        IF n > 0 AND f.attnotnull THEN
            RAISE EXCEPTION 'Qoladigan jadval %.% tozalanadigan jadvalga NOT NULL ishora qiladi — skript yangilansin', f.tbl, f.attname;
        END IF;
        IF n > 0 THEN
            EXECUTE format('UPDATE %s SET %I = NULL WHERE %I IS NOT NULL', f.tbl, f.attname, f.attname);
        END IF;
        EXECUTE format('ALTER TABLE %s DROP CONSTRAINT %I', f.tbl, f.conname);
    END LOOP;

    -- 7) 1-kompaniya jadvallari: bitta TRUNCATE (id lar va hujjat raqamlari 1 dan)
    SELECT string_agg(format('public.%I', x), ', ') INTO r FROM unnest(ochadi) x;
    EXECUTE 'TRUNCATE ' || r || ' RESTART IDENTITY';

    -- 8) qoladigan jadvallardagi oʻchgan xodimga ishoralar → NULL; xodimlar — faqat direktor
    FOR f IN SELECT c.conrelid::regclass AS tbl, a.attname, a.attnotnull
               FROM pg_constraint c JOIN pg_attribute a ON a.attrelid = c.conrelid AND a.attnum = c.conkey[1]
              WHERE c.contype = 'f' AND c.confrelid = 'public.employee'::regclass AND c.conrelid <> 'public.employee'::regclass
                AND c.conrelid NOT IN (SELECT rel FROM tz_jadval)
    LOOP
        EXECUTE format('SELECT count(*) FROM %s WHERE %I <> $1', f.tbl, f.attname) INTO n USING dir_id;
        IF n > 0 AND f.attnotnull THEN
            RAISE EXCEPTION 'Qoladigan jadval %.% xodimga NOT NULL ishora qiladi — skript yangilansin', f.tbl, f.attname;
        END IF;
        EXECUTE format('UPDATE %s SET %I = NULL WHERE %I <> $1', f.tbl, f.attname, f.attname) USING dir_id;
    END LOOP;
    CREATE TEMP TABLE tz_hisob ON COMMIT DROP AS
        SELECT DISTINCT m.account_id FROM platform.membership m
         WHERE m.company_id = 1 AND m.account_id <> dir_acc
           AND NOT EXISTS (SELECT 1 FROM platform.platform_admin p WHERE p.account_id = m.account_id);
    DELETE FROM employee WHERE id <> dir_id;

    -- 9) platforma: 1-kompaniya qatorlari, oʻchgan xodimlar hisobi va aʼzoligi, seanslar
    DELETE FROM platform.support_message WHERE ticket_id IN (SELECT id FROM platform.support_ticket WHERE company_id = 1);
    DELETE FROM platform.support_session WHERE company_id = 1;
    DELETE FROM platform.support_ticket WHERE company_id = 1;
    DELETE FROM platform.support_access_grant WHERE company_id = 1;
    DELETE FROM platform.announcement_dismissal WHERE company_id = 1;
    DELETE FROM platform.message_outbox WHERE company_id = 1 OR recipient_company_id = 1;
    DELETE FROM platform.device_route WHERE company_id = 1;
    DELETE FROM platform.telegram_route WHERE company_id = 1;
    DELETE FROM platform.spring_session_attributes;
    DELETE FROM platform.spring_session;
    DELETE FROM platform.login_throttle;
    DELETE FROM platform.membership WHERE company_id = 1 AND employee_id IS DISTINCT FROM dir_id;
    DELETE FROM platform.platform_backup_code WHERE account_id IN (SELECT account_id FROM tz_hisob);
    DELETE FROM platform.account WHERE id IN (SELECT account_id FROM tz_hisob)
       AND NOT EXISTS (SELECT 1 FROM platform.membership m WHERE m.account_id = account.id);
    UPDATE employee SET branch_id = NULL, failed_login_count = 0, pin_failed_count = 0, pin_locked_until = NULL WHERE id = dir_id
       AND (branch_id IS NOT NULL OR failed_login_count <> 0 OR pin_failed_count <> 0 OR pin_locked_until IS NOT NULL);

    -- 10) FK lar qayta (aynan avvalgi taʼrif, tekshirib) va triggerlar avvalgi holatiga
    FOR f IN SELECT k.tbl, k.nom, k.def FROM tz_fk k
              WHERE NOT EXISTS (SELECT 1 FROM pg_constraint c WHERE c.contype = 'f' AND c.conrelid::regclass::text = k.tbl AND c.conname = k.nom)
    LOOP
        EXECUTE format('ALTER TABLE %s ADD CONSTRAINT %I %s', f.tbl, f.nom, f.def);
    END LOOP;
    FOR f IN SELECT t.tbl, t.nom, t.tgenabled FROM tz_trigger t JOIN pg_trigger g
                 ON g.tgrelid::regclass::text = t.tbl AND g.tgname = t.nom AND NOT g.tgisinternal
              WHERE g.tgenabled <> t.tgenabled
    LOOP
        EXECUTE format('ALTER TABLE %s %s TRIGGER %I', f.tbl,
            CASE f.tgenabled WHEN 'O' THEN 'ENABLE' WHEN 'R' THEN 'ENABLE REPLICA' WHEN 'A' THEN 'ENABLE ALWAYS' ELSE 'DISABLE' END, f.nom);
    END LOOP;

    -- 11) tekshiruv (farq boʻlsa — xato, hammasi qaytadi)
    SELECT count(*) INTO n FROM ((SELECT tbl, nom, tgenabled FROM tz_trigger EXCEPT SELECT tgrelid::regclass::text, tgname::text, tgenabled
                                  FROM pg_trigger WHERE NOT tgisinternal)
                           UNION ALL (SELECT tgrelid::regclass::text, tgname::text, tgenabled FROM pg_trigger WHERE NOT tgisinternal
                                  EXCEPT SELECT tbl, nom, tgenabled FROM tz_trigger)) d;
    IF n > 0 THEN
        RAISE EXCEPTION 'Triggerlar avvalgi holatiga qaytmadi (% farq)', n;
    END IF;
    SELECT count(*) INTO n FROM ((SELECT tbl, nom, def FROM tz_fk EXCEPT SELECT conrelid::regclass::text, conname::text, pg_get_constraintdef(oid)
                                  FROM pg_constraint WHERE contype = 'f')
                           UNION ALL (SELECT conrelid::regclass::text, conname::text, pg_get_constraintdef(oid) FROM pg_constraint WHERE contype = 'f'
                                  EXCEPT SELECT tbl, nom, def FROM tz_fk)) d;
    IF n > 0 OR EXISTS (SELECT 1 FROM pg_constraint WHERE contype = 'f' AND NOT convalidated
                         AND (conrelid::regclass::text, conname::text) IN (SELECT tbl, nom FROM tz_fk WHERE convalidated)) THEN
        RAISE EXCEPTION 'FK taʼriflari avvalgi holatiga qaytmadi (% farq)', n;
    END IF;
    FOR f IN SELECT rel FROM tz_jadval LOOP
        EXECUTE format('SELECT count(*) FROM %s%s', f.rel,
            CASE WHEN f.rel::text IN ('platform.announcement_dismissal','platform.device_route','platform.support_access_grant',
                                      'platform.support_session','platform.support_ticket','platform.telegram_route')
                 THEN ' WHERE company_id = 1'
                 WHEN f.rel::text = 'platform.message_outbox' THEN ' WHERE company_id = 1 OR recipient_company_id = 1'
                 WHEN f.rel::text = 'platform.support_message' THEN ' WHERE ticket_id IN (SELECT id FROM platform.support_ticket WHERE company_id = 1)'
                 ELSE '' END) INTO n;
        IF n > 0 THEN
            RAISE EXCEPTION 'Tozalanmagan: % (% qator)', f.rel, n;
        END IF;
    END LOOP;
    IF (SELECT count(*) FROM employee) <> 1 OR (SELECT count(*) FROM platform.membership WHERE company_id = 1) <> 1
       OR NOT EXISTS (SELECT 1 FROM platform.membership WHERE company_id = 1 AND employee_id = dir_id AND account_id = dir_acc) THEN
        RAISE EXCEPTION 'Xodim / aʼzolik: faqat Direktor qolishi kerak edi';
    END IF;
    RAISE NOTICE 'Tozalandi: % ta jadval, qoldi — Direktor «%» (xodim id %), rol/ruxsat, sozlamalar, maʼlumotnomalar, platforma.',
        (SELECT count(*) FROM tz_jadval), direktor, dir_id;
END
$tozalash$;
COMMIT;
\echo 'Tozalash tugadi (COMMIT): 1-kompaniya 0 dan, faqat Direktor qoldi.'
