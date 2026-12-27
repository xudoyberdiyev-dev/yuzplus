# SA5 — Qoʻllab-quvvatlash: murojaatlar va SLA (reja va holat, 25.12.2026)

Manba: `PLAN.md` → SA5; dizayn `design/superadmin/Qo'llab-quvvatlash.dc.html` (A–M freymlar), `Qoidalar.dc.html` («Murojaatlar va SLA»,
«Xabarlar jadvali»), `Sozlamalar 12b.dc.html` («Murojaatlar» shablon guruhi), `docs/v2/SA4-reja.md`.

## Qoidalar (dizayndan)
- Holatlar: Yangi · Jarayonda · Mijoz javobi kutilmoqda · Hal qilindi · Yopilgan; «Ochiq» = birinchi uchtasi; son belgilari faqat ochiqlarni sanaydi.
- Birinchi javob muddati: Yuqori — 1 soat, Oʻrta — 4 soat, Past — 1 ish kuni (09:00–18:00, du–ju, Toshkent = 9 ish soati).
  30 daqiqadan kam qolsa — warning, oʻtsa — danger (ikonka + soʻz).
- «Mijoz javobi kutilmoqda»: 3 kundan keyin eslatma, 7 kundan keyin avtomatik «Hal qilindi». Hal qilingandan keyin mijoz yozsa — avtomatik «Jarayonda».
- Masʼul tayinlash va yopish — Egasi va Qoʻllab-quvvatlash (`support.assign`); javob, ichki eslatma, murojaat yaratish — barcha rollar (`support.work`).

## Qarorlar (sessiya, kichik — hisobotda)
- Muddat yaratilganda hisoblanib saqlanadi; ustuvorlik oʻzgarsa (javob hali yoʻq) — yaratilgan vaqtdan qayta hisoblanadi.
- Kompaniya ERP’dan yuborgan murojaat — ustuvorlik «Oʻrta» (xodim oʻzgartiradi). Ochiqdan toʻgʻridan-toʻgʻri «Yopilgan» yoʻq (avval «Hal qilindi»).
- Yopilgan murojaatga yozib boʻlmaydi (409) — yangi murojaat.
- SLA buzilishi ogohlantirishi — yangi shablon `SUPPORT_SLA_BREACH` (Telegram): masʼulga, masʼulsiz — barcha faol Egasi va Qoʻllab-quvvatlash xodimlariga
  (1-kompaniyadagi xodim yozuvi orqali). Mijozga: `SUPPORT_REPLY`, `SUPPORT_WAITING`, `SUPPORT_AUTO_RESOLVED` (Telegram — murojaatchiga; SMS —
  provayder ulanmagan). Hammasi SA4 navbati orqali, faqat `auto-send` yoqilganda.
- Avtomatik tekshiruv (5 daqiqada) — `yuzplus.platform.support.sweep` (standart yoqilgan; xabar yuborish baribir `auto-send` ga bogʻliq).
- Kompaniya tomoni — `/help` («Yangi imkoniyatlar» kaliti; profil sahifasida havola). Menyuga band qoʻshilmadi (UI-1 tasdiqlangan menyu) — egasi soʻrasa.

## Bosqichlar
- **SA5-1 (shu qism):** P18 (`support_ticket`, `support_message` — faqat qoʻshiladi, 4 shablon, outbox qabul qiluvchisi), `SupportRules`,
  `PlatformSupport`, `PlatformSupportController` (`/api/platform/support/*`), `CompanySupportController` (`/api/support/*`), `/admin/support`, `/help`.
- **SA5-2 (egasi qarori 27.12.2026 #7 — bajarildi, faqat koʻrish):** kompaniya nomidan kirish — faqat kompaniya ruxsati bilan, 1 soat, oʻzi yopiladi, har harakat auditda.
  - P27: `platform.support_access_grant` (Direktor / Bosh administrator beradi, 1 soat, erta bekor qilish, bir vaqtda bitta — kompaniya qatori qulfi),
    `platform.support_session` (bir martalik token, faqat SHA-256 xeshi, 2 daqiqa; sabab majburiy, murojaat ixtiyoriy — shu kompaniyaniki).
  - API: kompaniya `GET/POST /api/support/access`, `POST /api/support/access/revoke` («Yangi imkoniyatlar»; `/help` sahifasida karta);
    platforma `GET /api/platform/companies/{id}/support-access`, `POST …/support-access/session` (`impersonate.view`);
    ERP `POST /api/auth/support-session` (token → seans, permitAll), `GET /api/auth/support-session` (banner).
  - Seans: alohida sessiya (shu brauzerdagi oldingi sessiya — platforma ham — yopiladi; tavsiya: havolani yashirin oynada ochish). Principal — ruxsat
    bergan xodimning koʻrish doirasi, ism — platforma xodimi; `SessionFreshnessFilter` qayta oʻqimaydi.
  - `SupportSessionFilter` (har soʻrov): ruxsat muddati / bekor qilingani / xodim faol va `impersonate.view` / sessiya kompaniyasi = seans kompaniyasi —
    «Yangi imkoniyatlar» kaliti hali yoqilgan / ruxsat bergan xodim hali faol va Direktor yoki Bosh administrator —
    aks holda seans yopiladi (EXPIRED/REVOKED/STAFF/COMPANY/FEATURE_OFF/GRANTER) va 401 `supportAccess.ended`. Token almashtirishda ham shu
    tekshiruvlar (kalit oʻchiq / ruxsat beruvchi oʻzgargan — 401). Real vaqt oqimi `GET /api/notifications/stream` seansda 403 (ruxsat beruvchining
    shaxsiy bildirishnomalari, 30 daqiqalik ulanish); frontend seansda SSE ga ulanmaydi (`setLiveDisabled`). GET/HEAD/OPTIONS dan boshqasi — 403 `supportAccess.readOnly`
    (istisno: `POST /api/auth/logout` — LogoutHandler, sabab LOGOUT). Audit: start/end/denied va har API guruhi birinchi marta (`supportAccess.view`) —
    kompaniya `audit_log` va `platform_audit`; soʻrovlar/rad etilganlar soni seans qatorida, Direktor tarixni koʻradi.
  - **Koʻrish doirasi:** ruxsat bergan xodimning ruxsatlari va filiallari (tannarx ham — Direktor koʻradigan hamma narsa) seans boshida qotiriladi
    (rol keyin oʻzgarsa qayta oʻqilmaydi), lekin har soʻrovda ruxsat beruvchining holati va roli tekshiriladi — bloklansa yoki Direktor/Bosh
    administrator boʻlmay qolsa seans GRANTER bilan yopiladi.
  - **Kalit oʻchirilsa:** ochiq seanslar keyingi soʻrovda FEATURE_OFF bilan yopiladi, berilgan tokenlar almashtirilmaydi; Direktor kalitdan qatʼi
    nazar tarixni koʻradi va ruxsatni bekor qiladi (yangi ruxsat — faqat kalit yoqilganda).
  - **Qattiqlashtirish (3-tur):** filtr yoʻl qarorlarini dekodlangan, normallashtirilgan yoʻl boʻyicha qiladi (`/api/notifications/str%65am` ham
    oqim); `NotificationController.stream` ham seansda 403 (ikkinchi qatlam). Seansda `GET /api/notifications` boʻsh roʻyxat,
    `GET /api/profile/sessions` 403 (ruxsat beruvchining shaxsiy maʼlumoti). Eksport / fayl yuklab olish (`…/export`, `…/pdf`, `.xlsx` …) har
    safar `supportAccess.export` (yoʻli bilan) auditga. `POST /api/auth/support-session` filtrdan oʻtkaziladi — shu brauzerdagi oldingi
    seans REPLACED bilan yopiladi.
  - **Shaxsiy maʼlumot (4-tur):** ichki xabarlar (DM) **koʻrish doirasiga kirmaydi** — seansda `/api/messages/**` 403
    `supportAccess.privateMessages` (rad etilgan sifatida auditga); istisno — hujjat izohlari (`/docs/{type}/{id}/comments`, `/count`,
    `/doc-cards` — kompaniya maʼlumoti). Frontend seansda «Xabarlar» belgisi, menyu bandi va sahifasini koʻrsatmaydi. Ruxsat beruvchi
    (sessiyada `yuzplus.supportSession.granter`, yordamchi `AuditLog.hidesPersonalOf`) uchun `GET /api/profile` da telefon, email,
    tugʻilgan sana, oxirgi kirish, PIN va parol sanalari, `GET /api/me/telegram` da ulanish (linked=false, username yoʻq), xodim
    kartasida PIN sanasi berilmaydi. **Qaror:** kirish IP manzili va qurilmasi seansda **hamma xodimlar uchun** yashiriladi
    (`/api/employees/{id}/journal` kirishlari, `/api/audit` va `/export` — `ip` yoʻq, yangi qiymatdan `device` olib tashlanadi, qidiruv ham
    shu qiymat boʻyicha) — bitta qoida, ruxsat beruvchini aniqlashga bogʻliq emas. Yuklab olish auditi javobdan keyin: muvaffaqiyatli
    javobda `Content-Disposition` bor yoki turi JSON ham, `text/event-stream` ham emas boʻlsa — har safar `supportAccess.export`
    (yoʻl va id bilan), yoʻl nomidan qatʼi nazar (fayl, rasm, zip, shablon). Metod tekshiruvi — aniq `GET/HEAD/OPTIONS`.
  - **Audit va maxfiylik (5-tur):** koʻrish guruhi faqat 2xx javob va mos handler naqshidan (`BEST_MATCHING_PATTERN_ATTRIBUTE`, `{id}` siz);
    mavjud boʻlmagan yoʻllar guruh hosil qilmaydi. **Qaror:** guruhlar toʻplami 200 ga yetsa seans yopilmaydi — yangi guruh har soʻrovda
    auditga yoziladi (oddiyroq, ish uzilmaydi). Yuklab olish auditi tana yuborilishidan **oldin** (javob oʻrami: birinchi
    `getOutputStream/getWriter/flushBuffer`), maʼlum eksport yoʻllari — controllerdan oldin; audit yozilmasa javob tozalanadi, 500, fayl
    berilmaydi (fail-closed). Oddiy koʻrish auditi xatosi javobni buzmaydi (log). Seans audit yozuvlari alohida tranzaksiyada. Ruxsat
    beruvchining telefon, email, tugʻilgan sana, oxirgi kirish vaqti — `GET /api/employees` (roʻyxat, eksport) da berilmaydi; `/api/audit`
    va `/export` da uning xodim yozuvlari (`employee.*`, `profile.update`) eski/yangi qiymatidan shu kalitlar olib tashlanadi, qidiruv ham
    ularni topmaydi. `/api/shell` da shaxsiy xabarlar va vazifalar soni 0. Profil «Sessiyalar» roʻyxatida yordam seansi `support=true`
    («Yordam sessiyasi» belgisi); «Boshqalarini tugatish» uni ham yopadi (REVOKED, ikkala auditga `supportAccess.end`).
  - **Audit:** seans ichida yozilgan har `audit_log` yozuviga (markaziy `AuditLog`) `new_value.supportSession` = seans id qoʻshiladi.
  - **Tarix:** faolsizlik (30 daq, Spring sessiyasi oʻzi tugaydi) yoki ruxsat muddati tufayli yopilgan, lekin qatori ochiq qolgan seans tarixda
    `ended_at ?? least(ruxsat muddati, oxirgi soʻrov + 30 daq)` bilan, sabab IDLE/EXPIRED koʻrsatiladi (qator oʻzgarmaydi).
  - Qolgan: «Tahrirlash» rejimi (Egasi ruxsati bilan), «platforma seansi tugasa nomidan kirish ham tugaydi» (alohida brauzerda bogʻlash yoʻq — hozir
    xodim bloklansa / ruxsati olinsa tugaydi), murojaat sahifasidan «Ruxsat soʻrash» tugmasi, GET bilan oʻzgartiradigan endpointlar auditi.
- Keyin: shablon javoblar menyusi, fayl biriktirish, email/Telegram orqali kelgan murojaatlar va «Kompaniyaga biriktirish», murojaat yaratish oynasi (UI — API tayyor).
