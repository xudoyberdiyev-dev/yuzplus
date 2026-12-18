# Koʻchish ustasi — qisqa qoʻllanma

Eski tizimdan (SmartUp, 1C yoki Excel) **mahsulotlar, mijozlar, taʼminotchilar, tovar qoldigʻi, qarzlar va kassa**ni bitta joyda 100+ ga koʻchirish.

**Kim ishlatadi:** Direktor va Bosh administrator («Koʻchish ustasi» ruxsati). Usta «Yangi imkoniyatlar» kaliti ortida — Direktor uni *Sozlamalar → Yangi imkoniyatlar* boʻlimida yoqadi.
**Qayerda:** *Sozlamalar → Koʻchish ustasi* (`/settings/migration`).

## 5 qadam

1. **Manba.** SmartUp, 1C yoki «100+ shabloni»ni tanlang va **koʻchirish sanasi**ni kiriting — boshlangʻich qoldiq shu sana bilan yoziladi. Pastda «Koʻchirishlar tarixi» turadi.
2. **Fayllar.** Bir yoki bir nechta `.xlsx` fayl qoʻshing (har biri 10 MB gacha). Dastur har varaqning turini oʻzi taniydi: mahsulotlar, mijozlar, taʼminotchilar, tovar qoldigʻi, mijozlar qarzi, taʼminotchilar qarzi, kassa va bank. Tanilmagan varaqni qoʻlda tanlang yoki «Tanilmagan» qoldiring — u oʻtkazib yuboriladi.
   - Shablon kerak boʻlsa: **«Shablonni yuklab olish»** (7 varaq).
   - 1C: tovar qoldiqlari va 41, 60, 62, 50/51 schyotlar boʻyicha oborot-saldo vedomosti (rus sarlavhalari — *Номенклатура, Количество, Контрагент, ИНН, Склад, Серия, Годен до* — tanilinadi).
3. **Tekshirish.** Hech narsa yozilmaydi. Har varaq boʻyicha: qatorlar, dona, summa, yaratiladi / allaqachon bor / xato. Xatolar va ogohlantirishlar jadvalda (fayl, varaq, qator, nima boʻldi).
   - **«Xatolarni Excel qilib yuklab olish»** — xatoli qatorlar asl ustunlari bilan + «Xato» ustuni: tuzatib, qayta yuklang.
   - **«Yetishmayotgan mahsulotlar»** — qoldiqda bor, lekin katalogda yoʻq mahsulotlar roʻyxati mahsulot shabloni koʻrinishida: toʻldirib, shu ustaga qoʻshimcha fayl sifatida yuklang.
   - Shu fayl avval koʻchirilgan boʻlsa — ogohlantirish chiqadi (ikki marta koʻchirmang).
   ![Tekshirish natijasi](screenshots/koch-tekshirish.png)
4. **Qoʻllash.** Tartib: mahsulotlar → mijozlar → taʼminotchilar → boshlangʻich qoldiq. **Hammasi bitta amalda:** qoldiq, qarz yoki kassa qatorida xato boʻlsa, hech narsa yozilmaydi. Mavjud mahsulot va mijozlarga tegilmaydi — ular oʻtkazib yuboriladi.
   - **Qoralama sifatida** (tavsiya) — boshlangʻich qoldiq qoralama boʻlib yaratiladi; *Boshlangʻich qoldiq* sahifasida tekshirib, keyin oʻtkazasiz.
   - **Hammasini oʻtkazish** — qoldiq, qarz va kassa darhol oʻtkaziladi («Boshlangʻich qoldiqni tasdiqlash» ruxsati kerak). Oʻtkazilganini ustadan qayta yozib boʻlmaydi.
   Natijada: nechta yaratildi / oʻtkazib yuborildi va BQ hujjatlari roʻyxati (raqam, turi, filial / ombor, holat).
5. **Solishtirish.** Har ombor va filial boʻyicha fayldagi jami (qatorlar, dona, summa) dasturdagi bilan solishtiriladi. «Hammasi toʻgʻri koʻchdi» — tayyor; qizil «Farq» qatori boʻlsa — qoralamani ochib tekshiring yoki faylni tuzatib qayta koʻchiring.
   ![Solishtirish](screenshots/koch-solishtirish.png)

## Maslahatlar

- Avval **qoralama** bilan koʻchiring, solishtirishda «Mos» boʻlgach qoralamalarni oʻtkazing.
- Katta bazani qismlarga boʻling: bir varaqda mahsulotlar 20 000, kontragentlar 5 000 qatorgacha.
- Yangi mijozning qarz limiti va muddati ustada yozilmaydi — mijoz kartasida (filial sharti) belgilang.
- Har koʻchirish «Koʻchirishlar tarixi»da qoladi: sana, manba, fayllar, kim, holat (Tekshirildi / Qoralama / Oʻtkazildi / Bajarilmadi). Fayl matni saqlanmaydi — faqat xeshi (takrorni aniqlash uchun).
