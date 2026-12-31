# SA6 — Platforma holati, audit jurnali, xodimlar va rollar, sozlamalar (reja va holat, 25.12.2026)

Manba: `PLAN.md` → SA6; dizayn `design/superadmin/Audit jurnali.dc.html`, `Platforma holati.dc.html` (A–J), `Xodimlar va rollar.dc.html`
(A–M), `Sozlamalar.dc.html` (eʼlonlar, texnik ishlar, A–N), `Sozlamalar 12b.dc.html` (shablonlar, hujjat versiyalari, A–M);
qoidalar `Qoidalar.dc.html` («Audit jurnali», «Eʼlonlar va texnik ishlar», «Hujjat versiyalari», «Zaxira nusxa va monitoring»,
«Ruxsatlar matritsasi»); avvalgi bosqichlar `docs/v2/SA1-reja.md` … `SA5-reja.md`.

## Qoidalar (dizayndan)
- **Audit:** yozuvni oʻzgartirib ham, oʻchirib ham boʻlmaydi; kamida 3 yil saqlanadi. Har yozuvda yaxlitlik belgisi «Oʻzgartirilmagan ·
  tekshirildi», buzilgan boʻlsa — danger blok. Natija: Bajarildi / Rad etildi / Muvaffaqiyatsiz. Har eksport auditga yoziladi, bir eksportda
  ≤ 10 000 yozuv. Koʻradi — faqat Egasi.
- **Platforma holati:** Egasi — toʻliq, Qoʻllab-quvvatlash — faqat koʻrish (+ xato panelidan murojaat yaratish). Zaxira nusxa har kuni 03:00,
  30 kun saqlanadi, muvaffaqiyatsiz boʻlsa avto qayta urinish; tiklash sinovi oyiga 2 marta alohida serverda; monitoring 30 s da yangilanadi.
- **Xodimlar va rollar, Sozlamalar** — faqat Egasi (SA1 da xodimlar qurilgan; SA6 da qoldiqlari).
- **Eʼlonlar:** qabul qiluvchi — Faol + Toʻlov kutilmoqda + Sinov kompaniyalari; matn oʻzbekcha majburiy, ruscha ixtiyoriy.
  **Texnik ishlar:** rejalashtirilsa 24 soat oldin avtomatik banner (oʻchirib boʻlmaydi); davomida kompaniyalar ERP va haydovchi ilovasiga
  kira olmaydi, platforma paneli ishlaydi; favqulodda rejim — banner + Telegram avtomatik, SMS ixtiyoriy, tasdiq uchun «Texnik ishlar» soʻzi.
- **Hujjat versiyalari:** yangi versiya kuchga kirishidan ≥ 30 kun oldin eʼlon qilinadi; kuchga kirgunicha administrator «Keyinroq» bosa oladi,
  keyin — qabul qilmaguncha ERP’da ishlay olmaydi; eslatma har 3 kunda, ≤ 5 marta + har kirishda oyna; yangi kompaniya ustada qabul qiladi;
  eʼlon qilingan versiya oʻzgarmaydi, eʼlon auditga yoziladi.

## Qismlar
| Qism | Mazmun | Dizayn | API / jadval | Vaqt |
|---|---|---|---|---|
| **SA6-1** ✅ (shu ish) | Audit yaxlitlik zanjiri, tekshirish endpointi, filtrlar, `/admin/audit` (filtr, «Zanjir butun», yaxlitlik ustuni) | Audit jurnali (asosiy, boʻsh, xato, buzilgan) | **P19**: `platform_audit.seq/prev_hash/hash`, `audit_hash`, `audit_chain` triggeri, TRUNCATE taqiqi, `audit_chain_break()`; `GET /api/platform/audit?q&actions&from&to`, `GET /api/platform/audit/integrity` | 80 daq |
| SA6-2 | Audit: tafsilot paneli (kim/IP/qurilma/obyekt/oldin→keyin/sabab), «Natija» ustuni va filtri, xodim/kompaniya filtri, tezkor tugmalar, Excel eksport (≤ 10 000, auditga yoziladi), sahifada 50/100 | Audit jurnali (drawer, eksport modali) | `platform_audit` ga `result` (P-raqam keyin), `GET /api/platform/audit/export` | 70 daq |
| SA6-3 | Platforma holati: xizmatlar holati (API, baza, navbat, Telegram), oxirgi xatolar paneli, zaxira nusxalar roʻyxati (ochiq savol 2) | Platforma holati A, B, F, G, H, I, J | `GET /api/platform/health` (`system.health`) | 80 daq |
| SA6-4 | Eʼlonlar: roʻyxat, yaratish (uz/ru), kimga (barcha / tanlangan), ERP’da banner | Sozlamalar A–D, J, K, L, M | `platform.announcement` jadvali, `GET/POST /api/platform/announcements`, ERP `GET /api/announcements` | 90 daq |
| SA6-5 | Texnik ishlar: rejalashtirish, 24 soat oldin banner, «Hozir yoqish» (tasdiq soʻzi), davomida ERP/haydovchi ilovasiga kirish yopiladi | Sozlamalar F–I | `platform.maintenance`, kirish filtri | 90 daq |
| SA6-6 | Hujjat versiyalari: oferta/maxfiylik, versiya eʼloni (≥ 30 kun), qabul oynasi va bloklash, eslatmalar, ustada qabul | Sozlamalar 12b F–J2, M | `platform.legal_document`, `legal_acceptance` (faqat qoʻshiladi) | 90 daq |
| SA6-7 | Xodimlar va rollar qoldiqlari: dizayn M «1-qism tuzatishlari» va SA1 dan qolganlar bilan solishtirish | Xodimlar va rollar | — | 40 daq |

## SA6-1 qarorlari (sessiya, kichik — hisobotda)
- Xesh **bazada** (BEFORE INSERT trigger) hisoblanadi: Java’dagi `PlatformAdmins.audit`, testlar va SQL orqali qoʻshilgan har yozuv zanjirga
  tushadi, yozuvchini aylanib oʻtib boʻlmaydi. Kanonik maʼlumot — `jsonb_build_array(seq, vaqt UTC mikrosoniyagacha, kim, amal, kompaniya,
  tafsilot jsonb, ip, prev_hash)::text`, SHA-256 (PostgreSQL `sha256`), birinchi yozuvning `prev_hash` i — 64 ta «0».
- Tartib — `seq` (id emas: id qulfdan oldin olinadi, parallel tranzaksiyalarda tartib boshqacha boʻlishi mumkin). Qulf —
  `pg_advisory_xact_lock` (commit’gacha), `seq` UNIQUE — REPEATABLE READ tranzaksiyada yozilsa ham jim buzilmaydi, xato qaytadi.
- Mavjud yozuvlar P19 da id tartibida zanjirga ulandi (faqat migratsiyada append-only trigger vaqtincha oʻchirildi).
- Tekshiruv: xesh qayta hisoblanadi + oldingi yozuvga bogʻlanish + `seq` uzluksizligi (oʻchirilgan yozuv ham topiladi). Roʻyxatdagi har
  yozuvda `intact` belgisi.
- Harakat turlari (filtr) — dizayndagi guruhlar; murojaatlar «Kompaniyalar» guruhida (dizayn shunday), «Nomidan kirish» — SA5-2 dan keyin.
- Ruxsat — mavjud `audit.view` (faqat Egasi; Qoidalar «Audit jurnali … — faqat Egasi»). Buxgalterga ochilmadi.

## SA6-6b (keyin)
SA6-6 da qilinmagan, keyingi qismga qoldirilgan:
- Eslatmalar: qabul qilmagan kompaniya administratoriga har 3 kunda, ≤ 5 marta; super admin panelida «Eslatma yuborish» tugmasi.
  **Qilinmadi — egasi qarorini kutadi** (27.12).
- ✅ Yangi kompaniya ustasida (onboarding) amaldagi versiyalarni qabul qilish (27.12, `ish/a-sa6-6b`).
- ✅ G panel («Qabul qilmaganlar»): kompaniya administratorining ismi va oxirgi kirish vaqti (27.12).
- ✅ Hujjatni PDF sifatida yuklab olish (27.12).
- ✅ «Qoralama» holati (eʼlon qilinmagan, tahrirlanadigan versiya) (27.12).
- Bloklash hozir faqat ERP veb-oynasida (qabul oynasi); serverdagi soʻrov filtri yoʻq — egasi qarori. `/api/legal/pending` xato bersa oyna
  chiqmaydi (fail-open) — ataylab, shu qarorga koʻra. **Server tomon bloklash qilinmadi — egasi qarorini kutadi** (27.12).
- Qabul kutilayotganlar: har turda amaldagi (bittasi, kuchga kirgan → bloklaydi) + qabul qilinmagan barcha rejalashtirilganlar kuchga kirish
  sanasi tartibida; ERP ularni birma-bir koʻrsatadi (tekshiruv tuzatishi, 26.12).

## SA6-6b qarorlari (27.12, kichik — hisobotda)
- **Qoralama — alohida jadval** `platform.legal_draft` (**P25**), `legal_document` ga tushmaydi: ERP qabul oynasi, «Qabul qilmaganlar» va
  sanoqlar uni umuman koʻrmaydi (hech kimni bloklamaydi). Har turda bittagina ochiq qoralama (qisman UNIQUE indeks); maydonlar ixtiyoriy,
  toʻliq tekshiruv (≥ 30 kun, tartib, matn) — eʼlonda. Eʼlon — bitta tranzaksiyada `legal_document` ga yozuv + qoralama shu versiyaga
  bogʻlanadi; bogʻlangan qoralamani trigger oʻzgartirishga ham, oʻchirishga ham qoʻymaydi (TRUNCATE ham taqiq). Optimistik qulf `row_version`
  (saqlash va eʼlon — eskirgan boʻlsa 409). Audit: `platform.legalDraftSave`, `platform.legalDraftDelete`, eʼlon — `platform.legalPublish`
  (`draft` bilan). API: `POST/GET/PUT/DELETE /api/platform/legal/drafts[/{id}]`, `POST …/drafts/{id}/publish` (`settings.manage`).
- **«Qabul qilmaganlar» administratori** — kompaniya «xonasi»dagi faol xodim, roli `settings.security` ruxsatli (Direktor / Bosh
  administrator, ERP qabul oynasi bilan bir xil mezon); bir nechta boʻlsa — oxirgi kirgani. Oʻqib boʻlmasa — boʻsh (roʻyxat baribir chiqadi).
  Vaqt — `formatDateTime` (Asia/Tashkent, dizayndagidek «16.11.2026, 09:30»).
- **Ustada qabul** — `POST /api/platform/companies` ga `legalAccepted` (ustada koʻrsatilgan amaldagi versiyalar id’lari,
  `GET /api/platform/legal/current`, `companies.create`). Amaldagi versiya boʻlsa majburiy: berilmasa — 400 `legal.onboardingRequired`, aynan
  amaldagilar boʻlmasa (oraliqda yangi versiya kuchga kirgan) — 409 `legal.onboardingStale`; tekshiruv kompaniya yaratilishidan OLDIN.
  Qabul yozuvi — mavjud `legal_acceptance` (xodim — yangi Direktor), audit `platform.legalAccept` (`onboarding: true`, kim — super admin).
  Rejalashtirilgan versiyalar ustada qabul qilinmaydi — ERP’da odatdagidek soʻraladi.
- **PDF** — mavjud server vositasi (OpenHTMLtoPDF, `pdf/legal-document.html`): super admin `GET /api/platform/legal/{id}/pdf?lang=uz|ru`
  (`settings.manage` yoki `companies.create` — ustada mijozni tanishtirish uchun), ERP `GET /api/legal/{id}/pdf` (har qanday kirgan
  foydalanuvchi, oʻz tilida; ommaviy hujjat). Qoralamaning PDF’i yoʻq.

## Ochiq savollar (egasiga)
1. **Zanjir langari.** Baza maʼmuri trigger’ni oʻchirib, butun zanjirni qaytadan hisoblab qoʻyishi mumkin — buni faqat tashqi langar aniqlaydi
   (masalan, har kuni oxirgi xeshni Telegram kanaliga yoki boshqa joyga yozish). Kerakmi va qayerga?
2. **Platforma holati maʼlumoti** — zaxira nusxa, tiklash sinovi va monitoring Railway’da qayerdan olinadi (Railway API kaliti / alohida
   monitoring xizmati)? Hozir ilovada bunday maʼlumot yoʻq.
3. **Audit 3 yildan keyin** — eski yozuvlar arxivga koʻchiriladimi yoki abadiy qoladi? (Hozir hech narsa oʻchirilmaydi.)
4. **Eʼlon/texnik ishlar SMS** — SMS provayderi (SA4-3, pullik) ulanmaguncha faqat ERP banneri va Telegram.
5. **Hujjat matnlari** (ommaviy oferta, maxfiylik siyosati) — yurist tasdiqlagan matn kerak.
