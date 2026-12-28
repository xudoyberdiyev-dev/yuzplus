#!/usr/bin/env bash
# tozalash.sql (zaxira yoʻl: 1-kompaniyani 0 ga qaytarish) mashqi — MAHALLIY, soxta baza (production’ga ulanmaydi). Repo ildizidan:
#   PGHOST=/var/tmp PGPORT=55432 PGUSER=postgres scripts/sa0/tozalash-mashq.sh [eski-ref] [ish-papka]
# eski-ref — 27.12 relizi (standart origin/reliz/2026-12-27): uning migratsiyalari → scripts/s1/gen.sql + mashq-urug.sql soxta
# maʼlumot → P-migratsiyalar → V158+ → 1-kompaniya sinxroni (production 2.01 dagi holat) → V158+ va platforma jadvallariga
# qoʻshimcha soxta qatorlar → tekshiruvlar:
#   1) toʻxtash holatlari (tasdiqsiz, notoʻgʻri tasdiq, jonli ulanish, direktorsiz, notoʻgʻri direktor, roʻyxatda yoʻq jadval,
#      roʻyxatdagi jadval yoʻq, ikkinchi kompaniya) — xato va HECH NARSA oʻzgarmaydi (barcha jadval qatorlari + md5, triggerlar);
#   2) tozalash: tozalanadigan jadvallar boʻsh, qoladiganlar joyida, faqat Direktor, triggerlar va FK lar avvalgidek;
#   3) natija = boʻsh bazada backend birinchi ishga tushgan holat (P/V + CEO hisobi): jadvallar va qatorlar soni, triggerlar, FK;
#   4) ikkinchi marta ishga tushirish — oʻtadi, hech narsa oʻzgarmaydi; triggerlar ishlaydi (jurnalni oʻchirib boʻlmaydi);
#      id lar va hujjat raqamlagichi 1 dan.
# Flyway va backend ISHLAMAYDI (psql); flyway tarix jadvallari — taqlid.
set -euo pipefail
cd "$(dirname "$0")/../.."
case "${PGHOST:-}" in *,*) echo "PGHOST da vergul boʻlmasin" >&2; exit 2 ;; /*) ;; *) echo "PGHOST — mahalliy soket papkasi boʻlishi shart" >&2; exit 2 ;; esac
unset PGHOSTADDR PGSERVICE PGDATABASE
REF=${1:-origin/reliz/2026-12-27}; T=${2:-$(mktemp -d)}; S=scripts/sa0; DB=backend/src/main/resources/db
URUG=tozalash_mashq; BOSH=tozalash_mashq_bosh
export PGOPTIONS="-c client_min_messages=warning"
q() { psql -X -qAt -v ON_ERROR_STOP=1 "$@"; }
vers() { ls "$1" | sed -n "s/^$2\([0-9]*\)__.*\.sql$/\1/p" | sort -n; }
xato() { echo "❌ $1"; exit 1; }
sinxron() { python3 - <<'PY' | q -d "$1" -1 -f -
import re
s = open("backend/src/main/java/uz/yuzplus/shared/tenant/CompanyOneSync.java").read()
# 1-kompaniyani roʻyxatga olish (registerCompanyOne, texnik rejimsiz — mavjud baza) + STATEMENTS matn bloklari
reg = re.findall(r'"""\n(.*?)"""', s[s.index("static String registerCompanyOne"):s.index("STATEMENTS")], re.S)
print(";\n".join([b.replace("%s", "false") for b in reg] + re.findall(r'"""\n(.*?)"""', s[s.index("STATEMENTS"):], re.S)) + ";")
PY
}
platforma() { q -d "$1" -c "CREATE SCHEMA platform"
  for v in $(vers $DB/platform P); do PGOPTIONS="$PGOPTIONS -c search_path=platform" q -d "$1" -1 -f $DB/platform/P${v}__*.sql > /dev/null || xato "P$v"; done; }
vmig() { for v in $(vers $DB/migration V); do [ "$v" -gt "$2" ] || continue
  PGOPTIONS="$PGOPTIONS -c search_path=public,ext" q -d "$1" -1 -f $DB/migration/V${v}__*.sql > /dev/null || xato "V$v"; done; }
# Flyway tarix jadvallari (production’da bor; tozalash.sql roʻyxatida «qoladi»)
tarix() { q -d "$1" -c "CREATE TABLE public.flyway_schema_history (installed_rank int PRIMARY KEY, version varchar(50), description varchar(200),
    type varchar(20), script varchar(1000), checksum int, installed_by varchar(100), installed_on timestamp DEFAULT now(), execution_time int, success boolean)" \
  -c "CREATE TABLE platform.flyway_history (LIKE public.flyway_schema_history)" \
  -c "INSERT INTO public.flyway_schema_history (installed_rank, version, description, type, script, success) VALUES (1, '207', 'mashq', 'SQL', 'V207', true)"; }
# barmoq izi: har jadval qatorlari soni + md5, triggerlar holati, FK taʼriflari (natija faylda — repoga yozilmaydi)
iz() { q -d "$1" > "$T/$2.txt" <<'SQL'
CREATE FUNCTION pg_temp.iz(t regclass) RETURNS text LANGUAGE plpgsql AS $$ DECLARE r text; BEGIN
  EXECUTE format('SELECT count(*) || '' '' || coalesce(md5(string_agg(md5(x::text), '''' ORDER BY md5(x::text))), ''-'') FROM %s x', t) INTO r; RETURN r; END $$;
SELECT 'jadval ' || c.oid::regclass || ' ' || pg_temp.iz(c.oid) FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
 WHERE c.relkind IN ('r','p') AND n.nspname NOT IN ('pg_catalog','information_schema') AND n.nspname NOT LIKE 'pg_%' ORDER BY 1;
SELECT 'trigger ' || tgrelid::regclass || ' ' || tgname || ' ' || tgenabled::text FROM pg_trigger WHERE NOT tgisinternal ORDER BY 1;
SELECT 'fk ' || conrelid::regclass || ' ' || conname || ' ' || pg_get_constraintdef(oid) || ' ' || convalidated FROM pg_constraint WHERE contype='f' ORDER BY 1;
SQL
}
teng() { cmp -s "$T/$1.txt" "$T/$2.txt" || { diff "$T/$1.txt" "$T/$2.txt" | cut -c1-120 | head -20; xato "$3"; }; }
# oldingi psql ulanishi server tomonda yopilishini kutish (uzilish asinxron — aks holda «jonli ulanish» deb toʻxtaydi)
jim() { [ "${JIM:-1}" = 0 ] && return; for _ in $(seq 100); do [ "$(q -d postgres -c "SELECT count(*) FROM pg_stat_activity WHERE datname = '$URUG' AND backend_type = 'client backend'")" = 0 ] && return; sleep 0.1; done; xato "eski ulanish yopilmadi"; }
tz() { jim; q -d $URUG "$@" -f $S/tozalash.sql; }
# rad <nom> <kutilgan xato matni> [psql parametrlari…] — xato va hech narsa oʻzgarmaydi
rad() { local nom=$1 kut=$2; shift 2; iz $URUG rad1
  if tz "$@" 2> "$T/rad.log"; then xato "$nom: toʻxtamadi"; fi
  grep -q "$kut" "$T/rad.log" || { head -3 "$T/rad.log"; xato "$nom: kutilmagan xato"; }
  iz $URUG rad2; teng rad1 rad2 "$nom: nimadir oʻzgardi"; echo "✅ $nom — toʻxtadi, hech narsa oʻzgarmadi"; }

# 1) production 2.01 holati (soxta)
mkdir -p "$T/eski"; git archive "$REF" $DB/migration | tar x -C "$T/eski"
q -d postgres -c "DROP DATABASE IF EXISTS $URUG" -c "DROP DATABASE IF EXISTS $BOSH" -c "CREATE DATABASE $URUG" -c "CREATE DATABASE $BOSH"
for v in $(vers "$T/eski/$DB/migration" V); do q -d $URUG -1 -f "$T/eski/$DB/migration/"V${v}__*.sql > /dev/null || xato "eski V$v"; ENG=$v; done
q -d $URUG -v days=20 -v opd=30 -v lpo=4 -v markdiv=10 -f scripts/s1/gen.sql > /dev/null
q -d $URUG -f $S/mashq-urug.sql > /dev/null
platforma $URUG; vmig $URUG "$ENG"; sinxron $URUG; tarix $URUG
DIR=$(q -d $URUG -c "SELECT e.login FROM employee e JOIN role r ON r.id = e.role_id WHERE r.code = 'DIRECTOR' AND e.status = 'ACTIVE' AND e.account_id IS NOT NULL ORDER BY e.id LIMIT 1")
EGASI=$(q -d $URUG -c "SELECT e.login FROM employee e JOIN role r ON r.id = e.role_id WHERE e.account_id IS NOT NULL AND r.code <> 'DIRECTOR' ORDER BY e.id LIMIT 1")
[ -n "$DIR" ] && [ -n "$EGASI" ] || xato "urugʻda Direktor topilmadi"
# qoʻshimcha soxta qatorlar: platforma (1-kompaniya murojaati, eʼlon, xabar navbati, seans, qulf; super admin — 1-kompaniya xodimi,
# direktor emas; platforma xodimi — aʼzoligi yoʻq), qoladigan jadvallarda xodimga ishora, V158+ jadvallar
q -d $URUG > /dev/null <<SQL
INSERT INTO platform.platform_admin (account_id) SELECT account_id FROM employee WHERE login = '$EGASI';
INSERT INTO platform.platform_backup_code (account_id, code_hash) SELECT account_id, md5('k') FROM employee WHERE login = '$EGASI';
INSERT INTO platform.account (login, password_hash) VALUES ('platforma.xodim', 'x');
INSERT INTO platform.platform_admin (account_id) SELECT id FROM platform.account WHERE login = 'platforma.xodim';
INSERT INTO platform.support_ticket (company_id, channel, subject, priority, requester_employee_id, requester_name, first_response_due_at)
  SELECT 1, 'ERP', 'Sinov', 'MEDIUM', id, full_name, now() + interval '1 day' FROM employee ORDER BY id LIMIT 2;
INSERT INTO platform.support_message (ticket_id, kind, body, author_employee_id, author_name) SELECT id, 'CUSTOMER', 'salom', requester_employee_id, 'x' FROM platform.support_ticket;
INSERT INTO platform.login_throttle (login, failed_count) VALUES ('kimdir', 3);
INSERT INTO platform.message_outbox (event_key, template_code, company_id, vals) SELECT 'k1', code, 1, '{}' FROM platform.message_template LIMIT 1;
UPDATE app_setting SET updated_by = (SELECT max(id) FROM employee) WHERE key = 'pwMin';
UPDATE company_feature SET updated_by = (SELECT max(id) FROM employee);
UPDATE print_setting SET updated_by = (SELECT max(id) FROM employee);
SQL
# boʻsh qolgan tozalanadigan jadvallarga bittadan qator (FK/trigger chetlab — faqat TRUNCATE va trigger oʻchirishni sinash uchun)
q -d $URUG > "$T/toldir.txt" <<'SQL'
SET session_replication_role = replica;
DO $$ DECLARE t record; c record; cols text; vals text; ok int := 0; yoq int := 0; BEGIN
  FOR t IN SELECT c2.oid::regclass AS rel FROM pg_class c2 JOIN pg_namespace n ON n.oid = c2.relnamespace WHERE n.nspname = 'public' AND c2.relkind = 'r'
             AND c2.relname NOT IN ('app_setting','company_feature','country','district','employee','expense_item','flyway_schema_history','permission',
                                    'price_type','print_setting','region','role','role_permission','role_permission_default','unit','vat_rate') LOOP
    CONTINUE WHEN EXISTS (SELECT 1 FROM pg_class WHERE oid = t.rel AND reltuples > 0);
    EXECUTE format('SELECT EXISTS (SELECT 1 FROM %s)', t.rel) INTO c; CONTINUE WHEN c.exists;
    cols := NULL; vals := NULL;
    FOR c IN SELECT a.attname, format_type(a.atttypid, a.atttypmod) AS ty, a.atttypid FROM pg_attribute a
              WHERE a.attrelid = t.rel AND a.attnum > 0 AND NOT a.attisdropped AND a.attnotnull AND a.attidentity = '' AND a.attgenerated = ''
                AND NOT EXISTS (SELECT 1 FROM pg_attrdef d WHERE d.adrelid = t.rel AND d.adnum = a.attnum) LOOP
      cols := concat_ws(',', cols, quote_ident(c.attname));
      vals := concat_ws(',', vals, CASE WHEN c.ty IN ('bigint','integer','smallint') OR c.ty LIKE 'numeric%' THEN '1'
        WHEN c.ty = 'boolean' THEN 'false' WHEN c.ty = 'date' THEN 'current_date' WHEN c.ty LIKE 'timestamp%' THEN 'now()'
        WHEN c.ty IN ('jsonb','json') THEN '''{}''' WHEN c.ty LIKE '%[]' THEN '''{}''' WHEN c.ty = 'bytea' THEN '''\x00''' WHEN c.ty = 'uuid' THEN 'gen_random_uuid()'
        ELSE quote_literal('X') END || '::' || c.ty);
    END LOOP;
    BEGIN
      EXECUTE format('INSERT INTO %s %s', t.rel, CASE WHEN cols IS NULL THEN 'DEFAULT VALUES' ELSE '(' || cols || ') VALUES (' || vals || ')' END);
      ok := ok + 1;
    EXCEPTION WHEN OTHERS THEN yoq := yoq + 1;
    END;
  END LOOP;
  RAISE NOTICE 'toldirildi % / % (CHECK sabab qolmadi)', ok, yoq;
END $$;
SELECT count(*) FILTER (WHERE n > 0) || '/' || count(*) FROM (SELECT (xpath('/row/c/text()', query_to_xml(format('SELECT count(*) AS c FROM %s', c2.oid::regclass), false, true, '')))[1]::text::int AS n
  FROM pg_class c2 JOIN pg_namespace ns ON ns.oid = c2.relnamespace WHERE ns.nspname = 'public' AND c2.relkind = 'r') s;
SQL
echo "✅ soxta production: V$ENG → P$(vers $DB/platform P | tail -1)/V$(vers $DB/migration V | tail -1), boʻsh boʻlmagan public jadvallar $(tail -1 "$T/toldir.txt")"

# 2) etalon: boʻsh baza, backend birinchi ishga tushishi (TenantMigrations: P → V → sinxron; BootstrapAccount: CEO)
platforma $BOSH; vmig $BOSH 0; tarix $BOSH
q -d $BOSH -c "INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password) VALUES ('ceo', 'CEO', (SELECT id FROM role WHERE code='DIRECTOR'), 'x', true)"
sinxron $BOSH

# 3) toʻxtash holatlari
rad "tasdiqsiz" "Tasdiq yoʻq yoki notoʻgʻri" -v direktor="$DIR"
rad "notoʻgʻri tasdiq" "Tasdiq yoʻq yoki notoʻgʻri" -v tasdiq=boshqa_baza -v direktor="$DIR"
rad "direktorsiz" "Direktor koʻrsatilmagan" -v tasdiq=$URUG
rad "direktor emas (oddiy xodim)" "topilmadi" -v tasdiq=$URUG -v direktor="$EGASI"
rad "mavjud boʻlmagan login" "topilmadi" -v tasdiq=$URUG -v direktor=yoq.login
psql -X -q -d $URUG -c "SET application_name='mashq-backend'" -c "SELECT pg_sleep(600)" > /dev/null 2>&1 & ULAN=$!
trap 'kill $ULAN 2> /dev/null || true' EXIT
for _ in $(seq 50); do [ "$(q -d $URUG -c "SELECT count(*) FROM pg_stat_activity WHERE application_name='mashq-backend'")" = 1 ] && break; sleep 0.2; done
JIM=0 rad "jonli ulanish (tasdiq bilan ham)" "yana 1 ta mijoz ulangan (pid [0-9]*, mashq-backend" -v tasdiq=$URUG -v direktor="$DIR"
kill $ULAN 2> /dev/null || true; wait $ULAN 2> /dev/null || true
q -d postgres -c "SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE application_name='mashq-backend'" > /dev/null
for _ in $(seq 50); do [ "$(q -d $URUG -c "SELECT count(*) FROM pg_stat_activity WHERE application_name='mashq-backend'")" = 0 ] && break; sleep 0.2; done
q -d $URUG -c "CREATE TABLE public.yangi_jadval (id int)"
rad "roʻyxatda yoʻq jadval" "Roʻyxatda yoʻq jadval: public.yangi_jadval" -v tasdiq=$URUG -v direktor="$DIR"
q -d $URUG -c "DROP TABLE public.yangi_jadval"
# roʻyxatdagi jadval yoʻq: tashqi tranzaksiyada vaqtincha oʻchiriladi, skript xatosidan keyin ulanish yopiladi — ROLLBACK
iz $URUG rad1
jim; if q -d $URUG -c "BEGIN" -c "DROP TABLE public.system_error CASCADE" -v tasdiq=$URUG -v direktor="$DIR" -f $S/tozalash.sql 2> "$T/rad.log"; then xato "roʻyxatdagi jadval yoʻq: toʻxtamadi"; fi
grep -q "Roʻyxatdagi jadval bazada yoʻq: public.system_error" "$T/rad.log" || { grep -v WARNING "$T/rad.log" | head -3; xato "roʻyxatdagi jadval yoʻq: kutilmagan xato"; }
iz $URUG rad2; teng rad1 rad2 "roʻyxatdagi jadval yoʻq: nimadir oʻzgardi"; echo "✅ roʻyxatdagi jadval bazada yoʻq — toʻxtadi, hech narsa oʻzgarmadi"
q -d $URUG -c "CREATE SCHEMA c_0002" -c "CREATE TABLE c_0002.branch (id int)"
rad "kompaniya sxemasi (c_0002)" "Roʻyxatda yoʻq jadval: c_0002.branch" -v tasdiq=$URUG -v direktor="$DIR"
q -d $URUG -c "DROP SCHEMA c_0002 CASCADE" -c "INSERT INTO platform.company (id, name, schema_name, industry, status) VALUES (2, 'Ikkinchi', 'c_0002', 'PHARMA', 'ACTIVE')"
rad "ikkinchi kompaniya" "1-kompaniyadan boshqa kompaniya bor" -v tasdiq=$URUG -v direktor="$DIR"
q -d $URUG -c "DELETE FROM platform.company WHERE id = 2"

# 4) tozalash
iz $URUG oldin
tz -v tasdiq=$URUG -v direktor="$DIR" 2>&1 | grep -q "Tozalash tugadi" || xato "tozalash oʻtmadi"
iz $URUG keyin
grep '^trigger\|^fk' "$T/oldin.txt" > "$T/a.txt"; grep '^trigger\|^fk' "$T/keyin.txt" > "$T/b.txt"; cmp -s "$T/a.txt" "$T/b.txt" || xato "triggerlar/FK oʻzgardi"
[ "$(grep -c '^trigger .* O$' "$T/keyin.txt")" = "$(grep -c '^trigger' "$T/keyin.txt")" ] || xato "yoqilmagan trigger bor"
echo "✅ tozalash: triggerlar ($(grep -c '^trigger' "$T/keyin.txt") ta) hammasi yoqilgan va avvalgidek, FK ($(grep -c '^fk' "$T/keyin.txt") ta) avvalgidek"
QOLADI="app_setting company_feature country district expense_item permission price_type print_setting region role role_permission role_permission_default unit vat_rate"
for t in $QOLADI; do
  grep -q "^jadval $t $(grep "^jadval $t " "$T/oldin.txt" | cut -d' ' -f3) " "$T/keyin.txt" || xato "qoladigan jadval $t: qatorlar soni oʻzgardi"
done
[ "$(q -d $URUG -c "SELECT count(*) || '|' || min(login) FROM employee")" = "1|$DIR" ] || xato "xodimlar: faqat Direktor emas"
[ "$(q -d $URUG -c "SELECT (SELECT count(*) FROM platform.membership) || '|' || (SELECT count(*) FROM platform.account) || '|' || (SELECT count(*) FROM platform.platform_admin) || '|' || (SELECT count(*) FROM platform.platform_backup_code) || '|' || (SELECT count(*) FROM platform.reserved_login)")" = "1|3|2|1|0" ] \
  || xato "platforma: aʼzolik 1, hisob 3 (Direktor, super admin, platforma xodimi), super admin 2, zaxira kod 1 kutilgan — $(q -d $URUG -c "SELECT (SELECT count(*) FROM platform.membership) || '|' || (SELECT count(*) FROM platform.account)")"
[ "$(q -d $URUG -c "SELECT count(*) FROM employee WHERE branch_id IS NOT NULL") $(q -d $URUG -c "SELECT count(*) FROM app_setting WHERE updated_by IS NOT NULL AND updated_by NOT IN (SELECT id FROM employee)")" = "0 0" ] || xato "ishoralar"
echo "✅ qoladi: rol/ruxsat, sozlamalar, maʼlumotnomalar (qatorlar soni oʻzgarmadi), Direktor «$DIR», super admin hisoblari (1-kompaniya xodimi boʻlgani ham), platforma"

# 5) etalon bilan solishtirish (platforma hisoblari va Direktorning oʻz qatorlari — farqi maʼlum)
iz $BOSH bosh
sed -n 's/^jadval \([^ ]*\) \([0-9]*\) .*/\1 \2/p' "$T/keyin.txt" | grep -v "^platform\.\(account\|membership\|platform_admin\|platform_backup_code\) " > "$T/k.txt"
sed -n 's/^jadval \([^ ]*\) \([0-9]*\) .*/\1 \2/p' "$T/bosh.txt" | grep -v "^platform\.\(account\|membership\|platform_admin\|platform_backup_code\) " > "$T/b0.txt"
if cmp -s "$T/k.txt" "$T/b0.txt"; then echo "✅ etalon (boʻsh baza + CEO) bilan: jadvallar roʻyxati va qatorlar soni MOS"; else
  diff "$T/b0.txt" "$T/k.txt" | grep '^[<>]' | head -20 > "$T/farq.txt"; echo "ℹ️ etalon bilan FARQ (< boʻsh baza, > tozalangan):"; sed 's/^/     /' "$T/farq.txt"; fi
grep '^trigger\|^fk' "$T/bosh.txt" > "$T/c.txt"; cmp -s "$T/b.txt" "$T/c.txt" && echo "✅ etalon bilan: triggerlar va FK MOS" || { diff "$T/c.txt" "$T/b.txt" | head; xato "etalon bilan trigger/FK farq"; }

# 6) ikkinchi marta, triggerlar ishlaydi, raqamlar 1 dan
tz -v tasdiq=$URUG -v direktor="$DIR" 2>&1 | grep -q "Tozalash tugadi" || xato "ikkinchi marta oʻtmadi"
iz $URUG ikkinchi; teng keyin ikkinchi "ikkinchi marta: holat oʻzgardi"; echo "✅ ikkinchi marta: oʻtdi, hech narsa oʻzgarmadi"
q -d $URUG -c "INSERT INTO audit_log (action, entity_type, entity_id) VALUES ('sinov', 'x', '1')" 2> /dev/null || q -d $URUG -c "INSERT INTO audit_log DEFAULT VALUES" 2> /dev/null || true
if [ "$(q -d $URUG -c 'SELECT count(*) FROM audit_log')" -gt 0 ]; then
  if q -d $URUG -c "DELETE FROM audit_log" 2> /dev/null; then xato "audit_log jurnalini oʻchirib boʻldi — trigger ishlamayapti"; fi
  if q -d $URUG -c "TRUNCATE audit_log" 2> /dev/null; then xato "audit_log TRUNCATE oʻtdi — trigger ishlamayapti"; fi
  echo "✅ jurnal triggerlari ishlaydi (audit_log: DELETE va TRUNCATE rad etildi)"
else xato "audit_log ga sinov qatori yozilmadi"; fi
[ "$(q -d $URUG -c "INSERT INTO category (name) VALUES ('Sinov') RETURNING id")" = 1 ] || xato "id lar 1 dan boshlanmadi (category)"
echo "✅ id lar 1 dan (yangi kategoriya id = 1); document_sequence boʻsh — hujjat raqamlari 000001 dan"
[ "$(q -d $URUG -c 'SELECT count(*) FROM document_sequence')" = 0 ] || xato "document_sequence boʻsh emas"
q -d postgres -c "DROP DATABASE $URUG" -c "DROP DATABASE $BOSH"; echo "✅ TAMOM"
