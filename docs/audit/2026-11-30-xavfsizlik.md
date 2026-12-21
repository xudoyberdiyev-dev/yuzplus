# 100+ — ichki xavfsizlik tekshiruvi (XV) · 30.11.2026

**Usul:** faqat repozitoriydagi kod, sozlamalar, migratsiyalar, workflow'lar va bog'liqliklar ro'yxati o'qildi. Production yoki boshqa serverga hech qanday so'rov, skaner yoki parol tanlash qilinmadi. **Kod o'zgartirilmadi** — tuzatishni egasi aytadi (PLAN.md → XV, ⏸ ro'yxat).
**Qamrov:** backend (94 controller fayli skript bilan, ~30 ta `{id}` va ~12 ta `branchId` endpointi qo'lda), frontend (`next.config.ts`, `proxy.ts`, login), mobil (`mobile/src/lib`), `.github/workflows/*`, `deploy/`, `docker-compose.yml`, `pnpm audit`/`npm audit`.
**Oldingi audit:** [`2026-11-27-arxitektura-audit.md`](2026-11-27-arxitektura-audit.md) — 3-bo'lim (C1–C6) va I1 bu yerda takrorlanmaydi, faqat havola qilinadi.

## Qisqa xulosa

Jiddiy, darhol ishlatsa bo'ladigan teshik **topilmadi**: har API metodida `@PreAuthorize` bor (5 ta ochiq auth endpointidan tashqari), filial filtri izchil, SQL to'liq parametrlangan (dinamik ustun/saralash faqat enum'dan), fayl yuklash puxta himoyalangan, xato javoblari umumiy, kodda va git tarixida sir izi topilmadi.

Asosiy xavf — **ruxsat modelining o'zida**: bir nechta «ko'rish» kaliti aslida yozishga ham ruxsat beradi, xodimlarni boshqaruvchi istalgan rolni (Direktor ham) bera oladi, rol o'zgarishi ochiq sessiyalarga ta'sir qilmaydi, tannarx uch xil kalit bilan boshqariladi. Hozirgi standart matritsada bu kalitlar faqat Direktor/Admin'da bo'lgani uchun xavf **yashirin** — egasi rol muharririda bitta katakchani belgilasa, ochiladi.

Topilmalar: **🔴 0 · 🟠 6 · 🟢 15** (jami 21). Eslatma: oldingi auditdagi **I1 🔴 (zaxira)** hali ochiq — repo ommaviy bo'lgani uchun `backup.yml` umuman ishlamaydi (XV-6 ga qarang).

### Eng muhim 5 ta
1. **XV-1 🟠** Rollar matritsasini o'zgartirish `roles.view` («ko'rish») bilan — ko'rish huquqi berilgan har kim o'ziga istalgan ruxsatni bera oladi.
2. **XV-2 🟠** `staff.edit` egasi xodimga **Direktor** (yoki istalgan) rolni bera oladi va xodimni o'z doirasidan tashqari filialga ko'chira oladi.
3. **XV-3 🟠** Tannarx uch xil kalit bilan (`special.cost`, `prices.cost`, `invoices.costPrint`) va kirimda «teskari» qoida bilan ochiladi — bittasini olib tashlash tannarxni yashirmaydi.
4. **XV-4 🟠** Rol ruxsatlari o'zgarsa yoki olib tashlansa, ochiq sessiyalar eski ruxsatlar bilan ishlayveradi (faol foydalanuvchida — cheksiz).
5. **XV-5 🟠** Direktor/Admin/Kassir uchun 2FA yo'q, parol siyosati faqat «kamida 8 belgi».

---

## 🟠 O'rta

**XV-1 🟠 Rollar matritsasini yozish «ko'rish» kaliti bilan himoyalangan.**
JOYI: `identity/role/RoleController.java:48` (`PUT /matrix`), `:57` (`PUT /{code}/permissions`), `:66` (`POST /{code}/copy`) — hammasi `hasAuthority('roles.view')`; migratsiyalarda `roles.edit` kaliti umuman yo'q (`V9__permissions.sql:105`, `V58__role_matrix_details.sql:156`). Servis faqat DIRECTOR rolini himoya qiladi (`identity/role/Roles.java:273`).
XAVF: matritsada «Rollar: ko'rish» berilgan har qanday rol (masalan, Filial rahbari) o'z roliga yoki boshqa rolga istalgan ruxsatni (tannarx, sozlamalar, barcha filiallar) qo'sha oladi — imtiyozni o'zi oshiradi. Standart matritsada faqat Direktor/Admin'da.
TAKLIF: yangi migratsiyada `roles.edit` kaliti (Direktor/Admin'ga), yozuvchi endpointlarga shu kalit; qo'shimcha — o'zida bo'lmagan ruxsatni boshqa rolga bera olmaslik.
HAJM: 2–3 soat + test.

**XV-2 🟠 Xodimlarni boshqaruvchi istalgan rolni (Direktor ham) bera oladi; tahrirda yangi filial tekshirilmaydi.**
JOYI: `identity/employee/EmployeeController.java:92-100` → `identity/employee/Employees.java:331-334` (`create`: rol faqat mavjudligi tekshiriladi, `roleId()` — `:514-520`); `Employees.java:383-392` (`update`: faqat o'z rolini o'zgartirish va oxirgi Direktorni tushirish taqiqlangan; `checkBranch` — `:522-532` — faqat filial mavjudligini tekshiradi, actor doirasini emas).
XAVF: `staff.edit` berilgan (masalan, bitta filial bilan cheklangan) xodim yangi Direktor hisobi yaratib, uning vaqtinchalik parolini o'zi biladi — barcha filiallar va barcha ruxsatlar unga ochiladi. Shuningdek, xodimni o'zi ko'ra olmaydigan filialga ko'chira oladi.
TAKLIF: DIRECTOR/ADMIN rolini faqat Direktor beradi; beriladigan rolning ruxsatlari actor ruxsatlaridan oshmasin; `update` da yangi `branchId` ga `actor.canAccessBranch` tekshiruvi.
HAJM: 2–3 soat + test (`EmployeesIT`).

**XV-3 🟠 Tannarx uchinchi kalit (`prices.cost`) bilan ham ochiladi va kirimda «ruxsat — teskari» qoida.** (Oldingi C5 ning kengaytmasi.)
JOYI: `prices.cost` — `reporting/sales/SalesReportController.java:49`, `reporting/sales/ProductSalesReportController.java:49`, `reporting/home/DirectorHomeController.java:37`, `reporting/home/BranchHome.java:188`, `inventory/writeoff/WriteOffController.java:69`, `inventory/count/InventoryCountController.java:74`, `purchasing/receipt/SupplierReturnController.java:64`; `special.cost` — ombor qoldig'i, ochilish qoldiqlari, filial savdosi, narx o'zgarishi, tovar kartasi. Kirim: `purchasing/receipt/ReceiptController.java:67-69` va `catalog/counterparty/CounterpartyController.java:219` — `special.cost || !receipt.accept` (qabul qila olmaydigan har kim narxni ko'radi). Standartda PURCHASER'da `prices.cost` bor, `special.cost` yo'q (`V9__permissions.sql`).
XAVF: SPEC 13 («tannarx faqat ruxsati borlarga, API ham yubormaydi») — bitta kalitni olib tashlash yetmaydi; `receipt.view` berilgan yangi rol avtomatik ravishda kirim narxlarini ko'radi.
TAKLIF: egasi bilan bitta tannarx kalitini kelishish (yoki SPEC'da bo'linishni yozish), barcha tekshiruvlarni bitta yordamchiga (`CostVisibility`), kirimda aniq ruxsat ro'yxati; tannarx maydonli DTO'lar ro'yxatini tekshiruvchi test.
HAJM: 0,5–1 kun. **Biznes qoidasiga tegadi — egasining qarori kerak.**

**XV-4 🟠 Ruxsat o'zgarishlari ochiq sessiyalarga qo'llanmaydi.**
JOYI: `identity/role/Roles.java:265-268` («keyingi kirishida kuchga kiradi»), `RoleController.java:50`; ruxsatlar sessiyadagi principal'da nusxa (`identity/security/AuthService.java:115-123`). Harakatsizlik chegarasi 30 daq (`V72__system_settings.sql:24`, `AuthController.java:109-112`), mutlaq muddat yo'q (`application.yml:46` — 10 soat faqat standart). SSE ham actor'ni obuna paytida saqlaydi (`notification/NotificationStream.java:48-58`).
XAVF: ishdan bo'shayotgan yoki shubhali xodimning rolidan ruxsat olib tashlansa, u faol ishlayversa eski ruxsatlar bilan qolaveradi. (Xodim bloklansa, paroli tiklansa yoki roli almashtirilsa sessiyalar to'g'ri o'chiriladi — `Employees.java:151, 185, 205, 425`.)
TAKLIF: rol saqlanganda shu rol xodimlarining sessiyalarini o'chirish (Employees'dagidek) yoki principal'da «ruxsat versiyasi» va har so'rovda solishtirish; sessiyaga mutlaq muddat (masalan, 12 soat).
HAJM: 2–3 soat + test.

**XV-5 🟠 Ikki bosqichli kirish yo'q, parol siyosati zaif.**
JOYI: `identity/security/PasswordPolicy.java:18-23` (faqat minimal uzunlik, `V72__system_settings.sql:23` — 8); `AuthService.java:51-76` (login — faqat parol); bir xodimning parallel sessiyalari soni cheklanmagan.
XAVF: Direktor, Admin, Kassir, Buxgalter paroli sizsa (fishing, boshqa saytdagi takror parol) — pul va qarz amallariga to'liq kirish; ikkinchi omil yo'q. Login bo'yicha bloklash bor (C3), lekin IP bo'yicha emas.
TAKLIF: yuqori rollar uchun TOTP (Google Authenticator) yoki Telegram orqali kod; mashhur/sizgan parollar ro'yxatiga qarshi tekshiruv; yangi qurilmadan kirishda Telegram xabari.
HAJM: 1–2 kun (TOTP), 2 soat (parol ro'yxati). **SPEC'da yo'q — egasining qarori.**

**XV-6 🟠 Ommaviy repo: zaxira ishlamaydi, workflow ruxsatlari aniq emas, bog'liqliklar avtomatik tekshirilmaydi.**
JOYI: repo ommaviy (`frontend/features/mobile-app/links.ts:2` — ochiq releases havolasi); `backup.yml:22` (`if: github.event.repository.private`) → zaxira jimgina o'tkazib yuboriladi (oldingi **I1 🔴**). `permissions:` bloki yo'q: `ci.yml`, `ci-failure-alert.yml`, `demo.yml`, `load.yml`, `mobile.yml`, `telegram-report.yml`, `telegram-status.yml` (token huquqi repo sozlamasiga bog'liq). Uchinchi tomon action'lari teg bilan, SHA bilan emas (`ci.yml:65,122` `pnpm/action-setup@v4`, `docker.yml:38-56`). `mobile-apk.yml:47` — sir to'g'ridan-to'g'ri `run:` ichiga qo'yilgan (env orqali emas). `.github/dependabot.yml` va backend CVE tekshiruvi (OWASP dependency-check / Gradle) yo'q.
XAVF: production ma'lumotining kunlik nusxasi yo'q; action yoki bog'liqlik buzilsa (supply chain) yozish huquqli token bilan ishlashi mumkin; yangi CVE'lar sezilmaydi.
TAKLIF: zaxirani private joyga ko'chirish (alohida private repo yoki S3 + pgBackRest), har workflow'da `permissions: contents: read` (kerakligiga qo'shimcha), action'larni SHA'ga mahkamlash, Dependabot (npm, gradle, github-actions) yoqish, sirni `env:` orqali berish.
HAJM: 2–3 soat (workflow), zaxira — I1 bilan birga 0,5 kun.

---

## 🟢 Past

**XV-7 🟢 Boshqa «ko'rish» kalitlari bilan yozish.** `inventory/WarehouseController.java:37` (`MANAGE = 'warehouses.view'` — yaratish, zonalar, o'chirish), `identity/organization/BranchController.java:110, 119, 127` (`branches.view` — tahrir/faolsizlantirish), `identity/organization/BranchSignersController.java:85`. Xavf: XV-1 bilan bir xil naqsh, hozir faqat Direktor/Admin'da. Taklif: `warehouses.edit`, `branches.edit` kalitlari. Hajm: 2–3 soat.

✅ 15.12 tuzatildi: ombor/zonalarni yozish — yangi `warehouses.edit` kaliti (V154; `warehouses.view` bor har bir rolga ham berildi — mavjud huquq saqlandi), UI tugmalari shu kalit bilan; filial qismi — XB6 (V128, `branches.edit`). Test: `BranchWarehouseAdminIT.warehouseWritesNeedWarehousesEditNotView`, PermissionMatrixIT.

**XV-8 🟢 Chop etish imzochilari — filial doirasi tekshirilmaydi.** `identity/settings/SettingsController.java:312` (`PUT /print/signers/{branchId}`, faqat `settings.edit`). Xavf: shu kalit berilgan cheklangan rol boshqa filial hujjat imzochilarini o'zgartiradi. Taklif: `actor.canAccessBranch(branchId)`. Hajm: 15 daq.

✅ 15.12 tuzatildi: `PUT /print/signers/{branchId}` — `actor.canAccessBranch` (aks holda 403); sozlamalardagi imzochilar roʻyxati ham filial doirasida. Test: `SettingsIT.signersAreBranchScoped`.

**XV-9 🟢 Kontragent tarixi filiallararo.** `catalog/counterparty/CounterpartyDocuments.java:178-181` (chaqiruv — `CounterpartyController.java:223`): audit yozuvlari (xodim ismi, sabab) filial filtrisiz. Taklif: `a.branch_id` bo'yicha filtr, hammasi — faqat `allBranches()`. Hajm: 1 soat.

✅ 15.12 tuzatildi: «Tarix» — cheklangan xodim faqat oʻz filiali va filialsiz (Direktor/tizim) yozuvlarini koʻradi, hammasi — barcha filiallar doirasida. Test: `CounterpartyOverviewIT.historyIsBranchScoped`.

**XV-10 🟢 Push qurilma tokenini boshqa xodimga o'tkazish.** `notification/DeviceController.java:55-60` — `ON CONFLICT (token) DO UPDATE SET employee_id = …`. Xavf: boshqa qurilmaning push tokenini bilgan foydalanuvchi uning bildirishnomalarini o'ziga oladi/to'xtatadi. Taklif: faol token boshqa xodimniki bo'lsa — o'zgartirmaslik va audit. Hajm: 1 soat.

✅ 15.12 tuzatildi: boshqa xodimning faol tokeni (chiqmagan va 30 kun ichida ishlatilgan) oʻtkazilmaydi, urinish auditga (`device.tokenConflict`) yoziladi; chiqqan/eski token — yangi xodimga oʻtadi (umumiy qurilma). Test: `OrderIT` (haydovchi → kassir).

**XV-11 🟢 SSE ulanishlari soni cheklanmagan.** `notification/NotificationStream.java:33, 50-53`. Xavf: bitta hisob ko'p ulanish ochib server oqim/xotirasini band qiladi (resurs tugashi). Taklif: xodimga ≤5 emitter, eskisini yopish. Hajm: 1 soat.

✅ 15.12 tuzatildi: xodimga ≤ 5 ta SSE ulanish, oshsa eng eskisi yopiladi. Test: `NotificationStreamLimitTest`.

**XV-12 🟢 Xom xato matni saqlanadi va ko'rsatiladi.** `shared/error/SystemErrors.java:48-54` — `e.getMessage()` (500 belgigacha), `settings.security` egalariga ko'rinadi. Xavf: baza xatolarida SQL bo'lagi va kalit qiymatlari (STIR, telefon) bo'lishi mumkin. Taklif: faqat istisno klassi + SQLState/cheklov nomi. Hajm: 30 daq.

✅ 15.12 tuzatildi: `system_error.message` — faqat ildiz istisno turi, SQLState, cheklov nomi va kodimizdagi birinchi joy (xom matn yoʻq). Test: `SystemErrorsTest.storedMessageHasNoRawText`.

**XV-13 🟢 LIKE qidiruvida `%`/`_` ekranlanmaydi (4 joy).** `CustomerReturns.java:120`, `notification/Messages.java:111`, `BonusBalances.java:82`, `SalesZoneController.java:92` (qolganlari — AuditController, InvoiceTasks, ReserveCodes, OrderMarking, MarkingCodeReport, ExpectedReceipts — to'g'ri ekranlaydi; `InventoryCounts.java:293` belgilarni olib tashlaydi). Inyeksiya emas — noto'g'ri natija va og'ir skan. Taklif: `SearchText.likeEscape` + `ESCAPE` (Products/Counterparties'dagidek). Hajm: 30 daq.

✅ 15.12 tuzatildi: 4 joy (`CustomerReturns`, `Messages`, `BonusBalances`, `SalesZoneController`) — `SearchText.likeEscape` + `ESCAPE '\'`. Test: `SalesZoneIT` (`%`, `_`).

**XV-14 🟢 Fayl yuklashdagi mayda bo'shliqlar.** `CompanyLogos.java:17-18` — SVG tekshiruvi «taqiqlar ro'yxati» (javobda `CSP sandbox` + `nosniff` bor, shuning uchun yumshatilgan); `shared/excel/ExcelUploadGuard.java` — faqat `.xlsx` (zip) ni tekshiradi, eski `.xls` to'g'ridan-to'g'ri POI'ga (20 MB chegarasi bor); `Messages.java:670-674` — xabar ilovalarida tur tekshiruvi va kvota yo'q. Taklif: logoni faqat PNG/qayta render; `.xls` ni rad etish; xodimga kvota. Hajm: 2–3 soat.

✅ 15.12 tuzatildi: logo SVG — qoʻshimcha taqiqlar (XML entity, animatsiya, tashqi `href`/`url(http`, `@import`, `&#`, `data:text/html`); xabar fayllari — xodimga kutishdagi fayllar kvotasi (30 ta / 200 MB) va tur faqat `tur/kichik-tur[;…]`. ℹ️ `.xls` ataylab qoldirildi (SmartUp eksporti; OLE2 siqilmagan — bomba xavfi yoʻq, 20 MB chegarasi). Testlar: `CompanyLogosTest`, `ChatIT.pendingFilesQuotaAndSafeContentType`.

**XV-15 🟢 Og'ir so'rovlarga cheklov yo'q.** Bazada `statement_timeout` yo'q (`application.yml`), hisobot/eksport/PDF-ZIP va `shared/web/ClientTimingController.java:30` (`/api/telemetry` — har so'rov 20 tagacha WARN log) uchun foydalanuvchi bo'yicha chastota cheklovi yo'q. Xavf: kirgan foydalanuvchi serverni sekinlashtira oladi, loglarni to'ldiradi. Taklif: `statement_timeout` (masalan, 30 s, hisobotlarga alohida), eksport/telemetriyaga per-user limit. Hajm: 15 daq + 2–3 soat.

✅ 15.12 qisman: `statement_timeout` — sozlanadigan (`YUZPLUS_DB_STATEMENT_TIMEOUT`, Flyway — cheklovsiz), lekin standart oʻchiq (ℹ️ CI'da 120 s va 5 daqiqa ham sotuv tarixining katta jamlamasini — 1,8 mln qator — uzdi; umumiy chegara tungi yigʻishlarni buzishi mumkin, egasi/ops serverda qiymat beradi); eksport/Excel/ZIP — foydalanuvchiga 60/daq (429 `error.tooManyRequests`), `/api/telemetry` — 30/daq (ortigʻi jimgina tashlanadi). Test: `RateLimitsTest`.

**XV-16 🟢 CSP `script-src 'unsafe-inline'` va `object-src 'self' blob:`.** `frontend/next.config.ts:17, 23`. Xavf: XSS bo'lsa, CSP uni to'xtatmaydi (hozir React avtomatik ekranlaydi, `dangerouslySetInnerHTML` faqat statik tema skripti va server yaratgan QR SVG — `app/layout.tsx:23`, `features/mobile-app/app-download.tsx:27`). Taklif: nonce/hash (Next 16 `proxy.ts` orqali), `object-src 'none'`. Hajm: 0,5 kun (dinamik render ta'sirini o'lchash bilan).

ℹ️ 15.12: nonce qoʻllanmadi — `cacheComponents` (PPR) nonce-CSP bilan mos emas (Next 16 hujjati). Toraytirildi: `script-src-attr 'none'` (inline `on*=` atributlari). `object-src 'self' blob:` qoldirildi — blob: dan ochiladigan PDF siyosatni meros oladi va Chrome PDF koʻruvchisi `'none'` da bloklanadi.

**XV-17 🟢 `next` parametri tekshiruvida teskari slesh hisobga olinmagan.** `frontend/features/auth/session.ts:88-89` — `/` bilan boshlanib `//` bilan boshlanmasligi tekshiriladi; `/\` bilan boshlanuvchi qiymat ba'zi brauzerlarda tashqi manzil deb talqin qilinishi mumkin (ehtimol — Next router xatti-harakatiga bog'liq, sinab ko'rilmadi). Xavf: login'dan keyin boshqa saytga yo'naltirish (fishing). Taklif: `\` ni rad etish yoki `new URL(next, origin).origin === origin`. Hajm: 15 daq + test.

✅ 15.12 tuzatildi: `safeNext` — `\` va boshqaruv belgilari rad etiladi, `new URL(next, origin).origin` tekshiriladi. Test (vitest): `/\evil`, `/\/evil`, `/\t/evil` → `/`.

**XV-18 🟢 Mobil token — faqat harakatsizlik muddati.** `identity/security/MobileTokens.java:28, 111-114` — 30 kun ishlatilmasa eskiradi, ishlatilsa cheksiz; sertifikat pinning yo'q. (Saqlash to'g'ri: SecureStore — `mobile/src/lib/session.ts:4-12`; bazada SHA-256 xesh; bloklash/parol tiklashda bekor qilinadi.) Taklif: mutlaq muddat (masalan, 90 kun) va qurilmalar ro'yxatidan bekor qilish (bor bo'lsa — haydovchiga ham). Hajm: 1 soat.

✅ 15.12 tuzatildi: mobil token mutlaq muddati 90 kun (ishlatib turilsa ham). Test: `MobileAuthIT`. ℹ️ Pinning — qilinmadi (Expo; sertifikat almashsa ilova ishlamay qolishi xavfi).

**XV-19 🟢 Ishlab chiqish `docker-compose.yml` — portlar barcha interfeyslarda va standart parollar.** `docker-compose.yml:9-11` (Postgres 5432), `:23-24` (MinIO 9000/9001, standart maxfiy qiymat faylda). Mahalliy uchun normal; serverda adashib ishga tushirilsa baza internetga ochiladi. Taklif: `127.0.0.1:` ga bog'lash, fayl boshida «faqat lokal» ogohlantirishi. Hajm: 10 daq.

✅ 15.12 tuzatildi: dev `docker-compose.yml` — barcha portlar `127.0.0.1:` ga bogʻlandi, fayl boshida «faqat lokal» ogohlantirishi.

**XV-20 🟢 pgBackRest asosiy ombori o'sha serverda va shifrlanmagan.** `deploy/postgres/pgbackrest.conf:3-5` (repo1 — `/var/lib/pgbackrest`, cipher yo'q); tashqi shifrlangan repo2 faqat namuna (`deploy/pgbackrest/conf.d/repo2-s3.conf.example:15-16`). Xavf: server yo'qolsa/buzilsa nusxa ham yo'qoladi. Oldingi I1/I2 bilan birga hal qilinadi. Hajm: I1 ichida.

ℹ️ 15.12: konfiguratsiyada izoh — repo1 lokal (tezkor PITR), asosiy himoya — shifrlangan tashqi repo2 (productionda yoqish shart, I1); mavjud repo1 ni shifrlashga oʻtkazib boʻlmaydi (stanza qayta yaratiladi) — yangi oʻrnatishda `repo1-cipher-*` ni `stanza-create` dan oldin conf.d/ ga qoʻshish yoʻli yozildi.

**XV-21 🟢 Bog'liqliklar holati.** `pnpm audit --prod` (frontend) — **0**; to'liq — 1 o'rta (minimatch ReDoS, faqat lint vositasi orqali, `eslint-config-next`, GHSA-g3hv-75wg-m249). Mobil `npm audit --omit=dev` — 3 o'rta (xuddi shu minimatch, `@expo/fingerprint` orqali, yig'ish vaqti). Backend: Spring Boot 4.1.1, springdoc 3.0.2, Spring Modulith 2.1.1, POI 5.4.1, openhtmltopdf 1.1.22 — tarmoq (Maven Central) yopiq bo'lgani uchun CVE bazasi bilan solishtirib bo'lmadi; 2026-06 gacha ma'lum bo'lgan, shu versiyalarga tegishli kritik CVE bilmayman. Ish vaqtida foydalanuvchi ma'lumotiga ta'siri yo'q. Taklif: XV-6 dagi Dependabot + CI'da `pnpm audit --prod` va OWASP dependency-check. Hajm: XV-6 ichida.

✅ 15.12: `pnpm audit --prod` — 0; toʻliq auditdagi `cross-spawn` (faqat eslint, Windows) — `overrides: cross-spawn ^7.1.2` bilan 0. Mobil `npm audit --omit=dev` — 6 oʻrta (yigʻish vositalari, ish vaqtiga taʼsiri yoʻq). Dependabot va CI `pnpm audit --prod --audit-level high` — XV-6 da bor. ℹ️ Backend CVE solishtirish — tarmoq yopiq, Dependabot orqali.

🔁 21.12 (XH-1) qayta tekshiruv: `pnpm audit --prod` — 0. Toʻliq auditda 1 kritik — `vite` 8.3.5 (GHSA-p4f5-76q4-ffq7, dev server tarmoqqa ochilganda fayl oʻqish) faqat `vitest`/`@vitejs/plugin-react` orqali; dev server tarmoqqa ochilmaydi, productionga kirmaydi. Override lock faylini platformaga bogʻliq oʻzgartirgani uchun qilinmadi — Dependabot yangilaydi. XV-7…XV-21 yopilgan (15.12); qolganlari — ongli qaror: XV-15 umumiy `statement_timeout` standart oʻchiq (serverda qiymat beriladi), XV-16 nonce-CSP Next 16 PPR bilan mos emas, XV-20 shifrlangan tashqi repo2 — productionda I1 bilan yoqiladi.

---

## Yaxshi tomonlar (qisqa)
- `@PreAuthorize` — barcha 94 controller faylida, har mapping metodida (skript bilan tekshirildi); ochiqlari faqat login/csrf/login-info/mobil login.
- Filial doirasi: `find(id, actor)` + `canAccessBranch`, yozuvda `lock(actor, id)`; haydovchi reyslari `driver_id = actor`. ~42 namunada IDOR topilmadi. Mass-assignment yo'q (narx/holat/muallif mijozdan olinmaydi).
- Seans: `YUZPLUS_SESSION` httpOnly + Secure + SameSite=Lax, kirishda sessiya ID almashadi, CSRF (SPA cookie+sarlavha), bloklash/parol tiklash/login o'zgarishida sessiyalar va mobil tokenlar bekor qilinadi; noma'lum login uchun ham bcrypt vaqti (timing).
- SQL — 174 ta birlashtirish joyi va ~25 dinamik o'zgaruvchi ko'rildi: hammasi enum/konstanta, qiymatlar parametr.
- Fayllar bazada (diskka yo'l yo'q), tur + «magic bytes» tekshiruvi, zip-bomba himoyasi, yuklab olishda `attachment` + `nosniff` + `CSP sandbox`; PDF shablonlarida `th:utext` yo'q, tashqi resurs yo'q.
- Xato javoblari umumiy (`GlobalExceptionHandler:79-90`), loglarda parol/token yo'q; tashqi so'rovlar faqat Telegram va Expo (qat'iy manzil, timeout bor, TLS o'chirilmagan); CORS yo'q (boshqa domen rad etiladi); Next proksisi faqat `/api/*` (actuator tashqariga chiqmaydi), xavfsizlik sarlavhalari backend, Next va Caddy'da.
- Sir izlari: ishchi daraxt va butun git tarixida token/kalit/parolli URL naqshlari topilmadi; `.env`, keystore fayllari repoda yo'q (faqat `deploy/.env.example`).
