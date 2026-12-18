# KOʻCH — koʻchish ustasi: SmartUp / 1C / Excel’dan bir necha qadamda (batafsil reja)

> **Holat:** egasi 18.12.2026 14:28 «reja boʻyicha keyingi ishga oʻtaver» dedi (SA0 tugagan). KOʻCH-0 — 18.12 14:00 oynasida yozildi. Kod reja bilan parallel boshlanadi (PLAN → KOʻCH). Production’ga — faqat reliz tartibida (CLAUDE.md 6a), «Yangi imkoniyatlar» kaliti ortida.
> Manbalar: PLAN.md (KOʻCH, BQ1, SA0), SPEC 11 (import), mavjud kod: mahsulot import ustasi (`/api/products/import/*`), mijoz/taʼminotchi import ustasi (`/api/counterparties/import/*`), «SmartUp dan koʻchirish» (`/api/opening-import/*`, BQ1), Boshlangʻich qoldiq (BQ) hujjatlari.
> Rasmlar: `design/v2-koch/` (1–4).

---

## 1. Oddiy tilda: nima boʻladi

**Hozir:** yangi kompaniya 100+ ga oʻtishi uchun **4 ta alohida sahifada** ishlash kerak: Mahsulotlar → «Import», Mijozlar → «Import», Taʼminotchilar → «Import», Boshlangʻich qoldiq → «SmartUp dan koʻchirish». Tartibni bilmasa (masalan, avval qoldiqni yuklasa) — «mahsulot topilmadi» xatolari chiqadi va nima qilishni tushunmaydi. Oxirida «hammasi toʻgʻri koʻchdimi?» degan savolga javob beradigan joy yoʻq.

**KOʻCH dan keyin — bitta sahifa «Koʻchish ustasi»** (Sozlamalar → Koʻchish ustasi), 5 qadam:
1. **Manba:** SmartUp / 1C / Excel (100+ shabloni). Koʻchirish sanasi (boshlangʻich qoldiq sanasi) — bitta, hammasi uchun.
2. **Fayllar:** bitta yoki bir nechta fayl tashlanadi. Dastur har varaqni oʻzi taniydi (mahsulotlar, mijozlar, taʼminotchilar, tovar qoldigʻi, mijozlar qarzi, taʼminotchilar qarzi, kassa/bank) va ustunlarni moslaydi; moslanmagan ustunni foydalanuvchi qoʻlda tanlaydi (bir marta — keyingi safar eslab qoladi).
3. **Tekshirish:** har boʻlim boʻyicha karta — «yangi / allaqachon bor / xato» va jami (dona, summa). Xatolar oddiy tilda: dublikat, MXIK yoʻq, nomaʼlum birlik, manfiy qoldiq, muddati oʻtgan, katalogda yoʻq mahsulot, nomaʼlum mijoz. **Xatoli qatorlar Excel’da qaytariladi** (asl ustunlar + «Xato» ustuni) — tuzatib, qayta yuklanadi.
   - Qoldiq faylida katalogda yoʻq mahsulot boʻlsa — **«Yetishmayotgan mahsulotlar» fayli** (nom, shtrix-kod, kod oldindan toʻldirilgan; MXIK, ishlab chiqaruvchi kabi majburiy maydonlar boʻsh) — toʻldirib, 2-qadamga qaytariladi.
4. **Qoʻllash:** toʻgʻri tartibda — mahsulotlar → mijozlar → taʼminotchilar → boshlangʻich qoldiq qoralamalari (tovar, qarz, kassa). Tanlov: «Qoralama sifatida» (tekshirib, keyin oʻtkazish) yoki «Hammasini oʻtkazish». **Qayta ishga tushirilsa — takror yaratmaydi** (mavjud mahsulot/mijoz topiladi, qoralamalar oʻrniga yoziladi).
5. **Yakuniy solishtirish:** manba fayldagi jami ↔ dasturdagi jami: har ombor boʻyicha qoldiq (dona, tannarx summasi), har filial boʻyicha mijozlar qarzi, taʼminotchilar qarzi, kassa. Farq boʻlsa — qizil, qaysi qatorlardan kelgani bilan. Natija Excel’ga yuklab olinadi va «Koʻchirishlar tarixi»da saqlanadi.

**Oʻzgarmaydi:** mavjud import sahifalari (Mahsulotlar, Mijozlar, Taʼminotchilar, BQ) joyida ishlayveradi. Usta ular ustidan yozilgan «yoʻlboshchi»: yangi biznes qoidasi yoʻq, tekshiruvlar oʻsha-oʻsha.

---

## 2. Texnik yechim

### 2.1 Asos — mavjud kod (qaytadan yozilmaydi)

| Qism | Mavjud | KOʻCH da |
|---|---|---|
| Fayl oʻqish (.xlsx/.csv, varaqlar) | `ProductImport.read` (import ustasi) | umumiy oʻquvchi sifatida ishlatiladi |
| Mahsulot qatorlarini tekshirish/yaratish | `ProductImport.check(rows, apply)` | oʻzgarmaydi; usta chaqiradi |
| Mijoz/taʼminotchi | `CounterpartyImport.check(…, apply)` | oʻzgarmaydi |
| Qoldiq, qarz, kassa (SmartUp sarlavhalari, ikki qatorli sarlavha, Дт/Кт) | `OpeningImportSheets` + `OpeningImports` (BQ1) | 1C sinonimlari qoʻshiladi; «katalogda yoʻq» qatorlari alohida roʻyxat |
| Moslashtirish profili | `import_profile` (tur boʻyicha) | turlar: `koch.products`, `koch.clients`, … |
| Kalit | `Feature.NEW_FEATURES` | sahifa va API shu kalit ortida |

### 2.2 Yangi qismlar

**Backend — `integration.migration` (yangi paket, `integration` moduli ichida):**
- `MigrationSheets` — varaq turini aniqlash (sarlavhalar boʻyicha ball: mahsulot / mijoz / taʼminotchi / tovar / mijoz qarzi / YB qarzi / kassa). Sof Java, birlik testlar bilan.
- `Migrations` — orkestr: `preview(files, source, date)` → boʻlimlar natijasi; `apply(runId, mode)` → tartib bilan mavjud servislarni chaqiradi; `reconcile(runId)` → solishtirish.
- `MigrationController` — `/api/migration/*`:
  - `POST /api/migration/runs` (multipart: fayllar, `source` = SMARTUP | ONE_C | TEMPLATE, `date`) → `runId` + tekshirish natijasi (hech narsa yaratilmaydi).
  - `PUT /api/migration/runs/{id}/mapping` — qoʻlda ustun moslash (varaq → maydon → ustun), qayta tekshirish.
  - `GET /api/migration/runs/{id}/errors.xlsx` — xatoli qatorlar (asl ustunlar + «Xato»).
  - `GET /api/migration/runs/{id}/missing-products.xlsx` — yetishmayotgan mahsulotlar (mahsulot shabloni ustunlarida).
  - `POST /api/migration/runs/{id}/apply?mode=DRAFT|POST` — qoʻllash.
  - `GET /api/migration/runs/{id}/reconcile` (+ `.xlsx`) — solishtirish.
  - `GET /api/migration/runs` — koʻchirishlar tarixi.
  - `GET /api/migration/template` — bitta fayl, 7 varaq (100+ shabloni).
- Ruxsat: `migration.run` (yangi; standart — Direktor va Bosh administrator). Qoʻllashda qoʻshimcha mavjud ruxsatlar ham tekshiriladi (`products.create`, `clients.create`, `suppliers.create`, `opening.create`, oʻtkazishda `opening.post`). Filial — `Actor.canAccessBranch`.

**Baza (Flyway, yangi migratsiya; mavjudlari oʻzgarmaydi):**
- `migration_run` — id, kompaniya sxemasida (SA0), `source`, `opening_date`, `status` (CHECKED / APPLIED / POSTED / FAILED), fayllar roʻyxati (nom, hajm, SHA-256), `summary` (jsonb — boʻlimlar jami), `created_by`, `created_at`, `applied_at`.
- `migration_run_doc` — run → yaratilgan BQ hujjatlari (tur, id) — solishtirish va takror ishga tushirish uchun.
- Fayl matni bazada saqlanmaydi (faqat xesh va jami) — maxfiylik; tekshirish natijasi sessiya davomida xotirada/vaqtinchalik jadvalda (≤ 2 soat).
- Ruxsat qatori `migration.run` + rollarga biriktirish.

**Frontend — `features/migration/`, sahifa `/settings/migration`:**
- 5 qadamli usta (rasm 1–4), mavjud `import-wizard` komponentlaridan ustun moslash qismi qayta ishlatiladi.
- Boʻsh / yuklanish / xato / ruxsat yoʻq holatlari; uch tilda (`messages/*/migration.json`).
- Menyu: Sozlamalar → «Koʻchish ustasi» (faqat `new_features` yoqilgan va `migration.run` bor boʻlsa). BQ sahifasidagi «SmartUp dan koʻchirish» tugmasi joyida qoladi.

### 2.3 Qoʻllash tartibi va tranzaksiya

1. Mahsulotlar (`ProductImport.check(apply=true)`) — mavjud (kod / shtrix-kod / nom+ishlab chiqaruvchi) topilsa **tegilmaydi**, «allaqachon bor» deb sanaladi.
2. Mijozlar, taʼminotchilar (`CounterpartyImport.check(apply=true)`) — STIR yoki nom boʻyicha mavjud boʻlsa tegilmaydi.
3. BQ qoralamalari (`OpeningImports.apply`) — mavjud qoralama oʻrniga yoziladi; oʻtkazilgan BQ boʻlsa — xato (mavjud qoida).
4. `mode=POST` boʻlsa — mavjud post logikasi (qoldiq + jurnal + qarz + audit).

Xatoli qatorlar: mahsulot va kontragentlarda — oʻtkazib yuboriladi (mavjud import ustasi qoidasi); qoldiq, qarz va kassada — **xato qolsa qoʻllash yopiq** (mavjud BQ1 qoidasi: xato bilan BQ yaratilmaydi). Hammasi **bitta tranzaksiyada**: yozish paytida kutilmagan xato chiqsa — hech narsa yozilmaydi (mahsulot ham, mijoz ham). Katta fayl uchun chegara: 20 000 mahsulot, 20 000 kontragent, 50 000 qoldiq qatori (oshsa — boʻlib yuklash taklif qilinadi). Audit: `migration.apply` (run id, boʻlimlar jami).

**Takror ishga tushirish (idempotentlik):** 1–2-qadam mavjudni topadi; 3-qadam qoralamani almashtiradi; bir xil fayl xeshi bilan `POSTED` run boʻlsa — «bu fayl allaqachon koʻchirilgan (sana, kim)» ogohlantirishi.

### 2.4 Solishtirish (5-qadam)

| Boʻlim | Manba (fayl) | Dastur | Kalit |
|---|---|---|---|
| Tovar | qator yigʻindisi: dona, soni × tannarx | BQ hujjatlari (qoralama) yoki ombor qoldigʻi (oʻtkazilgan) | ombor |
| Mijozlar qarzi | Σ summa (avans — manfiy) | `party_doc_balance` / BQ qoralamasi | filial |
| YB qarzi | shunday | shunday | filial |
| Kassa va bank | Σ summa | kassa/bank qoldigʻi | filial × hisob |

Farq 0,00 boʻlmasa — sabab qatorlari koʻrsatiladi (masalan, faylda faqat jami summa bor qatorlarda tannarx «jami ÷ soni» bilan yaxlitlangan — tiyinlik farq; yoki qoralamada qoʻlda oʻzgartirilgan qator). Pul — `BigDecimal`, HALF_UP; miqdor — butun son.

### 2.5 1C (SmartUp’dan keyin)

1C «Оборотно-сальдовая ведомость» (41, 60, 62, 50/51 schyotlar) va «Остатки товаров» hisobotlari uchun sarlavha sinonimlari: «Номенклатура», «Ед. изм.», «Количество», «Сальдо на конец периода», «Дебет», «Кредит», «Контрагент», «ИНН», «Склад», «Серия», «Годен до»… — `OpeningImportSheets.SYNONYMS` ga qoʻshiladi, birlik testlari bilan. Egasidan haqiqiy 1C/SmartUp eksport fayli boʻlsa — sinonimlar shu fayl bilan tekshiriladi (fayl repoga saqlanmaydi).

---

## 3. Bosqichlar (har biri bitta oynaga sigʻadi)

| № | Nima | Tekshiruv |
|---|---|---|
| KOʻCH-0 | Shu reja + rasmlar | egasi koʻradi |
| KOʻCH-1 | Frontend usta qobigʻi (5 qadam, kalit ortida), mavjud API’lar bilan: fayl → varaq turini brauzerda aniqlash → mavjud tekshiruv endpointlari; uch til | unit (varaq turini aniqlash), typecheck, lint, build |
| KOʻCH-2 | Backend `migration_run`, `migration.run` ruxsati, `MigrationSheets` (varaq turi), `POST /runs` (preview) | birlik + IT (ruxsat, filial, SA0 izolyatsiya) |
| KOʻCH-3 | `apply` — bitta tranzaksiya, tartib, idempotentlik, audit | IT: toʻliq koʻchirish, takror, xato → hech narsa yozilmaydi, parallel ikki apply |
| KOʻCH-4 | Xatolar Excel’i, yetishmayotgan mahsulotlar fayli, 7 varaqli shablon | birlik + IT |
| KOʻCH-5 | Solishtirish + tarix + 1C sinonimlari | IT (manba = dastur), birlik (1C sarlavhalari) |
| KOʻCH-6 | E2E (shablon → tekshirish → qoralama → oʻtkazish → solishtirish), rasmlar, qisqa qoʻllanma | e2e, skrinshot |

---

## 4. Testlar

- **Birlik:** varaq turini aniqlash (SmartUp, 1C, 100+ shabloni, aralash fayl, nomaʼlum varaq), 1C sinonimlari, solishtirish arifmetikasi (BigDecimal), xato Excel’i ustunlari.
- **Integratsion (Testcontainers):** toʻliq koʻchirish (mahsulot + mijoz + YB + tovar + qarz + kassa) → solishtirish farqi 0; xato boʻlsa hech narsa yozilmaydi; takror qoʻllash dublikat yaratmaydi; ikki parallel `apply` — bittasi muvaffaqiyatli, ikkinchisi aniq xato; ruxsatsiz — 403; boshqa filial — topilmadi; ikki kompaniya (SA0) — bir-birining runini koʻrmaydi.
- **E2E:** usta qadamlari va holatlari (boʻsh, xato, ruxsat yoʻq).

---

## 5. Xavflar va choralar

| Xavf | Chora |
|---|---|
| Katta fayl — sekin, xotira | chegaralar (2.3), oqimli oʻqish, tekshirish natijasi sahifalab |
| Notoʻgʻri moslangan ustun → notoʻgʻri qoldiq | «Hammasini oʻtkazish» oldidan majburiy oldindan koʻrish + solishtirish; standart rejim — qoralama |
| Ikki marta koʻchirish | fayl xeshi, mavjudni topish, qoralamani almashtirish |
| Ishlab turgan kompaniyada adashib ishlatish | oʻtkazilgan BQ boʻlsa apply xato (mavjud qoida); usta asosan yangi kompaniya uchun |
| Production maʼlumotiga taʼsir | kalit standart oʻchiq; reliz tartibida; mavjud sahifalar oʻzgarmaydi |

---

## 6. Egasiga savollar (oddiy tilda)

1. **Katalogda yoʻq mahsulot:** qoldiq faylida boʻlib, mahsulotlar roʻyxatida yoʻq mahsulotni dastur oʻzi yaratsinmi? Mahsulot kartasida MXIK, ishlab chiqaruvchi, toifa majburiy — SmartUp qoldiq hisobotida ular yoʻq. **Taklif (standart):** oʻzi yaratmaydi; «Yetishmayotgan mahsulotlar» faylini beradi (nom va shtrix-kod toʻldirilgan) — toʻldirib qayta yuklanadi.
2. **Mavjud mahsulot/mijoz topilsa:** tegmaslik (taklif) yoki fayldagi maʼlumot bilan yangilash?
3. **Sotuv narxlari:** SmartUp’dagi sotuv narxlari ham koʻchsinmi (narx oʻrnatish hujjati qoralamasi sifatida)? Taklif: KOʻCH ning 2-navbati, alohida «ha» bilan.
4. **Kim ishlata oladi:** Direktor va Bosh administrator (taklif). Yana kimgadir kerakmi?
5. **Haqiqiy fayllar:** SmartUp (va 1C) dan bitta haqiqiy eksport (qoldiq, qarz, mahsulotlar) yubora olasizmi? Faqat sinonimlarni tekshirish uchun, repoga saqlanmaydi.

---

## 7. Rasmlar (`design/v2-koch/`)

1. `koch-1-manba.png` — 1–2-qadam: manba, sana, fayllar; varaqlar avtomatik tanilgan.
2. `koch-2-tekshirish.png` — 3-qadam: boʻlim kartalari, xatolar jadvali, «Xatolarni Excel qilib yuklab olish», «Yetishmayotgan mahsulotlar».
3. `koch-3-qollash.png` — 4-qadam: tartib, rejim (qoralama / oʻtkazish), tasdiq oynasi.
4. `koch-4-solishtirish.png` — 5-qadam: manba ↔ dastur, farqlar.

Manba HTML: `design/v2-koch/koch.html` (ERP dizayn tokenlari, oʻzbek lotin; namuna maʼlumot oʻylab topilgan).
