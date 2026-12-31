# SA4 — Xabarlar: shablonlar, kanallar, yuborish jurnali (reja, 24.12.2026, sessiya qarori)

Manba: `PLAN.md` → SA4; `design/superadmin/Sozlamalar 12b.dc.html` («Shablonlar»: roʻyxat A, tahrir B–E, xato K, yuklanish L),
`Sozlamalar.dc.html` (12a «Eʼlonlar» — kanallar, SMS belgilari, Telegram koʻrinishi), `Qoidalar.dc.html` («Xabarlar», «Ruxsatlar»:
«Sozlamalar — faqat Egasi»), `docs/v2/SA3-reja.md` (avto-vazifalar standart oʻchiq; SA3-2 «xabar — SA4»).

## Dizayn nimani talab qiladi
- **Shablonlar roʻyxati** — guruhlar (Toʻlovlar, Sinov va obuna, Takliflar, Murojaatlar, Platforma), har qatorda hodisa, qisqa tavsif, vaqt
  («Muddatdan 5 kun oldin» …), kanal belgilari (Email/SMS/Telegram · yoqilgan/oʻchirilgan), oxirgi oʻzgarish (sana, kim yoki «Standart»).
- **Tahrir** — kanal varaqlari (Email/SMS/Telegram, har biri «Bu kanal yoqilgan»), til varaqlari, matn maydoni, oʻzgaruvchilar roʻyxati
  (bosilganda kursor joyiga qoʻshiladi), notoʻgʻri oʻzgaruvchi — maydon xatosi va saqlash oʻchiq, toʻlov shablonida `{tolov_havolasi}` yoʻq —
  ogohlantirish (saqlashga toʻsqinlik qilmaydi), SMS belgilari hisobi (70 / 67), namuna qiymatlari bilan «Koʻrinish namunasi»,
  «Standartga qaytarish» (tasdiqlash oynasi), «Sinov xabarini yuborish», «Shablonni saqlash».
- Hodisa va vaqt tizimda qatʼiy (tahrirlanmaydi) — faqat matn va kanal yoqilgani.

## Qatʼiy chegaralar (egasi / ochiq savollar)
- **SMS — pullik provayder, egasi qarori kutiladi → yuborish kodi YOʻQ.** SMS matnlari saqlanadi va tahrirlanadi, kanal holati doim
  «Provayder ulanmagan».
- **Email — pochta xizmati tanlanmagan (SA1 dan ochiq savol).** Faqat `PlatformMailer` interfeysi va «sozlanmagan» amalga oshirish;
  SMTP/xizmatga ulanish yoʻq, kalit/parol kodga yozilmaydi (keyin faqat env).
- **Telegram** — mavjud bot (`yuzplus.telegram.bot-token`, env) — holat «Tayyor»/«Sozlanmagan»; yangi token yoʻq.
- **Avtomatik yuborish standart OʻCHIQ:** `yuzplus.platform.messages.auto-send` (env `YUZPLUS_PLATFORM_MESSAGES_AUTO_SEND`, `false`).
- Pul tegmaydi.

## Qarorlar (kichik, sessiya qabul qildi — hisobotda)
- **Ruxsat:** koʻrish va tahrir — `settings.manage` (faqat Egasi; Qoidalar «Sozlamalar — faqat Egasi»). Qolgan rollar — 403;
  ERP foydalanuvchisi (platforma xodimi emas) — 403.
- **Shablonlar 1-qismda — 11 ta** (dizayndagi 14 tadan «Murojaatlar» guruhidagi 3 tasi — SA5 bilan): Hisob-faktura yaratildi, Toʻlov eslatmasi,
  Toʻlov kechikdi, Avtomatik toʻxtatishdan oldin, Kompaniya toʻxtatildi, Sinov tugashidan oldin, Tarif narxi/limiti oʻzgarishi, Kompaniya
  administratori taklifi, Platforma xodimi taklifi, Texnik ishlar (faqat Telegram; ERP banneri — SA6), Hujjat yangi versiyasi.
  Kanallar va standart yoqilgani — dizayn jadvali boʻyicha.
- **Oʻzgaruvchilar** — dizayn nomlari (`{kompaniya_nomi}`, `{summa}`, `{tolov_muddati}`, `{hisob_faktura_raqami}`, `{tolov_havolasi}`,
  `{qolgan_kun}`, `{toxtatish_sanasi}` …); har shablonga ruxsat etilgan roʻyxat kodda (`MessageTemplate`). Roʻyxatda yoʻq oʻzgaruvchi —
  400 `msgTemplate.unknownVariable`.
- **Uch til:** uz-Latn va ru — majburiy; uz-Cyrl — ixtiyoriy: boʻsh boʻlsa lotinchadan avtomatik (`UzTranslit`, oʻzgaruvchilar `{…}`
  tegilmaydi). Email uchun mavzu (subject) majburiy.
- **Standart matn** bazada (`default_*`), tahrir qilingan matn alohida ustunda; `NULL` = standart. «Standartga qaytarish» — tahrirlarni
  oʻchiradi, kanallar yoqilgani saqlanadi (dizayn E).
- Kamida bitta kanal yoqilgan boʻlishi shart (`msgTemplate.noChannel`) — Qoidalar: tarif oʻzgarishi xabari majburiy.
- Bir vaqtda tahrir — shablon `version` (409 `msgTemplate.stale`).
- **Audit** — `platform.templateUpdate`, `platform.templateReset` (shu tranzaksiyada).

## Bosqichlar
- **SA4-1 (1-qism, shu sessiya):** P13 (`platform.message_template`, `platform.message_template_text`, 11 shablon × kanal, uz + ru
  standart matn), `MessageTemplate` + `MessageTexts` (oʻzgaruvchi tekshiruvi, namuna bilan koʻrinish, Cyrl, SMS qismlari),
  `PlatformMessageController`: `GET /api/platform/message-templates` (roʻyxat + kanal holatlari + autoSend),
  `GET …/{code}`, `PUT …/{code}`, `POST …/{code}/reset`; `PlatformMailer` (sozlanmagan); `/admin/settings/templates` sahifasi
  (roʻyxat, tahrir, koʻrinish, SMS hisobi, xato/yuklanish holatlari). Testlar: `MessageTextsTest`, `PlatformMessageIT`
  (403 rollar, ERP foydalanuvchisi, xato oʻzgaruvchi, stale, reset, audit), vitest.
- **SA4-2 (2-qism):** yuborish jurnali `platform.message_log` (shablon, kanal, kompaniya, qabul qiluvchi, holat SENT/FAILED/SKIPPED, sabab;
  faqat qoʻshiladi) va «Sinov xabarini yuborish» (Telegram — joriy xodimga, bot orqali); kompaniya administratorining Telegram chati
  (tenant `TelegramNotifier.personal`); SA3-2 hodisalariga ulash (WARNING → «Avtomatik toʻxtatishdan oldin», `platform.autoSuspend` →
  «Kompaniya toʻxtatildi», hisob-faktura → «Hisob-faktura yaratildi») — `auto-send` yoqilgandagina; Telegram tugma matni/havolasi;
  «Namuna» paneli holatini saqlash.
- **SA4-3 (egasidan keyin):** SMS provayder (Eskiz/Playmobile — shartnoma, pul), pochta xizmati (SMTP/servis — tanlov, env kalit).

## Egasini kutadi
1. SMS provayder tanlovi va shartnoma (pullik).
2. Pochta xizmati (SA1 dan ochiq): qaysi xizmat, yuboruvchi manzil, domen.
3. `{tolov_havolasi}` — Click/Payme/Uzum ulanmaguncha havola yoʻq (SA3: shartnoma va pul).

## Holat
- 24.12 06:00 oyna (A oqim, `ish/a-sa4-xabarlar`): reja yozildi; **SA4-1 bajarildi** — P13 (`message_template`, `message_template_text`,
  11 shablon / 24 kanal matni, uz + ru standart), `MessageTemplate`, `MessageTexts` (+ `MessageTextsTest`), `PlatformMailer` (sozlanmagan),
  `PlatformMessageController` (`GET/PUT /api/platform/message-templates[/{code}]`, `POST …/{code}/reset`, `settings.manage`),
  `PlatformMessageIT` (Qoʻllab-quvvatlash/Buxgalter/ERP foydalanuvchisi — 403, xato oʻzgaruvchi/kanalsiz/mavzusiz — 400, stale — 409,
  standart bilan bir xil — standart, reset kanallarni saqlaydi, audit); `/admin/settings/templates` (roʻyxat) va `/{code}` (tahrir: kanal/til
  varaqlari, oʻzgaruvchi chiplari, xato va toʻlov havolasi ogohlantirishi, SMS hisobi, namuna, standartga qaytarish), menyuda «Sozlamalar»;
  vitest (`messages.test.ts`, `template-editor-screen.test.tsx`). Kirill avtomatikda `{…}`, qisqartmalar (ERP, SMS) va havolalar lotincha qoladi.
  Qoldi: SA4-2 (yuborish jurnali, sinov xabari, SA3-2 hodisalariga ulash), SA4-3 (egasi).
- 24.12 14:00 oyna (A oqim, `ish/a-sa4-2`): **SA4-2 bajarildi** — P15 `platform.message_log` (faqat qoʻshiladi — UPDATE/DELETE trigger; qabul qiluvchi
  faqat turi + ichki id, telefon/chat/manzil yoʻq; `event_key` UNIQUE — takroriy hodisa bitta yozuv), `PlatformMessages` (billing hodisalari
  `AutoMessage` → tranzaksiyadan keyin: hisob-faktura yaratildi, avto-toʻxtatishdan oldin — kunlik vazifada, avto-toʻxtatish yoqilgandagina,
  kompaniya toʻxtatildi; faqat `auto-send` va shablonda kanal yoqilgan boʻlsa; Telegram — kompaniya direktorlariga, kompaniya tilida; SMS — SKIPPED
  «provayder ulanmagan», Email — «sozlanmagan»), `POST …/{code}/test` (joriy xodimga Telegram, 5/daqiqa), `GET …/{code}/log` (filtr holat/kanal);
  tahrir sahifasida «Sinov xabarini yuborish» (saqlanmagan oʻzgarish boʻlsa oʻchiq) va «Yuborishlar» jadvali. `{tolov_havolasi}` hozircha dastur
  manzili (onlayn toʻlov — egasi). Testlar: `PlatformMessageLogIT`, `PlatformMessageIT.autoSendOffWritesNothing`, `MessageTextsTest`, vitest.
  Qoldi: Telegram tugma matni/havolasi, «Namuna» paneli holatini saqlash, kompaniya administratori (direktordan boshqa) tanlovi; SA4-3 (egasi).
- 25.12 (A oqim, `ish/a-sa4-kichik` → develop 9280b038): **SA4-2 kichiklari bajarildi** (25.12 kechki oynada tasdiqlandi, kod oʻzgarmadi) —
  Telegram yuborish fonda (`PlatformMessages`: virtual oqimli `ThreadPoolExecutor`, navbat toʻlsa/xato — jurnalga, qayta urinish navbati
  `FOR UPDATE SKIP LOCKED`; `PlatformMessageLogIT.autoMessageIsSentInBackground`); `BillingDebtors.warn` — har kompaniya alohida try/catch
  (`BillingDebtorsWarningTest`); parallel yetkazish bir marta (`parallelDeliverSendsOnce`); Telegram tugmasi (matn kompaniya tilida, havola
  oʻzgaruvchidan; `telegramButtonIsSent`); «Namuna» paneli holati brauzer xotirasida (`features/platform/preview-pref.ts`).
  Qoldi: kompaniya administratori (direktordan boshqa) tanlovi; SA4-3 (egasi — SMS, Email).
