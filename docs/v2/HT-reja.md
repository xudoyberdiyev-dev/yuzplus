# HT — Hududiy savdo tahlili: HT-1…HT-3 batafsil rejasi (19.12.2026)

PLAN.md: «Har bosqich oldidan batafsil reja egasiga». Shu hujjat — HT-1…HT-3 rejasi va 19.12 14:00 oynasida qilingan ish.

## Qilindi (19.12.2026, develop, kalit ortida)
| # | Nima | Qayerda |
|---|---|---|
| HT-1a | `district` jadvali (viloyat → tuman/shahar, SOATO, uz/ru nomi) — **boʻsh**, mavjud maʼlumot oʻzgarmaydi | `V165__ht_district_customer_point.sql` |
| HT-1b | Mijozda yangi ustunlar: `district_id`, `geo_lat`, `geo_lng`, `geo_source` (DRIVER / AGENT / MANUAL), `geo_at` (toʻliq yoki boʻsh — CHECK) | V165 |
| HT-1c | Mijoz kartasida «Tuman / shahar» va «Xaritadagi nuqta» (faqat «Yangi imkoniyatlar» yoqilganda) | `counterparty-card.tsx`, `/api/counterparties/{id}` |
| HT-3 | Haydovchi bekatni «Yetkazildi» / «Qisman» belgilaganda GPS (aniqlik ≤ 100 m) — mijoz nuqtasi **boʻsh boʻlsa** yoziladi; qoʻlda yoki avval yozilgan nuqta ustidan yozilmaydi | `catalog.CustomerLocations`, `Trips.addPoint`, `OrderIT` |

Mavjud 14 ta viloyat (`region`, V5) — oʻzgarishsiz ishlatiladi (ISO kod hozircha kod ichida nom boʻyicha moslanadi, bazaga yozilmaydi).

## Egasi tasdigʻi kerak (production maʼlumoti)
1. **Tumanlar roʻyxati.** Qoralama: `docs/v2/HT-tumanlar-qoralama.csv` — xarita manbasidagi 199 ta tuman/shahar, uz-Latn nomi (qoralama). Manbada xatolar bor: Bektemir, Mirobod, Sergeli, Uchtepa Toshkent viloyatiga qoʻyilgan (aslida Toshkent shahri); Yangihayot, Boʻzatov, Taxiatosh, Tuproqqalʼa va boshqa yangi tumanlar yoʻq. Rasmiy SOATO roʻyxati bilan solishtirib tasdiqlang — keyin V166 bilan yangi jadvalga qoʻshiladi (mavjud qiymat oʻzgarmaydi, faqat yangi qatorlar).
2. **Mavjud mijozlarning erkin «hudud» qiymatlari** → tuman: HT-2 sahifasi orqali operator tasdiqlaydi (avtomatik yangilanmaydi).
3. **Yangi mijozda tuman majburiy** — tumanlar roʻyxati yuklangandan keyin yoqiladi (hozir roʻyxat boʻsh, shuning uchun majburiy emas).

## Keyingi qadamlar
- **HT-1d** (roʻyxat tasdiqlangach): V166 — tumanlar; mijoz formasida viloyat → tuman tanlovi (faqat shu viloyat tumanlari), yangi mijozda majburiy (kalit ortida).
- **HT-2 «Hududlarni belgilash»** (Sozlamalar / Mijozlar ichida, kalit ortida): manzil matnidan tumanni taxmin qilish (nomlar va sinonimlar: «Urgut», «Samarkand», «Smq»), operator «Tasdiqlash» bosadi; aniqlanmaganlar roʻyxati, qoʻlda tanlash. KOʻCH ustasi ham shu taxminni ishlatadi.
- **HT-3+**: agent ilovasi (AG) — `AGENT` manbasi; qoʻlda belgilash (`MANUAL`) mijoz kartasida.
- HT-4…HT-7 — 2-faza (pilot davomida).

Xarita geometriyasi: npm `react-uzbekistan-map` (MIT), asl manba geoBoundaries / UN OCHA ROCCA (CC BY 3.0 IGO — sahifada atributsiya majburiy).
