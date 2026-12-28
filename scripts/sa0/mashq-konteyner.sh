#!/bin/bash
# Production nusxasidagi mashq (docs/v2/reliz-2027-01-01.md → «Mashq»): faqat vaqtinchalik nusxa bazasi, postgres:18 konteynerida.
# Majburiy env: NUSXA (nusxa ulanishi, Railway havolasi orqali), KUT_V / KUT_P (kutilgan oxirgi V va P raqami),
#   YANGI / ESKI (yangi va 27.12 backend’ning ichki xost nomi).
# Ixtiyoriy env (standart qiymat — 28.12 mashqidagi):
#   MASHQ_PAPKA      — scripts/sa0 fayllari turgan papka (standart /tmp/sa0)
#   MASHQ_NUSXA_XOST — nusxa bazasining ichki xosti; NUSXA shu xostga ulanmasa skript toʻxtaydi (standart postgres-7883.railway.internal)
#   MASHQ_PORT       — backend’ning /actuator/health porti (standart 8080)
MASHQ_PAPKA=${MASHQ_PAPKA:-/tmp/sa0}; MASHQ_NUSXA_XOST=${MASHQ_NUSXA_XOST:-postgres-7883.railway.internal}; MASHQ_PORT=${MASHQ_PORT:-8080}
cd "$MASHQ_PAPKA" || exit 1; vaqt(){ TZ=Asia/Tashkent date +%H:%M:%S; }; say(){ echo "[$(vaqt)] $*"; }
for o in NUSXA KUT_V KUT_P YANGI ESKI; do [ -n "${!o:-}" ] || { say "XATO: $o oʻzgaruvchisi berilmagan"; exit 1; }; done

export PGOPTIONS='-c default_transaction_read_only=on'
q(){ psql "$NUSXA" -X -At -v ON_ERROR_STOP=1 "$@"; }
case "$NUSXA" in *@"$MASHQ_NUSXA_XOST":*) ;; *) say "XATO: manzil nusxaniki emas ($MASHQ_NUSXA_XOST emas)"; sleep 3600; exit 1;; esac
until [ "$(q -c 'select pg_is_in_recovery()' 2>/dev/null)" = f ]; do sleep 5; done
say "BAZA TAYYOR, boshlangan: $(q -c 'select pg_postmaster_start_time()') PG $(q -c 'show server_version')"
V(){ q -c "SELECT max(version::int) FROM flyway_schema_history WHERE success"; }
say "V=$(V)"
q -f snapshot.sql > oldin.txt && say "OLDIN: $(wc -l < oldin.txt) satr"
say "--- jadvallar (qatorlar soni)"; grep '^jadval' oldin.txt | awk '$3>0{printf "%s=%s ",$2,$3}'; echo
for t in sales_order counterparty employee audit_log party_ledger money_move stock_move; do say "$t: $(q -c "select count(*)||' | '||min(created_at)::date||' .. '||max(created_at)::date from $t" 2>&1 | head -1)"; done
say "KUTYAPMAN: yangi backend"
P(){ q -c "SELECT max(version::int) FROM platform.flyway_history WHERE success" 2>/dev/null; }
health(){ exec 3<>/dev/tcp/$1/$MASHQ_PORT || return 1; printf 'GET /actuator/health HTTP/1.0\r\nHost: x\r\n\r\n' >&3; timeout 10 cat <&3 | tr -d '\r' | sed -n '1p;$p' | tr '\n' ' '; exec 3>&-; }
ulan(){ q -c "select count(*) from pg_stat_activity where datname=current_database() and pid<>pg_backend_pid() and backend_type='client backend'"; }
OX=$(V); until [ "$(V)" = "$KUT_V" ] && [ "$(P)" = "$KUT_P" ]; do n=$(V); [ "$n" != "$OX" ] && { say "V=$n"; OX=$n; }; sleep 2; done
say "MIGRATSIYA TUGADI V=$(V) P=$(P)"
until h=$(health "$YANGI" 2>/dev/null) && [[ $h == *UP* ]]; do sleep 3; done; say "YANGI BACKEND SOGLOM: $h"
say "bogʻlanmagan xodim: $(q -c 'SELECT count(*) FROM public.employee WHERE account_id IS NULL')"
say "ENDI YANGI BACKENDNI TOXTATING"
until [ "$(ulan)" = 0 ]; do sleep 5; done; sleep 10; say "ulanish yoʻq"
q -f snapshot.sql > keyin.txt; say "KEYIN: $(wc -l < keyin.txt) satr"
IST='^< jadval (audit_log|employee|sales_order|sales_order_line|stock_reservation|notification|msg_[a-z_]+|telegram_[a-z_]+|mobile_device_token|money_alert) '
nat(){ if [ -s "$1" ]; then say "FARQ — $2: $(cut -d' ' -f1-3 "$1" | sort | uniq -c | head -40 | tr '\n' ';')"; else say "MOS — $2"; fi; }
diff <(grep '^nazorat' oldin.txt) <(grep '^nazorat' keyin.txt) > a; nat a "pul, qarz, qoldiq, kassa ($(grep -c '^nazorat' oldin.txt) ta koʻrsatkich)"
diff oldin.txt keyin.txt | grep '^<' | grep -vE "$IST" > b; nat b "mavjud jadvallar"
diff oldin.txt keyin.txt | grep '^< jadval' > c; nat c "istisnosiz"
diff oldin.txt keyin.txt | grep '^>' | grep -v '^> qator ' | grep -v ' 0 d41d8cd98f00b204e9800998ecf8427e$' > d; say "yangi toʻldirilgan jadvallar: $(cut -d' ' -f3 d | tr '\n' ' ')"
say "javobgarlik pul: $(q -c "SELECT (SELECT coalesce(sum(amount),0) FROM custody_entry WHERE event='OPENING') = (SELECT coalesce(sum(s.cash_collected),0) FROM trip_stop s JOIN trip t ON t.id=s.trip_id WHERE s.active AND s.cash_collected>0 AND s.cash_payment_id IS NULL AND s.cash_accept_id IS NULL AND t.status IN ('IN_TRANSIT','RETURN_WAIT')) + (SELECT coalesce(sum(amount),0) FROM trip_online_payment WHERE status='PENDING') + (SELECT coalesce(sum(balance),0) FROM employee_shortage_balance WHERE balance>0) + (SELECT coalesce(sum(amount),0) FROM debt_confirmation WHERE status='CUSTOMER_CLAIMS_PAID')" 2>&1)"
say "javobgarlik tovar: $(q -c "SELECT (SELECT count(*) FROM custody_goods_entry WHERE event='OPENING') = (SELECT count(*) FROM sales_return_pending r WHERE r.received_at IS NULL AND EXISTS (SELECT 1 FROM trip_stop s WHERE s.order_id = r.order_id AND s.active))" 2>&1)"
say "kalitlar: $(q -c "select string_agg(key||'='||enabled,' ' order by key) from company_feature")"
pg_dump "$NUSXA" -n platform -Fc -f p.dump && pg_restore -l p.dump >/dev/null && say "platforma nusxasi oʻqiladi"
PGOPTIONS= psql "$NUSXA" -X -v ON_ERROR_STOP=1 -f rollback.sql > rb.log 2>&1 && say "ROLLBACK OʻTDI" || say "ROLLBACK XATO: $(tail -3 rb.log)"
q -f snapshot.sql > rollback.txt; diff keyin.txt rollback.txt > e; nat e "rollbackdan keyin maʼlumot"
say "holat (6|5|0|0): $(q -c "SELECT (SELECT count(*) FROM information_schema.columns WHERE table_schema='public' AND data_type='integer' AND (table_name, column_name) IN (('product','min_qty'),('product','max_qty'),('inventory_count_line','counted_qty'),('branch_sale_line','received_qty'),('warehouse_transfer_line','received_qty'),('product_daily_sales','closing_stock'))), (SELECT count(*) FROM pg_trigger WHERE tgenabled='D' AND NOT tgisinternal AND tgname IN ('employee_account_ins','employee_account_upd','employee_account_link_guard','mobile_device_token_route','employee_telegram_route')), (SELECT count(*) FROM money_transfer WHERE status NOT IN ('POSTED','CANCELLED')), (SELECT count(*) FROM customer_return_line WHERE reason='RECALL')")"
say "KUTYAPMAN: eski backend"
until h=$(health "$ESKI" 2>/dev/null) && [[ $h == *UP* ]]; do sleep 3; done; say "ESKI BACKEND SOGLOM: $h"
q -c "SELECT count(*) FROM public.sales_order" -c "SELECT count(*) FROM public.stock_balance" >/dev/null && say "eski kod ustida soʻrov xatosiz"
q -f snapshot.sql > eski.txt; diff <(grep '^nazorat' oldin.txt) <(grep '^nazorat' eski.txt) > g; nat g "oxirida pul, qarz, qoldiq, kassa"
say "HAMMASI TUGADI"; sleep 7200
