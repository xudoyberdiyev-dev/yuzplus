# Integratsiya xavfsizligi (XH-4)

Egasi 21.12.2026 14:17: «kiber hujumlarga uchramasligi uchun yaxshilab himoyalash kerak». Bu hujjat — tashqi tizimlar
(1C, bank, Didox/Soliq, Telegram, kelajakdagi «Ochiq API» — V2Q) bilan ishlashning majburiy qoidalari. V2Q «Ochiq API»
shu qoidalar bilan quriladi; mavjud integratsiyalar shu roʻyxat boʻyicha tekshiriladi.

## 1. API kalitlar (tashqi tizim → 100+)

| Qoida | Qanday |
|---|---|
| Har kompaniyaga alohida kalit | kalit kompaniya sxemasidagi jadvalda; bir kompaniya kaliti boshqa kompaniyaga kirmaydi (TenantContext) |
| Bazada faqat xesh | `uz.yuzplus.shared.security.ApiKeys`: `yp_<12 hex prefiks>_<256 bit sir>`; saqlanadi — prefiks + SHA-256; toʻliq kalit faqat yaratilganda **bir marta** koʻrsatiladi |
| Ruxsat doirasi | har kalitga ruxsatlar roʻyxati (masalan `orders.read`, `stock.read`) — xodim ruxsatlari kabi, `@PreAuthorize` bilan |
| Muddat | `expires_at` majburiy (standart 1 yil); muddati oʻtgan kalit — 401 |
| Almashtirish | yangi kalit yaratiladi, eskisi 7 kungacha parallel ishlaydi, keyin bekor qilinadi |
| Oxirgi ishlatilgan vaqt | har soʻrovda `last_used_at` (daqiqasiga bir marta yangilanadi) — Sozlamalarda koʻrinadi |
| Bekor qilish | darhol; audit yoziladi (kim, qachon) |
| Chastota cheklovi | kalit boʻyicha `RateLimits` (daqiqasiga) |
| Uzatish | faqat `Authorization: Bearer yp_…` sarlavhasi, faqat HTTPS; URL parametrida kalit qabul qilinmaydi |

## 2. Webhook’lar (100+ → tashqi tizim va aksincha)

- Imzo: `uz.yuzplus.shared.security.WebhookSignature` — HMAC-SHA256(`"<unix soniya>.<tana>"`), sarlavhalar
  `X-Yuzplus-Timestamp` va `X-Yuzplus-Signature: v1=<hex>`.
- Qabul qiluvchi vaqt tamgʻasini ±5 daqiqa ichida tekshiradi (qayta yuborish hujumi), imzoni doimiy vaqtda solishtiradi.
- Webhook sir kaliti har obuna uchun alohida. HMAC uchun sirning oʻzi kerak boʻlgani sababli u bazada ochiq holda emas,
  env’dagi master-kalit bilan (AES-GCM) shifrlangan holda saqlanadi; master-kalit kodda va bazada yoʻq.
- Kiruvchi webhook (masalan Telegram): sir sarlavha (`secret_token`) majburiy, notoʻgʻri boʻlsa — 401 va hech narsa
  bajarilmaydi (V5-5 da qilingan).
- Bir xil hodisa ikki marta kelishi mumkin — qabul qiluvchi `event_id` boʻyicha idempotent ishlaydi.

## 3. Tashqi xizmat kalitlari

- Telegram bot tokeni, Didox/Soliq, SMS, bank kalitlari — **faqat env** (Railway Variables / GitHub Secrets); kodda,
  bazada, logda, xato matnida yoʻq. `gitleaks` (XH-2) har push’da tekshiradi.
- Kalit almashtirilganda eski kalit xizmat tomonida bekor qilinadi.
- **Istisno — mijoz (kompaniya/filial) kalitlari (INT-0, 22.12.2026):** Asl Belgisi (keyin Didox) kalitini mijozning oʻzi
  Sozlamalar → «Integratsiyalar» da kiritadi, shuning uchun u env’da emas, bazada saqlanadi — faqat shifrlangan holda:
  - jadval `integration_connection` (V186), filial × provayder; shifr **AES-256-GCM** (tasodifiy 12 bayt nonce, AAD = `kompaniya:filial:provayder`),
    master-kalit faqat env’da: `YUZPLUS_INTEGRATION_MASTER_KEY` (base64, 32 bayt; Railway Variables). Berilmasa ilova ishlaydi,
    faqat kalit kiritish taqiqlanadi («integration.masterKeyMissing»). Master-kalit almashsa eski kalitlar ochilmaydi — qayta kiritiladi.
  - kalit API javobida hech qachon qaytmaydi (faqat oxirgi 4 belgi), logga va xato matniga yozilmaydi; ulash/uzish/tekshirish — auditda (kalitsiz).
  - ruxsat — `integrations.manage` (standart: Direktor, Bosh administrator); «Yangi imkoniyatlar» kaliti ortida.
  - tashqi manzil (`YUZPLUS_ASL_BELGISI_BASE_URL`) boʻsh — soʻrov yoʻq; timeout bilan; xizmat ishlamasa holat «Xato» + sabab, ERP toʻxtamaydi.
    «Ulanishni tekshirish» (va ulash) — filial × provayder boʻyicha daqiqasiga 1 marta (Asl Belgisi cheklovi 100 / sutka).
    Javobda STIR boʻlmasa — «Xato» (fail-closed). Faqat oʻqiydigan usullar; davlat tizimida oʻzgartiradigan usullar yozilmaydi.

## 4. Loglar

- Logga yozilmaydi: parol, PIN, token, API kalit, cookie, `Authorization` sarlavhasi, toʻliq telefon raqami, pasport/STIR
  (faqat oxirgi 4 belgi), soʻrov tanasi (pul summalari va mijoz maʼlumoti boʻlishi mumkin).
- Kunlik xatolar xulosasi (Telegram, P4) — shaxsiy maʼlumotsiz.

## 5. Kirish himoyasi (XH-3, bogʻliq)

- Login boʻyicha: 5 xato → 15 daqiqa yopiq (`LoginThrottle`).
- IP boʻyicha: 15 daqiqada 30 xato kamida 5 xil loginga → manzil 15 daqiqa yopiq (`LoginIpThrottle`); ichki/lokal manzillar
  cheklanmaydi (proksi ortida hammaniki bir xil boʻlishi mumkin — productionda `YUZPLUS_FORWARD_HEADERS` toʻgʻri sozlanishi shart).
- Oson parollar va login=parol rad etiladi (`PasswordPolicy`).
- Login/IP yopilganda va direktor/administrator yangi qurilmadan kirganda — direktorlarga Telegram (`SecurityAlerts`).

## Holat (21.12.2026)

- ✅ `ApiKeys`, `WebhookSignature` + unit testlar (`IntegrationSecurityTest`).
- ⏸ API kalitlar jadvali, Sozlamalar sahifasi va Bearer filtri — V2Q «Ochiq API» bilan (egasi «boshla» deganda).
