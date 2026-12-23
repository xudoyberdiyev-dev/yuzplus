# SA3 — Billing: hisob-faktura, qoʻlda toʻlov, qarz/avans, avto-toʻxtatish (reja, 23.12.2026, sessiya qarori)

Manba: `PLAN.md` → SA3; `design/superadmin/Toʻlovlar va hisob-fakturalar.dc.html` (6-bosqich), `Qoidalar.dc.html` («Obuna va narx modeli»,
«Toʻlov kechikishi va toʻxtatish», «Hisob-faktura», «Qisman va ortiqcha toʻlov», «Ruxsatlar»), `docs/v2/SA2-reja.md` (oshish toʻlovi, tarif tahriri).
Hozirgi holat: `platform.tariff` (narx, limitlar, oshish narxi — P9), `company.tariff_id`/`trial_ends_at`, ruxsatlar `billing.view`
(Egasi, Sotuv, Buxgalter) va `billing.manage` (Egasi, Buxgalter) — `PlatformRole`.

## Qarorlar (kichik, sessiya qabul qildi — hisobotda)
- **Click / Payme / Uzum va e-faktura operatori — QILINMAYDI** (shartnoma, kalit va pul — egasi). UI’da «tez kunda»; toʻlov usuli sifatida faqat
  qoʻlda yoziladi (bank oʻtkazmasi, naqd, Click/Payme/Uzum kvitansiyasi boʻyicha qoʻlda).
- **Pul** — `NUMERIC(18,2)`, Java `Money` (HALF_UP), APIda satr («1200000.00»). Kiritishda 2 xonadan ortiq tiyin — xato (yaxlitlanmaydi).
- **Jurnal:** hisob-faktura, uni bekor qilish, toʻlov va taqsimot — faqat qoʻshiladigan yozuvlar (UPDATE/DELETE trigger bilan taqiqlangan).
  Kompaniya balansi `platform.billing_ledger` yigʻindisidan: `+` hisob-faktura, `−` bekor qilish, `−` toʻlov. Balans > 0 — qarz, < 0 — avans.
  Qarz = ochiq hisob-fakturalar qoldigʻi, avans = taqsimlanmagan toʻlovlar qoldigʻi; doim `balans = qarz − avans` (IT tekshiradi).
- **Raqam** `HF-YYYY-NNNN` — yil boʻyicha hisoblagich (`platform.billing_number`, `INSERT … ON CONFLICT DO UPDATE … RETURNING` — parallel holatda
  takrorlanmaydi, jumladan yilning birinchi raqamida), UNIQUE. 9999 dan keyin 5–6 xonali (`HF-2027-10000`); 999 999 dan keyin — 409
  `billing.numberExhausted`. Yil — `Clock` (Toshkent) boʻyicha.
- **Taqsimot** — toʻlov kiritilganda va hisob-faktura yaratilganda bitta tranzaksiyada: kompaniya qatori `FOR NO KEY UPDATE` (kompaniyaning barcha billing
  amallari ketma-ket; FK ning `KEY SHARE` qulfi bilan toʻqnashmaydi), toʻlov koʻrsatgan hisob-faktura birinchi, soʻng eng eski muddatli ochiq hisob-fakturalar (FIFO); ortgani — avans va keyingi
  hisob-fakturadan avtomatik ayriladi (Qoidalar «Ortiqcha toʻlov — Avans»).
- **Bekor qilish** — alohida yozuv (`billing_invoice_cancel`, sabab majburiy, Egasi/Buxgalter) + jurnalga teskari yozuv. Toʻlangan qism (toʻgʻridan-toʻgʻri
  toʻlovdan yoki avansdan) **teskari taqsimot** bilan (`billing_allocation.reverses_id`, manfiy summa) toʻlovga qaytadi — avans boʻladi va shu
  tranzaksiyada boshqa ochiq hisob-fakturalarga (FIFO) yoziladi. Bazada: tranzaksiya oxirida bekor qilingan hisob-faktura taqsimoti = 0
  (deferred trigger), teskari yozuv faqat bekor qilingan hisob-fakturaga va asl yozuvga aynan mos, bir marta.
- **Davr** — kompaniyada bekor qilinmagan hisob-fakturalar davrlari kesishmaydi (`daterange &&`, qulf ostida) — 409 `billing.periodTaken`.
- **Bazadagi himoya (oxirgi chegara):** taqsimot — bitta kompaniya, toʻlov/hisob-faktura summasidan oshmaydi (qatorlar `FOR NO KEY UPDATE`);
  jurnal yozuvi kompaniyasi va summasi hujjatnikiga teng; hisob-faktura summasi = qatorlar yigʻindisi (deferred), qator summasi = miqdor × narx.
- **Sinov/toʻxtatilgan kompaniya** — hisob-faktura kompaniya holatidan qatʼi nazar chiqariladi (sinov davridan keyingi birinchi oy uchun oldindan
  chiqarish va toʻxtatilganning qarzini hujjatlash kerak); avtomatik chiqarish (SA3-2) faqat `ACTIVE`/`SUSPENDED` uchun, sinovdagiga — sinov
  tugashidan. **Ochiq savol (egasiga):** sinov kompaniyasiga qoʻlda hisob-faktura chiqarishni taqiqlash kerakmi?
- **Holat** (hisoblanadi, saqlanmaydi): `ISSUED` «Yuborilgan», `PARTIAL` «Qisman toʻlangan», `PAID` «Toʻlangan», `OVERDUE` «Muddati oʻtgan»,
  `CANCELLED` «Bekor qilingan».
- **Summa** — hisob-faktura yaratilganda serverda: tarif narxi + (faol filial − limit)⁺ × filial oshish narxi + (faol foydalanuvchi − limit)⁺ ×
  foydalanuvchi oshish narxi (qatorlar alohida yoziladi). Qoʻshimcha modullar (1C, API) — INT bosqichida.
- **Audit** — har amal `platform_audit` ga, oʻsha tranzaksiyada.

## Bosqichlar
- **SA3-1 backend (P10):** `billing_invoice` + qatorlar, `billing_invoice_cancel`, `billing_payment`, `billing_allocation`, `billing_ledger`,
  `billing_number`; `PlatformBilling` (yaratish, bekor qilish, toʻlov + taqsimot, balans) va API:
  `GET /api/platform/companies/{id}/billing` (billing.view), `POST …/{id}/invoices`, `POST …/{id}/payments`, `POST /api/platform/invoices/{id}/cancel`
  (billing.manage). **Qabul:** raqam parallel yaratishda takrorlanmaydi; ikki parallel toʻlov bitta hisob-fakturani ortiqcha yopmaydi;
  qisman → `PARTIAL` + qoldiq; ortiqcha → avans → keyingi hisob-fakturaga; bekor qilishda toʻlangan qism avansga qaytadi; kesishuvchi davr — 409; `balans = qarz − avans`;
  Qoʻllab-quvvatlash/Sotuv — 403 (yozish), Qoʻllab-quvvatlash — 403 (koʻrish); jurnal jadvallarida UPDATE/DELETE — xato; i18n kalitlari 3 tilda;
  `PlatformBillingIT` + `BillingMathTest`; CI yashil.
- **SA3-2 qarzdorlar va avto-toʻxtatish:** kunlik vazifa (Toshkent 00:05): muddatdan 14 kun oʻtgan ochiq qarzli kompaniya → `SUSPENDED` + audit
  («platform.autoSuspend»), qarz toʻlangach qayta faollashtirish — Egasi/Buxgalter (mavjud `status`); kompaniya holati «Toʻlov kutilmoqda»
  (muddat oʻtgan, < 14 kun) roʻyxat/kartada; qarzdorlar roʻyxati API (qarz, kechikish kuni, avto-toʻxtatish sanasi); toʻlovni qaytarish
  (alohida yozuv; taqsimot teskari yozuv bilan — bekor qilishdagi mexanizm); oylik hisob-faktura avtomatik (muddatdan 5 kun oldin, davr — birinchi toʻlov kuni boʻyicha).
  Xabarlar (SMS/Telegram/Email ogohlantirish) — SA4. **Qabul:** IT (soat oʻrnatiladigan `Clock`): 13 kun — faol, 14 kun — toʻxtatilgan, toʻlangan —
  toʻxtatilmaydi, ikki marta ishga tushsa ham bitta audit; qaytarish jurnal bilan.
- **SA3-3 UI «Toʻlovlar va hisob-fakturalar»** (`/admin/billing`): KPI (tushgan, kutilayotgan, qarz, avans), varaqlar Toʻlovlar / Hisob-fakturalar /
  Qarzdorlar, davr filtri, «Toʻlovni qoʻlda kiritish» modali (kompaniya, summa, usul, sana, izoh, hisob-faktura), hisob-faktura paneli (tarix, bekor
  qilish sabab bilan), faqat koʻrish rejimi (Sotuv) va summasiz (Qoʻllab-quvvatlash — boʻlim yoʻq), Click/Payme/Uzum va e-faktura — «tez kunda»;
  boʻsh/yuklanish/xato holatlari, 3 til, vitest + skrinshot 360/1440. Excel eksport.
- **SA3-4 kartadagi «Toʻlovlar» varagʻi:** kompaniya kartasida balans (qarz/avans), hisob-fakturalar va toʻlovlar roʻyxati, shu kompaniya uchun
  toʻlov kiritish va hisob-faktura yaratish; sarlavhada «Toʻlov kutilmoqda · N kun» belgisi. **Qabul:** vitest, skrinshot, uch til.

## Holat
- 23.12 00:00 oyna: reja yozildi; **SA3-1 tayyor `ish/a-sa3` da** (P10, `BillingMath` + `BillingMathTest`, `PlatformBilling`,
  `PlatformBillingController`, `PlatformBillingIT` — 4 test, i18n `billing.*`, OpenAPI + frontend/mobil tiplari). Tekshiruvchi kamchiliklari
  tuzatildi: bekor qilishda teskari taqsimot (avansga qaytadi), davr kesishuvi, `FOR NO KEY UPDATE`, `summary` — read-only REPEATABLE READ,
  bazada jurnal/summa triggerlari, raqam chegarasi 409. Branch CI yashil (backend + frontend + E2E). Keyingi: develop’ga birlashtirish → SA3-2.
- 23.12 00:00 oyna (A oqim, `ish/a-sa3-2`): **SA3-2 bajarildi** — P11 (`billing_auto_suspend`, `billing_refund`, taqsimot/jurnal `refund_id`,
  jurnal turi `REFUND`, triggerlar yangilandi). `BillingDebtors`: qarzdorlar (`GET /api/platform/billing/debtors`, billing.view — qarz, muddati
  oʻtgan qism, eng eski hisob-faktura, kechikish kuni, toʻxtatish sanasi = muddat + 14, bosqich PAYMENT_AWAITED → WARNING (2 kun oldin, faqat
  holat; xabar — SA4) → SUSPEND_DUE → SUSPENDED); kunlik 00:05 avto-toʻxtatish (kompaniya qatori `FOR NO KEY UPDATE` — toʻlov bilan bir qulf,
  qulf ostida qarz qayta oʻqiladi; bitta hisob-faktura — bitta yozuv UNIQUE → takroriy/parallel ishga tushish bitta audit; qoʻlda qayta
  yoqilgan kompaniya shu hisob-faktura uchun qayta toʻxtatilmaydi). `BillingAutoInvoices`: kunlik 00:15, muddatdan 5 kun oldin, davr — oxirgi
  davrdan keyin / sinov tugagan kundan, muddat = davr boshi; davri butunlay oʻtgan (billingdan oldingi) — chiqarilmaydi (birinchisi qoʻlda).
  `POST /api/platform/payments/{id}/refund` (billing.manage): sabab majburiy, avans yetmasa — teskari taqsimot. Kompaniyalar roʻyxatida
  `paymentOverdueDays` («Toʻlov kutilmoqda»). IT: `PlatformBillingIT` (+4 test). **Ochiq:** 31-kun anchori (31.01 → 28.02 → 28.03 siljiydi) — keyin;
  avto-toʻxtatilgan kompaniyani qarz toʻlanmaguncha yoqishni taqiqlash kerakmi — egasiga savol (hozir Qoidalar boʻyicha faqat Egasi/Buxgalter).
- 23.12 06:00 oyna (A oqim, `ish/a-sa3-2`, tekshiruv tuzatishlari): (1) avto-faktura muddati = **max(davr boshi, bugun + 5)** — kechikib
  chiqarilsa ham oʻtgan muddat boʻlmaydi; muddat davr oxiridan oshsa (davrning oxirgi 5 kuni / davr oʻtgan) — chiqarilmaydi, qoʻlda. (2) ikkala
  kunlik vazifa `yuzplus.billing.auto-suspend.enabled` / `auto-invoice.enabled` (env `YUZPLUS_BILLING_AUTO_SUSPEND` / `_AUTO_INVOICE`) ortida,
  **standart oʻchiq**; avto-faktura faqat kamida bitta qoʻlda (`billing_invoice.auto = false`, bekor qilinmagan) hisob-fakturasi bor kompaniyaga
  (sinovdagiga ham — birinchisi doim qoʻlda). (3) SUSPENDED ga avto-faktura chiqmaydi; **imtiyoz** `company.billing_suspend_not_before`: qoʻlda
  qayta yoqilganda (SUSPENDED → ACTIVE) = bugun + 14, toʻxtatish sanasi = max(muddat + 14, imtiyoz). (4) qaytarish toʻlangan hisob-fakturani
  qayta ochsa — javob `BillingRefundResult {payment, reopenedInvoices, suspendNotBefore, warning}` (`billing.refundReopened`, 3 til; frontend
  `platform.billingRefundReopened` — SA3-3 UI uchun) va shu imtiyoz (bugun + 14). P11 da 2 ustun; IT: `reactivationGrace`, `refundReopensOldInvoiceWithGrace`,
  `autoMonthlyInvoice` qayta yozildi; `BillingScheduleTest`.
- 23.12 06:00 (2-tur tuzatish): davr **langari** — birinchi qoʻlda hisob-faktura davri boshi; n-davr = [langar + n oy, langar + (n+1) oy − 1]
  (31.01 → 28.02–30.03 → 31.03–29.04 …, 29.02.2028 → 29.03–28.04; 31-kun siljishi yopildi). Qarzdorlar roʻyxati va vazifa — bitta qoida
  (`suspendOn`/`suspendDue`): sabab = avto-toʻxtatish yozuvi yoʻq eng eski ochiq hisob-faktura, max(muddat + 14, imtiyoz); hammasi boʻyicha
  toʻxtatilgan (qoʻlda qayta yoqilgan) — `suspendOn = null`, bosqich PAYMENT_AWAITED. Imtiyoz SUSPENDED → ACTIVE/TRIAL. Avto-faktura holati:
  `GET /api/platform/companies/{id}/billing/auto-invoice` (WAITING / DUE / **STALLED** — davrni qoʻlda chiqaring / NOT_ELIGIBLE) —
  **SA3-3/SA3-4 UI** da kompaniya kartasida «Avto-faktura toʻxtagan — davrni qoʻlda chiqaring» belgisi sifatida koʻrsatilsin.
- 23.12 (3-tur): keyingi davr doim oxirgi davrdan keyingi kun (uzluksiz); davr oxiri — boshi langar toʻrida boʻlsa toʻr boʻyicha (qoʻlda ham:
  langar 31 da qoʻlda 28.02 → 30.03, keyingi avto 31.03), aks holda boshi + 1 oy − 1. Davr uzunligi xatosi — `billing.periodRange`; qarzdorlar
  roʻyxatida asosiy kompaniya yoʻq.
- 23.12 14:00 oyna: **SA3-3 2-qism ✅ develop’da** (7b0245b2): toʻlovni qoʻlda kiritish oynasi, hisob-faktura paneli + bekor qilish, toʻlov qaytarish (qayta ochilgan hisob-faktura ogohlantirishi), `GET /api/platform/billing/export` (billing.view, audit `platform.billingExport`), Click/Payme/Uzum va e-faktura «tez kunda». Kichik qoldiq: tarif nomi panelda kod koʻrinishida, eksport xatosi brauzerda fayl boʻlib yuklanadi (fetch+toast kerak), 20 000 chegara belgisi. Keyingi — SA3-4.
