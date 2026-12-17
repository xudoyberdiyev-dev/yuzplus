# SA0 — bitta dasturda bir nechta kompaniya va «100+ ID» (batafsil reja)

> **Holat:** egasi 17.12.2026 11:36 «boshla» dedi. SA0-1 — 17.12 14:00 oynasida (4-boʻlim oxiri). Production oʻzgarishi — faqat relizda (27.12 / 10.01).
> Tayyorlandi: 17.12.2026 06:00 oynasi. Manbalar: PLAN.md (SA, KS, KOʻCH/V2Q, HT, AG, B2B, 16.12 20:03 va 23:31 qarorlari), SPEC 2, 11, 12, 13, CLAUDE.md 6a (reliz tartibi), kodni tekshirish (161 jadval, 155 migratsiya).
> Rasmlar: `design/v2-sa0/` (1–4, oddiy tilda «oldin/keyin»).

---

## 1. Oddiy tilda: nima boʻladi

**Hozir:** 100+ — bitta kompaniya uchun. Ikkinchi kompaniyaga berish uchun dasturni toʻliq nusxalab, alohida server va baza ochish kerak (har biriga alohida yangilash, alohida zaxira, alohida pul).

**SA0 dan keyin:**
1. **Bitta dastur — koʻp kompaniya.** Har kompaniya maʼlumoti bazada oʻzining alohida «xonasi»da turadi. Bir kompaniya xodimi boshqasining hech narsasini koʻrmaydi — buni dastur ham, baza ham (ikki qavat himoya) taʼminlaydi.
2. **«100+ ID» — yagona login.** Bir odam bitta login/parol bilan kiradi. Bitta kompaniyada ishlasa — hozirgidek toʻgʻri oʻz ishiga tushadi. Ikki va undan ortiq kompaniyada ishlasa (masalan, buxgalter yoki egasining oʻzi) — kirgandan keyin kompaniyani tanlaydi va yuqori paneldan almashtira oladi. Keyinchalik 100+ Agent ilovasi va mijozlar boti ham shu login va kompaniyalardan foydalanadi.
3. **Super admin paneli (minimal).** Faqat egasi (va u bergan platforma xodimlari) uchun alohida sahifa: kompaniyalar roʻyxati, yangi kompaniya qoʻshish (nomi, STIR, **soha**, direktor), kompaniyani toʻxtatish/qayta yoqish. Super admin kompaniya ichidagi savdo, qarz, mijoz maʼlumotini KOʻRMAYDI — faqat umumiy holat (xodimlar soni, filiallar, oxirgi faollik).
4. **Hozirgi kompaniya maʼlumoti joyida qoladi.** Hech bir jadval koʻchirilmaydi, hech bir qator oʻzgartirilmaydi — u shunchaki «1-kompaniya» deb roʻyxatga yoziladi. Xodimlar hozirgi login/parol bilan kiraveradi, ekranlar oʻzgarmaydi.
5. **Tarif va toʻlov — keyinroq** (SA3). SA0 da kompaniya holati faqat «Sinov / Faol / Toʻxtatilgan».

---

## 2. Texnik yechim (tanlov va sababi)

### 2.1 Ikki yoʻl solishtirildi

| | A) Har kompaniyaga alohida sxema (TAVSIYA) | B) Barcha jadvallarga `company_id` |
|---|---|---|
| Kod oʻzgarishi | Soʻrovlar oʻzgarmaydi: ulanish ochilganda «qaysi kompaniya xonasi» (`search_path`) oʻrnatiladi | 107 ta filialsiz jadvalga ustun + **176 ta fayldagi** SQL/jOOQ soʻrovlarining har biriga filtr |
| Aralashib ketish xavfi | Past: unutilgan filtr degan narsa yoʻq; kontekst boʻlmasa ulanish «boʻsh xona»ga tushadi va xato beradi | Yuqori: bitta unutilgan `WHERE company_id` — boshqa kompaniya maʼlumoti koʻrinadi |
| Noyob qiymatlar (filial kodi TSH, STIR, mahsulot kodi, hujjat raqami) | Avtomatik kompaniya ichida noyob | Har UNIQUE cheklovni `(company_id, …)` ga qayta qurish |
| Mavjud maʼlumot | Joyida qoladi (`public` sxemasi = 1-kompaniya) | 161 jadvalga ustun qoʻshish va toʻldirish |
| Kompaniyani alohida zaxiralash / oʻchirish / eksport | Oson (`pg_dump -n`, `DROP SCHEMA`) | Qiyin |
| Kamchiligi | Har relizda migratsiya har kompaniyada bir marta ishlaydi (10–50 kompaniyada sekundlar–daqiqalar); fon ishlari kompaniyalar boʻyicha aylanadi | Hisobotlar barcha kompaniyalar boʻyicha bitta soʻrov bilan (bizga kerak emas) |

**Mahalliy tekshiruv (17.12.2026, PostgreSQL 16, kod oʻzgarmadi):** mavjud V1…V156 avval `public` ga, keyin pg_trgm `ext` ga oʻtkazilib, yangi `c_0002` sxemasiga (`search_path = c_0002, ext`) **xatosiz** qoʻllandi — ikkala sxemada 162 jadval, 58 funksiya/trigger funksiyasi; `similarity()` `ext` dan ishladi; `yz_c0002` roli bilan `public.product` → `permission denied`; `search_path = sa0_none` → «relation does not exist» (fail-closed); yoʻq sxema `search_path` da jim oʻtkazib yuborildi (1-reliz orqaga mosligi). Yaʼni A yoʻli mavjud migratsiyalarni oʻzgartirmasdan ishlaydi.

**Tavsiya: A.** Mijozlar soni oʻnlab (minglab emas) boʻladi, xavfsizlik va mavjud maʼlumotni tegmaslik birinchi oʻrinda. (Egasiga 1-savol — oddiy tilda.)

### 2.2 Bazaning tuzilishi (A yoʻli)

```
yuzplus (PostgreSQL)
├── platform            ← UMUMIY: kompaniyalar roʻyxati, 100+ ID hisoblar, aʼzoliklar, sessiyalar,
│                          mobil token va Telegram yoʻnaltirish, super admin, platforma auditi
├── ext                 ← kengaytmalar (pg_trgm) — hamma kompaniya ishlatadi, jadval yoʻq
├── public  = 1-kompaniya (hozirgi production, 161 jadval) — JOYIDA QOLADI
├── c_0002  = 2-kompaniya (V1…V156… hammasi yangidan, boʻsh)
└── c_0003  = 3-kompaniya …
```

- Har soʻrov ulanishida: `SET search_path = <kompaniya sxemasi>, ext`. Kompaniya aniqlanmagan boʻlsa — `search_path = sa0_none` (boʻsh sxema) → har qanday jadvalga murojaat **xato beradi** (fail-closed), hech qachon 1-kompaniyaga tushib qolmaydi.
- **Ikkinchi qavat (baza darajasida):** har kompaniyaga alohida baza roli (`yz_c0002` …), unga faqat oʻz sxemasi + `ext` ga ruxsat; ulanishda `SET ROLE`. Kodda xato boʻlsa ham baza boshqa kompaniya jadvalini bermaydi.
- `platform` jadvallariga faqat `platform.` prefiksi bilan murojaat qilinadi (alohida servis sinfi).
- Hujjat raqamlari (`document_sequence`) har sxemada alohida — `BY-TSH-000355` ikki kompaniyada boʻlishi normal.
- Fayllar (rasm, PDF, chat fayllari) bazada (`bytea`) — sxema bilan birga ajraladi.
- 1-kompaniyani keyinroq `public` → `c_0001` ga **nomini oʻzgartirish** (bir buyruq, bir zumda, orqaga qaytariladi) — ixtiyoriy, alohida tasdiq bilan, SA0 ga kirmaydi.

### 2.3 Yangi jadvallar (`platform` sxemasi)

| Jadval | Maqsad |
|---|---|
| `platform.company` | id, nomi, STIR (ixtiyoriy), **soha** (`PHARMA`, `FMCG`, `HOUSEHOLD`, `BUILDING`, `OTHER` — KS2), sxema nomi, holat (`TRIAL/ACTIVE/SUSPENDED`), yaratilgan sana, kim yaratgan. Tarif/limit ustunlari — SA3 da |
| `platform.account` | **100+ ID**: login (global noyob), telefon (noyob, ixtiyoriy hozircha), parol xeshi, «parolni almashtirish majburiy», holat, xato urinishlar, oxirgi kirish. 2FA maydonlari (super admin uchun majburiy) |
| `platform.membership` | hisob × kompaniya × `employee_id` (kompaniya ichidagi xodim), holat, oxirgi foydalanilgan vaqt (kompaniya tanlashda birinchi chiqadi) |
| `platform.platform_admin` | qaysi hisob super admin, roli (SA1 da 4 rol; SA0 da faqat «Egasi»), TOTP siri (shifrlangan) |
| `platform.platform_audit` | super admin amallari (faqat qoʻshiladigan) |
| `platform.device_route` | haydovchi (keyin agent) mobil tokeni xeshi → kompaniya (token boʻyicha qaysi xonaga kirishni bilish) |
| `platform.telegram_route` | Telegram chat → kompaniya + xodim (bitta bot hamma kompaniyaga xizmat qiladi) |
| `platform.spring_session*` | sessiyalar umumiy joyda (bir martalik qayta kirish — 5-boʻlim) |
| `platform.flyway_history` | platforma migratsiyalari tarixi (kompaniyalarniki — har sxemada oʻzida) |

Kompaniya sxemasida qoʻshiladi (yangi V-migratsiyalar, mavjudlari OʻZGARMAYDI):
- `employee.account_id` (NULL boʻlishi mumkin → eski kod ishlayveradi).
- `company_feature` (kalit, yoqilgan, kim, qachon) — «Yangi imkoniyatlar» kaliti va keyingi modul kalitlari (KS1).

### 2.4 Migratsiyalar roʻyxati (taxminiy raqamlar)

Kompaniya sxemalari (`db/migration`, har kompaniyada ishlaydi; mavjud V1…V156 tegilmaydi):
- **V157__company_feature.sql** — `company_feature` jadvali, `new_features` kaliti oʻchiq holda.
- **V158__employee_account_link.sql** — `employee.account_id BIGINT NULL` + indeks (FK yoʻq — boshqa sxemaga).

Platforma (`db/platform`, yangi papka, alohida Flyway, bir marta ishlaydi):
- **P1__ext_schema.sql** — `ext` sxemasi, `ALTER EXTENSION pg_trgm SET SCHEMA ext`, `ALTER DATABASE … SET search_path = public, ext` (eski kod ham ishlayveradi).
- **P2__platform_core.sql** — `company`, `account`, `membership`, `platform_admin`, `platform_audit`.
- **P3__routes.sql** — `device_route`, `telegram_route`, sessiya jadvallari.
- **P4__register_company_1.java** (Flyway Java migratsiya) — `public` sxemasini «1-kompaniya» deb yozadi (nomi `company` jadvalidan, soha `PHARMA`), har xodimdan `account` (login, parol xeshi, telefon aynan koʻchiriladi) + `membership`, `employee.account_id` toʻldiradi, mavjud mobil token va Telegram bogʻlanishlaridan yoʻnaltirish qatorlari. Takror ishlatilsa ham xavfsiz (idempotent).
- **P5__company_roles.sql** — har kompaniyaga baza roli (`yz_public` 1-kompaniya uchun) va ruxsatlar.

Tartib (har ishga tushganda): avval `platform`, keyin `platform.company` dagi har faol sxema uchun `db/migration` (Spring Boot’ning avtomatik Flyway’i oʻrniga oʻzimizning ishga tushiruvchi; bitta kompaniyada xato boʻlsa — dastur ishga tushmaydi, qolganlar yarim qolmaydi).

### 2.5 Servislar va kod (nima oʻzgaradi)

| Joy | Oʻzgarish |
|---|---|
| `shared/tenant` (yangi) | `TenantContext` (joriy kompaniya), `TenantDataSource` (ulanishda `SET search_path` + `SET ROLE`, qaytarishda `RESET ALL`), fail-closed, `TenantTaskDecorator` (fon/async oqimlarga kontekst uzatish), `Tenants.forEachActive(…)` |
| `identity/security` | Login → `account`; aʼzolik boʻyicha kompaniya; sessiyada `accountId + companyId + employeeId`; kompaniya almashtirish = yangi sessiya (eski bekor); xodim kompaniyada bloklansa — faqat oʻsha kompaniyaga kira olmaydi; hisob bloklansa — hech qayerga |
| `Actor.allBranches` | Oʻzgarmaydi — «barcha filiallar» endi avtomatik «oʻz kompaniyamning barcha filiallari» (boshqa sxemadagi filiallar koʻrinmaydi) |
| `MobileTokenFilter` | Token xeshi → `device_route` → kompaniya → keyin hozirgidek |
| Telegram webhook | `chat_id` → `telegram_route` → kompaniya; ulash kodi ham platformada |
| 10 ta `@Scheduled` ish (eslatmalar, kunlik hisobot, navbat, SSE …) | Har biri `Tenants.forEachActive` ichida; bitta kompaniyadagi xato boshqasini toʻxtatmaydi |
| SSE bildirishnomalar | Kanal kaliti `kompaniya + xodim` |
| `identity/setup` (sozlash ustasi) | Yangi kompaniya boʻsh sxemada ochiladi → direktor birinchi kirishda hozirgi ustadan oʻtadi (kompaniya, filiallar, omborlar…) |
| `platform` moduli (yangi, Spring Modulith) | `CompanyProvisioner` (sxema yaratish → migratsiyalar → direktor xodimi + hisob + aʼzolik), super admin API (`/api/platform/**`, alohida ruxsat, 2FA), platforma auditi |
| Frontend | Kompaniya tanlash sahifasi, yuqori panelda kompaniya nomi + almashtirish (faqat ≥2 aʼzolikda), `/admin` boʻlimi (super admin: roʻyxat, karta, yangi kompaniya ustasi), `useFeature()` |

### 2.6 «Yangi imkoniyatlar» kaliti (feature flag)

- Joyi: kompaniya sxemasidagi `company_feature`, kalit `new_features`, standart — **oʻchiq**. Sozlamalar → «Yangi imkoniyatlar» (faqat Direktor; har oʻzgarish auditda).
- Backend: `Features.isOn("new_features")`; kalit ortidagi API oʻchiq boʻlsa ishlamaydi (ruxsat xatosi). Frontend: `/api/auth/me` javobida yoqilgan kalitlar → `useFeature()` bilan menyu/sahifa koʻrsatiladi yoki eski koʻrinish qoladi.
- **SA0 da nimaga ishlatiladi:** SA0 ning oʻzi 1-kompaniya xodimlariga deyarli koʻrinmaydi (kompaniya tanlash faqat 2+ kompaniyali odamda chiqadi, super admin — alohida sahifa). Kalit mexanizmi SA0-1 da quriladi, chunki 1-fazaning keyingi ishlari — KOʻCH, UI-1/2/5/6 — shu kalit ortida chiqadi. Keyin KS1 modul kalitlari ham shu jadvalda.

---

## 3. Production: 1-kompaniyani xavfsiz oʻtkazish va orqaga qaytarish

**Asosiy tamoyil:** 1-kompaniya jadvallari va qatorlari koʻchirilmaydi va oʻzgartirilmaydi. Qoʻshiladi: yangi sxemalar (`platform`, `ext`), 2 ta yangi jadval/ustun (`company_feature`, `employee.account_id`). pg_trgm kengaytmasi `ext` ga oʻtadi (indekslar oʻz-oʻzidan ishlayveradi).

**Ikki relizga boʻlib chiqariladi (orqaga moslik uchun):**
1. **1-reliz** (SA0-1): kod ulanishda `search_path = public, ext` oʻrnatadi (`ext` hali yoʻq — PostgreSQL yoʻq sxemani jim oʻtkazib yuboradi, hech narsa oʻzgarmaydi) + `company_feature`. Bu relizda kompaniya/ID hali yoʻq.
2. **2-reliz** (SA0-2…5): platforma migratsiyalari + yangi kirish. Eski (1-reliz) kod bu bazada ham ishlay oladi → kerak boʻlsa kodni orqaga qaytarish xavfsiz.

**Reliz kuni tekshiruv roʻyxati (yakshanba 21:00 dan keyin, egasi «chiqar» degach):**
1. Oldin: Railway zaxirasi + `pg_dump` (MON tartibi), 161 jadvalning qatorlar soni va nazorat yigʻindisi (`scripts/sa0/snapshot.sql`) saqlanadi.
2. Reliz: migratsiyalar (kutilgan vaqt < 1 daqiqa; sessiyalar yangi joyga oʻtgani uchun hamma **bir marta qayta kiradi** — xodimlarga oldindan aytiladi).
3. Keyin: `snapshot.sql` qayta — sonlar aynan teng; 3 rol bilan kirish (Direktor, Operator, Kassir), haydovchi ilovasi tokeni, Telegram hisobot, chop etish, bitta buyurtma zanjiri (faqat koʻrish), e2e tutun testi.
4. Muammo boʻlsa **orqaga qaytarish** (oldindan sinab qoʻyilgan `scripts/sa0/rollback.sql`): kodni 1-reliz versiyasiga qaytarish → `DROP SCHEMA platform CASCADE`, `ALTER EXTENSION pg_trgm SET SCHEMA public`, `ALTER DATABASE … RESET search_path`. 1-kompaniya maʼlumoti tegilmagani uchun hech narsa yoʻqolmaydi. Eng yomon holatda — MON da sinalgan PITR tiklash (reliz oldidagi vaqtga).
5. Rollback skripti va butun reliz oldindan **production nusxasida** (zaxiradan tiklangan vaqtinchalik baza, MON-1 usuli) mashq qilinadi.
6. **2-reliz uchun Railway env (17.12 da qoʻshildi):** `YUZPLUS_PLATFORM_OWNER_LOGIN` (egasining «100+ ID» logini), `YUZPLUS_PLATFORM_SECRET_KEY` (uzun tasodifiy satr — TOTP sirlarini shifrlaydi; yoʻqolsa 2FA qayta ulanadi), `YUZPLUS_TENANT_STRICT=true` (kontekstsiz ulanish — xato; ikkinchi kompaniyadan oldin majburiy). Hammasi faqat Railway’da, kodda/chatda yoʻq.

---

## 4. Bosqichlar (har biri bitta oynaga sigʻadi)

| № | Bosqich | Natija | Production’ga |
|---|---|---|---|
| **SA0-1** | Kompaniya konteksti va kalit | `shared/tenant` (fail-closed, TaskDecorator), ulanishda `search_path = public, ext`, 10 ta fon ishi `forEachActive` orqali (hozircha 1 kompaniya), V157 `company_feature` + Sozlamalarda «Yangi imkoniyatlar» | 1-reliz (27.12) — xodimga koʻrinmaydi |
| **SA0-2** | Platforma sxemasi | `db/platform` P1–P3, ikki darajali migratsiya ishga tushiruvchi, P4 (1-kompaniyani roʻyxatga olish, hisoblar), V158; production nusxasida mashq | 2-reliz |
| **SA0-3** | 100+ ID kirish | Login → hisob → aʼzolik; kompaniya tanlash sahifasi va almashtirish; sessiya platformada; mobil token va Telegram yoʻnaltirish; parol almashtirish va bloklash hisob darajasida | 2-reliz |
| **SA0-4** | Yangi kompaniya yaratish + izolyatsiya | `CompanyProvisioner`, kompaniya baza rollari (`SET ROLE`), **izolyatsiya testlari** (6-boʻlim) | 2-reliz |
| **SA0-5** | Super admin paneli (minimal) | `/admin`: kirish + TOTP 2FA, kompaniyalar roʻyxati, kompaniya kartasi (umumiy holat), «Yangi kompaniya» ustasi (nomi, STIR, soha, direktor), toʻxtatish/yoqish, platforma auditi; uch tilda | 2-reliz |
| **SA0-6** | Yakuniy tekshiruv | 3 kompaniya bilan yuklama sinovi, reliz/rollback mashqi, hujjatlar (DEPLOY, RAILWAY), OQ prezentatsiyasiga «Kompaniya tanlash» slaydi | 2-reliz (10.01 yoki egasi aytgan sana) |

**Holat (18.12.2026 00:00 oynasi):** SA0-1 ✅, SA0-2 ✅, SA0-3 ✅, SA0-4 ✅ (baza rollari — standart oʻchiq, `YUZPLUS_TENANT_DB_ROLES`), SA0-5 ✅ (roʻyxat, karta, audit, yangi kompaniya, toʻxtatish/yoqish), SA0-6 — yuklama sinovi ✅, hujjatlar ✅; production nusxasida mashq — reliz oldidan (bu yerdan production’ga ulanilmaydi).

### SA0-1 natijasi (17.12 14:00 oyna)
- `shared/tenant`: `Tenant` (sxema nomi faqat `public` / `c_NNNN` / `sa0_none` — SQL ga matn boʻlib tushgani uchun oq roʻyxat), `TenantContext` (ThreadLocal, `runAs/callAs/wrap`), `TenantDataSource` (asosiy Hikari hovuzi va hujjat raqamlash hovuzi oʻraladi; har ulanishda `search_path = <sxema>, ext`, fizik ulanishga bir marta — kesh; `SET` avtomatik commit rejimida), `TenantFilter` (eng birinchi filtr, Spring Session’dan oldin), `Tenants.forEachActive` (SA0-1 da roʻyxat = faqat 1-kompaniya).
- **Kontekstsiz ulanish:** `yuzplus.tenant.strict=false` (1-reliz standarti) — 1-kompaniyaga yoʻnaltiriladi, hisoblanadi va ishga tushgandan keyingi birinchi 20 holat WARN + stek bilan loglanadi (qayerda kontekst unutilgani koʻrinsin). `true` — boʻsh sxema `sa0_none` → xato (fail-closed; `TenantDataSourceIT`). **Qatʼiy rejim SA0-4 da majburiy** (ikkinchi kompaniyadan oldin): ishga tushish (Flyway, Hibernate tekshiruvi) va IT testlar uchun ikki sxemali test asosi bilan birga.
- 8 ta rejali ish `forEachActive` orqali (SystemErrors, TelegramDailyReport, OrderQueue, TripReminders, ChatReminders, Messages, ReceiptReminders, ExpectedReceiptReminders); `NotificationStream.heartbeat` — maʼlumotsiz; `HealthAlerts` — tizim darajasi (SA0-2 da platformaga). Spring Session tozalash cron’i — SA0-3 da `platform.SPRING_SESSION`.
- 7a-1 ✅ (raqamlash hovuzi oʻraladi), 7a-3 ✅ (`Orders.facetCache` kaliti), 7a-4 ✅ (`NotificationStream` kaliti kompaniya + xodim; `RateLimits` ham), 7a-5 ✅ (`TelegramApprovals`, `DirectorOverviewController` — `TenantContext.wrap`). 7a-2 (pg_notify payload’ida sxema) — **SA0-4 ga koʻchirildi**: payload formatini oʻzgartirish eski kod bilan orqaga mos emas; hozir LISTEN oqimi 1-kompaniya kontekstida.
- `search_path` / `RESET ALL` / `DISCARD ALL` / `SET ROLE` ni ilova kodida ishlatish taqiqlangan (`TenantTest` matn tekshiruvi) — kesh toʻgʻriligi uchun.
- «Yangi imkoniyatlar»: V157 `company_feature` (`new_features` = oʻchiq), `Features.isOn/require/enabledKeys`, `GET/PUT /api/settings/features` (koʻrish — settings.view, oʻzgartirish — settings.edit = Direktor; audit `settings.feature`), `/api/auth/me` → `features[]`; frontend: Sozlamalar → «Yangi imkoniyatlar» (Switch + tasdiq oynasi), `useFeature()`.
- Testlar: `TenantDataSourceIT` (2 sxema, bir xil kod; A→B→A bitta ulanishda `prepareThreshold=1` bilan; qatʼiy rejim xatosi; bekor qilingan tranzaksiya; 6 oqim × 200 parallel; fon oqimiga uzatish), `TenantTest`, `NotificationStreamTenantTest`, `RateLimitsTest.perCompany`, `FeaturesIT`, `use-feature.test.ts`.

### SA0-2 natijasi (17.12 14:00 oyna)
- `db/platform`: **P1** — `ext` sxemasi, `pg_trgm` → `ext` (yangi bazada shu yerda yaratiladi), `ALTER DATABASE … SET search_path = public, ext`; **P2** — `platform.company` (1-kompaniya = `public`, CHECK bilan), `account` (login global noyob, 2FA maydoni), `membership`, `platform_admin`, `platform_audit` (faqat qoʻshiladi — trigger); **P3** — `device_route`, `telegram_route` (bitta chat bir nechta kompaniyada).
- Ishga tushiruvchi `TenantMigrations` (Spring Boot `FlywayMigrationStrategy`): platforma (tarix `platform.flyway_history`, prefiks `P`) → 1-kompaniya (`public`, Boot sozlamalari va `LegacyMigrationGuards` callback’i bilan — 7a-10) → `platform.company` dagi qolgan sxemalar (xuddi shu sozlamalar) → `CompanyOneSync` (1-kompaniyani roʻyxatga olish, xodim → hisob/aʼzolik, faol mobil token va Telegram yoʻnaltirishlari; bitta tranzaksiya, takror xavfsiz). Bitta kompaniyada xato — dastur ishga tushmaydi.
- **V158** `employee.account_id` (NULL boʻlishi mumkin, qisman UNIQUE). `BootstrapAccount` yangi CEO dan keyin sinxronni darhol chaqiradi (7a-12).
- `Tenants.active()` endi `platform.company` dan (toʻxtatilganlarsiz, 1 daqiqa kesh, xato keshlanmaydi).
- `scripts/sa0/snapshot.sql` (161 jadval: qatorlar soni + md5; `employee.account_id` hisobga olinmaydi) va `scripts/sa0/rollback.sql` — mahalliy PG16 da: P1–P3 → snapshot → rollback → snapshot (teng) → qayta P1–P3 → snapshot (teng).
- Production nusxasida mashq — SA0-6 da (MON-1 usuli; bu yerdan production’ga ulanilmaydi).

### SA0-3a natijasi (17.12 14:00 oyna) — backend, foydalanuvchiga koʻrinmaydi
- **P4**: `platform.spring_session(_attributes)` (`spring.session.jdbc.table-name`), `platform.login_throttle` (7a-7, 7a-9). 2-reliz kuni hamma bir marta qayta kiradi.
- **V159** triggerlar (kompaniya sxemasida): xodim yaratilganda → hisob + aʼzolik (login boshqa kompaniyada band boʻlsa — `unique_violation` → «login band»), parol/holat/telefon/login oʻzgarishi → hisob va aʼzolik, mobil token → `device_route`, Telegram bogʻlash → `telegram_route`. Platforma yoʻq yoki kompaniya roʻyxatda boʻlmasa — hech narsa qilmaydi (orqaga qaytarishda 1-reliz kodi buzilmaydi).
- `PlatformDirectory`: login → kompaniya (faol aʼzolik, toʻxtatilmagan kompaniya, oxirgi foydalanilgani), mobil token xeshi → kompaniya. Kirish (`/api/auth/login`, mobil login/parol) shu kompaniyada bajariladi; sessiyaga `YUZPLUS_COMPANY` yoziladi. `TenantFilter` endi sessiya filtridan keyin: sessiyadagi kompaniya; kompaniya toʻxtatilgan/yoʻq boʻlsa — sessiya bekor, soʻrov boʻsh sxemada (fail-closed). `MobileTokenFilter` — token yoʻnaltirishi boʻyicha.
- Test: `TenantLoginIT` (ikkinchi kompaniya sxemasi + direktor; kirish → `/me` va kalitlar B dan; 1-kompaniyada shu login bilan xodim yaratib boʻlmaydi; toʻxtatilgach ochiq sessiya 401, kirish 401), `PlatformMigrationsIT`.
- **SA0-3b (keyingi):** 2+ aʼzolikda kompaniya tanlash sahifasi va yuqori paneldagi almashtirish (yangi sessiya), `MeResponse` ga kompaniya, brauzer xotirasi kalitlariga kompaniya + almashtirishda keshni tozalash (7a-6), `/api/auth/login-info` platforma darajasida (7a-8), Telegram webhook: `chat_id`/ulash kodi/`callback_data` → kompaniya (7a-15), parol almashtirish va bloklash hisob darajasida (barcha kompaniyalarga).

### SA0-3b natijasi (17.12 14:00 oyna)
- API: `GET /api/auth/companies`, `POST /api/auth/company` (faqat oʻz faol aʼzoligi; eski sessiya bekor, yangisi shu kompaniyada), `MeResponse.company` + `companies` (aʼzoliklar soni).
- Frontend: kirishdan keyin 2+ kompaniya boʻlsa — `/select-company` (rasm 3), yuqori panelda kompaniya chipi (faqat 2+ aʼzolikda; 1-kompaniya xodimlari hech narsa koʻrmaydi), almashtirishda sahifa toʻliq qayta yuklanadi (TanStack Query keshi tashlanadi); brauzer xotirasidagi kompaniyaga bogʻliq kalitlar (qoralamalar, soʻnggi sahifalar, filial, saqlangan koʻrinish/hisobotlar) kompaniya almashganda tozalanadi — `lib/company-scope.ts` (7a-6).
- **P5** — bitta «100+ ID» paroli: hisob paroli/login/telefon oʻzgarsa, shu odamning barcha kompaniyalardagi xodim yozuviga koʻchadi. **V160** — xodim bloklansa faqat oʻsha kompaniya aʼzoligi bloklanadi (hisob emas).
- Telegram (7a-15): 2-kompaniyadan boshlab ulash kodi `c<id>-…`, tugmalar `c<id>.oa:…`; prefikssiz — 1-kompaniya (eski xabarlar ishlayveradi). `TelegramRouteTest`.
- `/api/auth/login-info` (7a-8): kirishdan oldin — 1-kompaniya (platforma egasi) yordam telefoni; qaror: shunday qoladi.

### SA0-4 (boshlandi, 17.12 14:00 oyna)
- `identity/company/CompanyProvisioner`: `platform.company` (TRIAL) → `CREATE SCHEMA c_NNNN` → barcha V-migratsiyalar → kompaniya nomi → Direktor (`direktor<id>`, 12 belgili vaqtinchalik parol, birinchi kirishda majburiy almashtirish); xatoda sxema va yozuv oʻchiriladi. Faqat «Farmatsevtika» (boshqalari — «Tez kunda»).
- `TenantIsolationIT`: yangi kompaniya B Direktori bilan OpenAPI dagi barcha parametrsiz GET (100+ ta) — 1-kompaniya belgisi hech bir javobda yoʻq; A xodimi id si bilan B dan — 403/404; A Direktori B ni koʻrmaydi.
- **V161** jonli signal (7a-2): 1-kompaniya payload’i oʻzgarmaydi («mavzu:filial»), boshqalari «sxema|mavzu:filial»; `LiveSignalListener` kompaniya boʻyicha yoʻnaltiradi (eski kod yangi koʻrinishni notoʻgʻri mavzu deb tashlaydi — xavfsiz).
- **V162** qulf kalitlari (7a-14): `pg_advisory_xact_lock` kalitlariga `yuzplus_lock_salt()` (XOR) — 1-kompaniyada 0 (kalitlar avvalgidek, reliz paytida eski/yangi kod mos), boshqa kompaniyada sxemadan. 10 joy (mahsulot nomi, xodim limiti, kompaniya, BQ pul, mijoz/taʼminotchi/avans qulfi, narx turi, bonus, kirim fakturasi).
- **Qatʼiy rejim testlarda yoqildi** (`yuzplus.tenant.strict=true` test sozlamasida): kontekstsiz ulanish — boʻsh sxema (xato). Ishga tushish davri (Flyway, Hibernate, boshlangʻich hisob) — 1-kompaniya (`TenantStartupListener`), test metodi — 1-kompaniya (`TenantTestExecutionListener`), parallel test oqimlari — `TestTenants.pool`. 527 backend testi qatʼiy rejimda yashil. Production’da hozircha `false` (1-reliz) — 2-relizdan oldin `YUZPLUS_TENANT_STRICT=true` qilinadi (SA0-6 tekshiruv roʻyxati).
- **Baza roli (7a-11) ✅ 18.12 00:00 oynasi:** `TenantRoles` — har kompaniyaga `yz_<sxema>` (NOLOGIN), faqat oʻz sxemasi + `ext` + platformaning ikki texnik jadvali (sessiyalar, kirish chegarasi). `TenantDataSource` har ulanishda sxema bilan birga rolni oʻrnatadi (`set_config('role', …)`, kesh bilan). Imtiyozli blok (`TenantContext.callElevated/callPlatform`) — migratsiyalar, platforma jadvallari, kompaniya yaratish: rolsiz. Kompaniya tranzaksiyasi ichidan platforma soʻrovi (`TenantRoles.platform`) — rol shu ulanishda vaqtincha (`set_config(…, true)`) olib tashlanadi, ikkinchi ulanish olinmaydi. **V163** — V159/V160 platformaga yozuvchi trigger funksiyalari `SECURITY DEFINER` (eski kodga taʼsiri yoʻq). Rollar ishga tushishda (har migratsiyadan keyin) va kompaniya yaratilganda yangilanadi. Sozlama `yuzplus.tenant.db-roles` (`YUZPLUS_TENANT_DB_ROLES`), standart **oʻchiq**.
- **Reja soddalashdi:** `SET ROLE` dan keyin ruxsat rol boʻyicha tekshiriladi — ulanish foydalanuvchisi superuser boʻlsa ham (mahalliy PG16 va `TenantRolesIT` da tekshirildi). Shuning uchun Railway’da alohida cheklangan foydalanuvchi yaratish **shart emas** (7-savol yechildi); himoya maqsadi — koddagi xato (SQL inyeksiyasiga qarshi emas — u `RESET ROLE` qila oladi; bunga qarshi — parametrli soʻrovlar, mavjud qoida).
- Testlar: `TenantRolesIT` (boshqa kompaniya jadvali sxema bilan ham — `permission denied`; platforma hisoblari faqat imtiyozli blokda; bitta ulanishda A→B→A; 6 oqim × 100 parallel; oʻchiq rejimda ulanish foydalanuvchisi oʻzgarmaydi), `TenantIsolationRolesIT` (butun izolyatsiya testi rollar bilan: kompaniya yaratish, Direktor kirishi, parol, 100+ GET — birorta 5xx boʻlmasligi shart).

### SA0-5 (boshlandi, 17.12 14:00 oyna) — backend
- `POST /api/platform/login` (login + parol + telefon ilovasi kodi; birinchi marta `SETUP`: `otpauth://` havola va sir → `POST /api/platform/totp/confirm`), `GET /api/platform/me`, `POST /api/platform/logout`, `GET /api/platform/companies` (faqat umumiy holat: xodimlar soni, oxirgi faollik; `secondLayer`), `POST /api/platform/companies` (CompanyProvisioner; Direktor logini va vaqtinchalik parol bir marta), `POST /api/platform/companies/{id}/status` (1-kompaniyani toʻxtatib boʻlmaydi). Har amal — `platform.platform_audit`.
- Super admin — faqat `YUZPLUS_PLATFORM_OWNER_LOGIN` dagi «100+ ID» (birinchi kirishda `platform_admin` ga yoziladi). TOTP (RFC 6238, mahalliy test vektorlari bilan tekshirildi) siri AES-GCM bilan shifrlangan, kalit — `YUZPLUS_PLATFORM_SECRET_KEY` (faqat Railway env; kodda yoʻq). Super admin sessiyasi kompaniya ichki API’siga kira olmaydi (`PlatformAdminIT`).
- **SA0-5 UI (17.12 16:30 sessiya) ✅ minimal:** `/admin/login` (login + parol → ilova kodi; birinchi marta QR + qoʻlda kalit + tasdiqlash), `/admin` (kompaniyalar roʻyxati — faqat umumiy holat, «Ikkinchi qavat himoyasi yoqilmagan» ogohlantirishi, toʻxtatish/yoqish tasdiq oynasi bilan, 1-kompaniyada tugma yoʻq), «Yangi kompaniya» oynasi (nomi, STIR, soha, Direktor → login va vaqtinchalik parol bir marta, nusxa olish). Proksi: `/admin/*` sessiyasiz → `/admin/login`. Uch tilda (`messages/*/platform.json`), unit testlar (`features/platform/api.test.ts`, `proxy.test.ts`). Mock bilan skrinshot tekshirildi.
- **Kompaniya kartasi va audit ✅ 18.12:** `GET /api/platform/companies/{id}` (umumiy holat + filiallar soni kompaniya «xonasi»dan + soʻnggi 20 platforma amali; savdo/qarz/mijoz yoʻq), `GET /api/platform/audit` (yangidan eskiga, `beforeId` sahifalash, `companyId` filtri); UI `/admin/companies/[id]`, `/admin/audit`, sarlavhada «Kompaniyalar | Audit». `PlatformAdminIT` kengaytirildi; skrinshot `reports/img/2026-12-18-sa0-5-*`.
- Qoldi (keyin, SA1): e2e (CI’da platforma kaliti sozlanganda), audit tafsilotlarini tarjima qilish.

### SA0-6 (18.12 00:00 oynasi)
- **Yuklama sinovi ✅** `TenantLoadIT`: 1-kompaniya + 2 ta yangi kompaniya, rollar yoqilgan, 12 oqim × 40 aylanish — hujjat raqami (alohida hovuz), tranzaksiyada yozish/oʻqish, har oqimda faqat oʻz roli va sxemasi; har kompaniyada raqamlar 1…160 uzluksiz va takrorsiz; yozuvlar boshqa kompaniyada koʻrinmaydi.
- **Hujjatlar ✅:** `docs/RAILWAY.md` → «V2: bir nechta kompaniya» (env oʻzgaruvchilar, yoqish tartibi, orqaga qaytarish).
- **Reliz oldidan (egasi «chiqar» deganda, bu yerda emas):** production nusxasida P1–P5/V157–V163 + rollback mashqi (MON-1 usuli), `scripts/sa0/snapshot.sql` oldin/keyin, OQ prezentatsiyasiga «Kompaniya tanlash» slaydi (2-relizdan oldin).

Taxminiy muddat: 6 oyna ≈ 2 kun (tasdiqlangan kundan). KOʻCH, HT-1…3 va UI-1/2/5/6 — SA0-3 dan keyin parallel boshlanishi mumkin (ular kompaniya ichida ishlaydi).

**SA0 ga kirmaydi (keyinroq):** tarif va toʻlov (SA3), SMS/Telegram kod bilan kirish (SA4; SMS — pullik provayder, egasi), kompaniya nomidan kirish / qoʻllab-quvvatlash (SA5), platforma xodimlarining 4 roli (SA1), modul kalitlari va soha shablonlari toʻliq (KS1–KS2), `admin.100plus.uz` domeni (SA7).

---

## 5. Foydalanuvchi uchun nima oʻzgaradi

| Kim | Oldin | Keyin |
|---|---|---|
| 1-kompaniya xodimi (bitta kompaniya) | Login → ish | Aynan shunday. Faqat 2-reliz kuni bir marta qayta kirish |
| Bir nechta kompaniyadagi odam | Har kompaniyaga alohida dastur va login | Bitta login → «Kompaniyani tanlang» → ish; yuqori paneldan almashtirish |
| Yangi mijoz kompaniya | Alohida server/baza oʻrnatish (soatlar, pul) | Super admin 2 daqiqada qoʻshadi → direktor vaqtinchalik parol bilan kiradi → sozlash ustasi |
| Egasi | Har kompaniyani alohida kuzatish | Bitta roʻyxat: holat, xodimlar, oxirgi faollik |
| Haydovchi ilovasi | Login + parol | Oʻzgarmaydi (token qaysi kompaniyaniki ekanini server oʻzi biladi) |

---

## 6. Testlar

- **Izolyatsiya (eng muhim):** ikki kompaniya (A, B) bir xil maʼlumot bilan (bir xil filial kodi TSH, bir xil mahsulot kodi, bir xil hujjat raqami) → B sessiyasi bilan OpenAPI’dagi **barcha GET** soʻrovlar chaqiriladi → javobda A ning birorta identifikatori yoʻqligi tekshiriladi; A obyektining id si bilan B dan soʻrov → 404/403.
- **Fail-closed:** kontekstsiz ulanish → xato (1-kompaniyaga tushmaydi); fon ishi kontekstsiz → xato logi + test.
- **Baza roli:** `yz_c0002` roli bilan `public.product` ni oʻqishga urinish → `permission denied`.
- **Ulanish qayta ishlatilishi:** bitta Hikari ulanishi A → B → A ketma-ket (search_path va tayyorlangan soʻrovlar keshi aralashmaydi); parallel A va B soʻrovlari (pul/qoldiq IT larining parallel holati ikki kompaniyada bir vaqtda).
- **Migratsiyalar:** toʻliq V1…V158 boʻsh sxemada; 1-kompaniyaning production nusxasida P1–P5 va rollback; qatorlar soni oldin/keyin teng.
- **Kirish:** bitta aʼzolik → toʻgʻridan-toʻgʻri; ikki aʼzolik → tanlash; kompaniyada bloklangan xodim; toʻxtatilgan kompaniya; parol xato chegarasi; kompaniya almashtirganda eski sessiya bekor.
- **Mobil va Telegram:** token / chat boshqa kompaniyaga oʻta olmaydi.
- **Super admin:** 2FA siz kira olmaydi; oddiy xodim `/api/platform/**` ga 403; super admin kompaniya ichki API’siga kira olmaydi.
- Mavjud barcha testlar (backend IT, `ModularityTest`, frontend vitest, e2e) yashil.

---

## 7. Xavflar va choralar

| Xavf | Chora |
|---|---|
| Bir kompaniya maʼlumoti boshqasiga koʻrinishi | Sxema ajratish + fail-closed + baza roli (2 qavat) + barcha GET boʻyicha izolyatsiya testi |
| Fon ishi yoki async hodisa kompaniyasiz qolishi | `TenantTaskDecorator`, `forEachActive`, kontekstsiz ulanish xato beradi |
| Reliz kuni production buzilishi | 2 relizga boʻlish, oldindan nusxada mashq, rollback skripti, PITR |
| Login toʻqnashuvi (yangi kompaniyada «admin» band) | Login global noyob; ustada band boʻlsa taklif: `admin.kompaniya` |
| Kompaniyalar koʻpaygach relizdagi migratsiya vaqti | 50 tagacha — daqiqalar; keyin parallel ishga tushirish |
| Sessiyalar koʻchishi | Bir martalik qayta kirish, xodimlarga oldindan xabar |
| Super admin hisobi oʻgʻirlanishi | TOTP 2FA majburiy, platforma auditi, kompaniya ichki maʼlumotiga kirish yoʻq |
| Kelajakdagi Agent/B2B | Hisob + aʼzolik modeli tashqi foydalanuvchiga ham mos (aʼzolik turi: xodim / agent / mijoz — keyin) |

---

## 7a. Mustaqil kod tekshiruvi topilmalari (17.12, reja shularni hisobga oladi)

Rejani kod bilan mustaqil solishtirish natijasi (kod oʻzgartirilmadi). Har biri koʻrsatilgan bosqichga qoʻshildi:

| № | Topilma (dalil) | Yechim | Bosqich |
|---|---|---|---|
| 1 | `DocumentSequenceService` oʻzining alohida Hikari hovuzini ochadi (`yuzplus-numbering`) — oʻrovchi DataSource unga taʼsir qilmaydi | Bu hovuz ham kompaniya oʻrovchisi orqali (search_path + rol) | SA0-1 |
| 2 | Jonli signallar `pg_notify('yuzplus_live', topic:branch_id)` (V100, V123) butun baza boʻyicha, bitta `LISTEN` | Yangi V-migratsiya trigger funksiyalarini `CREATE OR REPLACE` qilib payload’ga `current_schema()` qoʻshadi; `LiveSignalListener` kompaniya boʻyicha yoʻnaltiradi | SA0-1/SA0-4 |
| 3 | `Orders.facetCache` kaliti kompaniyasiz | Kalitga kompaniya; barcha xotiradagi keshlar roʻyxati va testi | SA0-1 |
| 4 | `NotificationStream` — `Map<Long,…>` (faqat xodim id) | Kalit `kompaniya + xodim` | SA0-1 |
| 5 | `TelegramApprovals` (`CompletableFuture.runAsync`) va `DirectorOverviewController` (oʻz executor’i) kontekstni TaskDecorator’siz uzatadi | Kompaniya kontekstini aniq uzatish | SA0-1 |
| 6 | Brauzer xotirasi (buyurtma qoralamasi, kirim zaxirasi, saqlangan koʻrinishlar) kompaniyasiz kalitlarda | Kalitlarga kompaniya id; almashtirishda TanStack Query keshini tozalash | SA0-3 |
| 7 | `login_throttle` kompaniya sxemasida, kirishdan oldin oʻqiladi | `platform` ga (hisob boʻyicha) | SA0-2/3 |
| 8 | `/api/auth/login-info` (ochiq) kompaniya jadvallarini oʻqiydi | Kirishdan oldingi maʼlumot — platforma darajasida yoki umumiy | SA0-3 |
| 9 | `Employees` va `ProfileSessionsController` `spring_session` ga xodim logini boʻyicha toʻgʻridan-toʻgʻri murojaat qiladi; sessiya tozalash cron’i kontekstsiz | `table-name=platform.SPRING_SESSION`, soʻrovlar prefiks bilan, principal = global hisob | SA0-3 |
| 10 | `LegacyMigrationGuards` — Flyway callback (V70) va `init-sqls` | Oʻz migratsiya ishga tushiruvchimiz ularni saqlaydi | SA0-2 |
| 11 | Rol ruxsatlari faqat mavjud jadvallarga; Railway foydalanuvchisi superuser boʻlishi mumkin (`RESET ROLE` himoyani chetlab oʻtadi) | `ALTER DEFAULT PRIVILEGES`, ketma-ketliklarga `USAGE`; ilova uchun superuser boʻlmagan baza foydalanuvchisi (**egasi Railway’da yaratadi — 7-savol**) | SA0-4 |
| 12 | `BootstrapAccount` kontekstsiz ishlaydi | 1-kompaniya kontekstida yoki platforma provisioning’i bilan almashtirish | SA0-2 |
| 13 | IT testlar bitta konteyner/sxema | Ikki sxemali test asos klassi | SA0-4 |
| 14 | Advisory lock kalitlari butun baza boʻyicha (kompaniyalar bir-birini kuttiradi, sizish yoʻq) | Kalitga sxema | SA0-4 |
| 15 | Telegram `callback_data` kompaniyasiz; bitta chat ikki kompaniyaga tegishli boʻlishi mumkin | `callback_data` ga kompaniya, chat → bir nechta kompaniya | SA0-3 |
| ✓ | 10 ta `@Scheduled` (+ sessiya tozalash), Modulith hodisa jadvali va `@Async` yoʻq; migratsiyalarda `public.` yoki `SECURITY DEFINER` yoʻq, Java migratsiya yoʻq; frontendda joy — `components/shell/topbar.tsx` (BranchSwitcher yonida), `/admin` uchun `proxy.ts`; `MeResponse` ga `company`, aʼzoliklar soni, `features[]` qoʻshiladi | — | — |

Natija: bosqichlar soni oʻzgarmaydi, lekin SA0-1 kattalashdi (1–5) — kerak boʻlsa ikki oynaga boʻlinadi (SA0-1a kontekst/hovuz/signal, SA0-1b keshlar/async/kalit).

---

## 8. Egasiga savollar (oddiy tilda)

1. **Maʼlumotni ajratish usuli:** har kompaniya maʼlumoti bazada alohida «xona»da turadi (tavsiya — xavfsizroq, hozirgi maʼlumotga tegilmaydi). Rozimisiz?
2. **Bir odam bir nechta kompaniyada:** bitta login bilan kirib, kompaniyani tanlaydi (rasm 3). Shunday boʻlsinmi yoki har kompaniyaga alohida login qolsinmi?
3. **Soha:** SA0 da faqat «Farmatsevtika» toʻliq ishlaydi; qolgan sohalar (oziq-ovqat, maishiy kimyo, qurilish) ustada koʻrinib «tez kunda» deb turadimi yoki tanlanishi mumkin, lekin farmatsevtika modullari bilan ochiladimi (KS tayyor boʻlgach moslanadi)?
4. **Super admin kimlar:** hozircha faqat siz (2FA — telefon ilovasi kodi bilan)? Yana kimgadir kerakmi?
5. **Production’ga chiqish vaqti:** 1-reliz (koʻrinmas tayyorgarlik) — 27.12; asosiy qism (100+ ID, super admin) — 10.01 relizida yoki pilot kompaniyalar ulanadigan sanadan oldin alohida reliz bilanmi? Reliz kuni xodimlar bir marta qayta kiradi.
6. **Yangi kompaniya direktoriga parol:** super admin ekranida bir marta koʻrsatiladi va siz uni oʻzingiz yuborasiz (SMS keyin, pullik) — maʼqulmi?
7. **Baza foydalanuvchisi (texnik, 5 daqiqa):** himoyaning ikkinchi qavati ishlashi uchun dastur bazaga «toʻliq huquqli» emas, cheklangan foydalanuvchi bilan ulanishi kerak. SA0-4 da Railway’da shunday foydalanuvchi yaratib, parolini faqat Railway sozlamasiga qoʻyishingiz kerak boʻladi (qadamlarni oʻsha kuni yozib beraman). Rozimisiz?

---

## 9. Rasmlar (`design/v2-sa0/`)

1. `sa0-1-kompaniyalar.png` — Super admin: kompaniyalar roʻyxati (oldin: yoʻq / keyin: roʻyxat).
2. `sa0-2-yangi-kompaniya.png` — Yangi kompaniya qoʻshish (soha tanlash bilan).
3. `sa0-3-kompaniya-tanlash.png` — 100+ ID: bitta login, bir nechta kompaniya → tanlash.
4. `sa0-4-erp-ozgarmaydi.png` — Kompaniya ichidagi ERP oʻzgarmaydi (oldin/keyin yonma-yon).

Manba HTML: `design/v2-sa0/sa0.html` (ERP dizayn tokenlari, oʻzbek lotin).
