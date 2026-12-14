# Zaxiradan tiklash — falokatda yoʻriqnoma (MON-1)

> Yozildi: 15.12.2026 tungi oyna. **Tiklash sinovi hali oʻtkazilmagan** — sabab va yechim pastda («Sinov holati»).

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
