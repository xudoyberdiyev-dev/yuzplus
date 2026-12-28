#!/usr/bin/env bash
# Katta reliz mashqi — MAHALLIY, soxta baza (production’ga ulanmaydi). Repo ildizidan:
#   PGHOST=/var/tmp PGPORT=55432 PGUSER=postgres scripts/sa0/mahalliy-mashq.sh <eski-ref> [ish-papka]
# Masalan: scripts/sa0/mahalliy-mashq.sh origin/reliz/2026-12-27
# Bosqichlar: eski-ref migratsiyalari → soxta maʼlumot → snapshot → P/V migratsiyalar → sinxron → snapshot → solishtirish →
# rollback → solishtirish, eski kod mosligi (moslik.py), platformasiz yozish → rollforward → qayta reliz → kalit yoqilgan holat →
# rollback taqiqlangan holatlar (jonli ulanish, huquq yetmay koʻrinmaydigan ulanish, kasr birlik, katta qiymat) → rollforward notoʻgʻri bazada (V157, platforma bor) → yarim yoʻlda toʻxtagan migratsiya
# (V158, V168, V181, V192, V195, V206) → V206 kodi yangi sxemada (V207: partiya kaliti, takror maʼlumot, yozuvlar, BQ takrori rad).
# Flyway va backend ISHLAMAYDI (psql, har fayl bitta tranzaksiyada): flyway_schema_history faqat taqlid (har qoʻllangan
# V uchun bitta muvaffaqiyatli qator — rollforward.sql himoyasi uchun); Flyway tekshiruvi va backend ishga tushishi sinalmaydi.
set -euo pipefail
cd "$(dirname "$0")/../.."
case "${PGHOST:-}" in *,*) echo "PGHOST da vergul (bir nechta xost) boʻlmasin — bitta mahalliy soket papkasi" >&2; exit 2 ;; /*) ;; *) echo "PGHOST — mahalliy soket papkasi boʻlishi shart (masalan /var/tmp)" >&2; exit 2 ;; esac
unset PGHOSTADDR PGSERVICE PGDATABASE
REF=${1:?eski relizning git ref’i kerak}; T=${2:-$(mktemp -d)}; S=scripts/sa0; DB=backend/src/main/resources/db
ESKI=reliz_mashq_eski; YANGI=reliz_mashq_yangi
export PGOPTIONS="-c client_min_messages=warning"
q() { psql -X -qAt -v ON_ERROR_STOP=1 "$@"; }
snap() { q -d $YANGI -f $S/snapshot.sql > "$T/$1.txt"; }
vers() { ls "$1" | sed -n "s/^$2\([0-9]*\)__.*\.sql$/\1/p" | sort -n; }
xato() { echo "❌ $1"; exit 1; }
teng() { cmp -s "$T/$1.txt" "$T/$2.txt" && echo "✅ $3" || { diff "$T/$1.txt" "$T/$2.txt" | cut -c1-90 | head -20; xato "$3"; }; }
sinxron() { python3 - <<'PY' | q -d $YANGI -1 -f -
import re
s = open("backend/src/main/java/uz/yuzplus/shared/tenant/CompanyOneSync.java").read()
# 1-kompaniyani roʻyxatga olish (registerCompanyOne, texnik rejimsiz — mavjud baza) + STATEMENTS matn bloklari
reg = re.findall(r'"""\n(.*?)"""', s[s.index("static String registerCompanyOne"):s.index("STATEMENTS")], re.S)
print(";\n".join([b.replace("%s", "false") for b in reg] + re.findall(r'"""\n(.*?)"""', s[s.index("STATEMENTS"):], re.S)) + ";")
PY
}
# Flyway tarixi taqlidi (Flyway jadvali tuzilishi; PostgreSQL’da yiqilgan migratsiya tarixga yozilmaydi — tranzaksiya qaytadi)
tarix() { # tarix <baza> <V>
  q -d "$1" -c "CREATE TABLE IF NOT EXISTS public.flyway_schema_history (installed_rank int PRIMARY KEY, version varchar(50),
      description varchar(200) NOT NULL, type varchar(20) NOT NULL, script varchar(1000) NOT NULL, checksum int,
      installed_by varchar(100) NOT NULL, installed_on timestamp NOT NULL DEFAULT now(), execution_time int NOT NULL, success boolean NOT NULL)" \
    -c "INSERT INTO public.flyway_schema_history SELECT coalesce(max(installed_rank), 0) + 1, '$2', 'mashq', 'SQL', 'V$2.sql', 0,
      current_user, now(), 0, true FROM public.flyway_schema_history"
}
vmig() { # vmig <dan keyin> <gacha>
  for v in $(vers $DB/migration V); do
    if [ "$v" -gt "$1" ] && [ "$v" -le "$2" ]; then PGOPTIONS="$PGOPTIONS -c search_path=public,ext" q -d $YANGI -1 -f $DB/migration/V${v}__*.sql > /dev/null || xato "V$v"; tarix $YANGI "$v"; fi
  done
}
# 27.12 kodi ishlata oladigan holat (hujjatdagi «6|5|0|0»)
holat() {
  q -d $YANGI -c "SELECT
    (SELECT count(*) FROM information_schema.columns WHERE table_schema='public' AND data_type='integer' AND (table_name, column_name) IN
       (('product','min_qty'),('product','max_qty'),('inventory_count_line','counted_qty'),('branch_sale_line','received_qty'),
        ('warehouse_transfer_line','received_qty'),('product_daily_sales','closing_stock'))),
    (SELECT count(*) FROM pg_trigger WHERE tgenabled='D' AND NOT tgisinternal AND tgname IN ('employee_account_ins',
       'employee_account_upd','employee_account_link_guard','mobile_device_token_route','employee_telegram_route')),
    (SELECT count(*) FROM money_transfer WHERE status NOT IN ('POSTED','CANCELLED')),
    (SELECT count(*) FROM customer_return_line WHERE reason='RECALL')"
}
platforma() {
  q -d $YANGI -c "CREATE SCHEMA platform"
  for v in $(vers $DB/platform P); do PGOPTIONS="$PGOPTIONS -c search_path=platform" q -d $YANGI -1 -f $DB/platform/P${v}__*.sql > /dev/null || xato "P$v"; done
}

mkdir -p "$T/eski"; git archive "$REF" $DB/migration | tar x -C "$T/eski"
q -d postgres -c "DROP DATABASE IF EXISTS $ESKI" -c "DROP DATABASE IF EXISTS $YANGI" -c "CREATE DATABASE $ESKI"
for v in $(vers "$T/eski/$DB/migration" V); do q -d $ESKI -1 -f "$T/eski/$DB/migration/"V${v}__*.sql > /dev/null || xato "V$v"; ENG=$v; done
for v in $(vers "$T/eski/$DB/migration" V); do tarix $ESKI "$v"; done
q -d $ESKI -v days=60 -v opd=60 -v lpo=5 -v markdiv=10 -f scripts/s1/gen.sql > /dev/null
q -d $ESKI -f $S/mashq-urug.sql > /dev/null
q -d postgres -c "CREATE DATABASE $YANGI TEMPLATE $ESKI"
echo "✅ eski baza: V$ENG"
# rollforward.sql notoʻgʻri bazada — xato va hech narsa oʻzgarmaydi
turlar() { q -d $YANGI -c "SELECT string_agg(table_name||'.'||column_name||'='||data_type, ',' ORDER BY table_name, column_name) FROM information_schema.columns
  WHERE table_schema='public' AND (table_name, column_name) IN (('product','min_qty'),('product','max_qty'),
  ('inventory_count_line','counted_qty'),('branch_sale_line','received_qty'),('warehouse_transfer_line','received_qty'),
  ('product_daily_sales','closing_stock'))"; }
rf_rad() { # rf_rad <nom> <xato matni>
  snap rf1; local t1; t1=$(turlar)
  if q -d $YANGI -f $S/rollforward.sql 2> "$T/rf.log"; then xato "$1: rollforward toʻxtamadi"; fi
  grep -q "$2" "$T/rf.log" || { head -3 "$T/rf.log"; xato "$1: kutilmagan xato"; }
  snap rf2; cmp -s "$T/rf1.txt" "$T/rf2.txt" || xato "$1: maʼlumot oʻzgardi"; [ "$(turlar)" = "$t1" ] || xato "$1: ustun turi oʻzgardi"
  echo "✅ $1 — rollforward toʻxtadi, hech narsa oʻzgarmadi"; }
rf_rad "rollforward V$ENG bazada" "V158+ migratsiyasi qoʻllanmagan"
[ "$(holat)" = "6|0|0|0" ] || xato "V$ENG: holat $(holat)"

snap oldin; b=$(date +%s); platforma
OXIRGI=$(vers $DB/migration V | tail -1); vmig "$ENG" "$OXIRGI"
sinxron; echo "✅ migratsiyalar: $(vers $DB/platform P | tail -1 | sed s/^/P/), V$OXIRGI — $(( $(date +%s) - b )) s"
snap keyin
[ -z "$(diff "$T/oldin.txt" "$T/keyin.txt" | grep '^<' || true)" ] || { diff "$T/oldin.txt" "$T/keyin.txt" | grep '^<' | cut -c1-90; xato "oldin → keyin: eski satr oʻzgargan"; }
echo "✅ oldin → keyin: «<» yoʻq; yangi, boʻsh boʻlmagan jadvallar:"
diff "$T/oldin.txt" "$T/keyin.txt" | grep '^> jadval' | grep -v ' 0 d41d8cd98f00b204e9800998ecf8427e$' | cut -d' ' -f3,4 | sed 's/^/     /' || true
[ "$(q -d $YANGI -c 'SELECT count(*) FROM employee WHERE account_id IS NULL')" = 0 ] || xato "bogʻlanmagan xodim bor"

q -d $YANGI -f $S/rollback.sql; snap rollback; teng keyin rollback "rollback: 1-kompaniya maʼlumoti teng"
[ "$(holat)" = "6|5|0|0" ] || xato "holat $(holat), kutilgan 6|5|0|0"
python3 $S/moslik.py "$REF" $ESKI $YANGI && echo "✅ eski kod SQL’lari rollback’dan keyin mos" || xato "eski kod mos emas"
q -d $YANGI > /dev/null <<'SQL' || xato "platformasiz yozish"
BEGIN;
UPDATE employee SET password_hash='y' WHERE id=50; UPDATE employee SET status='BLOCKED' WHERE id=51; UPDATE employee SET login='yangi1' WHERE id=52;
INSERT INTO employee (login,full_name,role_id,branch_id,password_hash) VALUES ('yangi2','Y',1,1,'x');
INSERT INTO mobile_device_token (employee_id,token_hash) VALUES (50,repeat('a',64));
INSERT INTO employee_telegram (employee_id,chat_id) VALUES (50,77); DELETE FROM employee_telegram WHERE employee_id=50;
INSERT INTO money_transfer (number,branch_id,from_account_id,to_account_id,transfer_date,amount,created_by) VALUES ('IO-N',1,11,13,current_date,10,4);
UPDATE money_transfer SET status='CANCELLED',cancel_reason='x' WHERE number='IO-N';
INSERT INTO stock_move (branch_id,warehouse_id,zone_id,product_id,batch_id,qty,doc_type,doc_id,doc_number,employee_id) VALUES (1,1,1,1,1,5,'KR',1,'KR-x',1);
INSERT INTO batch (product_id,number,expiry_date,cost,source_type) VALUES (1,'ab-123','2029-01-01',5,'KR');
UPDATE opening_balance SET status='POSTED',posted_by=1,posted_at=now() WHERE id=900004;
UPDATE opening_balance SET status='CANCELLED',cancelled_by=1,cancelled_at=now(),cancel_reason='x' WHERE id IN (900002,900004);
ROLLBACK;
SQL
echo "✅ platformasiz: xodim, token, Telegram, koʻchirma, ombor jurnali, partiya, BQ yoziladi"

q -d $YANGI -f $S/rollforward.sql; q -d $YANGI -f $S/rollforward.sql; platforma; sinxron; snap qayta; teng keyin qayta "qayta reliz (rollforward 2 marta): maʼlumot teng"
rf_rad "rollforward yangi backend’dan keyin (platforma bor)" "platform sxemasi bor"
[ "$(q -d $YANGI -c 'SELECT count(*) FROM employee WHERE account_id IS NULL')" = 0 ] || xato "qayta relizda bogʻlanmagan xodim"

# «Yangi imkoniyatlar» ishlatilgan holat: eski kod bilmaydigan holat nomlari
q -d $YANGI > /dev/null <<'SQL'
SET session_replication_role=replica;
INSERT INTO money_transfer (number,branch_id,from_account_id,to_account_id,transfer_date,amount,status,created_by,cancel_reason) VALUES
 ('IO-P',1,11,13,current_date,9000000,'PENDING',4,NULL), ('IO-R',1,11,13,current_date,9000000,'REJECTED',4,'kerak emas'),
 ('IO-U',1,11,13,current_date,9000000,'REJECTED',4,repeat('u',300));
INSERT INTO customer_return (id,number,branch_id,sale_id,order_id,customer_id,warehouse_id,return_date,status,total,created_by,recall_id)
 OVERRIDING SYSTEM VALUE SELECT 1,'QM-1',branch_id,id,order_id,customer_id,warehouse_id,current_date,'PENDING',1000,1,1 FROM sale ORDER BY id LIMIT 1;
INSERT INTO customer_return_line (customer_return_id,line_no,sale_line_id,product_id,batch_id,qty,price,amount,reason)
 SELECT 1,1,id,product_id,batch_id,1,1000,1000,'RECALL' FROM sale_line ORDER BY sale_id LIMIT 1;
SQL
# boshqa mijoz ulanishi (yangi backend taqlidi) — fon psql; tasdiq=<baza nomi> bilan rollback oʻtadi
ulan() { psql -X -q -d $YANGI -c "SET application_name='mashq-backend'" -c "SELECT pg_sleep(600)" > /dev/null 2>&1 & ULAN=$!
  for _ in $(seq 50); do [ "$(q -d $YANGI -c "SELECT count(*) FROM pg_stat_activity WHERE application_name='mashq-backend'")" = 1 ] && return; sleep 0.2; done
  xato "fon ulanish ochilmadi"; }
uzil() { kill $ULAN 2> /dev/null || true; wait $ULAN 2> /dev/null || true
  q -d postgres -c "SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE application_name='mashq-backend'" > /dev/null
  for _ in $(seq 50); do [ "$(q -d $YANGI -c "SELECT count(*) FROM pg_stat_activity WHERE application_name='mashq-backend'")" = 0 ] && return; sleep 0.2; done
  xato "fon ulanish yopilmadi"; }
snap ishlatilgan; ulan; q -d $YANGI -v tasdiq=$YANGI -f $S/rollback.sql; uzil; snap ishlatilgan-rollback
[ "$(q -d $YANGI -c "SELECT (SELECT count(*) FROM money_transfer WHERE status NOT IN ('POSTED','CANCELLED')) + (SELECT count(*) FROM customer_return_line WHERE reason='RECALL')")" = 0 ] || xato "eski kod bilmaydigan holat qoldi"
cmp -s <(grep '^nazorat' "$T/ishlatilgan.txt") <(grep '^nazorat' "$T/ishlatilgan-rollback.txt") || xato "ishlatilgan holatda nazorat farq qildi"
[ "$(q -d $YANGI -c "SELECT count(*) FROM audit_log WHERE reason LIKE 'Versiya qaytarildi%'")" = 4 ] || xato "audit yozuvi"
[ "$(q -d $YANGI -c "SELECT cancel_reason = repeat('u',300) FROM money_transfer WHERE number='IO-U'")" = t ] || xato "uzun rad sababi kesildi"
echo "✅ kalit ishlatilgan holatda rollback (jonli ulanish, -v tasdiq=<baza> bilan): holatlar eski kodga mos, audit yozildi, sabab kesilmadi, nazorat teng"

# Rollback taqiqlangan holatlar — xato va hech narsa oʻzgarmaydi
q -d $YANGI -f $S/rollforward.sql; q -d $YANGI -f $S/rollforward.sql
[ "$(q -d $YANGI -c "SELECT (SELECT count(*) FROM customer_return_line WHERE reason='RECALL') || '|' || (SELECT count(*) FROM audit_log
  WHERE action='release.rollforward' AND entity_type='customer_return' AND entity_id='1' AND new_value->>'reason'='RECALL')")" = "1|1" ] \
  || xato "rollforward: RECALL tiklanishi va audit yozuvi (2 marta ishga tushirilganda ham bitta)"
echo "✅ rollforward: RECALL tiklandi, audit_log da bitta yozuv"
platforma; sinxron
rad() { snap rad1; if q -d $YANGI -f $S/rollback.sql 2> "$T/rad.log"; then xato "$1: rollback toʻxtamadi"; fi
  grep -q "$2" "$T/rad.log" || { head -3 "$T/rad.log"; xato "$1"; }; snap rad2; cmp -s "$T/rad1.txt" "$T/rad2.txt" || xato "$1: maʼlumot oʻzgardi"
  [ "$(q -d $YANGI -c "SELECT count(*) FROM platform.company")" -gt 0 ] || xato "$1: platforma oʻchdi"; echo "✅ $1 — rollback toʻxtadi, hech narsa oʻzgarmadi"; }
ulan; rad "jonli bazada boshqa ulanish" "yana 1 ta mijoz ulangan (pid [0-9]*, mashq-backend"
rad_t() { snap rad1; if q -d $YANGI -v tasdiq=boshqa_baza -f $S/rollback.sql 2> "$T/rad.log"; then xato "notoʻgʻri tasdiq: rollback toʻxtamadi"; fi
  grep -q "mijoz ulangan" "$T/rad.log" || xato "notoʻgʻri tasdiq"; snap rad2; cmp -s "$T/rad1.txt" "$T/rad2.txt" || xato "notoʻgʻri tasdiq: maʼlumot oʻzgardi"
  echo "✅ notoʻgʻri tasdiq nomi — rollback toʻxtadi, hech narsa oʻzgarmadi"; }
rad_t; uzil
# Huquqsiz rol: rollback superuser/pg_read_all_stats boʻlmagan rol bilan, BOSHQA huquqsiz rol ulangan — uning backend_type
# NULL koʻrinadi, baribir sanalishi shart. Ulanish yoʻq boʻlsa fon jarayonlari (autovacuum…) xato bilan sanalmasin.
q -d postgres -c "DROP ROLE IF EXISTS mashq_rb" -c "DROP ROLE IF EXISTS mashq_boshqa" -c "CREATE ROLE mashq_rb LOGIN" -c "CREATE ROLE mashq_boshqa LOGIN"
PGUSER=mashq_boshqa ulan
[ "$(PGUSER=mashq_rb q -d $YANGI -c "SELECT count(*) FROM pg_stat_activity WHERE datname=current_database() AND usesysid='mashq_boshqa'::regrole AND backend_type IS NULL")" = 1 ] \
  || xato "huquqsiz rol: boshqa rol ulanishi backend_type NULL koʻrinmadi (mashq shartsiz)"
snap rad1; if PGUSER=mashq_rb q -d $YANGI -f $S/rollback.sql 2> "$T/rad.log"; then xato "huquqsiz rol: rollback toʻxtamadi"; fi
grep -q "yana 1 ta mijoz ulangan (pid [0-9]*, huquq yetmay koʻrinmaydi" "$T/rad.log" || { head -3 "$T/rad.log"; xato "huquqsiz rol: koʻrinmaydigan ulanish sanalmadi"; }
snap rad2; cmp -s "$T/rad1.txt" "$T/rad2.txt" || xato "huquqsiz rol: maʼlumot oʻzgardi"; uzil
if PGUSER=mashq_rb q -d $YANGI -f $S/rollback.sql 2> "$T/rad.log"; then xato "huquqsiz rol: rollback huquqsiz oʻtdi"; fi
! grep -q "mijoz ulangan" "$T/rad.log" || { head -3 "$T/rad.log"; xato "huquqsiz rol: ulanish yoʻq, lekin fon jarayoni sanaldi"; }
snap rad2; cmp -s "$T/rad1.txt" "$T/rad2.txt" || xato "huquqsiz rol: maʼlumot oʻzgardi"
q -d postgres -c "DROP ROLE mashq_rb" -c "DROP ROLE mashq_boshqa"
echo "✅ huquqsiz rol bilan rollback: boshqa rolning koʻrinmaydigan ulanishi sanaldi — toʻxtadi; ulanishsiz fon jarayonlari sanalmadi"
q -d $YANGI -c "SET session_replication_role=replica" -c "UPDATE unit SET scale=3 WHERE id=(SELECT min(unit_id) FROM product)"
rad "kasr miqdorli birlik" "unit.scale"
q -d $YANGI -c "SET session_replication_role=replica" -c "UPDATE unit SET scale=0" -c "UPDATE product SET max_qty=3000000000 WHERE id=1"
rad "INTEGER dan katta qiymat" "product.max_qty"
q -d $YANGI -v dan="$(date -d '1 day ago' '+%F %T%:z')" -v gacha="$(date -d '1 day' '+%F %T%:z')" -f $S/oraliq-tekshiruv.sql > "$T/oraliq.txt"
[ "$(wc -l < "$T/oraliq.txt")" = 8 ] && ! grep -q "bekatda olingan 0" "$T/oraliq.txt" || xato "oraliq-tekshiruv"
echo "✅ oraliq-tekshiruv.sql ishlaydi"

# Migratsiya yarim yoʻlda toʻxtagan: rollback → eski kod holati → rollforward → davom
for toxtash in 158:0 168:4 181:4 192:4 195:5 206:5; do
  v0=${toxtash%:*}; kut="6|${toxtash#*:}|0|0"
  q -d postgres -c "DROP DATABASE $YANGI" -c "CREATE DATABASE $YANGI TEMPLATE $ESKI"
  platforma; vmig "$ENG" "$v0"; snap yarim1; q -d $YANGI -f $S/rollback.sql; snap yarim2; teng yarim1 yarim2 "V$v0 da toʻxtagan: rollback, maʼlumot teng"
  [ "$(holat)" = "$kut" ] || xato "V$v0: holat $(holat), kutilgan $kut"
  q -d $YANGI -f $S/rollforward.sql; platforma; vmig "$v0" "$OXIRGI"; sinxron; snap yarim3
  [ -z "$(diff "$T/oldin.txt" "$T/yarim3.txt" | grep '^<' || true)" ] || xato "V$v0 dan davom: eski satr oʻzgargan"
  [ "$(q -d $YANGI -c 'SELECT count(*) FROM employee WHERE account_id IS NULL')" = 0 ] || xato "V$v0 dan davom: bogʻlanmagan xodim"
  echo "✅ V$v0: holat $kut; rollforward va V$OXIRGI gacha davom oʻtdi"
done

# V206 (V207 dan oldingi develop) kodi yangi sxemada: SQL’lari mos, oddiy yozuvlari oʻtadi; takror partiya kaliti bor maʼlumot migratsiyani
# yiqitmaydi. Kod ref’i — V207 qoʻshilgan commit’dan oldingisi (yoki ORALIQ_REF).
if [ "$OXIRGI" -gt 206 ]; then
  ORALIQ=reliz_mashq_oraliq
  V207=$(git log -1 --diff-filter=A --format=%H -- $DB/migration/V207__*.sql 2> /dev/null || true); ORALIQ_REF=${ORALIQ_REF:-${V207:+$V207^}}; ORALIQ_REF=${ORALIQ_REF:-HEAD}
  q -d postgres -c "DROP DATABASE IF EXISTS $ORALIQ" -c "DROP DATABASE $YANGI" -c "CREATE DATABASE $YANGI TEMPLATE $ESKI"
  platforma; vmig "$ENG" 206; sinxron
  # bir xil kalitli ikkita faol chaqirib olish — V206 qoidasi (upper) bunga yoʻl qoʻyadi
  q -d $YANGI > /dev/null <<'SQL'
INSERT INTO batch_recall (number,branch_id,product_id,series,reason,created_by) VALUES ('RK-1',1,1,'AB-123','x',1), ('RK-2',1,1,U&'\0410\0412-123','x',1);
SQL
  snap v206; q -d postgres -c "CREATE DATABASE $ORALIQ TEMPLATE $YANGI" -c "ALTER DATABASE $ORALIQ SET search_path = public, ext"
  b=$(date +%s%N); vmig 206 "$OXIRGI"; b=$(( ($(date +%s%N) - b) / 1000000 )); snap v207
  [ -z "$(diff "$T/v206.txt" "$T/v207.txt" | grep '^<' || true)" ] || xato "V206 → V$OXIRGI: eski satr oʻzgargan"
  [ "$(q -d $YANGI -c "SELECT (SELECT count(*) FROM batch WHERE number_key IS NULL) || '|' || (SELECT count(DISTINCT number_key) FROM batch
    WHERE id BETWEEN 900001 AND 900005) || '|' || (SELECT count(DISTINCT series_key) FROM batch_recall)")" = "0|1|1" ] || xato "V207: partiya kaliti"
  echo "✅ V206 → V$OXIRGI takror kalitli maʼlumotda oʻtdi ($(q -d $YANGI -c 'SELECT count(*) FROM batch') partiya, $b ms), maʼlumot teng"
  python3 $S/moslik.py "$ORALIQ_REF" $ORALIQ $YANGI && echo "✅ V206 kodi ($(git rev-parse --short "$ORALIQ_REF")) SQL’lari V$OXIRGI sxemasida mos" || xato "V206 kodi mos emas"
  q -d $YANGI > /dev/null <<'SQL' || xato "V206 kodi yozuvi V207 sxemasida"
BEGIN;
INSERT INTO batch (product_id,number,expiry_date,cost,source_type) VALUES (1,'ab-123','2029-01-01',5,'KR');
SET LOCAL yuzplus.batch_edit='on'; UPDATE batch SET number='AB-124', expiry_date='2029-02-01' WHERE id=900001; SET LOCAL yuzplus.batch_edit='off';
INSERT INTO batch_recall (number,branch_id,product_id,series,reason,created_by) VALUES ('RK-3',1,2,'S2-1','x',1);
UPDATE batch_recall SET status='CLOSED',closed_by=1,closed_at=now(),close_note='x' WHERE number='RK-1';
UPDATE opening_balance SET status='POSTED',posted_by=1,posted_at=now() WHERE id IN (900004,900005);
UPDATE opening_balance SET status='CANCELLED',cancelled_by=1,cancelled_at=now(),cancel_reason='x' WHERE id IN (900001,900002);
UPDATE opening_balance SET status='POSTED',posted_by=1,posted_at=now() WHERE id=900003;
SET LOCAL yuzplus.product_merge='on'; UPDATE batch SET product_id=2 WHERE product_id=1; UPDATE opening_balance_line SET product_id=2 WHERE product_id=1;
ROLLBACK;
SQL
  echo "✅ V206 kodi yozuvlari: partiya, partiya tahriri, chaqirib olish, BQ oʻtkazish/bekor, mahsulot birlashtirish"
  if q -d $YANGI -c "UPDATE opening_balance SET status='POSTED',posted_by=1,posted_at=now() WHERE id=900003" 2> "$T/bq.log"; then xato "BQ takrori oʻtib ketdi"; fi
  grep -q "BQ partiyasi bu omborda" "$T/bq.log" || { head -3 "$T/bq.log"; xato "BQ takrori: kutilmagan xato"; }
  snap v207b; teng v207 v207b "bitta omborda takror BQ rad etildi, hech narsa oʻzgarmadi"
  q -d postgres -c "DROP DATABASE $ORALIQ"
fi
q -d postgres -c "DROP DATABASE $ESKI" -c "DROP DATABASE $YANGI"; echo "✅ TAMOM"
