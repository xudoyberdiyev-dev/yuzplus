# AI2 — Qarz va pul nazorati (reja, 26.12.2026)

Egasi qarori (23.12.2026 12:34, PLAN «AI» boʻlimi): oddiy qoidalar, pullik AI yoʻq; **faqat koʻrsatadi** — hech narsani
toʻxtatmaydi va oʻzgartirmaydi; chegaralar Sozlamalarda; **bir holat — bir marta**; faqat Direktor va Bosh administrator.
V2-M4 (javobgarlik jurnali `custody_entry`, `party_doc_balance`, buyurtma chegirmalari) maʼlumotidan oʻqiydi.

## Qoidalar va formulalar
| Tur (`kind`) | Holat | Formula (mavjud jadvaldan) | Holat kaliti («bir marta») |
|---|---|---|---|
| `DEBT_OVERDUE` — toʻlamaslik xavfi | mijozning muddati `aiDebtOverdueDays` kundan oshgan ochiq qarzi bor | nomzodlar — `party_doc_balance` (`side='CUSTOMER'`, `own_rows>0`, `open_amount>0`, `due_date < bugun − N`); har nomzod `PartyLedger.remainingDebts` (finance ochiq API) bilan: taqsimlanmagan avans eng eski qarzlardan FIFO ayiriladi — `creditState` bilan **aynan bir xil qoida**; summa = FIFO dan keyin qolgan kechikkan (> N kun) qism, kun = shundaylarning eng eskisi | holat davri: (filial, mijoz) |
| `CASH_UNHANDED` — topshirilmagan naqd | haydovchi qoʻlidagi pulning bir qismi `aiCashHoldDays` kundan beri kassaga topshirilmagan | `custody_entry` (FIFO): balans B = Σ(→DRIVER) − Σ(DRIVER→); kirimlar yangidan eskiga yigʻiladi, yigʻindi B ga yetgan yozuv — eng eski topshirilmagan pul; uning vaqti `now − N kun` dan eski boʻlsa — holat. Avval `B > 0` haydovchilar (yigʻma), oyna faqat ular boʻyicha (`custody_entry_to_idx`; EXPLAIN — PG16, 200 ming yozuv: 58 ms) | holat davri: haydovchi («topshirilmagan davr» — `B > 0`) |
| `BIG_DISCOUNT` — katta chegirma | yuborilgan buyurtmada qator chegirmasi ≥ `aiDiscountPct` | `sales_order_line.discount_pct`; summa = Σ qty × (list_price − price) (`yuzplus_qty_amount`); faqat oxirgi 30 kun ichida yuborilganlar (yoqilganda eski tarix toʻlib ketmasin) | (buyurtma); `sales_order_submitted_idx` (qisman indeks) |
| `PRICE_OFF` — notoʻgʻri narx (**AI2-2**) | qatordagi narx turi mijozga biriktirilgan narx turidan farq qiladi yoki `list_price` amaldagi narxdan `aiPriceOffPct` dan koʻp farq qiladi | `sales_order_line.price_type_id` ↔ `counterparty_branch_terms.price_type_id`, `list_price` ↔ `price` / `batch_price` | (buyurtma qatori) |

«Toʻlov tarixi»: ogohlantirishda shu mijoz boʻyicha oldingi `DEBT_OVERDUE` holatlari soni («avval ham N marta kechiktirgan») — AI2-1 da;
AI2-2 da oxirgi 180 kundagi kechikib yopilgan hujjatlar ulushi.

**Holat davri (kod tekshiruvi 26.12):** qarz va naqd — kalit hujjat/yozuv emas, subyekt: (filial × mijoz) yoki haydovchi. Holat uzluksiz
davom etar ekan bitta ochiq yozuv (`closed_at IS NULL`, qisman unikal indeks `money_alert_open_once`): eng eski hujjat yopilsa yoki
qisman topshirilsa (langar oʻzgarsa) yangi ogohlantirish chiqmaydi — har tekshiruvda **joriy** summa, kun va hujjat raqami yangilanadi
(qarz oshsa ham qotib qolmaydi). Davr tugashi: qarz — FIFO dan keyin N kundan oshgan qarz qolmasa; naqd — haydovchi balansi 0 boʻlsa
(qisman topshirishdan keyin qolgan pul hali yangi boʻlsa ham davr davom etadi). Tugagan davr yopiladi (`closed_at`, tarix qoladi),
keyingi holat — yangi yozuv (`ref_key = ep:<boshlangan vaqt>`), `priorCount` — shu mijozning oldingi davrlari soni (soxta oshmaydi).
Chegirma — `UNIQUE (…, ref_key='order')`. Barcha yozish `ON CONFLICT DO NOTHING`; har qoida alohida tranzaksiyada
(`pg_advisory_xact_lock` — parallel tekshiruvlar navbat bilan; bir qoida yiqilsa qolganlari saqlanadi).

## Chegaralar (Sozlamalar → «Pul», standart — taklif)
| Kalit | Standart | Asos |
|---|---|---|
| `aiDebtOverdueDays` | **30** kun | mavjud `overdueDirDays` = 30 (shundan keyin buyurtmani faqat Direktor tasdiqlaydi) — bir xil chegarada koʻrsatish |
| `aiCashHoldDays` | **1** kun | naqd reys yopilganda (HD2) shu kuni topshiriladi; ertasiga ham haydovchida — gʻayrioddiy |
| `aiDiscountPct` | **10** % (oraliq 1–100, `NPCT`: 0 qoidani jim oʻchirmasin) | operator oʻzi 5 % gacha beradi (`Orders.DISCOUNT_SELF_PCT`), undan ortigʻi Filial rahbari tasdigʻida; 10 % — oʻz chegarasidan 2 baravar |
| `aiPriceOffPct` (AI2-2, V203) | 5 % (`NPCT` 1–100; farq chegaradan **koʻp** boʻlsa) | `refPriceTolPct`/`priceWarnPct` dan qatʼiy |

Haqiqiy production maʼlumotiga kirish yoʻq — standartlar mavjud sozlamalar va qoidalardan olindi; egasi Sozlamalarda oʻzgartiradi.

## Maʼlumot (V202)
- `money_alert`: `id, branch_id, kind, subject_type (CUSTOMER|DRIVER|ORDER), subject_id, ref_key, amount NUMERIC(18,2), days, pct, doc_number,
  detected_at, seen_at, seen_by, closed_at`. Trigger: DELETE/TRUNCATE yoʻq; kalit ustunlari oʻzgarmaydi; UPDATE — `seen_at/seen_by` bir marta,
  `closed_at` bir marta, `amount/days/doc_number` — faqat davom etayotgan qarz/naqd holatida.
- `sales_order_submitted_idx` — `sales_order (submitted_at) WHERE status NOT IN ('DRAFT','CANCELLED','REJECTED') AND submitted_at IS NOT NULL`.
- `app_setting`: `aiDebtOverdueDays=30`, `aiCashHoldDays=1`, `aiDiscountPct=10`.
- Ruxsat `alerts.money` (grp `money`, `top` qulf) — faqat `DIRECTOR`, `ADMIN`.

## API (reporting moduli, `uz.yuzplus.reporting.moneyalert`; «Yangi imkoniyatlar» kaliti oʻchiq — 403 `feature.off`)
- `GET /api/money-alerts?kind=&status=NEW|ALL&branchId=` — `alerts.money`; filial doirasi serverda (boshqa filial — 404).
  Javob: roʻyxat (nom/raqam bilan) + tur boʻyicha yangi soni.
- `POST /api/money-alerts/{id}/seen` — «Koʻrildi» (faqat belgi; boshqa hech narsa oʻzgarmaydi).
- Aniqlash: `@Scheduled` har 15 daqiqada, har faol kompaniya (`Tenants.forEachActive`); kalit oʻchiq kompaniyada `scan` hech narsa qilmaydi.

## Ekran (AI2-2)
Dizayn manbasi yoʻq (`design/` da «AI2» yoʻq) → mavjud 100+ komponentlari: «Javobgarlik» (`/custody`) yonida «Pul nazorati» varagʻi —
tur filtrlari (chip), jadval: holat (ikonka + soʻz + rang), kim/nima, summa, necha kun, aniqlangan sana, «Koʻrildi» tugmasi; boʻsh/yuklanish/xato/ruxsat
yoʻq holatlari; Direktor bosh sahifasida yangi ogohlantirishlar soni nishoni. Uch til.

## Qismlar
- **AI2-1** (shu ish): V202, aniqlash (3 qoida), API, IT (filial devori, «bir marta», ruxsat, kalit), Sozlamalar kalitlari.
- **AI2-2**: frontend «Pul nazorati» sahifasi + bosh sahifa nishoni; `PRICE_OFF`; toʻlov tarixi ulushi.
  Bajarildi (26.12, `ish/b-ai2-2`, **V203**): `/money-alerts` (Qarzlar hub’i varagʻi, `alerts.money`), Direktor bosh sahifasida nishon;
  `PRICE_OFF` — oxirgi **2 kunda** yuborilgan buyurtma qatorlari (har qator bir marta; 15 daqiqalik tekshiruv uzilsa ham ulguradi), kalit
  `line:<qator id>`, sabab `reason` ustunida (`TYPE`/`PRICE`/`TYPE_PRICE`). Narx yozuvlari — yuborish paytidagi holat
  (`effective_from <= yuborilgan kun` va `created_at <= submitted_at`). Qator partiyalari — zahira (`stock_reservation`, BY), zahirasiz boʻlsa
  omborda qoldigʻi bor partiyalar (eski/qoldiqsiz partiya hisobga kirmaydi).
  Kutilgan tur — `PriceBook.quotes` qoidasi: partiyalarda narx boʻlsa `mijoz turi` yoki `bazaviy` toʻgʻri (faqat uchinchi tur — holat);
  aks holda mijoz turida mahsulot narxi boʻlmasa bazaviy. Narx farqi — oraliq (mahsulot narxi + qator partiyalari narxi) dan tashqari qism;
  chegarada (aynan 5 %) — yoʻq.
  Summa: tur boshqa — |qator narxi − kutilgan tur narxi| × miqdor, aks holda oraliqdan tashqari qism × miqdor. Toʻlov tarixi — roʻyxatda
  hisoblanadi (`closedTotal`/`lateClosed`): yopilgan vaqt — hujjatga qoʻllangan oxirgi yozuv, Toshkent kuni > muddat — kech.
  Qoʻshimcha: qulf kaliti `# yuzplus_lock_salt()`, naqd FIFO `created_at` boʻyicha, chegirma/narx holatini yopish V203 qoʻriqchisida taqiqlandi.
  Maʼlum cheklov: mijoz shartlari (`counterparty_branch_terms`) tarixsiz — 2 kunlik oyna ichida mijoz narx turi oʻzgarsa, oldingi buyurtmalar «tur boshqa» chiqishi mumkin.
- **AI2-3** ✅ (egasi 27.12.2026 00:47, #4): ertalabki Telegram xulosa (TK-10) oxirida «⚠️ Pul nazorati» boʻlimi — koʻrilmagan
  («Yangilari», sahifa nishoni bilan bir xil) ogohlantirishlar soni tur boʻyicha va summasi eng katta 5 tasi (tur, summa, kun/foiz,
  hujjat raqami, kompaniya doirasida — filial; mijoz/haydovchi nomlarisiz), «Pul nazoratini ochish» tugmasi → /money-alerts. Faqat
  `alerts.money` li qabul qiluvchiga, xulosaning filial doirasida; «Yangi imkoniyatlar» oʻchiq — boʻlim yoʻq. Faqat koʻrsatadi.

## Egasiga savollar (javobgacha — eng ehtiyotkor variant)
1. Agent ham naqd yigʻadimi? Hozir javobgarlik jurnalida faqat haydovchi bor — AI2 faqat haydovchini koʻradi.
2. «Notoʻgʻri narx» — mijozga biriktirilgan narx turidan boshqa narx turi bilan sotish ham ogohlantirishmi (AI2-2 da shunday qilinadi)?
3. Ogohlantirish Telegramga ham borsinmi yoki faqat dasturda (hozir — faqat dasturda)?
