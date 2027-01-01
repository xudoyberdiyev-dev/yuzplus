# 100+ — loyihaning to'liq tavsifi va texnologiyalar

**Versiya:** 1.0 · **Sana:** 01.11.2026 · **Til:** o'zbek (lotin)
**Holat:** prototip (Claude Design) loyiha egasining barcha o'zgarishlari bilan qurib bo'lindi (T1–T12, Y0–Y4). Keyingi bosqich — haqiqiy dastur: V1, Claude Code bilan.

Bu hujjat loyihaning yagona umumiy tavsifi. Batafsil qarorlar tarixi `claude/yuzplus_ozgarishlar.md` da (25-bo'lim — amaldagi holat). Prototipdagi aniq ma'lumot tuzilmalari, 131 ruxsat kaliti va komponentlar Claude Design'dagi `notes/T12-topshirish.md` da. Bu hujjat bilan ziddiyat bo'lsa, eng keyingi sanali qaror ustun turadi.

---

## Mundarija

1. [Loyiha haqida](#1-loyiha-haqida)
2. [Tashkiliy tuzilma va asosiy tushunchalar](#2-tashkiliy-tuzilma-va-asosiy-tushunchalar)
3. [Rollar va ish joylari](#3-rollar-va-ish-joylari)
4. [Modullar va sahifalar](#4-modullar-va-sahifalar)
5. [Asosiy jarayonlar](#5-asosiy-jarayonlar)
6. [Biznes qoidalari](#6-biznes-qoidalari)
7. [Hujjatlar, raqamlash va holatlar](#7-hujjatlar-raqamlash-va-holatlar)
8. [Bosh sahifalar, panellar va hisobotlar](#8-bosh-sahifalar-panellar-va-hisobotlar)
9. [Dizayn tizimi va UX qoidalari](#9-dizayn-tizimi-va-ux-qoidalari)
10. [Texnologiyalar](#10-texnologiyalar)
11. [Arxitektura](#11-arxitektura)
12. [Ma'lumotlar modeli (asosiy obyektlar)](#12-malumotlar-modeli-asosiy-obyektlar)
13. [Xavfsizlik va ruxsatlar](#13-xavfsizlik-va-ruxsatlar)
14. [Sifat: testlar, kod qoidalari](#14-sifat-testlar-kod-qoidalari)
15. [Joylashtirish va ekspluatatsiya](#15-joylashtirish-va-ekspluatatsiya)
16. [Versiyalar va V1 ish rejasi](#16-versiyalar-va-v1-ish-rejasi)
17. [Claude Code bilan ishlash tartibi](#17-claude-code-bilan-ishlash-tartibi)
18. [Ochiq savollar va keyinga qoldirilganlar](#18-ochiq-savollar-va-keyinga-qoldirilganlar)

---

## 1. Loyiha haqida

**100+** — farmatsevtika ulgurji distribyutsiya kompaniyasi uchun ERP tizimi. U bitta tizimda quyidagilarni boshqaradi:
- tovar kirimi (yetkazib beruvchidan) va chiqimi (mijozga sotuv);
- partiya va yaroqlilik muddati bo'yicha qoldiqlar, zonalar, ko'chirishlar, inventarizatsiya;
- buyurtmani kiritishdan yetkazib berishgacha bo'lgan zanjir: yig'ish, markirovka, tekshiruv, hujjatlashtirish, yetkazish;
- narxlar: 8 narx turi, partiya narxi, narx tarixi;
- mijozlar va yetkazib beruvchilar, ularning qarzi, bonus balansi;
- pul: to'lovlar, kassa, Terminal, bank, xarajatlar;
- markirovka (2D kod, GS1 DataMatrix);
- bosh sahifalar, rol panellari, hisobotlar.

**Nimaning o'rnini bosadi:** hozir ish 1C, SmartUp va Excel'da yuritiladi. 100+ ularning o'rnini bosadi; boshlang'ich ma'lumot SmartUp'dan ko'chiriladi.

**Kim quradi:** bitta dasturchi (loyiha egasi). Dizayn Claude Design'da, kod Claude Code'da yaratiladi.

**Asosiy talablar:**
- pul va qoldiqda xato bo'lmasligi;
- texnik bilimi yo'q xodim ham birinchi kundan tushunishi;
- har rolga faqat o'z ishi ko'rinishi;
- uzoq yillar xizmat qilishi va yangi funksiya qo'shish oson bo'lishi.

---

## 2. Tashkiliy tuzilma va asosiy tushunchalar

| Tushuncha | Qaror |
|---|---|
| Kompaniya | «Shifo Dori» — kompaniyalar guruhi |
| Filiallar | 4 ta: Toshkent (TSH), Samarqand (SMQ), Buxoro (BXR), Farg'ona (FRG). Har biri alohida yuridik shaxs (o'z STIR) |
| Omborlar | ~10 ta, har biri bitta filialga tegishli |
| Zonalar | Har omborda: Qabul, Asosiy saqlash, Karantin, Jo'natish; kerak bo'lsa Sovuq, Seyf (nazoratdagi). Javon va yacheyka hisobi yo'q |
| Qoldiq tuzilishi | Filial → Ombor → Zona → Mahsulot → Partiya (yaroqlilik muddati, tannarx) → Miqdor |
| Sotuvga ochiq zonalar | Asosiy saqlash, Sovuq, Seyf. **Yopiq:** Qabul, Karantin, Jo'natish |
| Valyuta | Faqat so'm, tiyinlari bilan |
| QQS | Kompaniya QQS to'lovchi. Narx **QQS bilan** saqlanadi. Stavka 12%, sozlanadi (buxgalter tasdiqlaydi) |
| Tannarx | Har bir partiyaning o'z kirim narxi. Bonus tovar tannarxi 0 |
| Mijoz va yetkazib beruvchi | Kontragent kartasi markazda bitta (bitta STIR — bitta karta). Shartlar, limit, narx turi va qarz har filial bo'yicha alohida. Bitta karta ikki rolli bo'lishi mumkin |
| Filiallararo savdo | Guruh ichida tannarxda (QQSsiz baza), hisob-faktura bilan; QQS 12% tannarx ustiga qo'shiladi (egasi qarori 07.11.2026, buxgalter bilan tasdiqlash tavsiya qilinadi). Guruh ichidagi qarz umumiy jamiga kirmaydi |
| Foydalanuvchilar | 20–40 tagacha. O'zi ro'yxatdan o'tish yo'q — loginlarni administrator yaratadi |
| Birinchi ishga tushirish | Tizim faqat CEO hisobi bilan ochiladi. Sozlash ustasi orqali kompaniya, filiallar, omborlar va zonalar, rollar, xodimlar yaratiladi |
| Tillar | O'zbek (lotin) — asosiy; o'zbek (kirill), rus. Qidiruv lotin va kirillda bir xil ishlaydi. V1 da faqat lotin, kirill va rus — V2 da |
| Sana va vaqt | Ko'rinishi KK.OO.YYYY, 16:40. Vaqt zonasi Asia/Tashkent |
| Pul ko'rinishi | `1 250 000,00` — minglar bo'sh joy (U+00A0) bilan, tiyin vergul bilan (egasi 08.12.2026, T8-2) |

---

## 3. Rollar va ish joylari

Tizimda **11 ta rol**. Ruxsatlar rollar matritsasidan olinadi: prototipda 131 ta kalit. Matritsadagi standart qiymatlarni administrator o'zgartira oladi, rol nusxasini ham yarata oladi.

| № | Rol | Ish joyi | Asosiy vazifalari |
|---|---|---|---|
| 1 | **Direktor** | Bosh sahifa (to'liq) | Hammasi; Direktor darajasidagi tasdiqlar (tannarxdan past narx, katta limit) |
| 2 | **Bosh administrator** | Direktor kabi | Direktor bilan bir xil + tizim sozlamalari, xodimlar, rollar |
| 3 | **Filial rahbari** | Bosh sahifa | Buyurtma va limit tasdig'i, kirimni o'tkazish, bekor qilish, filial sozlamalari |
| 4 | **Operator** | Bosh sahifa | Buyurtma kiritish (asosiy ishi kompyuterda); o'zi kiritgan buyurtmalar bo'yicha savdo hisobotini ko'radi |
| 5 | **Xarid** | Xarid bosh sahifasi | Kirim kiritish, YB qarzini ko'rish, bonus, «Kim nomiga» tovarlari. Tannarxni faqat Narxlar sahifasida ko'radi |
| 6 | **Buxgalter** | Bosh sahifa | Kirimni o'tkazish, bonus tasdig'i, to'lovlar, o'z filiali hisobotlari (barcha filiallar — faqat Direktor ruxsat bergan buxgalterga; egasi qarori 07.11.2026). Qoldiqlar sahifasi yopiq |
| 7 | **Kassir** | **Kassir paneli** | Kassa: mijozdan to'lov (MT), chiqim (KO), haydovchidan pul, kunni yopish (tasdiq — Direktor / Bosh admin). Filial hisoblarini ko'radi, amallarni faqat o'z kassasida bajaradi |
| 8 | **Ombor mudiri** | **Ombor mudiri paneli** | Kirimni qabul qilish (o'tkazmaydi), buyurtmaga vaqt berish, hisobdan o'tkazish, hujjatlashtirish (reys), ko'chirish, inventarizatsiya, qaytgan tovar. Tannarxni ko'rmaydi |
| 9 | **Yig'uvchi** | **Yig'uvchi paneli** (menyuda faqat Panel) | Buyurtmani yig'ish, partiyani tasdiqlash |
| 10 | **Markirovkachi** | **Markirovkachi paneli** (menyuda faqat Panel) | 2D kodlarni skanerlash, kodlar jurnali |
| 11 | **Haydovchi** | **Haydovchi paneli** (menyuda faqat Panel) | Yuklash, yetkazish (rasm, imzo), naqd pulni olish |

Eslatma: oldingi «Omborchi» va «Ombor nazoratchisi» («Ombor menejeri») rollari bitta **Ombor mudiri** roliga birlashtirilgan. Barcha funksiyalar saqlangan.

**Qurilmalar:** asosiy rollar kompyuterda ishlaydi (1280–1920 px). Ombor mudiri planshetda ham (1024 px) ishlaydi. Yig'uvchi, Markirovkachi va Haydovchi panellari telefon (360–390 px), planshet va kompyuterda ishlaydi. Moslashuvchan veb-ilova; Haydovchi uchun qo'shimcha **Android ilova «100+ Haydovchi»** (egasi qarori 20.11.2026; React Native + Expo, APK — `docs/mobil-apk.md`), brauzerdagi Haydovchi paneli ham qoladi.

---

## 4. Modullar va sahifalar

| Modul | Sahifalar |
|---|---|
| **Kirish** | Login, birinchi kirishda parol almashtirish, sozlash ustasi (kompaniya → filiallar → omborlar va zonalar → rollar → xodimlar → yakun) |
| **Bosh sahifa** | Rolga qarab: Direktor/Admin, Filial rahbari, Operator, Buxgalter, Xarid; panellar: Kassir, Ombor mudiri, Yig'uvchi, Markirovkachi, Haydovchi |
| **Savdo** | Buyurtmalar (holat yorliqlari), Buyurtma kiritish + Mahsulot qo'shish (katalog), Buyurtma kartochkasi, Tasdiqlash, Jo'natish (reyslar), Mijozdan qaytarish (QM) |
| **Ombor** | Kirim (ikki bosqichli) + Mahsulot qo'shish, Qoldiqlar (pro jadval), Muddat nazorati, Ko'chirishlar (ZK, OK, FS), Inventarizatsiya, Hisobdan chiqarish (HC), YB ga qaytarish (QY), Boshlang'ich qoldiq (BQ) |
| **Pul** | To'lovlar (MT, YT), Kassa, Bank, Avans (AH), Mijozlar qarzi, Yetkazib beruvchilar qarzi va bonus balans, Akt sverka |
| **Ma'lumotnomalar** | Mahsulotlar, Mijozlar, Yetkazib beruvchilar, Narxlar (narx turlari, Narx o'rnatish, narx o'zgarishlari), kichik ma'lumotnomalar (ishlab chiqaruvchilar, kategoriyalar, birliklar, hududlar, mashinalar, xarajat moddalari, davlatlar) |
| **Hisobotlar** | Katalog: Savdo, Yalpi foyda, qoldiq, qarzlar, Operatorlar savdosi, Ta'minotchi xodim tovari, Ta'minotchi korxona tovari, Yig'uvchilar natijasi, Markirovkachilar natijasi va boshqalar |
| **Boshqaruv** | Kompaniya, Filiallar, Omborlar va zonalar, Xodimlar, Rollar va ruxsatlar, Sozlamalar (masalan, kechikish chegarasi), Audit jurnali, Profil |
| **Umumiy** | Ctrl+K (hujjat, mahsulot, kontragent, hisobot qidiruvi), bildirishnomalar (qo'ng'iroqcha), filial tanlagichi, chop etish shakllari |

**Olib tashlangan sahifalar:** Nazoratdagi jurnal; Terish sahifalari (PickQueue, PickScreen, PickFinish) — ularning o'rniga Yig'uvchi paneli; alohida «Markirovka navbati» — Markirovkachi paneliga ko'chirilgan.

**Jadvallar standarti** (Mahsulotlar, Qoldiqlar, Kontragentlar, Buyurtmalar, Narx o'rnatish):
- universal qidiruv — lotin/kirill farqsiz, topilgan joy qator ostida ko'rsatiladi;
- asosiy filtrlar va «Ko'proq filtrlar», faol filtrlar chip ko'rinishida;
- sana filtri, saralash, sahifalash;
- «Ustunlar» menyusi (yashirish, tartib, saqlash), saqlangan ko'rinishlar;
- .xlsx eksport, jami qatori;
- filtrlar URL'da saqlanadi (havola orqali ochish mumkin).

---

## 5. Asosiy jarayonlar

### 5.1 Kirim (yetkazib beruvchidan)

**Holatlar:** Qoralama → Qabul qilindi → O'tkazildi; yonidan Bekor qilingan.

1. **Qoralama.** Xarid, Operator yoki Ombor mudiri kiritadi. Sarlavha maydonlari:
   - yetkazib beruvchi, yuk xati;
   - **to'lov turi** (Naqd / Perechisleniye / Online);
   - **to'lov kuni** (standart: **hisob-faktura sanasi** + yetkazib beruvchi sharti — egasi qarori 13.11.2026; hisob-faktura sanasi yo'q bo'lsa — kirim sanasi; to'lov kuni hisob-faktura sanasidan oldin, hisob-faktura sanasi kirim sanasidan keyin bo'lmaydi; qo'lda o'zgartirilsa belgi qo'yiladi);
   - **Kim nomiga** (xodim, ixtiyoriy);
   - **100% oldindan to'langan** belgisi;
   - **Chegirma (bonus)** — summa yoki foiz va olish sanasi.

   Mahsulotlar **«Mahsulot qo'shish» katalog sahifasi** orqali qo'shiladi. Qatorda partiya, ishlab chiqarilgan sana, yaroqlilik, zona, soni, **aksiya bonusi** (soni), faktura narxi kiritiladi. Qoralama qoldiq va qarzga ta'sir qilmaydi.
2. **Qabul qilindi.** Ombor mudiri tovarni sanab, har qatorga haqiqiy sonini kiritadi. Narx unga ko'rinmaydi. Farq bo'lsa sababi majburiy: kam keldi, ortiqcha keldi yoki shikastlangan. Tovar Qabul zonasiga tushadi va sotuvga yopiq bo'ladi.
3. **O'tkazildi.** Filial rahbari, Buxgalter yoki Direktor o'tkazadi. Bunda:
   - tovar saqlash zonalariga o'tadi, shikastlangani Karantinga;
   - qarz va to'lov kuni yoziladi;
   - farq bo'lsa, qaror qilinadi: «haqiqiy soni bo'yicha» yoki «hujjat bo'yicha».
4. O'tkazilgan kirimni faqat Direktor yoki Admin bekor qila oladi, sababi bilan va tovar sotilmagan bo'lsa.

**Kutilayotgan kirim (KK, yuk xati) — egasi qarori 17.11.2026 (O15).** Yetkazib beruvchi tovarni chiqarib, yuk xatini darhol yuboradi, tovar ~1 hafta yo'lda bo'ladi. KK — **ixtiyoriy** hujjat (`KK-TSH-000001`, Xarid guruhida, Kirim yonida); yuk xatisiz tovar birga kelsa — odatdagi kirim qoladi. Yaratadi va tasdiqlaydi: Ombor mudiri, Filial rahbari, Direktor (`kk.create`, `kk.approve`); Buxgalter, Operator, Xarid — ko'radi (`kk.view`).
- Maydonlar: yetkazib beruvchi, ombor, yuk xati № va sanasi, hisob-faktura № va sanasi, shartnoma, to'lov (**qarzga** / oldindan to'langan / naqd), kutilayotgan kelish sanasi, qatorlar (mahsulot, soni, narx, QQS, partiya/yaroqlilik — ixtiyoriy), yuk xati fayli (PDF/rasm). Narx (tannarx) — faqat narx ko'rish huquqi bilan; «qarzga» KK hamma narxsiz tasdiqlanmaydi.
- **Qarz payti:** «qarzga» KK bo'lsa — **KK tasdig'ida** (bitta tranzaksiya), to'lov kuni = hisob-faktura sanasi (yo'q bo'lsa yuk xati sanasi) + YB sharti; holat **«Yo'lda»**, qoldiq o'zgarmaydi. Oldindan to'langan / naqd KK — qarz kirim o'tkazilganda, odatdagidek.
- **Yo'ldagi tovar** sotuvga va zahiraga olinmaydi, faqat ko'rinadi (Qoldiqlar → «Yo'lda», mahsulot, buyurtma kiritish, bosh sahifa).
- **Qabul qilish:** KK dan kirim qoralamasi tuziladi (narxlar KK dan; partiya, yaroqlilik, zona — ombordan), keyin kirim odatdagidek qabul qilinadi va o'tkaziladi: qoldiq kiradi, **qarz qayta yozilmaydi**. Qisman kelish — bitta KK dan bir nechta kirim; holatlar Yo'lda → Qisman qabul qilindi → Qabul qilindi.
- **Farq** («haqiqiy soni bo'yicha» qarori): kam kelgani uchun qarz shu summaga **avtomatik kamayadi**, ortiqchasi — ko'payadi (tuzatish KK hujjatiga qo'llanadi). «Hujjat bo'yicha» qarorida kelmagan qism hali kutilmoqda. Shikastlangan tovar Karantinga tushadi va QY bilan qaytarilganda qarz kamayadi (ikki marta kamaymasligi uchun — Claude qarori 18.11, egasi tasdig'ini kutmoqda). **Yakuniy qabul** — qolgan kelmagan soni hisobdan chiqariladi va qarz kamayadi; yoki KK «Qisman» holida «yana kutilmoqda» qoladi.
- **Bekor qilish** — sabab bilan, faqat hech narsa qabul qilinmagan bo'lsa; yozilgan qarz teskari yoziladi. KK dan qabul qilingan o'tkazilgan kirim bekor qilinmaydi (farq — QY bilan).

**Chegirma = bonus balans.** Chegirma qarzdan ayrilmaydi. Masalan, kirim 100 mln, chegirma 3 mln: qarz 100 mln bo'lib qoladi. Olish sanasida «Bonus tasdiqlandi» bosiladi (BNS hujjati) va yetkazib beruvchining **bonus balansi** +3 mln bo'ladi. Bonus balans hisobidan keyingi kirimni olish mumkin: bunday kirim qarz hosil qilmaydi, tannarxi 0, partiyasi «Bonus» belgili. Balansni bir necha kirimga bo'lib ishlatish mumkin. Bonus balans bilan qarzni yopib bo'lmaydi. Bonusning muddati yo'q; 30 kun ishlatilmasa, eslatma keladi. **Akt sverkada (CH1, egasi 04.12.2026):** taʼminotchi aktida qarz jadvali ostida alohida «4. Chegirma (bonus) hisobi — maʼlumot uchun, qarzga taʼsir qilmaydi»: davr boshidagi bonus balans + davrda tasdiqlangan chegirmalar (BNS — sana, raqam, summa, qaysi kirim; bekor qilish manfiy) − bonus hisobidan olingan tovar (kirim; YB ga qaytarilgan bonus tovar ayriladi) = davr oxiridagi balans. Manba — bonus jurnali (filial boʻyicha); bonus harakati va balansi yoʻq boʻlsa boʻlim chiqmaydi. Ekranda (qarz sahifasidagi akt va AS varagʻi), server PDF va .xlsx da, uch tilda. Foyda va zararda — CH2 maʼlumot qatorlari (R1).

**Aksiya (bonus tovar).** Misol: 10 + 1 — omborga 11 dona kiradi, qarz faqat 10 dona uchun yoziladi. Bonus tovar alohida partiya bo'ladi (tannarx 0, raqami «-B»), sotuvda oddiy narxda sotiladi.

**100% oldindan to'langan kirim.** Bunday kirimda qarz ham, to'lov kuni ham, eslatma ham yo'q, summa avansdan yopiladi. Avans yetmasa, ogohlantirish chiqadi va farq qarz bo'lib qoladi.

**Eslatmalar.** Ular Direktor, Buxgalter va «Kim nomiga» xodimiga yuboriladi:
- to'lov kunidan 3 kun oldin, to'lov kuni va kechikkan bo'lsa har kuni;
- bonusni tasdiqlash vaqti kelganda.

### 5.2 Buyurtma zanjiri (mijozga sotuv)

**10 ta asosiy holat + 3 ta yakuniy:**

| № | Holat | Kim | Mazmuni |
|---|---|---|---|
| 1 | Qoralama | Operator | Kiritilmoqda; qoldiq va qarzga ta'siri yo'q |
| 2 | Tasdiqlashda | Filial rahbari / Direktor | Limit, muddati o'tgan qarz yoki maksimal miqdor sababli. Sabablar aniq yoziladi |
| 3 | **Navbatda** | Ombor mudiri | FEFO partiya taklifi va zahira; Ombor mudiri **yig'ish va markirovka uchun vaqt** beradi (daqiqada, har buyurtmaga alohida) |
| 4 | Yig'ilmoqda | Yig'uvchi | «Yig'ishni boshlash» → teskari taymer → «Yakunlash» + partiya tasdig'i → tovar Jo'natish zonasiga |
| 5 | Markirovkada | Markirovkachi | HAR bir buyurtma shu bosqichdan o'tadi: markirovkali qatorlar to'liq skanerlanadi, markirovkasiz qatorlar «Tasdiqlash» bilan; hammasi markirovkasiz — «Markirovkasiz — tasdiqlash» (egasi qarori 07.11.2026) |
| 6 | Hisobdan o'tkazilmoqda | Ombor mudiri | Har qator «Tekshirildi», joylar soni (quti); xato bo'lsa — «Yig'ishga qaytarish» |
| 7 | Hujjatlashtirilmoqda | Ombor mudiri | Reys tuzish (faqat Ombor mudiri; Direktor/Admin — to'liq huquqli): mashina, haydovchi — sig'im tekshiruvi yo'q, mashinada faqat «Muzlatkichi bor» belgisi (egasi qarori 07.11.2026); nakladnoy raqamlanadi; yo'l varaqasi; kodlar .xlsx |
| 8 | Yuklanmoqda | Haydovchi | Har buyurtmani joylar soni bo'yicha «Qabul qildim» |
| 9 | Yo'lda | Haydovchi | «Yuklab bo'lindi — reysni boshlash» → **sotuv va hisob-faktura shu yerda yoziladi** (qoldiq kamayadi, mijoz qarzi oshadi) |
| 10 | Yetkazildi | Haydovchi | Kamida 1 rasm majburiy, imzo ixtiyoriy; qisman yetkazish mumkin |
| — | Yetkazilmadi | Haydovchi | Sabab majburiy; sotuv va qarz bekor bo'ladi; tovar «Qaytmoqda» |
| — | Rad etilgan | Tasdiqlovchi | «Tasdiqlashda» bosqichida, sabab bilan |
| — | Bekor qilingan | Ruxsat bo'yicha | Sabab majburiy; zahira va kodlar bo'shaydi, yig'ilgan tovar saqlash zonasiga qaytadi. «Yo'lda» va undan keyin bekor qilinmaydi |

**Parallel faktura holati (egasi 13.11.2026, O10d–e):** buyurtma «Yuklanmoqda» ga oʻtganda, kodlar «Mijoz nomiga» yoki toʻlov Perechisleniye boʻlsa, Buxgalterda «Faktura yuborilishi kerak» → «Yuborildi» (e-faktura № va sanasi; e-faktura va imzolangan TTN fayllari ≤ 10 MB) holati ochiladi — buyurtma zanjirini toʻxtatmaydi. Navbat: Pul → «Fakturalar» va Buxgalter bosh sahifasi; natija — «Buxgalter natijasi» hisoboti. TTN (yuk xati) PDF ni 100+ oʻzi chop etadi (buyurtma, reys, faktura boʻyicha).

**Qoidalar:**
- **Qoralamaga qaytarish** faqat «Tasdiqlashda» holatidan mumkin.
- **Bekor qilish huquqi:** Operator — faqat o'z buyurtmasini, Qoralama yoki Tasdiqlashda bosqichida. Navbatda … Yuklanmoqda bosqichlarida — Filial rahbari, Direktor, Ombor mudiri.
- **Kechikish:** yig'ish va markirovkada berilgan vaqtdan o'tsa, taymer qizilga o'tadi va natija «Kechikdi: N daqiqa» bo'ladi. Umumiy kechikish — buyurtma shu holatga o'tgan paytdan boshlab «N kundan oshgan»; chegara sozlamada belgilanadi, standart 2 kun.
- **Bitta faol ish:** bir yig'uvchi yoki markirovkachida bir vaqtda faqat bitta faol buyurtma bo'ladi. Boshqasi uni ko'radi, lekin «Band: …» deb turadi.
- **«Muammo bor»:** yig'uvchi, markirovkachi yoki haydovchi sabab tanlab yuboradi, xabar Ombor mudiriga keladi; taymer to'xtamaydi.
- **Yig'ishga qaytarish:** belgilangan qatorlar va sabab bilan buyurtma «Navbatda»ga qaytadi. Qayta yig'ish va qayta markirovkada faqat shu qatorlar ochiq bo'ladi; ularning kodlari bekor qilinadi (tarixda qoladi).
- **«O'zi olib ketadi»:** buyurtma barcha bosqichlardan o'tadi, lekin mashina va haydovchisiz. Mijozga topshirilgach darhol «Yetkazildi» bo'ladi (oraliq «Yo'lda» yo'q) va mijoz qaytarishiga ochiladi; qaytarish muddati asl topshirish vaqtidan sanaladi. Avval «Yo'lda» qolib ketgan buyurtmalar Jo'natish → «Tayyor» da alohida belgi bilan ko'rinadi va qayta topshirish bilan yakunlanadi (egasi qarori 24.12.2026).
- **Reys holatlari:** Qoralama → Rejalashtirilgan (Yuklanmoqda) → Yo'lda → Qaytish kutilmoqda → Yakunlangan.

### 5.3 Buyurtma kiritish (Operator)

- **Sarlavha:** mijoz (qidiruv: nom, STIR, telefon); ombor; yetkazish turi; sana; manzil; **to'lov turi — ochiladigan ro'yxat** (standarti mijozning oxirgi buyurtmasidan, bo'lmasa Perechisleniye); izoh.
- **Mijoz qatori:** narx turi, qarz, muddati o'tgan qarz (kunlar bilan), limit va qolgan limit, holat. Muammo bo'lsa aniq matn chiqadi, masalan: «Limitdan 4,2 mln oshadi — Filial rahbari tasdig'i kerak». Bloklangan va nofaol mijoz tanlanmaydi.
- **«Mahsulot qo'shish» — alohida katalog sahifasi:**
  - tepada hujjatning qisqa ma'lumoti;
  - jadvalda kod, mahsulot, ishlab chiqaruvchi, mavjud qoldiq, narx (QQS bilan), eng yaqin muddat, min/max va miqdor;
  - «Faqat bor mahsulotlar» (standart yoqilgan), klaviatura bilan ishlash;
  - «Qo'shish va qaytish» — sarlavha ma'lumotlari saqlanadi.
- **«Oldingi buyurtmani takrorlash»:** oxirgi 5 buyurtmadan biri tanlanadi, Alt+1…5. Qoldiq va narx yangidan hisoblanadi; qoldig'i yetmaydiganlar belgi bilan qo'shiladi.
- **Miqdor qoidalari:**
  - qoldiqdan ko'p — qizil, yuborilmaydi;
  - minimaldan kam — yuborilmaydi;
  - maksimaldan ko'p — yuboriladi, lekin tasdiqqa ketadi.
  - Min/max — mahsulotning ixtiyoriy maydonlari.
- **«N ta muammo» paneli:** barcha xato va ogohlantirishlar bitta joyda, bosilsa tegishli joyga olib boradi.
- **Savdo zonasi (egasi 13.11.2026, O6):** mijozning filial shartlarida majburiy tanlov (filialda faol zona boʻlsa); zona bitta filialga tegishli, nomi filial ichida unikal, oʻchirilmaydi — faolsizlantiriladi. Maʼlumotnomalar → «Savdo zonalari»; Mijozlar, Buyurtmalar, Mijozlar qarzi filtrlari va Savdo hisobotida guruhlash.
- **Ochiq hujjat:** katalogga yoki boshqa sahifaga o'tib qaytganda hujjat shu holatda ochiladi; saqlanmagan o'zgarish bo'lsa ogohlantiradi.
- **Avval qoralama (V1T-2c, egasi qarori 03.12.2026 22:59):** Direktor va Bosh administrator boʻlmagan har kim (operator va b.) yaratgan buyurtma avval **qoralama** boʻlib saqlanadi — formadagi asosiy tugma «Qoralamani saqlash». Qoralama kartasida dastur yuborish bilan bir xil baholashni bajaradi (`GET /api/orders/{id}/advice`, holat oʻzgarmaydi) va maslahat beradi: 🟢 «Muammo topilmadi — navbatga oʻtkazishingiz mumkin» + «Navbatga oʻtkazish»; 🟠 aniq sabablar (limit oshishi, muddati oʻtgan qarz, chegirma, max dan koʻp …) + kim tasdiqlaydi + faqat «Tasdiqlashga yuborish»; 🔴 xatolar — yuborilmaydi. Serverda: muammoli buyurtma tasdiqsiz «Navbatda»ga oʻtmaydi (yuborish qoidasi oʻzgarmagan). Operator bosh sahifasida «Qoralamada turgan buyurtmalar: N ta» (havola). Direktor/Admin — forma «Yuborish» bilan avvalgidek (tasdiq qoidasi oʻzgarmagan: tasdiq sababi boʻlsa — «Tasdiqlashda»).
- **Operator koʻrinishi (V1T-2a, 03.12.2026):** `clients.zoneOnly` ruxsatli xodim buyurtmalar roʻyxati, kartasi (shu jumladan PDF), qidiruv (global ham), eksport va filtr variantlarida faqat oʻz zonasi mijozlarining buyurtmalarini va oʻzi yaratgan buyurtmalarni koʻradi — serverda majburiy; boshqa buyurtma — 404. Operator mijoz qoʻsha olmaydi (V133: OPERATOR dan `clients.create` olindi), mijozlar sahifasi koʻrinadi.

### 5.4 Panellar (qisqa)

#### 5.4a Buyurtma navbati tartibi (NQ, egasi 04.12.2026 18:05)
- **Qatʼiy navbat faqat Yigʻuvchi panelida.** Yigʻuvchi buyurtma tanlamaydi: «Navbat» yorligʻida faqat sonlar (navbatda, shoshilinch, sizga berilgan, toʻxtatilgan, eng uzoq kutayotgani) va **«Keyingisini olish»**. Tartib: shu yigʻuvchiga navbatsiz berilgani → «Shoshilinch» → eng eski (`queued_at`). Vaqt berilmagan, toʻxtatilgan va boshqa yigʻuvchiga berilgan buyurtma berilmaydi. `POST /api/orders/pick/next` — `FOR UPDATE SKIP LOCKED` (ikki yigʻuvchi bir buyurtmani olmaydi); `…/pick/start` faqat navbat boshi yoki oʻziga berilgan buyurtmaga (aks holda `queue.notNext`). **Markirovkachi (egasi 12.12.2026, Q12-1):** xuddi shunday qatʼiy navbat — «Keyingisini olish» (`POST /api/marking/next`, `SKIP LOCKED`): shu markirovkachiga navbatsiz berilgani → shoshilinch → «Markirovkada»ga eng oldin oʻtgani; Ombor mudiri «Markirovkachiga navbatsiz berish» (sabab majburiy, audit). Sozlama «Markirovkachida qatʼiy navbat» (Sozlamalar → Ombor, standart — yoqilgan); oʻchirilsa — avvalgi roʻyxatdan tanlash.
- **«Navbatsiz berish» — Ombor mudiri** (`orders.outOfQueue`): buyurtma kartasida — yigʻuvchi (filialdagi faol, hozir nima yigʻayotgani koʻrinadi) + sabab (majburiy) → audit `order.outOfQueue`, yigʻuvchiga bildirishnoma; bekor qilish mumkin.
- **«Shoshilinch» — Filial rahbari / Direktor** (`orders.urgent`): Tasdiqda yoki Navbatda; sabab majburiy (qoʻyish va olish), audit; navbat boshiga oʻtadi.
- **Kutish** — yuborilgan paytdan (`submitted_at`) yoʻlga chiqquncha (Tasdiqda … Yuklanmoqda). Chegaralar **filial boʻyicha** (`branch_queue_sla`, `orders.queueSla` — Direktor, Filial rahbari; standart 24 soat sariq / 48 soat qizil; 1 ≤ sariq < qizil ≤ 720): Sozlamalar → Savdo va «Turib qolgan buyurtmalar» sahifasida. «Kutmoqda: N daq/soat/kun» (ikonka + soʻz + rang) — Buyurtmalar roʻyxati (yangi ustun), buyurtma kartasi, Ombor mudiri monitori, Markirovkachi navbati.
- **Eskalatsiya** (har soat :10): qizil chegaradan oshgan buyurtma — **bir marta** (`queue_escalated_at`) Direktor, Bosh administrator va shu filial rahbariga bildirishnoma + tizim Telegram chatiga qisqa xulosa (raqam, filial, soat — mijoz nomisiz). Direktor bosh sahifasi «Diqqat talab qiladi» → «Uzoq kutayotgan buyurtmalar»; Filial rahbari bosh sahifasida qizil ogohlantirish; Ombor mudiri — faqat monitorda qizil.
- **Toʻxtatish sababi** (`orders.hold`; Tasdiqda yoki Navbatda): Ombor mudiri / Yigʻuvchi — «Tovar yoʻq / yetmayapti», Operator — «Mijoz soʻradi», hammasi — «Boshqa» (izoh majburiy); avtomatik — «Qarz limiti oshgan» (tasdiqqa limit yoki muddati oʻtgan qarz sababli tushgan, `approval_debt`), «Tasdiq kutilmoqda». Toʻxtatilgan buyurtma navbatdagi joyini saqlaydi, lekin yigʻuvchiga berilmaydi; «Davom ettirish» — joyiga qaytadi. Hammasi auditda.
- **Hisobot «Turib qolgan buyurtmalar»** (Hisobotlar; `reports.all` / `reports.view` — Direktor, Filial rahbari): sariq chegaradan uzoq kutayotganlar — sabab × soni × oʻrtacha kun × eng uzoq, va roʻyxat (eng uzoq kutgani birinchi).

- **Yig'uvchi paneli.** Yorliqlar: Navbat, Mening yig'ishim, Bugun yakunlanganlar, «Bugungi natijam».
  - Navbat: tanlov roʻyxati yoʻq — «Keyingisini olish» (5.4a).
  - Katta taymer, qatorlarda «Olindi» belgisi, terish varag'ini chop etish.
  - Partiya tasdig'i: «Ha, shundan oldim» / «Boshqa partiyadan oldim».
- **Markirovkachi paneli.** Yorliqlar: Navbat, Mening markirovkam, Bugun yakunlanganlar, Kodlar jurnali.
  - Doimiy fokusli skanerlash maydoni: USB yoki Bluetooth skaner klaviatura rejimida.
  - Hisoblagichlar «10 / 10 quti · 25 dona».
  - Xato bo'lsa katta qizil ekran va ovoz chiqadi; to'g'ri kodda yashil ekran va qisqa ovoz.
- **Ombor mudiri paneli.** Yorliqlar: Monitor (bosqichlar ustunlari, jonli taymerlar, kechikkanlar), Vaqt berish, Hisobdan o'tkazish, Hujjatlashtirish, Muammolar, Kirim qabuli, Ko'chirish qabuli, Qaytgan tovar; «Ombor holati» bloki.
- **Haydovchi paneli.** Yorliqlar: Reysim, Yakunlangan reyslar.
  - Har buyurtmada manzil, telefon, joylar soni, summa va naqd bo'lsa olinadigan summa.
  - Yuklash → reysni boshlash → har manzilda: Yetkazildi (rasm) / Qisman / Yetkazilmadi → naqd pul → «Reysni yakunlash».
- **Haydovchi mobil ilovasi (20.11.2026).** Login + parol bir marta → qurilma tokeni, keyin 4 xonali PIN (telefonda; 5 xato → login qayta). Ekranlar: Bosh (faol reys yo'q / oxirgi reyslar), Yuklash (qutilarni sanab «Qabul qildim» → «Reysni boshlash»), Keyingi manzil (yo'l, qo'ng'iroq, «Yetib keldim»), Bekatda (rasm majburiy, mijoz imzosi ixtiyoriy, naqd summa), Qisman / Yetkazilmadi (sabab), Reys yakuni (Kassirga topshiriladigan naqd, omborga qaytadigan tovar), Tarix, Profil. **Naqd kam olinsa** — farq mijoz qarzida qoladi (sotuv qarzi faqat olingan naqd bilan kamayadi); ko'p olish mumkin emas. Internet yo'q bo'lsa amallar telefonda navbatga yoziladi va tartib bilan yuboriladi.
- **Qaytgan tovar** ikki bosqichda o'tadi: «Qaytmoqda» → Ombor mudiri sanab qabul qiladi → Karantin. Farq bo'lsa muammo sifatida yoziladi. Qisman qaytgan tovar asl sotuv narxida qaytarish (QM) sifatida yoziladi.
- **Haydovchidagi pul:** naqd pul → «Haydovchidagi pul» → Kassir qabul qiladi → MT yoziladi, mijoz qarzi kamayadi.
- **Naqdni kam/ortiq qabul qilish (egasi qarori 23.11.2026, KT1).** Kassir HAQIQATDA SANAGAN summani qabul qiladi. Farq ≠ 0 bo'lsa izoh majburiy va sabab tanlanadi:
  - **(a) «Mijoz toʻlamagan»** — kassir buyurtma(lar) va summani tanlaydi → o'sha bekat(lar)ning olingan naqdi kamayadi (audit: eski/yangi qiymat), farq mijoz qarzida qoladi (sotuv qarzi o'zgarmaydi, faqat to'lov kam yoziladi).
  - **(b) «Haydovchi kamomadi»** — mijozlar to'lovi haydovchi aytgan summada TO'LIQ yoziladi, farq haydovchi (xodim) kamomadi sifatida qo'shiladigan jurnalga yoziladi (summa, reys, sabab, qabul qilgan kassir); Filial rahbari va Direktorga bildirishnoma.
  - (a) va (b) aralash bo'lishi mumkin — summalar yig'indisi farqqa teng bo'lishi shart.
  - **Ortiqcha** — izoh bilan mijoz avansi/to'lovi sifatida yoziladi (kassir mijozni tanlaydi; standart — reysning oxirgi bekati).
  - Hammasi bitta tranzaksiyada (`FOR UPDATE`, audit); ruxsat — kassa ruxsatlari.
  - **Kamomadni yopish:** kassa kirimi «Haydovchi kamomadini qaytardi» (xodim bo'yicha) yoki Direktor «Hisobdan chiqarish» (sabab bilan). Oylikdan ushlash yo'q (dasturda ish haqi moduli yo'q). Hisobot: Xodimlar → kamomadlar (ochiq/yopilgan), xodim kartasida qoldiq.
  - Keyin (HD2): reysdagi yo'l xarajatlari shu qabul oynasida tasdiqlanadi/rad etiladi; rad etilgan xarajat — haydovchi kamomadi; topshiriladigan = yig'ilgan naqd + avans − tasdiqlangan xarajatlar.
  - Amalga oshirish (23.11): kamomad KO chiqim «Haydovchi kamomadi» (manba SHORTAGE — xarajat hisobotiga kirmaydi, qo'lda bekor qilinmaydi) + `employee_shortage` jurnali va qoldig'i; «Qaytardi» — KO kirim «Haydovchi kamomadini qaytardi»; sahifa Kassa → «Kamomadlar» (`/cash/shortages`).
- **GPS, push, APK (HD1, 23.11.2026).** Joylashuv faqat «Yetib keldim» va bekat natijasida bir martalik olinadi (ruxsat so'raladi, bermasa ham ishlaydi; fon kuzatuvi yo'q), oflayn navbat orqali; rahbar reys sahifasida xronologiyani ko'radi. Push — Expo Notifications: qurilma tokeni serverda, har bildirishnoma (yangi reys, reys o'zgardi/bekor qilindi, kamomad …) xodimning qurilmasiga ham ketadi; Android uchun FCM kaliti Expo loyihasiga egasi yuklaydi. APK — GitHub Releases; ommaviy sahifa `/app` (QR kod, o'rnatish yo'riqnomasi uch tilda).
- **Yo'l xarajatlari va reys avansi (egasi qarori 23.11.2026, HD2).**
  - Avans: kassir haydovchiga reysdan oldin (yoki yo'lda) reys kartasidan beradi — KO chiqim «Haydovchiga avans» (manba ADVANCE, xarajat hisobotiga kirmaydi).
  - Xarajat: haydovchi mobil ilovada yozadi — tur (Yoqilg'i / Ovqatlanish / Yo'l to'lovi-parkovka / Ta'mir / Boshqa), summa, manba (avansdan / yig'ilgan naqddan / o'z pulidan), izoh («Boshqa» da majburiy), vaqt, joy (ruxsat bo'lsa); yoqilg'ida chek rasmi MAJBURIY (rasmsiz tasdiqlanmaydi), litr, narx; spidometr ixtiyoriy. Oflayn navbat, takroriy yuborishdan himoya (clientUuid).
  - Tasdiq — kassir naqd qabulida (KT1 oynasi): har kutilayotgan xarajat chek bilan ko'rilib tasdiqlanadi yoki sabab bilan rad etiladi. Topshiriladigan = bekatlar naqdi + ochiq avans − tasdiqlangan xarajatlar; manfiy bo'lsa kassa haydovchiga aynan shu summani to'laydi. Rad etilgan (o'z pulidan bo'lmagan) xarajat summasi topshirilmasa — (b) «Haydovchi kamomadi».
  - Pul jurnali (bitta tranzaksiyada): avans qaytdi — KO kirim «Haydovchi avansi qaytdi» (ADVANCE), har tasdiqlangan xarajat — KO chiqim mos modda bilan (Yoqilg'i/Yo'l to'lovi/Ta'mir → transport moddalari, Ovqatlanish, Boshqa; manba TRIP_EXPENSE, xarajat hisobotiga kiradi). Bu KO lar qo'lda bekor qilinmaydi; hisob-kitob qilingan xarajat/avans o'zgarmaydi (trigger).
  - Hisob-kitob qilinmagan avans/xarajat bo'lsa reys «Qaytish kutilmoqda» da qoladi. Sahifa «Yo'l xarajatlari» (Kassa → tugma, ruxsat tripExpenses.view): ro'yxat, chek, holat; hisobot haydovchi / mashina / oy / tur, litr, km (spidometr bo'yicha) va 1 km ga so'm. Limit — Sozlamalar → Pul «Yo'l xarajati limiti» (standart 0 — o'chiq): oshgan xarajat kassirga «Limitdan oshgan» belgisi bilan ko'rinadi, bloklanmaydi.

### 5.5 Pul

- **MT (mijozdan to'lov):** eng eski qarzdan avtomatik taqsimlanadi (qo'lda o'zgartirish mumkin); ortiqcha summa avans bo'ladi. Holatlar: qoralama → o'tkazilgan.
- **YT (yetkazib beruvchiga to'lov):** qoralama → tasdiqlashda → o'tkazilgan.
- **KO / BO** — kassa va bank kirim/chiqim operatsiyalari (moddalar bilan). Kassa chiqimi 2 000 000 so'mdan katta bo'lsa (sozlama «Kassa chiqimi — Direktor tasdigʻi») — **Direktor yoki Bosh administrator** tasdig'i kerak.
- **Pulga oid tasdiqlar — faqat Direktor va Bosh administrator (egasi qarori 12.12.2026, Q12-4):** kassa/bank chiqimi (`cash.approve`), taʼminotchiga toʻlov YT (`payments.ytApprove`), kassa kunini yopish, kamomadni hisobdan chiqarish (`shortage.writeOff`), yuqori summali hisobdan chiqarish va inventarizatsiya kamomadi (`hc.director`, `inventory.director`), yoʻl xarajati limitidan oshgan xarajat. Bu kalitlar rollar matritsasida «top» qulfli — boshqa rolga (nusxa rol ham) berilmaydi. Filial rahbari pul hujjatlarini koʻradi, lekin tasdiqlamaydi; kassalar nazoratchisi sifatida ishlaydi (`cash.supervise`). Mijoz limiti tasdigʻi (savdo) — oʻzgarmaydi.
- **Menyu va ruxsat (egasi 12.12.2026, Q12-2):** Yigʻuvchi va Markirovkachida buyurtmalar roʻyxati yoʻq (`orders.view` olib tashlandi; oʻz paneli, ombor bosqichidagi buyurtma kartasi va ombor fakturasi ochiladi); Kassirga mahsulotlar roʻyxati API yopiq; Operatorda «Muddat nazorati»; Filial rahbarida «Monitor» (Ombor monitori); Filial rahbari va Ombor mudiri «Taʼminotchiga qaytarish»ni «Qaytarish va hisobdan chiqarish» yorligʻidan ochadi (prototip tuzilmasi). **IO** — hisoblar orasidagi o'tkazma, shu jumladan «Terminal → bank».
- **Hisoblar:** har filialda kassa(lar), **Terminal** (Online — karta to'lovlari shunga tushadi) va bank hisoblari.
- **Kunni yopish (egasi 12.12.2026, Q12-3):** faqat kassalarda — kassir kupyuralar sanogʻini kiritadi, dastur farqni koʻrsatadi; farq «Kunni yopish — izohsiz ruxsat etilgan farq» sozlamasidan (standart 0 soʻm) katta boʻlsa izoh majburiy → «Kunni yopish» → kun **«Yopilmoqda»**. Tasdiq — **faqat Direktor yoki Bosh administrator** (`cash.closeApprove`), dasturda (Kassa → kun sahifasi, Filial rahbari bosh sahifasi roʻyxati) yoki Telegram «✓ Tasdiqlash / ✕ Rad etish» tugmasi bilan. Tasdiqlansa — farq tuzatuvchi KO bilan yoziladi, kun «Yopilgan»; rad etilsa — sabab bilan, kassirga xabar, kassir qayta sanaydi. «Yopilmoqda» va «Yopilgan» kunga (va oldingi kunlarga) shu kassada pul harakati yozilmaydi (dastur + baza triggeri). Direktor / Bosh admin oʻzi sanab yopsa — darhol yopiladi. Avvalgi «farqni PIN bilan imzolash» (`cash.closeDiff`) olib tashlandi. Bankda kunni yopish o'rniga ko'chirma bilan solishtirish qilinadi.
- **Xarajat moddalari:** Transport va yoqilg'i, Xo'jalik, Bank komissiyasi, Soliqlar, Ish haqi, Ijara, Kommunal, Boshqa. Kirim moddalari: Boshqa kirim, Bank foizi, Qaytarilgan mablag'.
- **Qarz** faqat hujjatlardan hisoblanadi (jurnal). Muddati o'tgan qarz to'lov kunidan sanaladi. Qarz muddatlari guruhlari: muddati kelmagan / 1–30 / 31–60 / 61–90 / 90+ kun.
- **Akt sverka:** prototipdagi holatida qoladi. To'liq SmartUp shaklidagi akt V1 ishga tushgandan keyin quriladi (18-bo'lim).

---

### 5.6 Xabarlar va hujjat izohlari (O12 17.11.2026, CHT 11.12.2026)
- **Suhbatlar:** shaxsiy (ikki xodim, yagona), guruh (tanlangan xodimlar, rol yoki butun filial — `messages.broadcast`). Har xodim oʻz filialidagilarga va barcha filiallar doirasidagi rahbarlarga yozadi. Topshiriq — sarlavha, muddat, har ijrochi holati (Yangi → Bajarilmoqda → Bajarildi / Bekor). Fayl ≤ 20 MB, oʻz xabarini 15 daqiqa ichida tahrirlash/oʻchirish.
- **Hujjat izohlari (CHT-1):** buyurtma, kirim (KR), kutilayotgan kirim (KK) va kontragent kartasida «Izohlar · N». Har hujjatga bitta `DOC` suhbat; hujjatni koʻrish huquqi bor har kim (ruxsat + filial + operator zonasi — hujjat moduli qoidasi bilan bir xil) oʻqiydi va yozadi, aks holda 404. Yangi izoh — hujjat egalariga (yaratuvchi, masʼul/yigʻuvchi) va izoh qatnashchilariga bildirishnoma. Izohda topshiriq berilmaydi.
- **@belgilash (CHT-2):** suhbatda — faqat qatnashchilar, izohda — koʻrinadigan xodimlar; belgilanganga alohida bildirishnoma («… sizni belgiladi») va Telegram. Matndagi BY-/KR-/KK- raqami — havola va kartochka (mijoz/taʼminotchi, summa, holat · N kun) faqat koʻrish huquqi boʻlsa; kirim/KK summasi — faqat `prices.cost` bilan.
- **Javob (CHT-3):** xabarga javob — iqtibos (muallif, matn); bosilsa asl xabarga oʻtadi; oʻchirilgan xabar — «Xabar oʻchirilgan».
- **Qidiruv (CHT-4):** «Xabarlar» sahifasida matn, xodim ismi yoki hujjat raqami boʻyicha (≥ 2 belgi, ≤ 50 natija) — faqat aʼzo suhbatlar va koʻra oladigan hujjat izohlari; trigram indeks. Natija bosilsa — suhbatdagi joy.
- **Telegram eslatma (CHT-5):** oʻqilmagan xabar `chatRemindMin` daqiqadan keyin (standart 30; Sozlamalar → Savdo, kompaniya boʻyicha), @belgilash — darhol, topshiriq muddati 1 soat qolganda va oʻtganda. Har xabar/topshiriq uchun bir xodimga bir marta; 22:00–08:00 — navbatda, ertalab. Telegram’da «✓ Bajarildi» (topshiriq) va «Dasturda ochish». Faqat Telegram bogʻlagan xodimlarga (Profil → «Telegramni ulash»).
- **Telegram kunlik hisobot (egasi 12.12.2026, Q12-5):** Sozlamalar → Telegram: vaqt (`telegramReportTime`, standart 18:30) va qabul qiluvchilar — faqat Telegram bogʻlagan faol xodimlar (`settings.edit`, audit `settings.telegramReport`). Kuniga bir marta (`telegram_report_sent`): kompaniya boʻyicha bugungi sotuv (soni, summa), mijoz toʻlovlari, kassa chiqimlari va tasdiq kutayotganlar (buyurtmalar, kassa chiqimlari, kun yopish); mijoz nomlarisiz; «Dasturda ochish» → Direktor analitikasi. Sozlamalar sahifasida: «Chop etish» → «Kompaniya rekvizitlari» (filial rekvizitlari va boʻsh maydonlar — hujjatlar shu maʼlumotdan chop etiladi; tahrir filial kartasida), «PIN himoyasi» (urinishlar + bloklash vaqti bitta qatorda), **«Hozirgi taʼsir»** — oxirgi 30 kunda joriy qiymat bilan qoida necha marta ishlagani (kassa chiqimi tasdigʻi, kun yopish farqi, PIN bloklanishi; filial doirasida).
- **Haydovchi ilovasi (CHT-6):** «Chat» tabi — suhbatlar, yangi xabar (faqat oʻz filialidagi Ombor mudiri, Operator, Filial rahbari — serverda cheklangan), rasm (kamera/galereya), ovozli xabar (bosib turib, ≤ 2 daqiqa, m4a/aac), push (bosilsa suhbat ochiladi), internet yoʻqda — navbat. Veb: ovozli xabar yozish (webm/opus yoki mp4) va tinglash. Ovozli fayl ≤ 5 MB.

## 6. Biznes qoidalari

**O'zgarmas tizim qoidalari:**
1. Mahsulot katalogda bir marta yaratiladi. Har mahsulotning **8 raqamli noyob kodi** bor: tasodifiy, boshida 0 bo'lmaydi; o'zgartirsa bo'ladi, o'zgarish tarixga yoziladi.
2. Qoralama hujjat qoldiq va qarzga ta'sir qilmaydi.
   - **Markirovka/nazorat belgisi (V1T-3, egasi 03.12.2026):** mahsulot boʻyicha harakat boʻlsa birlik, qadoqdagi soni, «Nazoratdagi» va «Markirovka majburiy» oddiy tahrirda qulflanadi. Istisno — `products.flagsOverride` ruxsati (standart faqat Direktor): «Belgilarni oʻzgartirish» oynasida faqat shu ikki belgi oʻzgaradi (birlik va qadoq soni qulfda qoladi); oldin qoldiq va shu mahsulotli «Markirovka»…«Hujjatlashtirish» bosqichidagi buyurtmalar soni koʻrsatiladi; bunday buyurtma boʻlsa — rad etiladi («avval N ta buyurtmani yakunlang» + roʻyxat); sabab majburiy, audit (eski/yangi qiymat, sabab). Yangi qiymat faqat hali markirovkaga yetmagan buyurtmalarga taʼsir qiladi (markirovka paneli, zaxira kodlar, e-faktura kod fayli shu paytdagi belgidan).
   - **Raqamli maydonlar (V1T-1, 03.12.2026):** telefon — bazada E.164 («+998901234567»), Oʻzbekiston uchun aynan 9 milliy raqam, boshqa davlat kodi bilan 7–15 raqam; STIR 9, JShShIR 14, MFO 5, bank hisob raqami 20 raqam — faqat raqamlar saqlanadi, kiritishda va koʻrsatishda guruhlanadi. Eski (standartgacha) qiymat oʻzgartirilmasa tekshirilmaydi va saqlashni bloklamaydi.
3. Qoldiq faqat tasdiqlangan (o'tkazilgan) hujjat orqali o'zgaradi; qo'lda tuzatib bo'lmaydi.
4. Tasdiqlangan hujjat tahrirlanmaydi va o'chirilmaydi — faqat sababi bilan bekor qilinadi, tarix saqlanadi.
5. Qoldiq hech qachon minusga tushmaydi; hech qaysi partiyadan kirimdan ko'p sotilmaydi.
6. Muddati o'tgan tovar sotilmaydi. Sotuvga yopiq zonadagi tovar buyurtmaga tushmaydi.
7. **FEFO:** buyurtma «Navbatda»ga o'tganda tizim muddati eng yaqin partiyani taklif qiladi va zahiraga qo'yadi. Bunda sotuvga ochiq zona va mijozning minimal muddat talabi hisobga olinadi. Yig'uvchi boshqa partiyani tanlasa, ogohlantirish chiqadi, lekin bu bloklamaydi.
8. Tizim qaysi dori sovuq ekanini bilmaydi: zonani kirimda Ombor mudiri tanlaydi. Nazoratdagi mahsulot faqat ruxsati bor omborga va litsenziyali mijozga beriladi.
9. Mijozdan qaytgan va yetkazilmagan tovar Karantinga tushadi.
10. Qarz, avans, bonus balans va kassa qoldig'i faqat hujjatlardan hisoblanadi, qo'lda kiritilmaydi.
11. Ruxsatlar serverda tekshiriladi; xodim faqat o'z filiali va roli doirasida ishlaydi.
12. Barcha muhim harakatlar o'zgarmas audit jurnaliga yoziladi.
13. Filial, ombor, mahsulot, mijoz va xodim o'chirilmaydi — faqat nofaol qilinadi yoki bloklanadi.

**Narx:**
- **8 ta narx turi:** Narx (bazaviy), Promo, Aksiya, Vozvrat, Health Line narxi, Ulgurji partiya narxi, Tovar chegirmasi, Distribyutor narxi. Mijozga narx turi filial shartida biriktiriladi. Vozvrat turi QM da avtomatik ishlatiladi.
- **Narx tuzilishi:** narx = mahsulot × narx turi × filial × kuchga kirish sanasi, QQS bilan. Har saqlash NO hujjati bo'ladi va tarixi yoziladi.
- **Nazorat:** tannarxdan past narx — Direktor tasdig'i bilan; 20% dan ko'p o'zgarish — ogohlantirish. Narx yaxlitlanmaydi — so'm va tiyinigacha aniq (egasi qarori 07.11.2026). Ommaviy ustama o'rtacha kirim narxiga, oxirgi kirim narxiga, bazaviy narxga yoki partiya narxiga nisbatan qo'llanadi.
- **Narx o'rnatish ikki rejimda:** «Mahsulot bo'yicha» va **«Kirim bo'yicha»**. Ikkinchisida narx faqat tanlangan kirim partiyalariga qo'yiladi; faqat o'tkazilgan kirimga qo'yish mumkin.
- **Narx tanlash tartibi:** 1) shu partiyaning narxi (mijoz turida, bo'lmasa bazaviy turda); 2) mijoz narx turining narxi; 3) bazaviy narx. Partiya narxi ustun turadi.
- Bir qator bir necha partiyaga tushsa, har partiya o'z narxida hisoblanadi; qator narxi o'rtacha tortilgan narx bo'ladi.
- **Narxni muzlatish:** tasdiqlangan buyurtmada narx o'zgarmaydi. Qoralamada narx o'zgarsa, «Narx o'zgardi» ogohlantirishi chiqadi.

**Tannarxdan past sotuv (TK-9, egasi 23.12.2026; «Yangi imkoniyatlar» kaliti yoqilganda):** buyurtma qatorining sotuv narxi (chegirmadan keyin) FEFO rejasidagi partiyaning tannarxidan past boʻlsa — buyurtma Direktor yoki Bosh admin (`approvals.belowCost`) tasdigʻiga tushadi; ikkalasi bir xil QQS asosida (narx ham, kirim narxi ham QQS bilan, mahsulotning QQS stavkasida) solishtiriladi. Operator yuborishda sababni tanlaydi: muddati yaqin / aksiya / doimiy mijoz / boshqa (izoh majburiy) — server tekshiradi. Muddati yaqinga istisno yoʻq. Direktor shu narxni NO hujjatida tannarxdan past deb oldindan tasdiqlagan boʻlsa (qoʻshimcha chegirmasiz) — qayta soʻralmaydi. Bonus partiya (tannarx 0) tekshirilmaydi. Tannarx qiymati ruxsatsizga API’da ham berilmaydi — faqat «Direktor tasdigʻi kerak». Boshqa sabab Direktor darajasida boʻlsa (masalan, limit > 20 %) — faqat Direktor. Sabab auditga yoziladi; Tasdiqlar sahifasi va direktor bosh sahifasida («Tannarxdan past sotuv») koʻrinadi.

**Kredit nazorati:** limit oshsa yoki muddati o'tgan qarz bo'lsa — bloklanmaydi, buyurtma tasdiqqa ketadi. Limit ≤ 20% oshsa — Filial rahbari tasdiqlaydi; > 20% oshsa yoki muddati o'tgan qarz 30 kundan ortiq bo'lsa — Direktor. Bloklangan yoki litsenziyasi o'tgan mijozga buyurtma kiritilmaydi.

**Markirovka (har skanerlashda tekshiruv tartibi):** format → takror (barcha buyurtmalar bo'yicha global) → mahsulot (GTIN) → partiya (yig'uvchi tasdiqlagan) → tur (quti yoki dona, qator birligiga mos) → qator to'lganmi.
- Kod reestrda bor va sotilmagan bo'lsa qabul qilinadi.
- Bekor qilingan kodni qayta urish mumkin.
- Qabul qilingan kodni yakunlashdan oldin, sababi bilan olib tashlash mumkin.
- Kod formati GS1: (01) GTIN · (21) seriya · (17) yaroqlilik · (10) partiya · (91) Q/D.
- **Saplayn tekshiruvi (egasi 13.11.2026, O10a):** hammasi skanerlangach yakunlash ikki qadamda — «Excelʼga chiqarish» (toʻliq kod, GTIN, seriya, partiya, yaroqlilik, Q/D, buyurtma, mijoz, STIR) → «Saplaynʼda tekshirildi — yakunlash» (tasdiq majburiy). Saplayn rad etgan kod «Saplayn: …» sababi bilan olib tashlanadi va oʻrniga boshqasi skanerlanadi.
- **Kodlar egasi (O10b):** har buyurtmada «Mijoz nomiga» yoki «Zaxira kodlarga». Standart toʻlov turidan: Perechisleniye → Mijoz nomiga; Naqd / Terminal / Online → Zaxira kodlarga. Ombor mudiri, Filial rahbari, Direktor yetkazilguncha oʻzgartiradi (`marking.owner`). Yetkazilmagan tovar kodlari «Qaytarilgan» boʻladi.
- **Zaxira kodlar (O10c):** «Zaxira kodlarga» buyurtmalarning kodlari Ombor → «Zaxira kodlar» sahifasida: Zaxirada → Ishlatildi / Hisobdan chiqarildi (izoh majburiy, audit). Ruxsatlar `zcodes.view` / `zcodes.edit`; filial filtri serverda.
- **Qator boʻyicha kodlar egasi (O26, egasi 04.12.2026):** egasi endi **dori qatori** boʻyicha — «Mijozga» / «Zaxiraga» (qator ichida boʻlish yoʻq; quti va ichidagi donalar qator bilan birga). Markirovkachi «Markirovkada» holatida oʻzi tanlaydi (Ombor mudiri tasdigʻisiz), rahbarlar (`marking.owner`) yetkazilguncha tuzatadi; har tanlov auditga (`order.lineCodesOwner`). Qator tanlovi boʻlmasa — buyurtma tanlovi (O10b), u ham boʻlmasa — toʻlov turidan; buyurtma boʻyicha tanlov qator tanlovlarini bekor qiladi. Buyurtma holati avtomatik: **Zaxirasiz / Qisman zaxira / Toʻliq zaxira**; markirovka yakunida xulosa. Mijoz kodlari (mijoz kartochkasi), e-faktura kodlar fayli va hisob-fakturadagi kodlar soni — faqat «Mijozga» qatorlari; yetkazilganda «Zaxiraga» qatorlari kodlari «Zaxira kodlar»ga tushadi (Qisman / Toʻliq belgisi va filtri).

**Mijozdan qaytarish muddati (egasi 13.11.2026, O8):** Sozlamalar → Savdo: «Mijozdan qaytarish muddati (kun)», standart 10, 0 = cheksiz. Muddat sotuv yetkazilgan sanadan sanaladi. Muddat oʻtgan sotuvga QM faqat `qm.late` ruxsati bilan (Direktor, Admin, Filial rahbari) yaratiladi; hujjatda «Muddatdan keyin» belgisi va audit.

**Savdo ko'rsatkichi:** «Savdo» = **sof savdo** — sotuv − qaytarishlar (QM) − yetkazilmaganlar, QQS bilan. Bosh sahifa kartasi, Operatorlar bloki va Savdo hisoboti bir xil manbadan hisoblanadi.

**Ta'minotchi hisobi:** Olib keldi = Sotildi + Qoldi + boshqa harakat (QY, hisobdan chiqarish). Hisob tannarxda, bonus tovar ham kiradi; ko'rsatkichlar xodim («Kim nomiga») va korxona bo'yicha alohida.

**Takror kirimning oldini olish (egasi 01.12.2026, KR1):**
- *Qattiq taqiq:* bir filialda bir xil taʼminotchidan bir xil **hisob-faktura** (yoki yuk xati) raqami bilan bekor qilinmagan boshqa kirim boʻlsa — saqlash, qabul va oʻtkazish rad etiladi. Raqam normallashtiriladi: boʻsh joylarsiz, katta-kichik harf farqsiz. Xato: «Bu faktura allaqachon kiritilgan: {raqam}, {sana}, {kim}» + mavjud kirimga havola. Bazada qisman UNIQUE indeks (hisob-faktura raqami); mavjud takrorlar boʻlsa indeks yaratilmaydi, roʻyxat Kirimlar sahifasida (receipt.post / Direktor) koʻrinadi. Kutilgan kirimdan (KK) yaratilgan kirimlarga ham; bir KK ning qisman qabullari bir-biriga takror hisoblanmaydi.
- *Ogohlantirish:* faktura raqami boʻsh yoki boshqacha, lekin shu taʼminotchidan shu mahsulot + partiya oxirgi N kunda (sozlama «Takror kirim ogohlantirishi», standart 30) kirim qilingan — «Rostdan yana kiritasizmi?», izoh majburiy, audit (`receipt.duplicateAck`).
- Hisob-faktura raqami boʻsh boʻlsa — formada eslatma.

**Dublikat mahsulot (egasi 01.12.2026, DP1):**
- *Serverda qattiq taqiq* (yaratish, tahrir, Excel import): ishlab chiqaruvchi + normallashtirilgan nom bir xil boʻlsa rad, mavjud kartaga havola. Normallashtirish (`product_norm_name`): kichik harf; «№ / No / N» + raqam → «n»+raqam; мг→mg, мл→ml, таб→tab; kirill-lotin oʻxshash harflar lotinga; boʻsh joy va tinish belgilari olib tashlanadi («500 mg» = «500mg» = «500-МГ»). Bazada UNIQUE (ishlab chiqaruvchi, normallashtirilgan nom) — mavjud dublikat boʻlsa yaratilmaydi.
- *Shtrix-kod majburiy:* yangi mahsulotda kamida bitta. Istisno «Shtrix-kodi yoʻq» + sabab — `products.noBarcode` ruxsati (standart Direktor, Admin), audit. Mavjud mahsulotlarga tegilmaydi.
- *Oʻxshash nom* (pg_trgm ≥ 0,6, 5 tagacha) — «Shu mahsulotmi?» ogohlantirishi (shaklda va importda).
- «Ehtimoliy dublikatlar» (Direktor/Admin, faqat koʻrish): qoldiq va oxirgi harakat bilan. Birlashtirish — DP2 (egasi tasdigʻi bilan).

**Operator savdo zonalari, reja va KPI (egasi 01.12.2026, OK):**
- *Zona → operator:* 1 zona = 1 operator (bir operatorda bir nechta zona mumkin). Faqat Direktor biriktiradi (`salesZones.assign`). Direktor zonani muddatli vaqtincha boshqa operatorga oʻtkaza oladi (dan–gacha, masalan taʼtil) — oʻsha davr savdosi vaqtincha egaga yoziladi. Tarix faqat qoʻshiladi (`sales_zone_operator`), audit.
- *Operator cheklovi (serverda):* `clients.zoneOnly` ruxsati bor xodim (standart — Operator) faqat oʻziga shu sanada biriktirilgan zonalardagi mijozlarni koʻradi va faqat ulardan buyurtma oladi (barcha mijoz turlari). Mijozlar roʻyxati, mijoz tanlagich, mijoz kartasi, buyurtma yaratish/tahrir, qarz hujjatlari. Zonasiz mijoz operatorga koʻrinmaydi; Direktorga «Zonasiz mijozlar» ogohlantirishi.
- *Sotuv atributi:* sotuv (SV) qaysi zona/operatorga yozilgani sotuv paytida qotiriladi (mijoz keyin boshqa zonaga oʻtsa ham oʻzgarmaydi); OK dan oldingi sotuvlar — mijoz zonasining sotuv sanasidagi egasi.
- *Savdo rejasi:* Direktor operator uchun davr (oy / hafta / ixtiyoriy dan–gacha) va reja summasi (QQS bilan) kiritadi; KPI foizi (standart 7,5% — sozlama «KPI foizi») va rejadan **oshgan** qism foizi (standart yoʻq, majburiy) — har reja uchun. Bir operatorda kesishgan rejalar boʻlmaydi. Davr boshlangach — faqat Direktor oʻzgartiradi (audit).
- *Hisob qoidalari:* savdo = operator zonalari mijozlariga oʻtkazilgan sotuvlar (QQS bilan) − shu davrdagi qaytarishlar (QM). Tushgan pul = shu sotuvlarga taqsimlangan mijoz toʻlovlari (mavjud taqsimot: MT/YT/AH → SV). **KPI faqat puli tushgan summadan**; pul qaysi davrda tushsa, KPI oʻsha davrga yoziladi (oʻtgan oy savdosi uchun ham). Tushum sotuv davri rejasining rejagacha / rejadan oshgan qismlari nisbatida boʻlinadi:
  `rejagacha = tushum × min(reja, savdo) / savdo`, `oshgan = tushum − rejagacha`, `KPI = rejagacha × KPI% + oshgan × oshgan%`.
  **Misol:** reja 100 mln, savdo 120 mln, tushum 90 mln, oshgan foiz 10% → 75 mln × 7,5% + 15 mln × 10% = **7 125 000**.
  Sotuv sanasini qoplaydigan reja boʻlmasa — u sotuv tushumidan KPI hisoblanmaydi. Qaytarish KPI berilgandan keyin boʻlsa (oldingi davrlarda puli tushgan sotuv) — keyingi davr KPI sidan ayiriladi: `−min(qaytarish, oldin tushgan) × shu sotuv rejasining stavkasi` (manfiy tuzatish qatori). Hammasi jurnaldan, BigDecimal HALF_UP, 2 xona.
- *Operator bosh sahifasi:* joriy davr — reja, savdo, rejagacha qolgan (yoki «Reja bajarildi 112%»), progress, qolgan kun va kunlik kerakli temp; shu davr savdosidan puli tushgan / qarzda (muddati oʻtmagan) / muddati oʻtgan; «Puli tushmagan mijozlar» (mijoz, hujjat, summa, muddat, necha kun); hisoblangan KPI va «pul tushsa yana qoʻshiladigan KPI». Rang: reja ≥ 100% — yashil, yaqin (≥ 80% yoki kutilgan tempdan ortda emas) — sariq, ortda — qizil (ikonka + soʻz + rang).
- *Direktor — «Operatorlar KPI»:* har operator: zonalar, reja, savdo, %, tushum, qarz, KPI; davr filtri; Excel. KPI — faqat hisoblash/koʻrsatish, kassadan avtomatik toʻlov yoʻq.

---

## 7. Hujjatlar, raqamlash va holatlar

**Raqam formati:** `PREFIKS-FILIAL-000001` (masalan, `BY-TSH-000355`). Raqam qoralama yaratilganda bir marta beriladi va qayta ishlatilmaydi.

| Prefiks | Hujjat | Prefiks | Hujjat |
|---|---|---|---|
| BY | Buyurtma | MT | Mijozdan to'lov |
| SV | Sotuv | YT | Yetkazib beruvchiga to'lov |
| HF | Hisob-faktura | KO / BO | Kassa / bank operatsiyasi |
| NK | Nakladnoy | IO | Hisoblar orasida o'tkazma |
| RS | Reys | AH | Avansni hisobga olish |
| KR | Kirim | AS | Akt sverka |
| BNS | Bonus (yetkazib beruvchidan) | ZK / OK | Zona / ombor ko'chirishi |
| QM | Mijozdan qaytarish | FS | Filiallararo savdo |
| QY | YB ga qaytarish | IN | Inventarizatsiya |
| HC | Hisobdan chiqarish | BQ | Boshlang'ich qoldiq |
| NO | Narx o'zgarishi | | |

**Holatlar mashinalari** (9 ta, batafsili `notes/T12-topshirish.md` da): buyurtma (5.2), kirim (5.1), MT, YT, NO (Qoralama → Direktor tasdig'ida → Tasdiqlangan / Rad etilgan / Bekor qilingan), reys, inventarizatsiya (Qoralama → Sanoq → Tekshirish → Tasdiqlangan), ko'chirish (Jo'natildi → Yo'lda → Qabul qilindi), akt sverka.

**Chop etish shakllari:** nakladnoy, hisob-faktura, terish varag'i (bir necha buyurtma bitta varaqda), yo'l varaqasi, kassa orderi, NO, akt sverka.
**Hisob-faktura — rasmiy shakl (egasi 13.11.2026, O11):** albom A4; sotuvchi va xaridor: nomi, manzili, STIR, QQS to'lovchi reg. kodi, hisob raqami, bank, MFO, telefon; shartnoma raqami va sanasi; qatorlar: MXIK (IKPU), o'lchov birligi va uning kodi, partiya/yaroqlilik, miqdor, narx, QQSsiz qiymat, QQS stavkasi va summasi, QQS bilan qiymat, markirovka kodlari soni (to'liq ro'yxat — .xlsx ilova); jami so'z bilan; imzolar: Rahbar, Bosh buxgalter, Topshirdi, Qabul qildi (ishonchnoma). PDF va Excel; reys bo'yicha ommaviy chop etish; MXIK bo'sh qatorlar — buyurtma kartasida ogohlantirish, Mahsulotlarda «MXIK yo'q» filtri.

---

## 8. Bosh sahifalar, panellar va hisobotlar

**Direktor va Admin bosh sahifasi:**
- **4 ta karta** — Savdo (sof), Mijozlar qarzi, Ta'minotchilarga qarz, Xarajatlar. Har birida jami va Naqd / Perechisleniye / Online bo'yicha. Davr: Bugun / Hafta / Oy / Ixtiyoriy. Ostida filiallar bo'yicha 4 yorliqli jadval.
- **«Diqqat talab qiladi»:**
  - muddati o'tgan qarz (1–30 / 31–60 / 61–90 / 90+);
  - Direktor tasdiqlari;
  - muddati tugaydigan partiyalar (0–30 / 31–60 / 61–90);
  - yo'ldagi ko'chirishlar;
  - ta'minotchiga to'lov kuni (kechikkan / bugun / 3 kun ichida);
  - bonus tasdig'i, o'tkazish kutayotgan kirimlar, haydovchidagi pul.
  - Har qator bosilsa, sahifa tegishli filtr bilan ochiladi.
- **Filiallar kesimi**, **Eng katta qarzdorlar**.
- **Buyurtma holatlari bloki:** 11 katak (soni + summa + «N kundan oshgan»), filtr: Hammasi / Bugungi / Kechikkanlar.
- **Operatorlar** (top 5, savdo QQS bilan), **Ta'minotchi xodim** va **Ta'minotchi korxona** (Olib keldi / Sotildi / Qoldi, top 5, Aktiv / Passiv).

**Buyurtmalar sahifasi:** jadval ustida holat yorliqlari — «Hammasi» + 13 holat, har birida soni va summasi; raqamlar filtrga bog'liq. «Hozir kimda» ustuni bor.

**Kassir paneli:**
- filtrlar: davr, hisob, to'lov turi;
- 5 karta: Qoldiq pullar (Naqd / Terminal / Bank), Kirim pullar, Chiqim pullar, Xarajatlar (moddalar bo'yicha), Kutilayotgan pullar (haydovchidagi pul, mijozlarning to'lov kuni, tasdiqlanmagan MT);
- hisoblar jadvali (davr boshi + kirim − chiqim = joriy), kunlik dinamika, oxirgi operatsiyalar, amallar.

**Boshqa bosh sahifalar:** Filial rahbari, Operator, Buxgalter, Xarid (qabul / o'tkazish kutayotgan kirimlar, YB qarzi va to'lov kunlari, bonus, «O'z nomimdagi tovar»).

**Hisobotlar:** katalog bo'yicha. Har hisobotda filtr, jami qatori va .xlsx eksport bor; qator bosilsa, hujjatlari ochiladi. Ruxsat reports.* kalitlari bilan beriladi; tannarx ustunlari faqat tannarx ko'rish ruxsati borlarga ko'rinadi.

**Bitta manba qoidasi:** bir xil ko'rsatkich hamma joyda bir xil chiqadi — qarz, qoldiq, holatlar, kassa. Prototipda bu tekshirilgan.

---

### Direktor hisobotlari (DH, egasi 04.12.2026; dizayn `design/direktor-hisobotlari/`)
- **Direktor analitikasi — bosh sahifa (DH6)** (`/reports/director`, menyuda «Direktor analitikasi»; `reports.all`/`reports.view`): kartalar va xulosa R1–R5 hisobotlarining oʻzidan (bir xil API, filial tanlovi bilan) — ruxsat yetmagan karta koʻrsatilmaydi (masalan, `prices.cost` siz — foyda va ombor). KPI: Savdo QQS bilan (R3 fakti; oʻtgan oyning shu kunigacha bilan solishtirish; oy oxiri prognozi oraligʻi), Yalpi foyda (R1 joriy oy, har 100 soʻmdan, prognoz), **Tushgan pul** (`GET /api/reports/director/summary`, + `cdebt.view`: shu oy boshidan bugungacha mijoz toʻlovlari — `party_ledger` MT; savdoga nisbatan %; «Kutilmoqda 30 kunda» — R4), Pul yetarliligi (R2: birinchi manfiy kungacha kun, yoʻq — «30+ kun»), Mijozlar qarzi (R4), Ombor tannarxda (R5). «Bu oy nima boʻlyapti»: reja ortda/oldinda (eng orqada qolgan filial/operator), foyda ulushi oʻzgarishi, pul yetishmovchiligi. «Bugun eʼtibor bering»: pul yetishmovchiligi, eng xavfli mijoz (Yuqori xavf, muddati oʻtgan), rejadan eng orqada qolgan qator, muddatigacha sotilib ulgurmaydigan partiyalar — har biri tegishli hisobotga havola. «PDF paketni yuklab olish» — sahifani chop etish/PDF. R6–R7 (ABC/XYZ, mijozlar tahlili) — keyingi bosqich.
- **R1 Foyda va zarar** (`/reports/director/profit-loss`, `reports.all`/`reports.view` + `prices.cost`): oylar kesimida savdo QQSsiz − qaytarish QQSsiz − sof tannarx = «Savdodan qoldi» (+ «har 100 soʻmdan X soʻm»); − xarajatlar (oʻtkazilgan KO/BO chiqim, kamomad/avanssiz) guruhlari: «Ish haqi» → maosh va KPI; transport/yoqilgʻi/yoʻl/taʼmir/haydovchi ovqati → yetkazib berish; «Ijara» + «Kommunal»; qolganlari — boshqa = «Qoʻlimizda qoldi». Joriy oy — hozirgacha va oy oxiri taxmini: kunlik savdo × hafta kuni vaznlari (oxirgi 13 hafta), oraliq — oxirgi 3 tugagan oyda shu usul shu kunda adashgan eng katta foiz (2–30 %, tarix yoʻq — 10 %); doimiy xarajatlar — hozirgacha va oxirgi 3 oy oʻrtachasining kattasi, yetkazish — savdoga mutanosib. «Nima boʻlyapti» — 2–3 avtomatik izoh. Raqam bosilsa — tegishli hisobot shu davr bilan. Excel, PDF (chop etish). **CH2 maʼlumot qatorlari** (sof foydaga QOʻSHILMAYDI, ikki marta sanalmasin): «Olingan chegirmalar» — oy davomida tasdiqlangan taʼminotchi chegirmalari (BNS, bonus balansga); «Bonus tovar sotuvidan foyda» — bonus partiyalar (tannarx 0) sotuvi QQSsiz minus tannarx (qaytarishlarsiz) — «Savdodan qoldi» ichida.
- **R2 Pul oqimi prognozi** (`/reports/director/cash-flow`, `reports.all`/`reports.view` + `cdebt.view` + `sdebt.view` + `cash.view`; 30/60/90 kun): hozirgi pul = faol kassa + bank + terminal qoldigʻi. Kirim — mijozlarning ochiq qarz hujjatlari (avans eng eski qarzdan ayriladi) muddati kuni × toʻlov intizomi (R4 bilan bir qoida; oraliq — 3/6 oylik intizom); muddati oʻtgani — bugun + 7 kunda olinadi deb hisoblanadi; muddatsiz hujjat kirmaydi. Chiqim — taʼminotchilarga ochiq kirim qarzi muddati kuni (muddati oʻtgani — ertaga); doimiy xarajatlar — oxirgi 3 tugagan oydagi oʻtkazilgan KO/BO chiqimlari oʻrtachasi (R1 bilan bir manba): «Ish haqi» — oyda bir marta (oxirgi maosh kuni), qolganlari — har kuni teng. Kunma-kun qoldiq (kutilgan + oraliq), eng past nuqta; birinchi manfiy kun — qizil ogohlantirish: sabab (shu kundagi eng katta toʻlov), shu kungacha tushum, yechimlar (toʻlovni qoldiq qayta musbat boʻladigan kunga kelishish, muddati oʻtgan qarzi eng katta mijozdan undirish). Jadval — ≥ 50 mln harakatlar (boʻlmasa — eng katta 10 tasi), «Bu aniqmi?» (hujjat muddati / har oy / mijoz intizomi: ≥ 0,9 deyarli aniq, ≥ 0,5 ehtimol, past — gumon) va «Hisobda qoladi». Yoʻq (keyin): minimal zaxira sozlamasi.
- **R5 Ombor salomatligi** (`/reports/director/stock-health`, `reports.all`/`reports.view` + `prices.cost`): ombor qiymati = qoldiq × partiya tannarxi. Mahsulot boʻyicha kunlik sotuv = oxirgi 90 kunda oʻtkazilgan sotuvlardagi miqdor / 90; qoldiq necha kunda tugashi → guruh: Tez ≤ 30, Oʻrta 31–60, Sekin 61+, Oʻlik — 90 kunda sotilmagan. Aylanish (kun) = ombor qiymati / (90 kunlik sotilgan tannarx / 90). Muddatigacha sotilib ulgurmaydigan partiyalar — FEFO (avval muddati yaqin partiya sotiladi): partiyadan sotiladigan = min(qoldiq, kunlik × muddatgacha kun − oldingi partiyalardan sotilgan); xavfdagi summa = sotilmaydigan qism × tannarx. Tavsiya: muddatgacha ≤ 45 kun yoki < 30 % sotiladi — taʼminotchiga qaytarish; ≥ 60 % sotiladi — boshqa filialga koʻchirish; aks holda — aksiya. «Nima boʻlyapti»: oʻlik tovarning ulushi eng katta 3 ishlab chiqaruvchida, xavfli partiyalar soni va summasi, ≤ 7 kunda tugaydigan tez sotiladigan dorilar. «Aksiya roʻyxatini tuzish» — .xlsx. Yoʻq (keyin): ombor/ishlab chiqaruvchi filtri, aylanish maqsadi.
- **R3 Reja va fakt** (`/reports/director/plan-fact`, `reports.all`/`reports.view`): joriy oy. **Reja** — operator savdo rejalari (OK3, QQS bilan); reja davri oyga toʻliq tushmasa — oyga tushgan kunlar ulushi; filial rejasi — shu filial xodimi boʻlgan operatorlar rejalari yigʻindisi; zona va ishlab chiqaruvchi uchun reja yoʻq (oʻtgan oyning shu kunigacha fakt bilan solishtiriladi). **Fakt** — oʻtkazilgan sotuv qatorlari QQS bilan (sotuv sanasi) minus qaytarish qatorlari (qaytarish sanasi); kesim kaliti: filial, sotuv operatori (OK, `sale_operator_v`), zona (sotuvda qotirilgan, boʻlmasa mijoz zonasi), mahsulot ishlab chiqaruvchisi; kalitsizlar — «biriktirilmagan» qatori. **Prognoz** — R1 usuli (fakt × hafta kuni vaznlari koeffitsiyenti; oraliq — oxirgi 3 oy xatosi). Kerakli temp = (reja − fakt) ÷ qolgan kalendar kunlar; hozirgi temp = fakt ÷ oʻtgan kunlar. **Holat**: fakt ≥ reja — «Reja bajarildi»; prognoz ≥ 100 % — «Reja bajariladi»; ≥ 90 % — «Yaqin»; aks holda «Ortda» (filial qatorida — ortda qolgan operatorlar soni); rejasiz — «Reja yoʻq». Grafik — yigʻma fakt, reja chizigʻi (teng taqsimlangan), prognoz va oʻtgan oy. Filial qatori bosilsa — shu filial operatorlari kesimi. Yoʻq (keyin): ish kunlari kalendari, Excel.
- **R4 Qarz va undirish** (`/reports/director/debt-collection`, `reports.all`/`reports.view` + `cdebt.view`): mijozlar qarzi va muddat guruhlari — «Mijozlar qarzi» bilan bitta manba (ochiq hujjatlar, avans eng eski qarzdan ayriladi). **DSO** = qarz / oxirgi 90 kun savdosi × 90; «shartnoma boʻyicha» — qarzdorlar toʻlov sharti, qarz bilan vaznlangan. **30 kunda qaytishi kutiladi** = Σ (muddati oʻtgan + 30 kun ichida muddati keladigan ochiq qarz, mijoz qarzidan oshmaydi) × toʻlov intizomi (oxirgi 6 oyda toʻlangan / sotilgan, ≤ 1; tarix yoʻq — 0,5); oraliq — 3 oylik va 6 oylik intizomning kichigi/kattasi. **Xavf balli (0–100)**: kechikish (1+ kun 12, 30+ 22, 60+ 30, 90+ 35) + muddati oʻtgan ulushi × 20 + (1 − intizom) × 20 (tarix yoʻq — 5) + qarz oxirgi 30 kunda oʻsgan 10 + kredit limitidan oshgan 10 + jami qarzning ≥ 5 % i 5; ≥ 60 — Yuqori, ≥ 30 — Oʻrta, aks holda Past. **Tavsiya**: Yuqori — «Yangi buyurtmani toʻxtatish, akt sverka»; limitdan oshgan — «yangi buyurtma faqat toʻlovdan keyin»; Oʻrta yoki muddati oʻtgan — «Operator qoʻngʻiroq qilsin»; muddati oʻtgan yoʻq, intizom ≥ 0,9 va limit bor — «Qarz chegarasini oshirsa boʻladi»; qolgani — «Kuzatib borish». **Qarz manbai** (akkordeon, ochiq sotuvlar avans ayrilgach): NAQD buyurtma reysda topshirilgan, lekin qarzda qolgan — haydovchi (reys haydovchisi, yetkazishlar soni); qolgan sotuvlar — operator qarzga rasmiylashtirgan (mijoz zonasi/biriktirilgan operator, boʻlmasa buyurtmani yaratgan xodim); sotuvdan boshqa hujjatlar — «boshqa». «Nima boʻlyapti»: muddati oʻtganning yarmi necha mijozda, eng katta DSO li zona (kompaniyadan ≥ 5 kun koʻp), eng xavfli mijoz, haydovchilar ulushi. Roʻyxat — eng xavfli 50 mijoz; «Eslatma roʻyxatini tuzish» — .xlsx (500 tagacha: telefon, qarz, kechikish, xavf, tavsiya, manba). Yoʻq (keyin): «oʻtgan oyga» p.p. farqi, operator filtri.

## 9. Dizayn tizimi va UX qoidalari

Manba — Claude Design'dagi **«100+» dizayn tizimi** (tokens.json, README). Uslub: Linear, Stripe Dashboard kabi toza va jiddiy. Qimmat ko'rinish bezakdan emas, intizomdan keladi.

**Ranglar (tokenlar):**

| Token | Qiymat | Qayerda |
|---|---|---|
| brand-900 | #123C3A | Sidebar foni |
| primary | #0D9488 | Faol ikonka, fokus halqasi, progress (matnda emas) |
| primary-button | #0F766E | Asosiy tugma, havola matni |
| primary-button-hover | #115E59 | Asosiy tugma hover holati |
| primary-soft | #DDF5EE | Tanlangan qator yoki element |
| background / surface | #F5F7F8 / #FFFFFF | Sahifa foni / kartalar |
| table-header | #F8FAFA | Jadval sarlavhasi va hover |
| text-primary / secondary / disabled | #172B2A / #5B6B6A / #94A3A1 | Matn |
| border | #E2E8F0 | Chegaralar |
| success / warning / danger / info | #15803D / #B45309 / #B91C1C / #1D4ED8 | Holat matni (fonlari: #F0FDF4 / #FFFBEB / #FEF2F2 / #EFF6FF) |

**Tipografiya:** Inter (400, 500, 600); JetBrains Mono — hujjat raqami, kod, partiya, STIR uchun.
- O'lchamlar: sahifa sarlavhasi 24/32; bo'lim sarlavhasi 18/26; asosiy matn 14/20; jadval 13/18; izoh 12/16; KPI 28/36.
- Raqamlar tabular, o'ngga tekislangan.

**O'lchamlar:**
- masofalar 4 px ga karrali;
- tugma va maydon balandligi: 32 / 36 / 44 px; panellarda kamida 48 px;
- jadval qatori 40 / 36 px;
- radius: 6 px (tugma), 8 px (karta), 12 px (oyna);
- soya faqat oynalar va menyularda;
- ikonkalar faqat Lucide, chiziq qalinligi 1,5.

**UX qoidalari:**
1. Har ekranda bitta asosiy tugma. Tugma matni fe'l bilan yoziladi: «Kirimni o'tkazish», «OK» emas.
2. Holat doim ikonka + so'z + rang bilan ko'rsatiladi.
3. Xavfli harakatda tasdiq oynasi chiqadi va oqibatni raqamlar bilan aytadi; bekor tugmasi — «Ortga».
4. Xato matni ikki qismdan iborat: nima bo'ldi + nima qilish kerak. Texnik kodlar ko'rsatilmaydi.
5. Ruxsati yo'q harakatda kim bajara olishi yoziladi.
6. Klaviatura bilan ishlash mumkin, fokus ko'rinib turadi.
7. Matn kontrasti ≥ 4,5:1. Auditda izoh matni 2,9:1 va havolalar 3,7:1 chiqdi — V1 da tuzatiladi.
8. Har jadval va sahifada bo'sh, yuklanish, xato va «ruxsat yo'q» holatlari bo'ladi.
9. Imlo: o'zbek lotinida ʻ (U+02BB) va ʼ (U+02BC) belgilari; sarlavhalarda faqat birinchi harf katta.

---

## 10. Texnologiyalar

Tanlov mezonlari: uzoq muddatli qo'llab-quvvatlash (LTS), pul va qoldiqda xatosizlik, bitta dasturchi + Claude Code uchun qulaylik, katta ekotizim.

> Loyiha egasi qarori: backend — **Java + Spring Boot**, ma'lumotlar bazasi — **PostgreSQL**, frontend — **Next.js + TypeScript**. Bu oldingi taklifni (`yuzplus_texnologiyalar.md`: TypeScript/NestJS) almashtiradi.

### 10.1 Asosiy stek

| Qatlam | Tanlov | Versiya | Nega |
|---|---|---|---|
| Backend tili | **Java** | **25 (LTS)** | Uzoq muddatli versiya; virtual oqimlar (virtual threads), record'lar, pattern matching |
| Backend freymvork | **Spring Boot** | **4.1.x** (joriy barqaror) | Spring Framework 7, Jakarta EE 11; 4.0 qo'llab-quvvatlashi 2026-yil dekabrida tugaydi, shuning uchun 4.1 olinadi |
| Qurish | **Gradle** (Kotlin DSL) | 9.x | Tez, Spring Boot bilan standart |
| Ma'lumotlar bazasi | **PostgreSQL** | **18.x** | Qo'llab-quvvatlash 2030-yilgacha; tranzaksiyalar, CHECK, triggerlar, JSONB, to'liq matnli qidiruv |
| Migratsiyalar | **Flyway** | Spring Boot 4.1 bilan mos | Har o'zgarish versiyalangan SQL fayl |
| Ma'lumotga kirish | **Spring Data JPA (Hibernate 7)** + **jOOQ** (hisobotlar va murakkab so'rovlar uchun) | Boot 4.1 bilan mos | Oddiy CRUD — JPA; jurnal, qarz, hisobot — SQL'ga yaqin va tiplari xavfsiz jOOQ |
| Modullar | **Spring Modulith** | 2.x | Modulli monolit: Ombor, Savdo, Pul va boshqalar alohida modul; chegaralar test bilan tekshiriladi |
| Xavfsizlik | **Spring Security 7** + **Spring Session JDBC** | Boot bilan | Login/parol, server sessiyasi httpOnly cookie'da; ruxsatlar metod darajasida |
| API | **REST (JSON)** + **springdoc-openapi** | 3.x | OpenAPI sxemasidan TypeScript tiplari avtomatik yaratiladi |
| Validatsiya | Jakarta Bean Validation (Hibernate Validator) | Boot bilan | Server tomonda yakuniy tekshiruv |
| Fon vazifalari | Spring Scheduling + **ShedLock** (PostgreSQL) | — | Eslatmalar, muddatlar, kunlik hisoblar; Redis kerak emas |
| Real vaqt | **Server-Sent Events** (Spring MVC) | — | Ombor mudiri monitori, taymerlar, bildirishnomalar |
| Kesh | **Caffeine** | — | Ma'lumotnomalar, ruxsatlar; V1 da Redis kerak emas |
| Excel | **Apache POI** (SXSSF) | 5.x | Import (SmartUp) va katta eksportlar |
| PDF / chop etish | **Thymeleaf** shablon → **OpenHTMLtoPDF** | — | Nakladnoy, hisob-faktura va boshqa shakllar bir xil dizaynda |
| Fayllar (rasm, imzo) | **S3-mos saqlash (MinIO)** | — | Haydovchi rasmlari, imzolar, import fayllari |
| Loglar va monitoring | Spring Boot **Actuator** + **Micrometer** → **Prometheus** + **Grafana**; **Sentry** | — | Xatoni foydalanuvchidan oldin bilish |
| **Frontend freymvork** | **Next.js** (App Router) | **16.2.x** | Joriy barqaror versiya |
| UI kutubxona | **React** | **19.x** | Next.js 16 bilan |
| Til | **TypeScript** | 5.x (joriy barqaror), `strict` | Tiplar xavfsizligi |
| Server ma'lumoti (holat) | **TanStack Query (React Query)** | **v5** | Kesh, qayta yuklash, optimistik yangilash. **Redux kerak emas** (pastga qarang) |
| Mahalliy holat | **Zustand** | 5.x | Faqat kichik global holat: filial tanlovi, ochiq hujjat, UI sozlamalari |
| Jadvallar | **TanStack Table** | v8 | Ustunlar, saralash, guruhlash, ochiladigan qatorlar, virtualizatsiya |
| Formalar | **React Hook Form** + **Zod** | — | Tez formalar, sxema bilan tekshiruv |
| Stil | **Tailwind CSS** | **4.x** | 100+ tokenlari CSS o'zgaruvchilari sifatida |
| Komponentlar | **shadcn/ui** (Radix asosida) — 100+ dizayniga moslab | — | Kirish imkoniyati (a11y) tayyor; kod loyiha ichida |
| Ikonkalar | **lucide-react** | — | Dizayn tizimi talabi |
| Tillar | **next-intl** | — | uz-Latn, uz-Cyrl, ru; kalitli lug'atlar |
| Grafiklar | **Recharts** | — | Kassir paneli dinamikasi, bosh sahifa |
| API mijozi | **openapi-typescript** + **openapi-fetch** (yoki Orval) | — | OpenAPI'dan tiplangan so'rovlar va React Query hook'lari |
| Paket menejeri | **pnpm** | — | Tez va tejamkor |
| Node.js | **24 LTS** | — | Next.js uchun |

**Nega Redux emas, React Query?** 100+ ma'lumotining deyarli hammasi serverda yashaydi: hujjatlar, qoldiqlar, qarzlar. React Query aynan shu uchun yaratilgan: keshlash, eskirganini yangilash, xatolarni boshqarish. Redux bu ishlar uchun ko'p qo'shimcha kod talab qiladi. Haqiqiy global holat kam (filial, ochiq hujjat, UI), uning uchun yengil Zustand yetarli.

**Nega Next.js?** Next.js katta ekotizimga ega va marshrutlash tayyor. U `/api` so'rovlarini Spring'ga proksi qiladi, shuning uchun sahifa va API bir domenda ishlaydi (cookie va xavfsizlik oddiy). ERP login ortida ishlaydi, shuning uchun sahifalar asosan mijoz tomonda chiziladi (client components). Server tomonda chizish (SSR) faqat login va qobiq uchun kerak.

### 10.2 Ishlab chiqish vositalari

| Vosita | Vazifa |
|---|---|
| **Claude Code** | Kodni bosqichma-bosqich yozish (17-bo'lim) |
| Git + GitHub | Kod, PR, tarix |
| GitHub Actions | Har PR'da build, test, lint |
| Docker + Docker Compose | Lokal muhit va serverda bir xil ishga tushirish |
| Testcontainers | Haqiqiy PostgreSQL bilan integratsion testlar |
| Spotless / Checkstyle, ESLint + Prettier | Kod uslubi |
| IntelliJ IDEA yoki VS Code | Muharrir |

### 10.3 Qurilmalar

- **Skaner:** USB yoki Bluetooth 2D skaner, klaviatura rejimida (drayver kerak emas). GS1 kodlari frontendda o'qiladi, serverda yana bir bor tekshiriladi.
- **Printer:** oddiy A4 printer. Chop etish PDF orqali.
- **Telefonlar** (Yig'uvchi, Markirovkachi, Haydovchi): brauzer va kamera (haydovchi rasmi uchun).

---

## 11. Arxitektura

**Modulli monolit** — bitta Spring Boot ilovasi, ichida aniq modullar bor. Mikroservislar ishlatilmaydi: bitta dasturchi uchun ular ortiqcha murakkablik.

```
yuzplus/
├── backend/                 # Spring Boot 4.1, Java 25, Gradle
│   └── src/main/java/uz/yuzplus/
│       ├── shared/          # pul, sana, raqamlash, audit, xatolar
│       ├── identity/        # login, xodimlar, rollar, ruxsatlar, filiallar
│       ├── catalog/         # mahsulotlar, ma'lumotnomalar, kontragentlar
│       ├── pricing/         # narx turlari, narxlar, NO
│       ├── inventory/       # omborlar, zonalar, partiyalar, harakatlar jurnali, ko'chirish, inventarizatsiya
│       ├── purchasing/      # kirim, bonus balans, QY
│       ├── sales/           # buyurtma, tasdiq, zanjir, sotuv, HF, QM
│       ├── warehouse/       # yig'ish, markirovka, tekshiruv, hujjatlashtirish (panellar)
│       ├── delivery/        # reys, haydovchi, qaytgan tovar
│       ├── finance/         # MT, YT, kassa, Terminal, bank, IO, kunni yopish, qarz jurnali
│       ├── reporting/       # bosh sahifalar, hisobotlar (jOOQ)
│       ├── notification/    # bildirishnomalar, eslatmalar, SSE
│       └── integration/     # import (SmartUp), keyin: e-faktura, «Asl belgisi», bank
├── frontend/                # Next.js 16, TypeScript
│   ├── app/                 # sahifalar (marshrutlar)
│   ├── components/ui/       # 100+ komponentlari (shadcn asosida)
│   ├── features/            # modullar bo'yicha (orders, receipts, stock …)
│   ├── lib/api/             # OpenAPI'dan yaratilgan mijoz
│   └── messages/            # uz-Latn, uz-Cyrl, ru
├── docs/                    # TZ, ma'lumotlar modeli, qarorlar (ADR)
├── docker-compose.yml
└── CLAUDE.md
```

**Arxitektura qoidalari:**
1. **Jurnal (ledger):** ombor va pul harakatlari faqat qo'shiladigan jurnalga yoziladi. Qoldiq, qarz, avans, bonus balans va kassa qoldig'i shu jurnaldan hisoblanadi. Tezlik uchun qoldiqlar jadvali bor, lekin u faqat jurnal bilan bir tranzaksiyada yangilanadi.
2. **Pul:** `NUMERIC(18,2)` (bazada) va `BigDecimal` (Java'da), yaxlitlash HALF_UP. Kasr son (float/double) hech qachon ishlatilmaydi. Miqdor butun son.
3. **Tranzaksiyalar:** hujjatni o'tkazish bitta tranzaksiya: qoldiq + jurnal + qarz + audit birga yoziladi. Bir vaqtda o'zgartirishdan himoya: optimistik qulf (`@Version`) va zahirada `SELECT … FOR UPDATE`.
4. **Bazadagi himoya:** qoldiq ≥ 0 (CHECK); tasdiqlangan hujjatni o'zgartirish triggerlar bilan taqiqlanadi; noyob raqamlar (UNIQUE).
5. **Filial:** har yozuvda filial bor. Filial filtri serverda majburiy qo'llanadi.
6. **Vaqt:** `timestamptz`, ko'rsatishda Asia/Tashkent.
7. **Holatlar:** har hujjatning holat mashinasi bor. O'tishlar faqat ruxsat etilgan yo'llar bo'yicha, ruxsat kaliti bilan va audit bilan bo'ladi.
8. **Integratsiyalar** alohida modul va adapter orqali ulanadi, asosiy kodga tegmaydi.
9. **Hodisalar:** modullar orasida Spring Modulith hodisalari ishlatiladi. Masalan, «SotuvYozildi» hodisasidan keyin qarz va bildirishnoma yangilanadi.

---

## 12. Ma'lumotlar modeli (asosiy obyektlar)

To'liq maydonlar va bog'lanishlar dasturlashdan oldin alohida «Ma'lumotlar modeli» hujjatida yoziladi. Manba — `notes/T12-topshirish.md`.

| Guruh | Obyektlar |
|---|---|
| Tashkilot | Company, Branch, Warehouse, Zone (turi, sotuvga ochiqmi), Employee, Role, Permission (kalit), RolePermission, Session, AuditLog |
| Katalog | Product (8 raqamli kod, nomi, shartnomadagi nomi, klassifikator nomi, ishlab chiqaruvchi, kategoriya, davlat, ta'minot mas'uli, IKPU, Farm ID, shtrix-kodlar, birlik, nazoratdagi, markirovkali, retsept, QQS, min/max, holat), Manufacturer, Category, Unit, Country, Region, Vehicle, ExpenseItem |
| Kontragent | Counterparty (STIR, nomlar, kontaktlar, bank, litsenziyalar, shartnomalar), CounterpartyBranchTerms (mijoz: limit, muddat, narx turi, minimal muddat, operator; YB: muddat, asosiy to'lov turi, ta'minot mas'uli) |
| Narx | PriceType (8 ta, bazaviymi, partiyalimi), Price (mahsulot, tur, filial, partiya?, narx, kuchga kirish sanasi, NO), PriceChange (NO: manba, kirim?, holat, tasdiq) |
| Ombor | Batch (partiya: mahsulot, raqam, yaroqlilik, tannarx, bonusmi, kirim qatori), StockBalance (zona × partiya), StockMove (jurnal), Transfer, InventoryCount, WriteOff (HC), OpeningBalance (BQ) |
| Xarid | Receipt + ReceiptLine (soni, haqiqiy soni, farq sababi, bonus soni), SupplierBonus (BNS), SupplierReturn (QY) |
| Savdo | Order + OrderLine (narx muhri, partiya bo'linishi, zahira), OrderStatusHistory, ApprovalRequest (sabablar), Issue (muammo), PickTask (vaqt, natija), MarkingTask + MarkingCode, CheckTask, Sale (SV) + Invoice (HF), CustomerReturn (QM) |
| Yetkazish | Trip (RS) + TripStop, DeliveryProof (rasm, imzo), ReturnIntake (qaytgan tovar qabuli), DriverCash |
| Pul | Account (kassa, Terminal, bank), Payment (MT/YT) + Allocation, CashOperation (KO/BO), InternalTransfer (IO), DayClose, Advance (AH), DebtLedger (qarz jurnali), Reconciliation (AS) |
| Tizim | DocumentSequence (raqamlash), Notification, Setting (masalan, kechikish chegarasi), ImportJob |

---

## 13. Xavfsizlik va ruxsatlar

- **Kirish:** login va parol (BCrypt/Argon2). Birinchi kirishda parolni almashtirish majburiy. Bloklangan xodim kira olmaydi. Sessiya httpOnly va Secure cookie'da, CSRF himoyasi bilan.
- **Ruxsatlar:** rol → ruxsat kalitlari (prototipda 131 ta, masalan `orders.queue`, `receipt.post`, `marking.scan`, `special.cost`). Har API metodida tekshiriladi (`@PreAuthorize`). Frontend faqat ko'rinishni boshqaradi, yakuniy qaror serverda.
- **Ma'lumot doirasi:** xodim faqat o'z filialini ko'radi. Barcha filiallar — faqat ruxsati borlarga (Direktor, Admin; Buxgalter — faqat Direktor xodim kartasida bergan belgi bilan, audit — egasi qarori 07.11.2026). Kassir amallarni faqat o'z kassasida bajaradi.
- **Tannarx:** faqat tannarx ruxsati borlarga ko'rinadi (Direktor, Admin, Filial rahbari, Buxgalter; Xarid — faqat Narxlarda). API ham tannarx maydonini yubormaydi.
- **PIN:** rahbar tasdiqlari va kassa farqi uchun ikkinchi tasdiq.
- **Mobil qurilma tokeni (Haydovchi ilovasi):** faqat DRIVER roli; `Authorization: Bearer` (cookie va CSRF ishlatilmaydi); bazada faqat SHA-256 xesh; 30 kun ishlatilmasa eskiradi; xodim bloklansa, roli o'zgarsa yoki «Sessiyalarni tugatish» bosilsa — bekor; berish/chiqish auditda. Vaqtinchalik parolli hisob token olmaydi (avval brauzerda parolni almashtiradi).
- **Audit:** kim, qachon, nima, eski → yangi qiymat. Jadval faqat qo'shiladigan.
- **Zaxira:** kunlik to'liq nusxa va WAL arxivi (pgBackRest), boshqa joyda nusxa; tiklash har oy sinab ko'riladi.
- **Shaxsiy ma'lumotlar:** O'zbekiston qonunchiligi bo'yicha fuqarolarning shaxsiy ma'lumotlarini O'zbekiston hududidagi serverda saqlash talabi bor — yurist bilan tasdiqlash kerak (18-bo'lim).

---

## 14. Sifat: testlar, kod qoidalari

**Testlar:**
- **Birlik testlari** (JUnit 5, AssertJ): narx tanlash, FEFO, QQS, qarz taqsimoti, markirovka tekshiruvi, holat o'tishlari.
- **Integratsion testlar** (Testcontainers + PostgreSQL 18): hujjatni o'tkazish → qoldiq, jurnal, qarz va audit birga to'g'ri yoziladi; bir vaqtda ikki zahira — qoldiq minusga tushmaydi.
- **Modul chegaralari:** Spring Modulith testi.
- **Frontend:** Vitest + Testing Library (komponentlar), **Playwright** (e2e: buyurtma zanjiri boshidan oxirigacha, kirim, kassa).
- **Prototip raqamlari etalon sifatida:** prototipdagi seed va natijalar (masalan, sof savdo, qarz jami) testlarda tekshiruv raqami bo'lib xizmat qiladi.

**Kod qoidalari:**
- Java: record'lar (DTO), bo'sh qiymatdan qochish (Optional), istisnolar ma'nolari bilan, xato matnlari foydalanuvchi tilida (i18n kalit).
- TypeScript: `strict`, `any` taqiqlangan, API tiplari faqat OpenAPI'dan olinadi.
- Har PR: build + test + lint yashil bo'lishi kerak; ma'lumotlar bazasi o'zgarishi faqat Flyway migratsiyasi orqali.

---

## 15. Joylashtirish va ekspluatatsiya

- **Muhitlar:** lokal (Docker Compose), sinov (staging), ishchi (production).
- **Server tarkibi (V1 uchun yetarli):**
  - `yuzplus-backend` (Spring Boot, Java 25);
  - `yuzplus-frontend` (Next.js, Node 24);
  - PostgreSQL 18;
  - MinIO (fayllar);
  - **Caddy** (HTTPS, teskari proksi);
  - Prometheus + Grafana (ixtiyoriy).
- **Server joyi:** O'zbekistondagi ma'lumotlar markazi yoki ofis serveri (mahalliylashtirish talabi tufayli). Docker tufayli istalgan joyga ko'chirish mumkin.
- **Taxminiy quvvat (20–40 foydalanuvchi):** 4 vCPU, 8–16 GB RAM, 200 GB SSD + zaxira saqlash joyi.
- **Yangilash:** GitHub Actions → Docker image → serverda `docker compose pull && up`. Migratsiyalar avtomatik bajariladi.

---

## 16. Versiyalar va V1 ish rejasi

| Versiya | Maqsad | Tarkib |
|---|---|---|
| **V1** | Toshkent filialida kundalik ish to'liq 100+'da (SmartUp bilan parallel) | Poydevor (login, usta, 11 rol, xodimlar, audit) · Ma'lumotnomalar (mahsulotlar, kontragentlar, narxlar) · Kirim, Qoldiqlar, Muddat · Buyurtma zanjiri va 4 panel · Pul (MT, YT, kassa, Terminal, bank, qarzlar, bonus) · Bosh sahifalar · Asosiy hisobotlar · Chop etish · SmartUp'dan import |
| **V2** | Barcha filiallar va ombor nazorati | Qolgan 3 filial · Ko'chirishlar (ZK, OK, FS) · Inventarizatsiya · Hisobdan chiqarish · QY · **Akt sverka (to'liq, SmartUp shakli)** · To'liq hisobotlar · **Kirill va rus tillari** |
| **V3** | Tashqi tizimlar | E-faktura · «Asl belgisi» API · Bank integratsiyasi · 1C |
| **V4** | Kengaytmalar | To'liq buxgalteriya · Harorat datchiklari · Xarid buyurtmasi · Xarajatlar batafsil · SmartUp'dan boshqa qismlar |

**V1 bosqichlari (Claude Code bilan):**

| № | Bosqich | Natija |
|---|---|---|
| 0 | Loyiha poydevori | Repozitoriy, Docker Compose, CI, CLAUDE.md, Flyway, OpenAPI → TS, 100+ UI komponentlari asosi |
| 1 | Identifikatsiya | Login, sessiya, xodimlar, rollar, ruxsatlar matritsasi, filiallar, sozlash ustasi, audit |
| 2 | Katalog | Mahsulotlar (kod, pro jadval, import), ma'lumotnomalar, kontragentlar va filial shartlari |
| 3 | Narxlar | Narx turlari, Narx o'rnatish (2 rejim), NO, tarix, narx tanlash qoidasi |
| 4 | Ombor | Omborlar va zonalar, partiyalar, jurnal, Qoldiqlar, Muddat nazorati, BQ (SmartUp) |
| 5 | Kirim | Ikki bosqichli kirim, katalog sahifasi, bonus balans, aksiya, to'lov kuni, eslatmalar |
| 6 | Buyurtma | Buyurtma kiritish + katalog, kredit nazorati, tasdiq, Buyurtmalar (yorliqlar) |
| 7 | Ombor zanjiri | Navbatda, Yig'uvchi, Markirovkachi, Ombor mudiri panellari, reys, nakladnoy, terish varag'i |
| 8 | Yetkazish | Haydovchi paneli, sotuv/HF, qisman yetkazish, qaytgan tovar, haydovchidagi pul |
| 9 | Pul | MT, YT, kassa, Terminal, bank, IO, kunni yopish, qarz va avans, Kassir paneli |
| 10 | Bosh sahifa va hisobotlar | Rollar bosh sahifalari, «Diqqat talab qiladi», hisobotlar katalogi |
| 11 | Ishga tushirish | SmartUp'dan to'liq import, sinov, o'qitish, parallel ishlash, xatolarni tuzatish |

Har bosqich: kichik vazifalar → kod → testlar → loyiha egasi ko'rib chiqadi → keyingi bosqich.

---

## 17. Claude Code bilan ishlash tartibi

1. **Kodlashdan oldin tayyorlanadigan hujjatlar:**
   - TZ'ni yangilash: Claude Docs + Word;
   - **Ma'lumotlar modeli** (12-bo'lim asosida, `notes/T12-topshirish.md` bilan);
   - **CLAUDE.md**: stek, papkalar tuzilmasi, kod qoidalari, test qoidalari, «qilinmaydigan» narsalar, ishlash tartibi.
2. **Manbalar:** `yuzplus_loyiha_toliq.md` (shu hujjat), `yuzplus_ozgarishlar.md` (qarorlar tarixi), Claude Design prototipi (har ekranning namunasi), `notes/T12-topshirish.md` va `notes/T12-audit.md` (V1 da tuzatiladigan 23 ta kamchilik).
3. **Har vazifa uchun tartib:** reja → loyiha egasi tasdiqlaydi → kod va testlar → build/test yashil → qisqa hisobot → keyingi vazifa.
4. **Qoidalar:**
   - bir vaqtda bitta modul;
   - pul va qoldiq kodi faqat testlar bilan yoziladi;
   - prototipdagi demo vositalari (demo soat, demo skaner, demo rejimi) haqiqiy dasturga o'tkazilmaydi.

---

## 18. Ochiq savollar va keyinga qoldirilganlar

**V1 dan oldin hal qilinishi kerak:**
- SmartUp'dan 2–3 qatorli namuna eksport fayli (mahsulotlar, qoldiqlar, qarzlar);
- e-faktura qaysi xizmat orqali chiqariladi (V3 uchun, lekin HF raqami formatiga ta'sir qiladi);
- buxgalter bilan: QQS 12%, bonus tovarning tannarxi (0) va hisobi, guruh ichida tannarxda sotishning soliq oqibatlari;
- yurist bilan: shaxsiy ma'lumotlarni mahalliylashtirish (server joyi), nazoratdagi mahsulotlar hisobi talablari;
- yetkazib beruvchilarning chegirma jadvali (agar bo'lsa);
- server: o'z serverimi yoki O'zbekistondagi ma'lumotlar markazi.

**Keyinga qoldirilgan:**
- Akt sverka (to'liq) — V1 ishga tushgandan keyin (SmartUp namunasi saqlangan);
- kirill va rus tarjimasi — V2;
- auditdagi O'rta va Kichik kamchiliklar (23 ta) — V1 dasturlashda hisobga olinadi;
- yetkazishda mijoz imzosi (majburiy emas), Telegram bot, xarid buyurtmasi — keyingi versiyalarda.

**Prototipning oxirgi qadamlari:** T12a (qoralamaga qaytarishni cheklash, ruxsatlar, topshirish to'plamini to'ldirish) va `notes/` fayllarini loyihaga olish.

---

*Manbalar (texnologiya versiyalari, 01.11.2026 holatiga):*
- Spring Boot versiyalari va qo'llab-quvvatlash muddatlari: [HeroDevs — Spring Boot versions, April 2026](https://www.herodevs.com/blog-posts/spring-boot-versions-eol-dates-and-latest-releases-april-2026)
- Spring Boot 4.0 chiqishi: [spring.io blog — Spring Boot 4.0.0 available now](https://hn.jakechampion.name/reader/https://spring.io/blog/2025/11/20/spring-boot-4-0-0-available-now)
- PostgreSQL versiyalari: [postgresql.org — Versioning policy](https://www.postgresql.org/support/versioning)
- Next.js joriy versiyasi: [Next.js 16.2 — current stable](https://abhs.in/blog/nextjs-current-version-march-2026-stable-release-whats-new)
