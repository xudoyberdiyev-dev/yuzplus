# Zaxiradan tiklash — falokatda yoʻriqnoma (MON-1)

> Yozildi: 15.12.2026 tungi oyna; PITR boʻlimi — 15.12 22:30 oyna; qoʻlda PITR sinovi ✅ 16.12 (pastda); **oylik avtomatik sinov — TK-18** (oxirgi boʻlim).

## Zaxiralar qayerda

| Zaxira | Qayerda | Qachon | Saqlanadi | Holat (15.12) |
|---|---|---|---|---|
| Railway volume zaxirasi (`postgres-volume`) | Railway → `upbeat-hope` → `Postgres` → Backups | har kuni ~11:48 (Toshkent), har hafta | kunlik 6 kun, haftalik 27 kun, qoʻlda olingan — muddatsiz | ✅ ishlayapti (oxirgisi 14.12 11:48, 244 MB) |
| Shifrlangan `pg_dump` (GitHub Actions «Zaxira nusxa») | Actions artefakti, 14 kun | har kuni 02:17 | 14 kun | ❌ ishlamayapti: repo ommaviy (XV-6), `PROD_DATABASE_URL` va `BACKUP_PASSPHRASE` sirlari kerak |

- **RPO** (yoʻqotilishi mumkin boʻlgan maʼlumot): Railway zaxirasi bilan — **1 kungacha** (oxirgi kunlik zaxiradan keyingi hamma narsa).
- **RTO** (qayta ishga tushish vaqti): baholash ~10–20 daqiqa (244 MB volume); **haqiqiy raqam sinovdan keyin yoziladi**.

## Kim nima qiladi

- **Egasi**: falokat haqida qaror qabul qiladi (qaysi zaxiraga qaytish), Railway’da «Restore» ni tasdiqlaydi, xodimlarga xabar beradi.
- **Claude (sessiya)**: faqat egasi aniq soʻraganda; production bazaga oʻzi hech narsa qilmaydi.

## Falokat boʻlganda — qadamma-qadam

1. **Toʻxtating, oʻchirmang.** Hech narsani oʻchirmang (volume, xizmat). Railway tiklashda eski volume saqlanib qoladi — bu ham zaxira.
2. **Muammoni aniqlang.** Railway → Observability («Backend 5xx», «Postgres disk») va Telegram ogohlantirishlari (MON-2). Baza ishlayaptimi yoki maʼlumot buzilganmi?
3. **Foydalanuvchilarni toʻxtating.** Xodimlarga yozing: «Dastur 30 daqiqa ishlamaydi, qogʻozga yozib turing». Kerak boʻlsa `medix-backend` xizmatini toʻxtating (yangi yozuvlar boshqa volume’ga ketmasin).
4. **Qaysi zaxiraga qaytishni tanlang.** Railway → `Postgres` → Backups — vaqt tamgʻasi boʻyicha (buzilishdan oldingi oxirgi zaxira). Shu zaxiradan keyingi hujjatlar qoʻlda qayta kiritiladi — roʻyxatini oldindan yozib oling (audit jurnali, qogʻoz).
5. **Tiklash.** Zaxira qatoridagi **Restore** → Railway yangi volume yaratadi va oʻzgarishni «staged» qiladi → **Deploy** bilan tasdiqlang. Eski volume oʻchirilmaydi.
6. **Tekshiring** (Postgres → Data yoki `psql`):
   - `SELECT max(installed_rank) FROM flyway_schema_history WHERE success;` — migratsiyalar bor;
   - `SELECT count(*) FROM product; … counterparty; … sales_order; … stock_move;` — oldingi kunlik raqamlarga yaqin;
   - kassa qoldigʻi va mijozlar qarzi — «Pul hisoblari» va «Qarzlar» sahifalarida oxirgi maʼlum raqamlar bilan.
7. **Backend’ni qayta ishga tushiring**, 2–3 xodim bilan kirib koʻring (buyurtma, kassa, qoldiq).
8. **Hisobot**: qachon buzildi, qaysi zaxiraga qaytildi, qancha maʼlumot qayta kiritildi, necha daqiqa ketdi — `reports/` ga.

## Sinov holati (15.12.2026)

Egasi topshirigʻi: zaxirani **faqat alohida vaqtinchalik joyga** tiklab sinash, production bazaga tegmaslik. Tekshirilgan yoʻllar:

| Yoʻl | Natija |
|---|---|
| Railway volume zaxirasini «Restore» | ❌ faqat **shu xizmatning oʻziga** (production Postgres volume’i almashtiriladi) — joyida tiklash, taqiqlangan |
| Point-in-time recovery → yangi xizmat | ✅ xavfsiz (asl xizmatga tegmaydi), lekin PITR **yoqilmagan**; yoqish — production bazasi sozlamasini oʻzgartirish va doimiy xarajat → egasi qarori |
| Muhitni fork qilish (copy-on-write) | ❌ fork backend’ni production sozlamalari bilan ishga tushiradi: Telegram webhook’ni (setWebhook) oʻziga oladi va bildirishnomalar yuborishi mumkin |
| GitHub Actions `pg_dump` + `restore-test.sh` (vaqtinchalik konteyner) | ✅ eng xavfsiz va bepul, lekin repo ommaviy va sirlar yoʻq |

**Egasidan bittasi kerak** (keyingi oynada sinov 15–20 daqiqada bajariladi):
1. Repo’ni **private** qilish va GitHub Secrets: `PROD_DATABASE_URL` (Railway → Postgres → Connect → Public URL), `BACKUP_PASSPHRASE`. Shunda har kuni 02:17 da Railway’dan tashqarida shifrlangan nusxa olinadi **va avtomatik tiklash sinovi** oʻtadi (`scripts/backup/restore-test.sh`: jadvallar soni, product / counterparty / sales_order / stock_move / party_ledger / money_move qatorlari, pul va qarz yigʻindilari, tiklash soniyalari). Tavsiya — shu.
2. Yoki Railway’da Postgres uchun **PITR**ni yoqish (xarajat) — keyin tiklash yangi vaqtinchalik xizmatga qilinadi, raqamlar solishtiriladi, xizmat oʻchiriladi.

## PITR (point-in-time recovery) — egasi qarori 15.12.2026 11:57 (B varianti)

**Nima:** Postgres har bir WAL segmentini Railway bucket’iga (`Postgres-PITR`, ams) pgBackRest bilan yozadi; haftalik toʻliq + kunlik differensial zaxira, oxirgi 4 toʻliq saqlanadi → **~4 hafta oynasi, istalgan soniyaga** qaytish. Xarajat — faqat bucket saqlash (baza ~25 MB → oyiga < $1).

**Railway hujjati boʻyicha xavfsizlik:** tiklash tanlangan vaqtga **yangi alohida Postgres xizmati** yaratadi («The source service is never touched»); yangi xizmat oddiy (arxivlamaydigan) baza. Oyna yoqilgan paytdagi birinchi base backup’dan boshlanadi — orqaga (yoqishdan oldingi vaqtga) tiklab boʻlmaydi.

**Holat (15.12 22:30 oyna):**
- PITR yoqish oʻzgarishi yaratildi va Railway’da **STAGED** (buzuvchi emas): Postgres’ga `WAL_ARCHIVE_*` (6 ta) oʻzgaruvchi, `clusterRole=root`, volume zaxira jadvaliga `MONTHLY` qoʻshildi, yangi bucket `Postgres-PITR`. Yoqishdan oldin volume zaxirasi (restore point) ham boshlandi.
- **Deploy tasdigʻi olinmadi:** Railway tasdiqlashni foydalanuvchidan soʻraydi, rejali sessiyada javob beruvchi yoʻq (180 s kutildi). Production Postgres va backend **oʻzgarmadi**.

**Egasi qiladi (1 daqiqa, tunda yoki tushlikda):** Railway → `upbeat-hope` → `production` → yuqoridagi «Apply / Deploy changes» (10 ta oʻzgarish, «Deploy Postgres PITR») → Deploy. Postgres qisqa qayta ishga tushadi (~1 daq); backend Hikari bilan oʻzi qayta ulanadi. Keyin sessiya: backend loglari/`/actuator/health`, birinchi base backup tayyorligini kutadi va tiklash sinovini qiladi.

### Falokatda PITR bilan tiklash (yoqilgandan keyin)
1. Buzilish vaqtini aniqlang (audit jurnali, loglar) → maqsad vaqti = buzilishdan **1–2 daqiqa oldin** (UTC, RFC 3339).
2. Railway → `Postgres` → Backups → Point-in-time → vaqt → **Restore** (yoki sessiya: `restore-database-to-time`). Yangi xizmat `Postgres-restored-YYYYMMDD-HHMM` yaratiladi; asl baza ishlab turadi.
3. Yangi xizmatda tekshiring (6-banddagi soʻrovlar: flyway, product/counterparty/sales_order/stock_move qatorlari, kassa va qarz yigʻindilari).
4. Toʻgʻri boʻlsa — `medix-backend` ning `DATABASE_URL`/`PG*` oʻzgaruvchilarini yangi xizmatga (`${{Postgres-restored-….DATABASE_URL}}`) yoʻnaltiring → Deploy. Eski bazani **oʻchirmang** (kamida 1 hafta).
5. Yangi bazada PITR’ni qayta yoqing (tiklangan nusxa arxivlamaydi).

### Tiklash sinovi tartibi (vaqtinchalik, production’ga tegmaydi)
1. `describe-database` → PITR yoqilgan, eng erta tiklash vaqti.
2. `restore-database-to-time` → yangi xizmat `pitr-sinov-YYYYMMDD` (soʻnggi vaqt). Boshlanish/tugash vaqti → RTO.
3. Asl va tiklangan bazada: jadvallar soni, product / counterparty / sales_order / stock_move / party_ledger / money_move qatorlari, kassa va qarz yigʻindilari.
4. Vaqtinchalik xizmat va **uning volume’i** oʻchiriladi (faqat sinov yaratgani).

## PITR tiklash sinovi natijasi — 16.12.2026 22:30 oyna (MON-1 ✅)

PITR 16.12 12:30 da yoqilgan (egasi Deploy bosdi); birinchi toʻliq base backup — `20261216-073018F` (16.12 07:30 UTC). Tiklash **yangi alohida xizmatga** qilindi, asl `Postgres`ga tegilmadi.

| Qadam | Vaqt (UTC) |
|---|---|
| Soʻrov: 17:28:00 holatiga tiklash → Railway oxirgi tranzaksiyaga moslab oldi: **16:04:55** (xid 31910; undan keyin bazada yozuv boʻlmagan) | 17:31:50 |
| Yangi xizmat `pitr-sinov-20261216` (volume `postgres-restored`) — base backup yuklandi, WAL qayta oʻqildi (redo 204 s) | 17:31:58 → 17:37:18 |
| «database system is ready to accept connections» | 17:37:19 |

**Tiklash vaqti (RTO): ~5,5 daqiqa** (baza ~25 MB; vaqtning asosiy qismi — kun boʻyi toʻplangan WAL’ni qayta oʻqish). **RPO:** WAL har daqiqada arxivlanadi → ≤ 1–2 daqiqa.

**Solishtirish** (faqat oʻqish: alohida vaqtinchalik `pitr-sinov-sorov` konteyneri `psql`, `default_transaction_read_only=on`, ichki tarmoq; ikkala baza bir vaqtda, 17:39 UTC):

| Koʻrsatkich | Asl `Postgres` | Tiklangan |
|---|---|---|
| public jadvallar | 163 | 163 |
| Flyway oxirgi migratsiya | 155 | 155 |
| product | 249 | 249 |
| counterparty | 4 | 4 |
| sales_order | 16 | 16 |
| stock_move | 321 | 321 |
| party_ledger | 18 | 18 |
| money_move | 5 | 5 |
| audit_log | 1 120 | 1 120 |
| employee | 35 | 35 |
| Kassa (money_move) jami | 1 989 045,00 | 1 989 045,00 |
| Mijozlar qarzi (party_ledger CUSTOMER) | 1 522 800,00 | 1 522 800,00 |
| Ombor qoldigʻi (stock_balance qty) jami | 18 202 211 | 18 202 211 |
| money_move md5 (id:amount) | 6520c986…caef7 | 6520c986…caef7 |
| Oxirgi audit yozuvi | 16.12 15:14:28 UTC | 16.12 15:14:28 UTC |

**Natija: tiklangan baza asl baza bilan toʻliq mos.**

**Vaqtinchalik resurslar:** `pitr-sinov-20261216` (+ volume `postgres-restored`, 50 GB) va `pitr-sinov-sorov` — oʻchirish soʻraldi, lekin Railway oʻchirishga **foydalanuvchi tasdigʻini soʻradi**, rejali sessiyada javob boʻlmadi → **oʻchirilmadi** (list-services 17:47 UTC da ikkalasi bor). **Egasi:** Railway → upbeat-hope → production → har bir xizmat → Settings → Delete service; soʻng Volumes → `postgres-restored` → Delete. (`pitr-sinov-sorov` 1 soatdan keyin oʻzi toʻxtaydi, restart NEVER.)

**Kuzatuv (falokat yoʻriqnomasiga):** tiklangan xizmatga Railway yangi superuser paroli qoʻyadi; kirish — `${{<yangi-xizmat>.DATABASE_URL}}`. Tiklash yangi timeline (2) bilan ochiladi, PITR unda yoqilmagan — doimiy almashtirsa, PITR qayta yoqiladi.

## Oylik avtomatik sinov (TK-18, egasi tasdiqladi 23.12.2026)

16.12 dagi qoʻlda sinov endi **har oy oʻzi** takrorlanadi. Workflow: `.github/workflows/restore-check.yml` («Zaxiradan tiklash sinovi (oylik)»), mantiq va himoya: `scripts/backup/monthly_restore_check.py`, testlar: `scripts/backup/test_monthly_restore_check.py`.

**Qachon:** har oyning **1-yakshanbasi 02:37 (Toshkent)**; qoʻlda — Actions → «Zaxiradan tiklash sinovi (oylik)» → Run workflow. ⚠️ GitHub jadvalni faqat asosiy branch’dan (`main`) ishga tushiradi — workflow relizdan keyin ishlay boshlaydi.

**Nima qiladi (bitta ish, ~10–20 daqiqa):**
1. Railway public GraphQL API (`backboard.railway.com/graphql/v2`, Railway CLI `railway postgres pitr restore` bilan bir xil `volumeInstancePITRRestore` amali) bilan production `Postgres` volume’idan **3 daqiqa oldingi holatga YANGI** `pitr-sinov-YYYYMMDD-HHMM` xizmatini yaratadi. Railway hujjati: tiklash har doim yangi alohida xizmat yaratadi, asl xizmatga tegmaydi.
2. Jarayon tugashini, deploy `SUCCESS` boʻlishini kutadi; **faqat vaqtinchalik xizmatga** TCP proxy qoʻshadi (ochiq ulanish uchun) va baza `pg_is_in_recovery() = false` boʻlguncha kutadi → **RTO (daqiqa)**.
3. Asl va tiklangan bazada bir xil koʻrsatkichlar (16.12 jadvali): public jadvallar, Flyway, product / counterparty / sales_order / stock_move / party_ledger / money_move / audit_log / employee qatorlari, kassa jami, mijozlar qarzi, ombor qoldigʻi jami, money_move md5, oxirgi audit yozuvi. Ulanish `default_transaction_read_only=on` + `BEGIN TRANSACTION READ ONLY` — asl bazaga yozish urinishini server rad etadi. Asl bazaning ochiq manzili (`DATABASE_PUBLIC_URL`) boʻlmasa — production’ga proxy **qoʻshilmaydi**, faqat tiklangan baza raqamlari yuboriladi.
4. Natija: **✅ OK** (hammasi teng), **⚠️ DRIFT** (farq bor, lekin asl bazada nishon vaqtidan keyin yozuv bor — kutilgan), **🔴 FAIL** (farq bor yoki tiklangan bazada migratsiya yoʻq → workflow qizil).
5. **Har holda** (xato, vaqt tugashi, bekor qilish — `if: always()`) vaqtinchalik xizmat va **uning volume’i** oʻchiriladi; xizmat kech paydo boʻlsa 10 daqiqa kutib oʻchiradi.
6. Egasiga Telegram (`TELEGRAM_BOT_TOKEN`/`TELEGRAM_CHAT_ID`): raqamlar «asl / tiklangan», RTO, oʻchirildimi. Token yoʻq boʻlsa — «⏸ token kutilmoqda» (workflow yiqilmaydi).

**Himoya (kodda, testlar bilan):** oʻchiriladigan yoki ulanadigan nishon id’si production Postgres/backend id’siga yoki sinovdan **oldin mavjud boʻlgan** biror xizmat id’siga teng boʻlsa, nomi `pitr-sinov-`/`zaxira-sinov-` bilan boshlanmasa yoki sinov nomiga mos kelmasa — **darhol toʻxtaydi** (hech narsa oʻchirilmaydi, egasiga xabar). Volume faqat shu vaqtinchalik xizmatga ulangan va sinovdan oldin boʻlmagan boʻlsa oʻchiriladi. Production xizmatlar qayta ishga tushirilmaydi, ularning oʻzgaruvchilari oʻzgartirilmaydi. Repo ommaviy: logga raqamlar chiqmaydi (faqat «mos/FARQ», daqiqa), sirlar va baza manzillari `::add-mask::`, raqamlar faqat Telegram’da.

**Mahalliy sinov:** `python3 -m unittest discover -s scripts/backup -p 'test_*.py'` (Railway’siz: himoya, solishtiruv, toʻliq oqim soxta API bilan, token yoʻq holati). PostgreSQL bilan: `RESTORE_CHECK_TEST_PG=postgresql://user@localhost:PORT/db` — solishtiruv SQL va «faqat oʻqish» tekshiriladi.

### Egasi qiladi (bir marta, ~5 daqiqa)
1. **Railway token:** Railway → `upbeat-hope` → Project **Settings → Tokens** → «Create token», muhit — **production**, nomi `github-zaxira-sinov`. (Loyiha tokeni — eng tor doira: faqat shu loyiha/muhit; header `Project-Access-Token`, skript oʻzi aniqlaydi.)
   - Agar birinchi sinovda Telegram’ga «Not Authorized» kelsa (loyiha tokeni PITR tiklashga ruxsat bermasa): Account → **Tokens** → workspace tokeni (faqat shu workspace) va GitHub → Settings → Variables → Actions: `RAILWAY_PROJECT_ID` = loyiha id (Railway → Project Settings → General), `RAILWAY_TOKEN_KIND` = `bearer`.
2. **GitHub:** Settings → **Environments** → New → `zaxira-sinov` → «Deployment branches and tags» = **Selected: main** → Environment secret **`RAILWAY_RESTORE_TOKEN`** = 1-banddagi token. (Muhit ichida saqlansa, boshqa branch’dagi oʻzgartirilgan workflow tokenni ololmaydi.)
3. Ixtiyoriy (xizmat nomlari oʻzgarsa): Variables → `RAILWAY_PG_SERVICE_ID`, `RAILWAY_BACKEND_SERVICE_ID`, `RAILWAY_ENVIRONMENT_ID`. Standart: nomlar boʻyicha — `Postgres`, `medix-backend`, `production`.
4. Relizdan keyin bir marta qoʻlda: Actions → «Zaxiradan tiklash sinovi (oylik)» → **Run workflow** → Telegram’da natija.

**Xarajat:** vaqtinchalik Postgres oyiga bir marta ~15–20 daqiqa ishlaydi va oʻchiriladi — bir necha sent (egasi rozi, 23.12.2026). **Tokenni bekor qilish:** Railway → Tokens → Delete — workflow «token kutilmoqda» deb yozadi.
