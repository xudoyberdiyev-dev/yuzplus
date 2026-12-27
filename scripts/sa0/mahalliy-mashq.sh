#!/usr/bin/env bash
# Katta reliz mashqi — MAHALLIY, soxta baza (production’ga ulanmaydi). Repo ildizidan:
#   PGHOST=/var/tmp PGPORT=55432 PGUSER=postgres scripts/sa0/mahalliy-mashq.sh <eski-ref> [ish-papka]
# Masalan: scripts/sa0/mahalliy-mashq.sh origin/reliz/2026-12-27
# Bosqichlar: eski-ref migratsiyalari → soxta maʼlumot → snapshot → P/V migratsiyalar → sinxron → snapshot → solishtirish →
# rollback → solishtirish, eski kod mosligi (moslik.py), platformasiz yozish → rollforward → qayta reliz → kalit yoqilgan holat.
# Flyway va backend ISHLAMAYDI (psql, har fayl bitta tranzaksiyada): Flyway tarixi/tekshiruvi va backend ishga tushishi sinalmaydi.
set -euo pipefail
cd "$(dirname "$0")/../.."
case "${PGHOST:-}" in /*) ;; *) echo "PGHOST — mahalliy soket papkasi boʻlishi shart (masalan /var/tmp)" >&2; exit 2 ;; esac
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
print(";\n".join(re.findall(r'"""\n(.*?)"""', s[s.index("STATEMENTS"):], re.S)) + ";")
PY
}
platforma() {
  q -d $YANGI -c "CREATE SCHEMA platform"
  for v in $(vers $DB/platform P); do PGOPTIONS="$PGOPTIONS -c search_path=platform" q -d $YANGI -1 -f $DB/platform/P${v}__*.sql > /dev/null || xato "P$v"; done
}

mkdir -p "$T/eski"; git archive "$REF" $DB/migration | tar x -C "$T/eski"
q -d postgres -c "DROP DATABASE IF EXISTS $ESKI" -c "DROP DATABASE IF EXISTS $YANGI" -c "CREATE DATABASE $ESKI"
for v in $(vers "$T/eski/$DB/migration" V); do q -d $ESKI -1 -f "$T/eski/$DB/migration/"V${v}__*.sql > /dev/null || xato "V$v"; ENG=$v; done
q -d $ESKI -v days=60 -v opd=60 -v lpo=5 -v markdiv=10 -f scripts/s1/gen.sql > /dev/null
q -d $ESKI -f $S/mashq-urug.sql > /dev/null
q -d postgres -c "CREATE DATABASE $YANGI TEMPLATE $ESKI"
echo "✅ eski baza: V$ENG"

snap oldin; b=$(date +%s); platforma
for v in $(vers $DB/migration V); do [ "$v" -le "$ENG" ] || PGOPTIONS="$PGOPTIONS -c search_path=public,ext" q -d $YANGI -1 -f $DB/migration/V${v}__*.sql > /dev/null || xato "V$v"; done
sinxron; echo "✅ migratsiyalar: $(vers $DB/platform P | tail -1 | sed s/^/P/), V$v — $(( $(date +%s) - b )) s"
snap keyin
[ -z "$(diff "$T/oldin.txt" "$T/keyin.txt" | grep '^<' || true)" ] || { diff "$T/oldin.txt" "$T/keyin.txt" | grep '^<' | cut -c1-90; xato "oldin → keyin: eski satr oʻzgargan"; }
echo "✅ oldin → keyin: «<» yoʻq; yangi, boʻsh boʻlmagan jadvallar:"
diff "$T/oldin.txt" "$T/keyin.txt" | grep '^> jadval' | grep -v ' 0 d41d8cd98f00b204e9800998ecf8427e$' | cut -d' ' -f3,4 | sed 's/^/     /' || true
[ "$(q -d $YANGI -c 'SELECT count(*) FROM employee WHERE account_id IS NULL')" = 0 ] || xato "bogʻlanmagan xodim bor"

q -d $YANGI -f $S/rollback.sql; snap rollback; teng keyin rollback "rollback: 1-kompaniya maʼlumoti teng"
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
ROLLBACK;
SQL
echo "✅ platformasiz: xodim, token, Telegram, koʻchirma, ombor jurnali yoziladi"

q -d $YANGI -f $S/rollforward.sql; platforma; sinxron; snap qayta; teng keyin qayta "qayta reliz: maʼlumot teng"
[ "$(q -d $YANGI -c 'SELECT count(*) FROM employee WHERE account_id IS NULL')" = 0 ] || xato "qayta relizda bogʻlanmagan xodim"

# «Yangi imkoniyatlar» ishlatilgan holat: eski kod bilmaydigan holat nomlari
q -d $YANGI > /dev/null <<'SQL'
SET session_replication_role=replica;
INSERT INTO money_transfer (number,branch_id,from_account_id,to_account_id,transfer_date,amount,status,created_by,cancel_reason) VALUES
 ('IO-P',1,11,13,current_date,9000000,'PENDING',4,NULL), ('IO-R',1,11,13,current_date,9000000,'REJECTED',4,'kerak emas');
INSERT INTO customer_return (id,number,branch_id,sale_id,order_id,customer_id,warehouse_id,return_date,status,total,created_by,recall_id)
 OVERRIDING SYSTEM VALUE SELECT 1,'QM-1',branch_id,id,order_id,customer_id,warehouse_id,current_date,'PENDING',1000,1,1 FROM sale ORDER BY id LIMIT 1;
INSERT INTO customer_return_line (customer_return_id,line_no,sale_line_id,product_id,batch_id,qty,price,amount,reason)
 SELECT 1,1,id,product_id,batch_id,1,1000,1000,'RECALL' FROM sale_line ORDER BY sale_id LIMIT 1;
SQL
snap ishlatilgan; q -d $YANGI -f $S/rollback.sql; snap ishlatilgan-rollback
[ "$(q -d $YANGI -c "SELECT (SELECT count(*) FROM money_transfer WHERE status NOT IN ('POSTED','CANCELLED')) + (SELECT count(*) FROM customer_return_line WHERE reason='RECALL')")" = 0 ] || xato "eski kod bilmaydigan holat qoldi"
cmp -s <(grep '^nazorat' "$T/ishlatilgan.txt") <(grep '^nazorat' "$T/ishlatilgan-rollback.txt") || xato "ishlatilgan holatda nazorat farq qildi"
echo "✅ kalit ishlatilgan holatda rollback: holatlar eski kodga mos, nazorat teng"
q -d postgres -c "DROP DATABASE $ESKI" -c "DROP DATABASE $YANGI"; echo "✅ TAMOM"
