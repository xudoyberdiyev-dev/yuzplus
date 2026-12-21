# V2-M4 — Pul zanjiri: reja va boʻshliqlar tahlili (21.12.2026)

Manba: PLAN.md → «V2-M4 PUL ZANJIRI» (8 band). Tamoyil: har soʻm va har quti har lahzada kimningdir javobgarligida — dalil bilan.
Pul kodi faqat testlar bilan (birlik + Testcontainers IT, parallel holat). Katta oʻzgarishlar «Yangi imkoniyatlar» kaliti ortida.

## Mavjud asos (kod boʻyicha tez koʻrik — har bosqich boshida chuqur tekshirilsin)
| Band | Bor | Yoʻq / kengaytirish |
|---|---|---|
| 1. Yetkazishda mijoz tasdigʻi | Bekat yopish: naqd/onlayn/qarz (`TripPayments.record`), foto (`delivery_photo`), mijoz imzosi (M4 mobil), qisman/yetkazilmadi sababi | Qarzga berilganda **mijoz tasdigʻi holati** (imzo+foto bor/yoʻq) qarz yozuviga bogʻlanmagan; «mijoz haydovchiga toʻladim dedi» → haydovchi javobgarligi yoʻq |
| 2. Safarni yopish | HD2 naqd topshirish, kamomad → `DriverShortages`/`Shortages` | Hammasi yopilmaguncha safar tugamasligi — tekshirish (holatlar: PLANNED/IN_TRANSIT/RETURN_WAIT/DONE) |
| 3. Qaytarish | `RETURN_WAIT` holati, `CustomerReturns`, monitor kechikishi | «Qaytarildi» → avtomatik kutilayotgan vozvrat va omborchi qabul qilguncha haydovchi javobgarligi (miqdor farqi → haydovchiga) — tekshirib, yetishmaganini qoʻshish |
| 4. Karta/onlayn | `trip_online_payment` (CARD/CLICK/PAYME/BANK, PENDING navbati `/cash/online`), `BankReconciliations` | Chek skrinshoti; bank koʻchirmasi bilan avtomatik solishtirish — V2 bank integratsiyasiga bogʻliq (keyin) |
| 5. Bogʻlanmagan pul | Avans/`Allocator`/`AdvanceOffsets` | «Taqsimlanmagan pullar» navbati: summa, necha kun, kim qabul qilgan — yangi koʻrinish |
| 6. Akt sverka | `ReconActs` + `DebtActPdf`/`ReconActDoc` | Oylik toʻplam tayyorlash; mijoz eʼtirozi → «ochiq ish» (kim, qachon, dalil) — yangi jadval |
| 7. Javobgarlik paneli | Qarz qoldiqlari (`DebtSummaries`, `Aging`) | Har yuk xati alohida qator: mijoz turi · mijoz · menejer · kassir · haydovchi · qarz (naqd/oʻtkazma/onlayn); odam boʻyicha qoʻlidagi pul, tasdiqlanmagan qarz, muddati oʻtgan, eʼtirozlar |
| 8. Ogohlantirish/cheklov | — | Qizil belgilar; tasdiqlanmagan qarz limiti oshgan haydovchiga yangi safar bermaslik (Sozlamalarda, standart oʻchiq) |

## Bosqichlar (har biri alohida commit, CI yashil)
1. ✅ (21.12) **M4-1 Qarz tasdigʻi:** bekatda qarzga berilganda `debt_confirmation` (stop_id, order_id, customer, summa, holat: TASDIQLANGAN imzo/foto bilan · TASDIQLANMAGAN · MIJOZ_TOʻLADIM_DEDI → haydovchi javobgarligi). Migratsiya + servis + IT (parallel bekat yopish). Mobil va veb bekat oynasida tanlov. **Bajarildi:** holat avtomatik (imzo → tasdiqlangan); «toʻladim dedi»ni menejer belgilaydi (`/approvals` bloki) — mobil/veb bekatda alohida tanlov qoʻshilmadi (haydovchi oʻzi oʻziga javobgarlik belgilamaydi).
2. ✅ (21.12) **M4-2 Javobgarlik jurnali** (qoʻshiladigan): kim qoʻlida — mijoz/haydovchi/kassir/omborchi; har harakat (yetkazildi, naqd olindi, topshirildi, qaytarildi, qabul qilindi) jurnalga. Qoldiq jurnaldan. **Bajarildi (pul qismi):** V174 `custody_entry` (ikki tomonlama: kimdan → kimga, faqat qoʻshiladi, trigger; boshlangʻich qoldiq — haydovchidagi naqd, kutilayotgan online, ochiq kamomad, «toʻladim dedi»), `finance.CustodyJournal` (ochiq API), hodisalar: CASH_COLLECTED, ONLINE_PENDING/CONFIRMED/REJECTED, CASH_HANDOVER, CASH_UNPAID, CASH_OVERAGE (haydovchidan), DRIVER_SHORTAGE, SHORTAGE_REPAID/WRITTEN_OFF, DEBT_CLAIMED_PAID; API `GET /api/custody/balances`, `/api/custody/entries` (shortage.view yoki approvals.director). Quti (tovar) harakati — M4-3 da. **Ochiq:** «toʻladim dedi» summasi haydovchida qoladi — u kassaga ortiqcha boʻlib topshirilsa kamayadi; daʼvoni rad etish (DRIVER→CUSTOMER) yoki kamomadga aylantirish — M4-5/M4-6 da.
3. ✅ (21.12) **M4-3 Qaytarish zanjiri:** «qaytarildi» → kutilayotgan vozvrat; omborchi qabul qilganda farq → haydovchi kamomadi (`Shortages`).
4. ✅ (21.12) **M4-4 Taqsimlanmagan pullar** navbati (backend soʻrov + sahifa, kunlar soni, qabul qilgan).
   - M4-3 bajarildi: V175 `custody_goods_entry` (vozvrat qatori → haydovchi: «Yetkazilmadi» — OMBOR→HAYDOVCHI, «Qisman» — MIJOZ→HAYDOVCHI; qabulda HAYDOVCHI→OMBOR kelgan miqdor; qiymat — sotuv qatorlari summasidan), `GET /api/custody/goods`. **Farqni pulga (haydovchi kamomadiga) aylantirish — egasi qarori bilan** (narx: sotuv yoki tannarx? avtomatikmi yoki menejer tasdigʻi bilanmi?) — hozircha kam kelgani haydovchi javobgarligida koʻrinadi.
   - M4-4 bajarildi: `GET /api/custody/unallocated` (qarz jurnalida manfiy ochiq qoldiqli hujjat: summa, sana, kunlar, kim qabul qilgan, hisob, mijoz qarzi → AH bilan yopish mumkin). Sahifa — M4-5 panelida («Taqsimlanmagan pullar» varagʻi).
5. ✅ (21.12) **M4-5 Javobgarlik paneli** (1-qism: `/custody` — haydovchilardagi pul + jurnal, qaytgan tovar, taqsimlanmagan pullar; 2-qism: «Yuk xatlari» — `GET /api/custody/waybills`, har ochiq qarzli sotuv qatori: mijoz turi · mijoz · menejer · kassir · haydovchi · toʻlov turi · qarz · muddati; odam kartalari menejer/haydovchi/kassir boʻyicha) (jadval yuk xati boʻyicha + odam boʻyicha kartalar; 4 holat: boʻsh/yuklanish/xato/ruxsat yoʻq).
6. ✅ **M4-6 Akt sverka eʼtirozi** → ochiq ish; oylik akt toʻplami. **1-qism ✅ (21.12):** V176 `recon_case` — mijoz akti «Farq bor» boʻlganda ish ochiladi (bitta aktda bitta ochiq ish; qayta DIFF — ochiq ish turganda yangisi ochilmaydi, snapshot birinchi eʼtirozdan), qoʻlda yopish (natija majburiy) yoki akt imzolanganda avtomatik; `/api/recon-cases`; «Javobgarlik → Eʼtirozlar». Yetkazib beruvchi aktlarida ish ochilmaydi. **2-qism ✅ (21.12):** oylik akt toʻplami — `POST /api/reconciliations/batch`, «Oylik toʻplam» oynasi.
7. ✅ (21.12) **M4-7 Ogohlantirish va limit** — Sozlamalar `driverLimit` (V177, standart 0 — oʻchiq): javobgarlik jurnalidagi pul + tasdiqlanmagan qarzlar limitdan oshsa yangi reys tuzilmaydi (`trip.driverLimit`). Reysda haydovchini almashtirishda hali tekshirilmaydi.
8. **M4-8 Chek skrinshoti** onlayn toʻlovga (avtomatik bank solishtirish — bank integratsiyasi bilan, keyin).

## Ochiq savollar (egasiga, ishni toʻxtatmaydi)
- Tasdiqlanmagan qarz limiti standart qiymati (summa) — hozircha Sozlamalarda oʻchiq.
- «Mijoz haydovchiga toʻladim dedi» holatini kim belgilaydi (haydovchimi yoki keyin menejer) — taklif: menejer, akt sverka eʼtirozi orqali.
