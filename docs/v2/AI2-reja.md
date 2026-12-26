# AI2 — Qarz va pul nazorati (reja, 26.12.2026)

Egasi qarori (23.12.2026 12:34, PLAN «AI» boʻlimi): oddiy qoidalar, pullik AI yoʻq; **faqat koʻrsatadi** — hech narsani
toʻxtatmaydi va oʻzgartirmaydi; chegaralar Sozlamalarda; **bir holat — bir marta**; faqat Direktor va Bosh administrator.
V2-M4 (javobgarlik jurnali `custody_entry`, `party_doc_balance`, buyurtma chegirmalari) maʼlumotidan oʻqiydi.

## Qoidalar va formulalar
| Tur (`kind`) | Holat | Formula (mavjud jadvaldan) | Holat kaliti («bir marta») |
|---|---|---|---|
| `DEBT_OVERDUE` — toʻlamaslik xavfi | mijozning muddati `aiDebtOverdueDays` kundan oshgan ochiq qarzi bor | `party_doc_balance`: `side='CUSTOMER'`, `own_rows>0`, `open_amount>0`, `due_date < bugun − N`; summa = shu hujjatlar ochiq qoldigʻi yigʻindisi, kun = bugun − eng eski `due_date` | (filial, mijoz, eng eski kechikkan hujjat) |
| `CASH_UNHANDED` — topshirilmagan naqd | haydovchi qoʻlidagi pulning bir qismi `aiCashHoldDays` kundan beri kassaga topshirilmagan | `custody_entry` (FIFO): balans B = Σ(→DRIVER) − Σ(DRIVER→); kirimlar yangidan eskiga yigʻiladi, yigʻindi B ga yetgan yozuv — eng eski topshirilmagan pul; uning vaqti `now − N kun` dan eski boʻlsa — holat | (haydovchi, oʻsha yozuv id) |
| `BIG_DISCOUNT` — katta chegirma | yuborilgan buyurtmada qator chegirmasi ≥ `aiDiscountPct` | `sales_order_line.discount_pct`; summa = Σ qty × (list_price − price) (`yuzplus_qty_amount`); faqat oxirgi 30 kun ichida yuborilganlar (yoqilganda eski tarix toʻlib ketmasin) | (buyurtma) |
| `PRICE_OFF` — notoʻgʻri narx (**AI2-2**) | qatordagi narx turi mijozga biriktirilgan narx turidan farq qiladi yoki `list_price` amaldagi narxdan `aiPriceOffPct` dan koʻp farq qiladi | `sales_order_line.price_type_id` ↔ `counterparty_branch_terms.price_type_id`, `list_price` ↔ `price` / `batch_price` | (buyurtma qatori) |

«Toʻlov tarixi»: ogohlantirishda shu mijoz boʻyicha oldingi `DEBT_OVERDUE` holatlari soni («avval ham N marta kechiktirgan») — AI2-1 da;
AI2-2 da oxirgi 180 kundagi kechikib yopilgan hujjatlar ulushi.

Holat kaliti `UNIQUE (branch_id, kind, subject_type, subject_id, ref_key)` — `INSERT … ON CONFLICT DO NOTHING`: qayta tekshiruvda, parallel
ishga tushganda ham bir holat bir marta yoziladi. Holat yopilsa (qarz toʻlandi, pul topshirildi) yozuv qoladi (tarix), yangi holat — yangi kalit.

## Chegaralar (Sozlamalar → «Pul», standart — taklif)
| Kalit | Standart | Asos |
|---|---|---|
| `aiDebtOverdueDays` | **30** kun | mavjud `overdueDirDays` = 30 (shundan keyin buyurtmani faqat Direktor tasdiqlaydi) — bir xil chegarada koʻrsatish |
| `aiCashHoldDays` | **1** kun | naqd reys yopilganda (HD2) shu kuni topshiriladi; ertasiga ham haydovchida — gʻayrioddiy |
| `aiDiscountPct` | **10** % | operator oʻzi 5 % gacha beradi (`Orders.DISCOUNT_SELF_PCT`), undan ortigʻi Filial rahbari tasdigʻida; 10 % — oʻz chegarasidan 2 baravar |
| `aiPriceOffPct` (AI2-2) | 5 % | `refPriceTolPct`/`priceWarnPct` dan qatʼiy |

Haqiqiy production maʼlumotiga kirish yoʻq — standartlar mavjud sozlamalar va qoidalardan olindi; egasi Sozlamalarda oʻzgartiradi.

## Maʼlumot (V202)
- `money_alert`: `id, branch_id, kind, subject_type (CUSTOMER|DRIVER|ORDER), subject_id, ref_key, amount NUMERIC(18,2), days, pct, doc_number,
  detected_at, seen_at, seen_by`. Trigger: DELETE/TRUNCATE yoʻq, UPDATE faqat `seen_at/seen_by` bir marta (NULL → qiymat).
- `app_setting`: `aiDebtOverdueDays=30`, `aiCashHoldDays=1`, `aiDiscountPct=10`.
- Ruxsat `alerts.money` (grp `money`, `top` qulf) — faqat `DIRECTOR`, `ADMIN`.

## API (reporting moduli, `uz.yuzplus.reporting.moneyalert`; «Yangi imkoniyatlar» kaliti oʻchiq — 403 `feature.off`)
- `GET /api/money-alerts?kind=&status=NEW|ALL&branchId=` — `alerts.money`; filial doirasi serverda (boshqa filial — 404).
  Javob: roʻyxat (nom/raqam bilan) + tur boʻyicha yangi soni.
- `POST /api/money-alerts/{id}/seen` — «Koʻrildi» (faqat belgi; boshqa hech narsa oʻzgarmaydi).
- Aniqlash: `@Scheduled` har 15 daqiqada, har faol kompaniya (`Tenants.forEachActive`); kalit oʻchiq kompaniyada ishlamaydi.

## Ekran (AI2-2)
Dizayn manbasi yoʻq (`design/` da «AI2» yoʻq) → mavjud 100+ komponentlari: «Javobgarlik» (`/custody`) yonida «Pul nazorati» varagʻi —
tur filtrlari (chip), jadval: holat (ikonka + soʻz + rang), kim/nima, summa, necha kun, aniqlangan sana, «Koʻrildi» tugmasi; boʻsh/yuklanish/xato/ruxsat
yoʻq holatlari; Direktor bosh sahifasida yangi ogohlantirishlar soni nishoni. Uch til.

## Qismlar
- **AI2-1** (shu ish): V202, aniqlash (3 qoida), API, IT (filial devori, «bir marta», ruxsat, kalit), Sozlamalar kalitlari.
- **AI2-2**: frontend «Pul nazorati» sahifasi + bosh sahifa nishoni; `PRICE_OFF`; toʻlov tarixi ulushi.
- **AI2-3**: Telegram (ertalabki xulosaga «yangi ogohlantirishlar» qatori, faqat Direktor/Bosh admin) — egasi tasdiqlasa.

## Egasiga savollar (javobgacha — eng ehtiyotkor variant)
1. Agent ham naqd yigʻadimi? Hozir javobgarlik jurnalida faqat haydovchi bor — AI2 faqat haydovchini koʻradi.
2. «Notoʻgʻri narx» — mijozga biriktirilgan narx turidan boshqa narx turi bilan sotish ham ogohlantirishmi (AI2-2 da shunday qilinadi)?
3. Ogohlantirish Telegramga ham borsinmi yoki faqat dasturda (hozir — faqat dasturda)?
