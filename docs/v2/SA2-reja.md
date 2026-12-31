# SA2 — Kompaniyalar roʻyxati, kartasi, «Yangi kompaniya» ustasi, tarif/modul/limitlar (reja, 22.12.2026, sessiya qarori)

Manba: `design/superadmin/Kompaniyalar.dc.html` (2-bosqich), `Kompaniya kartasi*.dc.html` (3, 3b, 3c), `Yangi kompaniya ustasi.dc.html` (4),
`Tariflar va modullar.dc.html` (5), `Qoidalar.dc.html` («Tariflar va limitlar», «Sinov», «Ruxsatlar matritsasi»).
Hozirgi holat (SA0-5/KS1–KS3): `platform.company` (nomi, STIR, soha, holat TRIAL/ACTIVE/SUSPENDED), `/api/platform/companies` (roʻyxat, yaratish,
toʻxtatish, karta, modullar, atama), `/admin` sahifalari (oddiy roʻyxat/karta).

## Qarorlar (kichik, sessiya qabul qildi — hisobotda)
- **Tarif** — `platform.tariff` jadvali (Start 750 000,00 / Biznes 1 200 000,00 / Korporativ 2 500 000,00 soʻm/oy; limitlar 1/10/1, 3/25/3, 10/100/10;
  oshish narxi: filial +250 000,00, foydalanuvchi +150 000,00 soʻm/oy). Narx `NUMERIC(18,2)`. Tarifni tahrirlash (30 kun oldin eʼlon) — SA3 (billing) bilan.
- **Tarif modullari** — dizayndagi «Katalog, Ombor, Kirim, …» bizda umumiy yadro (doim bor). Tarif faqat haqiqiy `CompanyModule` kalitlarini cheklaydi:
  Start — `mod_batch_expiry`, `mod_pharma`, `mod_fractional_qty`, `mod_tara` (markirovka va haydovchi ilovasi yoʻq); Biznes va Korporativ — hammasi.
  Qoʻshimcha modullar (1C, API) — INT bosqichida (hali qurilmagan).
- **Limitlar majburlash:** omborlar — qatʼiy (limitdan ortiq ombor yaratib boʻlmaydi); filial va foydalanuvchi — ruxsat, lekin «oshgan» belgisi
  (oshish toʻlovi SA3 hisob-fakturasida). Tarifda yoʻq modulni yoqib boʻlmaydi (`module.notInTariff`).
- **Sinov:** `trial_ends_at` — yaratishda 14 kun (ustada 14–30), uzaytirish jami ≤ 30 kun (`companies.trial` — Egasi, Sotuv). Avto-toʻxtatish — SA3.
- **STIR qidiruvi** (soliq bazasi) — tashqi manba, kalit/shartnoma kerak (INT, egasi). Hozircha STIR qoʻlda; bir STIR bilan ikkinchi kompaniya — yoʻq (UNIQUE).
- 1-kompaniya (`public`) — Korporativ, ACTIVE (pilot mijozi), sinovsiz.

## Bosqichlar
- **SA2-1 backend:** P9 — `platform.tariff` (+ uchta tarif), `company.tariff_id` (NOT NULL, mavjudlari → Korporativ), `trial_ends_at`, STIR UNIQUE;
  `GET /api/platform/tariffs`; roʻyxat/karta: tarif, filiallar/foydalanuvchilar/omborlar soni va limitdan oshish; `PUT …/{id}/tariff` (sabab, `companies.tariff`;
  yangi tarifda yoʻq yoqilgan modul — oʻchiriladi va javobda aytiladi); `POST …/{id}/trial` (kun, jami ≤ 30, `companies.trial`); modul yoqishda tarif tekshiruvi;
  yaratishda tarif + sinov kuni. IT: `PlatformCompanyIT`.
- **SA2-2 ERP’da limit:** ombor yaratishda tarif limiti (`warehouse.tariffLimit`), filial/foydalanuvchi — ogohlantirish (`/api/me` da `limits`), IT.
- **SA2-3 UI roʻyxat:** `/admin/companies` dizayn boʻyicha — qidiruv (nomi/STIR), filtrlar (holat, tarif, soha), ustunlar, holat belgilari, limit oshgan, Excelga eksport,
  boʻsh/yuklanish/xato holatlari; 3 til; vitest.
- **SA2-4 UI karta:** sarlavha (holat, tarif, sinov), «Umumiy» (rekvizitlar, limitlar, modullar tarif bilan), tarifni oʻzgartirish va sinovni uzaytirish modallari (sabab).
- **SA2-5 UI usta:** 4 qadam (Kompaniya → Soha va tarif → Administrator → Xulosa), farmatsevtika + Start ogohlantirishi, taxminiy oylik narx, oferta belgisi;
  natija ekrani (login + vaqtinchalik parol, bir marta).

## Holat
- 22.12 14:00 oyna: **SA2-1 ✅** (P9 `platform.tariff` + `company.tariff_id`/`trial_ends_at`; `/api/platform/tariffs`, `PUT …/{id}/tariff`, `POST …/{id}/trial`;
  roʻyxatda tarif, sinov tugashi, faol filial/ombor soni; tarifda yoʻq modul — 409 `module.notInTariff`; STIR takrorlanmaydi; `PlatformCompanyIT`).
  **SA2-2 (ombor qismi)** V185 `company.max_warehouses` (yaratishda va tarif oʻzgarganda platforma yozadi; NULL — cheklovsiz, 1-kompaniya),
  `Warehouses.create` qatʼiy tekshiradi (kompaniya qatori qulflanadi; `warehouse.tariffLimit`). Filial/foydalanuvchi limitidan oshish — faqat belgi (SA3 toʻlovi).
  **UI:** roʻyxatda Tarif/Filiallar ustunlari va «Sinov · sana gacha»; kartada «Tarif va limitlar», tarifni oʻzgartirish va sinovni uzaytirish modallari,
  modullar kartasida «tarifga kirmaydi». **SA2-2 ERP ogohlantirishi ✅ (22.12 17:35)** — `/api/me` oʻrniga alohida `GET /api/company/limits` (company.view/edit, branches.edit, staff.edit): faol filial / faol xodim / faol ombor soni + tarif limiti (`platform.tariff` dan, ombor — `company.max_warehouses`); ombor limiti yozilmagan kompaniya (1-kompaniya) — cheklovsiz; `exceeded` = filial yoki foydalanuvchi oshgan (`CompanyIT.tariffLimitsWarnWhenExceeded`). UI: «Kompaniya» sahifasida «Tarif va limitlar» kartasi, Filiallar va Xodimlar sahifasi tepasida ogohlantirish (toʻldi — maʼlumot, oshdi — ogohlantirish; yaratish taqiqlanmaydi). **SA2-3 ✅ (22.12 18:00)** — `/admin/companies`: qidiruv (nomi/STIR), holat/tarif/soha filtrlari, «N / M ta kompaniya», «topilmadi» holati, `GET /api/platform/companies/export` (.xlsx, xuddi shu filtrlar, `platform.companiesExport` auditi; `PlatformCompanyIT`), vitest `company-filter.test.ts`. Qolgan: SA2-4 karta tekshiruvi (dizayn bilan solishtirish), SA2-5 usta (4 qadam).
