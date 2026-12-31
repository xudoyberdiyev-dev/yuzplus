# TM — Taʼminot: «Dori kam qoldi — eng maʼqul taklifni topib qoʻydim»

Egasi qarori: 22.12.2026 (12:16 «baribir qilamiz», 12:26 asosiy maqsad, 12:37 va 12:41 Lekko — manba, 12:44 «toʻliq batafsil rejaga ol»).
Demo: `design/taminot/demo.html` · https://claude.ai/artifact/DCwBxXvp3CHVmq7UeisKq2
Taqdimot (mijoz uchun): https://claude.ai/artifact/W2nqUrkhrJDi5UHuyioE3d

## 1. Maqsad
Omborda dori kam qolganda dastur buni oʻzi sezadi, qancha olish kerakligini hisoblaydi va yuklangan narxlar orasidan eng maʼqul taklifni topib turadi. Odam koʻradi va tasdiqlaydi.

Vazifalar taqsimoti: **Lekko (yoki prays-list)** — bozorda nima bor va qancha turadi. **100+** — bizga nima va qancha kerak, qaysi birini olish maʼqul.

Mijoz koʻlami: 5 000 nomenklatura sotiladi, bozorda 16 000, 180 yetkazib beruvchi.

## 2. Ish tartibi (foydalanuvchi koʻzi bilan)
1. Taʼminotchi «Tugayotgan dorilar»ni ochadi: qaysi dori necha kunga yetadi, qancha olish kerak.
2. Lekkoga oʻzi kirib, prays-listni yuklab oladi va 100+ ga tashlaydi (yoki yetkazib beruvchining Excel fayli).
3. Dastur fayldagi nomlarni bizdagi dorilarga moslaydi. Yangi nomni odam bir marta tasdiqlaydi, keyin oʻzi taniydi.
4. Har dori yonida taklif turadi: kimdan, narxi, muddati, toʻlov sharti va **nega aynan shu**.
5. Taʼminotchi tasdiqlaydi yoki boshqasini tanlaydi → har yetkazib beruvchiga alohida buyurtma hujjati.
6. Tovar kelsa, kirim shu buyurtmaga bogʻlanadi; soʻragan mijozlar roʻyxati operatorga chiqadi.

## 3. Hozir bor narsalar (qayta yozilmaydi)
- `/api/avg-sales` (`reporting/avgsales`): kunlik sotuv, qoldiq − zahira, yoʻldagi tovar, necha kunga yetadi, tavsiya miqdor, oxirgi yetkazib beruvchilar va narxlari (`AvgCheapest`, `AvgSupplier`), Excel roʻyxat.
- `counterparty_branch_terms.supplier_delivery_days` — yetkazish muddati.
- `product`: `mnn`, `dose`, `dosage_form`, `manufacturer_id`, `product_barcode`, `norm_name` (trigram indeks bilan) — nom moslash uchun asos.
- `ExpectedReceiptImport`, `ReceiptExcel` — Excel oʻqish (Apache POI); `Notifications` — bildirishnoma va Telegram; KK va kirim hujjatlari.

**Yoʻq narsalar:** yetkazib beruvchilarning JORIY takliflari, nom moslash, buyurtma hujjati, yetishmagan tovar soʻrovi.

## 4. Taklif tanlash qoidasi
1. Faqat amaldagi narxlar: prays-list sanasi N kundan eski boʻlsa (standart 7), taklif «eskirgan» deb belgilanadi va tavsiya qilinmaydi.
2. Yaroqlilik muddati chegaradan qisqa boʻlsa (standart 12 oy) — koʻrsatiladi, lekin tavsiya qilinmaydi. Faylda muddat yoʻq boʻlsa — «muddati nomaʼlum» belgisi.
3. Qolganlar ichidan eng arzoni. Narx teng boʻlsa — toʻlov sharti yaxshirogʻi, keyin tezroq yetkazadigani.
4. Bloklangan yetkazib beruvchi tavsiya qilinmaydi. Bazamizda yoʻq yetkazib beruvchi koʻrinadi, lekin buyurtmadan oldin kartasi ochiladi.
5. Eng kam buyurtma summasidan kam boʻlsa — ogohlantirish (toʻxtatmaydi).
6. Sabab har doim yozuv bilan: «eng arzoni», «arzonrogʻi bor, lekin muddati qisqa (06.2027)», «siz tanladingiz».

QQS: faylda narx QQS bilanmi yoki QQSsizmi — yuklashda tanlanadi, solishtirish bir xil asosda. Pul `NUMERIC(18,2)`/`BigDecimal`, AI hech qachon hisoblamaydi.

## 5. Nom moslash qoidasi
Tartib: tasdiqlangan moslik xotirasi → shtrix-kod → nom+doza+shakl+soni+ishlab chiqaruvchi (kirill/lotin bir xil koʻrinishga keltiriladi) → oʻxshashlik (trigram) → AI taklifi (TM-5).
- **Doza, shakl yoki qadoqdagi soni farq qilsa — mos deb taklif qilinmaydi.** Oʻqib boʻlmasa — «Tekshiring».
- Ishlab chiqaruvchisi boshqa, tarkibi (MNN) va dozasi bir xil dori — **alohida taklif: «oʻrinbosar»**, avtomatik almashtirilmaydi.
- Ommaviy tasdiqlash faqat «aniq mos» qatorlarga. Moslikni bekor qilsa boʻladi; kim va qachon tasdiqlagani saqlanadi.
- Bizda yoʻq dorilar «Bozor roʻyxati»ga tushadi (16 000), mahsulot kartasi oʻzi ochilmaydi.

## 6. Bosqichlar
### TM-1 — Narxlarni yuklash va moslash (asos)
- Yuklash oynasi: manba (Lekko / yetkazib beruvchi), sana, QQS, ustunlarni moslash; ustun shabloni manba boʻyicha eslab qolinadi. Bitta faylda koʻp yetkazib beruvchi boʻlishi mumkin («taʼminotchi» ustuni).
- Tekshiruv: takror fayl, boʻsh/xato narx, oldingi narxdan keskin farq (standart ±50%) — xato qatorlar roʻyxati, qolganlari yuklanadi.
- Moslash sahifasi: Aniq mos / Tekshiring / Bizda yoʻq. Tarix: har yuklash saqlanadi (narx oʻzgarishi koʻrinadi).
- **Qabul mezoni:** 16 000 qatorli fayl yuklanadi va moslanadi; ikkinchi yuklashda tasdiqlangan nomlar qayta soʻralmaydi; 400 mg ↔ 200 mg hech qachon mos deb chiqmaydi (test).

### TM-2 — «Tugayotgan dorilar» + eng maʼqul taklif (asosiy natija)
- «Oʻrtacha sotuv»ning «Buyurtma berish kerak» roʻyxatiga taklif ustuni, «Takliflar: N ta» ochilishi, boshqasini tanlash, sababi.
- Jami summa, oxirgi xarid narxiga nisbatan farq; taklifi yoʻq dorilar alohida («narx topilmadi — prays-list yuklang»).
- Kunlik ogohlantirish (vaqti sozlanadi): «6 ta dori tugayapti, 5 tasiga taklif bor» — bildirishnoma va Telegram; bir dori uchun takror yuborilmaydi.
- **Qabul mezoni:** tavsiya 4-boʻlim qoidasi bilan bir xil (birlik testlar), 5 000 mahsulot × 180 manbada sahifa ≤ 1 soniya.

### TM-3 — Yetkazib beruvchiga buyurtma hujjati
- Holatlar: Qoralama → Tasdiqlangan → Yuborilgan → Qisman keldi → Yopilgan / Bekor. Raqam `DocumentSequenceService` orqali.
- Taklif sahifasidan bir bosishda har yetkazib beruvchiga alohida qoralama; Excel/PDF; **oʻzi yuborilmaydi**.
- «Yoʻlda» hisobiga kiradi (qayta buyurtma tavsiya qilinmaydi); KK va kirim bogʻlanadi; kelgan miqdor/narx farqi koʻrinadi. Qoldiq, jurnal va qarzga TAʼSIR QILMAYDI — ular faqat kirimda.
- **Qabul mezoni:** bir dori ikki marta buyurtma qilinmaydi (parallel holat testi).

### TM-4 — Yetishmagan tovarlar (call-markaz)
- Operator: mijoz, dori (bizdagi yoki «Bozor roʻyxati»dan), soni; oʻrinbosar bor-yoʻqligi koʻrsatiladi (doza farqi — ogohlantirish).
- Soʻrovlar TM-2 ehtiyojiga qoʻshiladi. Kirim oʻtganda operatorga: «Dorixona soʻragan edi, qoʻngʻiroq qiling» → buyurtma. Holatlar: Kutilmoqda / Yoʻlda / Keldi / Sotildi / Kerak emas.
- Hisobot: eng koʻp soʻralgan, lekin bizda yoʻq dorilar.

### TM-5 — AI yordamchi
- a) nom moslashga taklif (faqat 5-boʻlim oddiy usullari topmaganlarga, tasdiq bilan); b) rasm/PDF prays-listni oʻqish; c) savol-javob: «amoksitsillinni kimdan olsak yaxshi?»
- AI savolni tushunadi va tayyor soʻrovni tanlaydi; narx, muddat, miqdor FAQAT bazadan. Ruxsat va filial filtri foydalanuvchiniki.
- Oldin: haqiqiy fayllarda sinov (aniqlik, 1 fayl narxi) → **egasi xarajatni tasdiqlaydi**. Modul kaliti bilan, standart oʻchiq.

### TM-6 — Lekko / Dorim bilan bevosita ulanish
- Faqat rasmiy yoʻl (API, eksport, kelishuv). Saytdan ruxsatsiz koʻchirish va xodim paroli bilan avtomatik kirish QILINMAYDI.
- TM-1 manba interfeysi ustiga quriladi; «Integratsiya xavfsizligi» qoidalari (`docs/xavfsizlik/integratsiya.md`).

## 7. Maʼlumotlar (taxminiy, `purchasing` moduli)
`price_source` (manba, ustun shabloni) · `price_upload` (fayl, sana, kim, holat) · `market_item` (xom nom, ishlab chiqaruvchi, normallashtirilgan) · `supplier_offer` (upload, market_item, yetkazib beruvchi, narx, QQS, muddat, qoldiq) · `market_match` (market_item → product, holat, kim/qachon) · `purchase_order` + `purchase_order_line` · `customer_demand` (mijoz, product yoki market_item, soni, holat).
Hammasida filial/kompaniya filtri. Narxlar tarixi faqat qoʻshiladi.

## 8. Ruxsatlar (yangi — egasi tasdigʻi kerak)
| Ruxsat | Standart rollar |
|---|---|
| Taklif va narxlarni koʻrish, fayl yuklash, moslash | Xarid, Direktor, Bosh admin |
| Buyurtma tasdiqlash va yuborish | Xarid, Direktor, Bosh admin |
| Yetishmagan tovar yozish | Operator, Filial rahbari, Direktor, Bosh admin |

**Operator xarid narxini koʻrmaydi** (tannarx qoidasi) — API ham yubormaydi.

## 9. Umumiy talablar
«Yangi imkoniyatlar» kaliti va «Taʼminot takliflari» moduli ortida. Umumiy asosga kiradi; MNN, oʻrinbosar va doza tekshiruvi — Farmatsevtika moduli yoqilganda. Matnlar 3 tilda. Kasr miqdor (KS5) qoidalari amal qiladi. Har bosqich — tekshiruvchi agent + CI yashil.

## 10. Xavflar
- Narx yangilanmasa, taklif eskiradi → sana har joyda koʻrinadi, eskirgani tavsiya qilinmaydi.
- Qoldiq notoʻgʻri boʻlsa, tavsiya ham notoʻgʻri → avval pilotda ombor hisobi tartibga keladi.
- Lekko fayli faqat bitta dorini bersa, qoʻlda ish koʻp → TM-6 muhimroq boʻladi.
- Notoʻgʻri dori moslash → doza/shakl/soni qoidasi va odam tasdigʻi.

## 11. Egasi / mijozdan kerak
1. Lekkodan yuklab olingan haqiqiy fayl va qidiruv ekranining rasmi (hamma dorini berdimi yoki faqat qidirilganni?).
2. 2–3 ta yetkazib beruvchining oʻz prays-listi.
3. Mijozning hozirgi dasturi qaysi («dastur mavjud» degani).
4. Eng qisqa maqbul muddat (standart 12 oy) va zaxira kuni (standart 30).
5. 8-boʻlimdagi ruxsatlar tasdigʻi.
6. TM-5 dan oldin — AI xarajati tasdigʻi; TM-6 dan oldin — Lekko javobi.

**Javobsiz boshlasa boʻladi:** TM-3, TM-4, TM-1 ning umumiy qismi. **Fayl kelgach:** TM-1 ustun shabloni va moslash aniqligi, keyin TM-2.

## 12. Natijani oʻlchash (pilot, 1 oy)
Tugab qolgan dorilar soni va kunlari · xaridda oxirgi narxga nisbatan farq · tavsiya qabul qilingan ulushi · oʻzi tanilgan nomlar ulushi. Boshlanishidan oldin bir oylik «avvalgi holat» olinadi.
