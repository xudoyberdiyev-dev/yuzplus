# Haydovchi va kassir — qisqa qoʻllanma (100+)

Haydovchi ishi ilovada (APK, `/app` sahifasidan) yoki brauzerdagi «Haydovchi paneli»da bajariladi. Kassir pulni Kassa sahifasida qabul qiladi.

## 1. Reysdan oldin — avans (kassir)

1. **Joʻnatish → Reyslar** sahifasidan reysni oching.
2. «Avans va yoʻl xarajatlari» blokida **«Avans berish»** tugmasini bosing.
3. Kassani va summani tanlang. Kassadan «Haydovchiga avans» chiqimi yoziladi. Bu chiqim xarajat hisobotiga kirmaydi, chunki pul haydovchida turibdi.

## 2. Yuklash va yoʻl (haydovchi)

1. **Yuklash:** har buyurtma uchun joylar sonini sanang va «Qabul qildim» tugmasini bosing. Hammasi yuklangach — «Reysni boshlash».
2. **Keyingi manzil:** ekranda birinchi boʻlib keyingi manzil turadi. U yerda quyidagi tugmalar bor:
   - «Yoʻl» — navigatorni ochadi.
   - «Qoʻngʻiroq».
   - «Yetib keldim» — joylashuv bir marta yoziladi. Ruxsat bermasangiz ham ish davom etadi.
3. **Bekatda** qadamlarni shu tartibda bajaring:
   - rasm (majburiy);
   - imzo (ixtiyoriy);
   - naqd: haqiqatda olingan summa. Kam olinsa, farq mijoz qarziga yoziladi.

   Shundan keyin natijani tanlang: «Yetkazildi», «Qisman» yoki «Yetkazilmadi» (sabab bilan).
4. Internet boʻlmasa ham ishlayvering. Amallar telefonda navbatga turadi va internet paydo boʻlganda yuboriladi.

![Haydovchi paneli — keyingi manzil va yoʻl xarajatlari](screenshots/hd3-haydovchi-panel.png)

## 3. Yoʻl xarajatlari (haydovchi)

1. Ilovadagi **«Yoʻl xarajatlari»** tugmasini bosing, keyin **«Xarajat qoʻshish»**.
2. Turni tanlang: Yoqilgʻi, Ovqatlanish, Yoʻl toʻlovi / parkovka, Taʼmir yoki Boshqa. Keyin summani kiriting.
3. Xarajat qaysi pul hisobidan qilinganini tanlang:
   - **avansdan** — avans yetsa, ilova shuni oʻzi tanlaydi;
   - **yigʻilgan naqddan**;
   - **oʻz pulimdan** — kompaniya bu pulni sizga qaytaradi.
4. Qoʻshimcha shartlar:
   - **Yoqilgʻi:** chek rasmi majburiy. Litr, narx va spidometr ixtiyoriy.
   - **Boshqa:** izohda nimaga sarflanganini yozing.
5. Xarajat «Tasdiq kutilmoqda» holatida turadi. Uni kassir naqdni qabul qilayotganda tasdiqlaydi.

## 4. Reys yakuni va topshirish

1. Hamma bekatlarda natija belgilangach, **«Reysni yakunlash»** tugmasini bosing.
2. «Topshirish» blokida ikki holat koʻrinadi:
   - naqd: olinishi kerak / olindi, holati «Kassir qabul qilishi kutilmoqda»;
   - qaytgan tovar: holati «Ombor mudiri qabul qilishi kutilmoqda».

   Kod kerak emas.

## 5. Naqdni qabul qilish (kassir)

1. **Kassa** sahifasini oching. «Haydovchilardan kutilayotgan pul» roʻyxatidagi reysda **«Qabul qilish»** tugmasini bosing.
2. **Yoʻl xarajatlari:** har bir xarajatning chekini koʻrib, **«Tasdiqlash»** yoki **«Rad etish»** ni tanlang. Rad etsangiz, sababini yozing.
   - Chek rasmisiz yoqilgʻini tasdiqlab boʻlmaydi.
   - Sozlamada limit qoʻyilgan boʻlsa, undan oshgan xarajat «Limitdan oshgan» deb belgilanadi.
3. Topshiriladigan summa shunday hisoblanadi: **yigʻilgan naqd + avans − tasdiqlangan xarajatlar**.
   - Natija manfiy chiqsa, kassa haydovchiga aynan shu summani beradi.
4. Sanalgan summani kiriting. Kutilgandan farq qilsa, izoh yozing. Kam boʻlsa, sababini tanlang:
   - **Mijoz toʻlamagan** — qaysi mijoz qancha toʻlamaganini kiriting. Farq mijoz qarzida qoladi.
   - **Haydovchi kamomadi** — farq haydovchi hisobiga yoziladi. Rad etilgan xarajat (oʻz pulidan boʻlmagan) odatda shu yerga tushadi.
   - **Aralash** — farqning bir qismi mijozda, qolgani haydovchida.
5. Ortiqcha pul tanlangan mijozga toʻlov yoki avans boʻlib yoziladi.
![Kassa — reys boʻyicha qabul, yoʻl xarajatlari](screenshots/hd2-kassa-qabul.png)

6. «Pulni qabul qilish» bosilgach, hammasi bir vaqtda yoziladi:
   - mijoz toʻlovlari (MT);
   - avans qaytdi (KO kirim);
   - tasdiqlangan xarajatlar (KO chiqim, xarajat hisobotida koʻrinadi);
   - kamomad, agar boʻlsa.

## 6. Hisobotlar

- **Kassa → «Yoʻl xarajatlari»** sahifasi:
  - roʻyxat: chek, holat;
  - hisobot haydovchi / mashina / oy / tur boʻyicha: litr, km (spidometr boʻyicha) va 1 km ga soʻm.
![Yoʻl xarajatlari sahifasi](screenshots/hd2-yol-xarajatlari.png)

- **Kassa → «Kamomadlar»** sahifasi: haydovchi kamomadi qoldigʻi. Kamomad ikki yoʻl bilan yopiladi:
  - «Qaytardi» — pul kassaga kirim qilinadi;
  - «Hisobdan chiqarish» — faqat Direktor qila oladi.
- **Sozlamalar → Pul → «Yoʻl xarajati limiti»:** standart 0, yaʼni oʻchiq.

## 7. Haydovchi ilovasining yangi koʻrinishi (HV)

Yangi koʻrinish faqat **«Yangi imkoniyatlar»** kaliti yoqilgan kompaniyada chiqadi. Kalit oʻchiq boʻlsa, ilova yuqoridagidek ishlayveradi. Hamma amallar (yuklash, bekat, toʻlov, xarajat, chat, reys yakuni) oʻsha-oʻsha, faqat ekranlar yangilangan.

- **Pastki menyu:** Reys · Xarita · Xarajat · Chat · Yana. «Tarix» va «Profil» — «Yana» ichida.
- **Kunduzgi va tungi rejim:** «Yana» → mavzu (tizim / kunduzgi / tungi).
- **Xarita:** manzillar tartibi koʻrinadi. Yoʻlni koʻrish uchun «Navigatorda ochish» tugmasini bosing.
- **Manzil:** 4 qadam — tovar, rasm, toʻlov, imzo (ixtiyoriy). Keyin «Yetkazildi», «Qisman» yoki «Yetkazilmadi».
- **Kirish:** PIN, yangi APK’da barmoq izi bilan ham.
- **«… yonidasiz — yetkazdingizmi?» eslatmasi:** reys yoʻlda boʻlsa va siz mijoz nuqtasidan 100 m ichida 5 daqiqadan koʻp tursangiz, manzil esa hali belgilanmagan boʻlsa, telefonga eslatma keladi. Uni bossangiz, oʻsha manzil ochiladi. Eslatma hech narsani bloklamaydi.
  - Eslatma faqat **ilova ochiq** paytda ishlaydi va joylashuvga ruxsat berilgan boʻlishi kerak («Yetib keldim» bosilganda soʻraladi).
  - Mijozning xaritadagi nuqtasi maʼlum boʻlishi kerak. Nuqta mijoz kartasida qoʻlda qoʻyiladi yoki haydovchi birinchi marta yetkazganda oʻzi yoziladi.
