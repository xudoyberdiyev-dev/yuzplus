# INT1 + INT2 — Asl Belgisi va Didox (reja, 22.12.2026)

Holat: **TASDIQLANDI — egasi 22.12.2026 14:40, mijoz rozi.** INT-0/INT-1 — navbatda (SA dan keyin); INT-2…4 — Didox tokeni, API hujjati va sinov serveri kelgach.
Manba: egasi bergan tadqiqot «Didox va Asl belgisi API boʻyicha 15 savol» https://claude.ai/artifact/YUyvyq7shah6EZM1r6NdRF (22.12.2026).
Qayta tekshirildi (22.12): API kalit 90 kun va roli, faktura tekshiruvi — CRPT Turon yordam markazi; Didox narxi — buxgalter.uz solishtiruvi. Didox API’ning oʻzi (token, maydonlar, sinov serveri) **rasmiy tasdiqlanmagan**.

## 1. Asosiy xulosa: bu bitta zanjir
Markirovkali dori topshirilganda kodlar hisob-fakturaga yoziladi, xaridor ERI bilan tasdiqlaydi va tovar uning balansiga oʻtadi. Asl Belgisi API’si orqali topshirish yoʻq.
- **Asl Belgisi API** — koʻrish va tekshirish: kod holati, egasi, quti ichidagi kodlar.
- **Didox** — yuborish: kodlar yozilgan faktura.
- **Bitta kod xato boʻlsa, butun faktura roʻyxatga olinmaydi.** Shuning uchun eng katta foyda — kodlarni fakturadan OLDIN tekshirish.

## 2. Nima kerak, kimdan
| Narsa | Kim oladi | Izoh |
|---|---|---|
| Didox hamkor tokeni, sinov kirishi, API hujjati | Egasi | (78) 148-49-00 yoki t.me/Didox_account (saytida eʼlon qilinmagan kontakt — telefon orqali tasdiqlansin) |
| CRPT Turon hamkorlik memorandumi, sinov muhiti | Egasi | partners@crpt-turon.uz |
| E-IMZO domen kaliti (100+ domeni uchun) | Egasi | «Yangi texnologiyalar» markazi |
| Asl Belgisi API kaliti | Mijoz | Alohida texnik foydalanuvchi, roli «Observer» (faqat koʻrish) + «Participant's API key manager»; 90 kungacha |
| Didox’ga kirish | Mijoz | Usuli Didox bilan aniqlanadi (8-boʻlim) |
| ERI kaliti | Mijozda QOLADI | Imzo uning kompyuterida; 100+ ga hech qachon berilmaydi |

## 3. Bosqichlar
### INT-0 — «Integratsiyalar» sahifasi (umumiy asos)
- Sozlamalar → Integratsiyalar: ulash, uzish, holati, oxirgi xato, «Ulanishni tekshirish». Faqat Direktor / Bosh admin.
- Kompaniya kalitlari: AES-GCM bilan shifrlangan, master-kalit env’da; kiritilgach qayta koʻrsatilmaydi (faqat oxirgi 4 belgi); logda yoʻq; audit. `docs/xavfsizlik/integratsiya.md` 3-boʻlimiga shu istisno qoʻshiladi (hozir «faqat env» — bu platforma kalitlari uchun).
- Tashqi soʻrovlar navbat orqali: qayta urinish, cheklov, tashqi xizmat ishlamasa ERP toʻxtamaydi.

### INT-1 — Asl Belgisi: faqat tekshirish (BIRINCHI)
- Markirovkadan keyin, faktura oldidan: kod bor-yoʻqligi, holati, **egasi bizmi**, tovar (GTIN) mosligi. Natija qator boʻyicha: «3 ta kod muammoli» + sababi + nima qilish.
- Soʻrovlar 1 000 tadan toʻplanadi; cheklov sozlanadigan (hozir soniyasiga 100, 10 ga tushishi rejalashtirilgan → boshidan 10 ga moslab yoziladi).
- Quti kodi → ichidagi donalar (100 tagacha quti bir soʻrovda).
- Kalit muddati: 14 kun oldin ogohlantirish; API orqali yangilash (`…/api-keys/refresh`, rasmiy hujjatda bor — 9-boʻlim).
  - **Holat (23.12.2026, `ish/b-int1-kalit`):** muddat nazorati QILINDI — `AslKeyExpiryWatch` har kuni 07:10 (Toshkent): `api-keys/check` kuniga ≤ 1 marta har ulanishga (sozlama `yuzplus.integration.asl-belgisi.key-check.enabled` / `YUZPLUS_ASL_BELGISI_KEY_CHECK_ENABLED`, standart **oʻchiq** — mijoz kaliti bilan haqiqiy soʻrov, roziligidan keyin yoqiladi); 14/3/1 kun qolganda va tugaganda `integrations.manage` egalariga bildirishnoma (har muddat × bosqich bir marta); tugagan kalit — tashqi soʻrovsiz «Xato: kalit muddati tugagan»; API `keyDaysLeft`/`keyExpiringSoon`, kartada ogohlantirish. **Qolgan:** `api-keys/refresh` (rasmiy javob formati tasdiqlanmagan).
- Standart — **ogohlantirish rejimi** (buyurtma toʻxtamaydi); qatʼiy rejim — sozlama.
- **Qabul mezoni:** xato, begona va takror kod fakturadan oldin topiladi; xizmat ishlamasa buyurtma davom etadi.

### INT-2 — Didox: faktura yuborish
- 100+ dagi hisob-fakturadan Didox qoralamasi (oddiy ESF / farmatsevtika ESF) → odam koʻradi → E-IMZO bilan imzolaydi → holat 100+ da.
- Holatlar soʻrab turiladi (webhook topilmagan): Qoralama / Mijoz imzosini kutyapti / Imzolangan / Rad etilgan. Rad etilsa — sababi va buxgalterga vazifa.
- Bir faktura ikki marta yuborilmaydi (tashqi ID, idempotentlik, parallel test). Summa va QQS 100+ dan, qayta hisoblanmaydi.
- Oylik hujjat soni koʻrsatiladi (Didox tarifi: 10 tagacha bepul, keyin 800 → 350 soʻm; mijoz toʻlaydi).
- **Qabul mezoni:** sinov serverida 20 ta faktura, jumladan markirovkali va kasr miqdorli, summasi tiyinigacha mos.

### INT-3 — Kirim: yetkazib beruvchining fakturasi
- Didox’dagi kiruvchi ESF → kirim yoki KK qoralamasi (nom, miqdor, narx, kodlar). Kodlar reyestri — MK1/MK3 bilan bitta ish.
- Skanerlangan kodlar fakturadagi bilan solishtiriladi; farq koʻrsatiladi. ESF’ni tasdiqlash — faqat odam, ERI bilan.

### INT-4 — Qaytarish va hisobdan chiqarish
- Markirovkali qaytarish — qoʻshimcha («manfiy») ESF; undagi kodlar asl ESF’dagi bilan mos boʻlishi shart.
- Muddati oʻtgan/brak kodlar: hozir Soliq kabinetida; API chiqsa qoʻshiladi.

## 4. Tartib va nega
1. **INT-0 + INT-1** — hujjati ochiq, kalitni mijoz oʻzi yaratadi, shartnoma kutilmaydi.
2. **INT-2** — Didox tokeni va hujjati kelgach. Soʻrov HOZIR yuboriladi, chunki kutish vaqti nomaʼlum.
3. **INT-3**, keyin **INT-4**.

Sinov muhiti berilmasa, INT-1 mijozning haqiqiy kaliti bilan faqat oʻqish rejimida sinaladi (egasi va mijoz roziligi bilan). INT-2 sinov serverisiz production’da SINALMAYDI.

## 5. Umumiy asos va soha moduli
INT-0 va INT-2 — umumiy asos (faktura hammaga kerak). INT-1 — «Markirovka» moduli yoqilganlarga. Operator adapteri umumiy interfeys bilan: keyin Faktura.uz va boshqalar qoʻshilishi mumkin.

## 6. Xavflar
- Didox javoblari ochiq koddan olingan → API hujjati qoʻlga tegmaguncha INT-2 kodi yozilmaydi.
- Didox paroli orqali kirish kerak boʻlib chiqsa, parol saqlash xavfi → avval parolsiz yoʻl (E-IMZO kirish yoki alohida ruxsat) soʻraladi; boʻlmasa shifrlangan holda va mijoz roziligi bilan.
- API kalit 90 kunda tugaydi → ogohlantirish va yangilash.
- Majburiy sanalar (VMQ-149) lex.uz asl ilovasi bilan solishtirilsin; yuridik savollar — mijoz buxgalteri/yurist.

## 7. Egasining 3 ta xati
1. Didox: token, sinov kirishi, API hujjati, narx, shartnoma.
2. CRPT Turon: memorandum, sinov muhiti.
3. Mijoz: Didox yoki boshqa operatormi; oyiga nechta faktura; Asl Belgisi kabineti va «Observer» foydalanuvchi ocha oladimi; kim imzolaydi va qaysi kompyuterda.

## 8. Didoxdan hal qiluvchi javoblar
1. Bitta token bilan koʻp kompaniyaga xizmat rasman mumkinmi va mijoz parolsiz ulana oladimi?
2. Token/API uchun alohida toʻlov bormi?
3. Markirovka va quti kodlari API’da qaysi maydonda?
4. Koʻp fakturani bir martada imzolash bormi?

## 9. Asl Belgisi API usullari (xTrace Open API v1.45.0, 14.09.2026, rasmiy PDF; 22.12 da oʻqildi — 1–9-boʻlimlari, 10–12 (tovar, hujjat, kontragent) kod oldidan oʻqilsin)
PDF: https://help.crpt-turon.uz/hc/en-us/article_attachments/50850611073041

**Ishlatamiz (faqat oʻqish + kalit):**
| Vazifa | Usul | Rol | Cheklov |
|---|---|---|---|
| Kalit shu kompaniyanikimi va qachon tugaydi | GET `/public/api/v1/party/parties/tin/api-keys/check` | Default | 100 / sutka |
| Kalitni yangilash | POST `/public/api/v1/party/parties/tin/api-keys/refresh` | API key manager | 100 / sutka |
| Kod haqida umumiy maʼlumot | POST `/public/api/cod/public/codes` | Default | 1 000 kod / soʻrov |
| Kod haqida batafsil | POST `/public/api/cod/private/codes` | Observer («Marking Codes») | begona kodda 307 |
| Quti ichi va egasi | POST `/public/api/cod/nested-codes/owner-check` | Observer («Marking Codes») | 100 kod / soʻrov |
| Toʻliq kodlarni tekshirish | `/public/api/v1/code-verification/verify` | Observer («Marking Codes») | HTTP usuli kodda aniqlansin |
| Bizdagi kodlar roʻyxati | `/public/api/cod/exports` (+ status, result) | Observer («Marking Codes») | 100 / s (10 ga tushadi) |

**ISHLATMAYMIZ (yozadigan usullar):** kod buyurtmasi, qoʻllash/agregatsiya/disagregatsiya hisobotlari, kod maʼlumotini tuzatish, kod oʻtkazish soʻrovi, AIC. Mijoz kalitida ularning rollari ham berilmasin.

## 10. Didox javobi va API hujjati (22.12.2026 15:51 — akkaunt menejeri Telegram’da; hujjat https://api-docs.didox.uz/ru/home, ochiq)
**Narx va token:** hamkor tokeni 250 000 soʻm/oy — 1 mln soʻrovgacha; oshsa har 100 000 soʻrovga +30 000 soʻm/oy. Bitta tokenni bir nechta korxonaga ishlatish mumkin. Ariza (PDF, muhr/imzo) — **toʻlaydigan korxona nomidan**. 8-boʻlimdagi 1- va 2-savol — javob olindi.
**Ariza IP soʻraydi** (test va production). Railway’da doimiy chiqish IP faqat Pro tarifda → IP majburiymi, Didox’dan aniqlansin.
**Serverlar:** sinov `https://testapi3.didox.uz/`, production `https://api-partners.didox.uz/`. Har soʻrovda `Partner-Authorization` + `user-key`.
**Kirish:** `POST /v1/auth/{taxId}/token/{locale}` — E-IMZO imzosi bilan, **parolsiz**; token 360 daqiqa. Parol bilan usul bor, lekin ISHLATILMAYDI (parol saqlanmaydi).
**Imzo:** E-IMZO brauzerdan (`wss://127.0.0.1:64443`, `create_pkcs7`) → `POST /v1/dsvs/timestamp` → `POST /v1/documents/{id}/sign`. ERI buxgalter kompyuterida qoladi. Birinchi imzodan oldin Didox ofertasi imzolangan boʻlishi shart. Kiruvchi hujjat uchun E-IMZO ≥ 6.3.5.
**Hujjat:** `POST /v1/documents/{docType}/create/{locale}` — qoralama. Turlar: **008 — ESF (FARM)**, 002 — aktsiz ESF. 008 da `Serial`, `BaseSumma` (bazaviy narx), `ProfitRate`, `DispenseType`, `HasMarking`, `Marks`. Roʻyxat/holat — `GET /v2/documents` (1 hamkor imzosini kutadi, 3 imzolangan, 4 rad etilgan, 40 haqiqiy emas); webhook hujjatda koʻrilmadi → soʻrab turiladi, soʻrovlar soni 1 mln chegarasiga hisoblansin.
**Hali ochiq (Didox’dan soʻraladi):** `Marks` toʻldirilgan namunasi (dona/quti kodlari); toʻlov qachondan boshlanadi va sinov bepulmi; IP majburiymi; hujjat uchun alohida toʻlov (mijoz tarifi) qoladimi; koʻp fakturani birdan imzolash.

### 10.1 Didoxning ikkinchi javobi (22.12.2026 16:21)
- **Test token 2 oy bepul**, keyin production tokeniga toʻlov (250 000 soʻm/oy). Tartib: avval testda, keyin production’da.
- **IP manzil majburiy emas** → Railway’da doimiy IP (Pro tarif) shart emas.
- Bitta token — bir nechta korxona; ariza toʻlaydigan korxona nomidan.
- Hali javobsiz: `Marks` namunasi, hujjat boʻyicha alohida tarif, koʻp fakturani birdan imzolash, YaTT nomidan ariza, test serverida kirish uchun korxona/ERI.
- Test token GitHub Secrets’ga (`DIDOX_TEST_PARTNER_TOKEN`) egasi tomonidan qoʻyiladi; bulut sessiyasidan testapi3’ga tarmoq yopiq boʻlishi mumkin → sinov GitHub Actions orqali. Chatga va kodga yozilmaydi.
- INT-2 sharti: INT-0 tugagan + test token kelgan. 2 oylik muddat token berilgan kundan → token INT-0 tayyor boʻlganda olinsa yaxshi.

### 10.2 Didoxning uchinchi javobi (22.12.2026 16:47)
- YaTT nomidan ariza — **mumkin**. Shartnoma tuziladi; bepul 2 oy **shartnomadan keyin** boshlanadi.
- Test serveriga kirish — yoʻriqnoma test token bilan birga beriladi. Shartnomadan keyin Didox dasturchilari bor texnik guruh ochiladi — `Marks` formati va koʻp fakturani imzolash oʻsha yerda soʻraladi.
- Toʻlov: 250 000 soʻm/oy, 1 mln soʻrov. Hujjat boʻyicha korxona tarifi alohida qoladimi — **aniq javob yoʻq**, shartnoma matnidan tekshirilsin.
- Shartnoma imzolanishidan oldin tekshiriladi: toʻlov boshlanish sanasi, avtomatik uzayish, bekor qilish, 2 oydan keyin majburiyat, narx oʻzgarishi, javobgarlik, maʼlumot maxfiyligi.
