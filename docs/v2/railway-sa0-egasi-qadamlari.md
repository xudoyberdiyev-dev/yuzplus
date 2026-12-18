# Railway: SA0 (bir nechta kompaniya) uchun egasi bajaradigan qadamlar

> Tayyorlandi: 18.12.2026 14:00 oynasi. **Qachon:** 10.01.2027 relizi kuni (SA0-2…6 chiqqanda), egasi «chiqar» degandan keyin.
> **27.12 relizida bu qadamlarning birortasi ham kerak emas** — u relizda Railway’ga hech narsa qoʻshilmaydi.
> Parol va kalitlar faqat Railway sozlamasiga yoziladi — chatga, Telegramga, kodga yozilmaydi.

## Qisqasi

| № | Nima | Qachon | Kim |
|---|---|---|---|
| 1 | Zaxira (backup) | Reliz oldidan | Egasi (Railway) |
| 2 | Super admin login va maxfiy kalit (2 ta oʻzgaruvchi) | Reliz kuni, merge’dan oldin | Egasi (Railway) |
| 3 | Qatʼiy rejim va ikkinchi qavat himoyasi (2 ta oʻzgaruvchi) | Ikkinchi kompaniyani qoʻshishdan **oldin** | Egasi (Railway) |
| 4 | Tekshirish | Har qadamdan keyin | Egasi + Claude (hisobotda) |

## «Cheklangan baza foydalanuvchisi» haqida (SA0-4, 7-savol)

Avvalgi rejada Railway’da alohida, kam huquqli baza foydalanuvchisi yaratish bor edi. **Endi bu shart emas** (17.12 dagi tekshiruvdan keyin reja soddalashdi):

- Dastur har bir kompaniya uchun bazada alohida «rol» yaratadi (`yz_public`, `yz_c_0002`, …). Har bir soʻrovda dastur oʻsha kompaniya roliga oʻtadi; bu rolga faqat oʻz kompaniyasining jadvallari ochiq.
- Bazaga qaysi foydalanuvchi bilan ulanganidan qatʼi nazar (Railway’dagi hozirgi `postgres` ham), rolga oʻtgandan keyin ruxsat **rol boʻyicha** tekshiriladi. Bu avtomatik testda (`TenantRolesIT`, `TenantIsolationRolesIT`) tasdiqlangan: boshqa kompaniya jadvalini oʻqishga urinish — «permission denied».
- Shuning uchun siz Railway’da **yangi baza foydalanuvchisi ham, yangi parol ham yaratmaysiz**. Bitta oʻzgaruvchi yoqiladi: `YUZPLUS_TENANT_DB_ROLES=true` (3-qadam).

## 1-qadam. Zaxira (reliz oldidan, 2 daqiqa)

1. Railway → loyiha → **Postgres** xizmati → **Backups** → **Create backup** (yoki MON tartibidagi kabi).
2. Zaxira roʻyxatda «Completed» boʻlguncha kuting. Shundan keyin Claude’ga «chiqar» deysiz.

## 2-qadam. Super admin (reliz kuni)

1. Telefoningizga ikki bosqichli kod ilovasi oʻrnatilganini tekshiring (Google Authenticator, Microsoft Authenticator yoki shunga oʻxshash — bepul).
2. Oʻz kompyuteringizda uzun tasodifiy satr yarating (kamida 32 belgi). Masalan, parol menejeridagi «parol yaratish» tugmasi, yoki terminalda `openssl rand -base64 48`. **Bu satrni hech kimga yubormang.**
3. Railway → loyiha → **backend** xizmati → **Variables** → **New Variable**, ikkitasini qoʻshing:
   - `YUZPLUS_PLATFORM_OWNER_LOGIN` = sizning 100+ dagi loginingiz (Direktor sifatida kiradigan login).
   - `YUZPLUS_PLATFORM_SECRET_KEY` = 2-banddagi satr.
4. Railway «Deploy changes» / **Deploy** tugmasini koʻrsatadi — bosing (backend qayta ishga tushadi, 2–3 daqiqa).
5. Tekshirish: brauzerda `…/admin/login` → loginingiz va parolingiz → birinchi marta QR kod chiqadi → telefon ilovasi bilan skanerlang → ilovadagi 6 xonali kodni kiriting. «Kompaniyalar» sahifasida bitta qator — sizning kompaniyangiz («1-kompaniya»).

> Muhim: `YUZPLUS_PLATFORM_SECRET_KEY` ni keyin **oʻzgartirmang**. Oʻzgartirilsa yoki yoʻqolsa — telefon ilovasini qaytadan ulash kerak boʻladi (maʼlumot yoʻqolmaydi, faqat qayta QR).

Rasm (mock maʼlumot bilan): `reports/img/2026-12-18-sa0-super-admin.png` — sariq ogohlantirish «Ikkinchi qavat himoyasi yoqilmagan» 3-qadamdan keyin yoʻqoladi.

![Super admin — kompaniyalar](../../reports/img/2026-12-18-sa0-super-admin.png)

## 3-qadam. Ikkinchi kompaniyadan oldin (bir marta)

Faqat ikkinchi kompaniyani qoʻshishga tayyor boʻlganingizda (10.01 kuni yoki keyinroq):

1. Railway → **backend** → **Variables** → ikkitasini qoʻshing:
   - `YUZPLUS_TENANT_STRICT` = `true` — kompaniyasi nomaʼlum soʻrov hech qachon sizning kompaniyangiz maʼlumotiga tushmaydi (xato beradi).
   - `YUZPLUS_TENANT_DB_ROLES` = `true` — har kompaniyaga alohida baza roli (yuqoridagi tushuntirish).
2. **Deploy** → 2–3 daqiqa.
3. Tekshirish:
   - Oddiy kirish (Direktor, Operator, Kassir) — avvalgidek ishlaydi; buyurtmalar roʻyxati, kassa, chop etish ochiladi.
   - `/admin` da sariq «Ikkinchi qavat himoyasi yoqilmagan» yozuvi **yoʻq**.
   - Railway → backend → **Deploy Logs** da `Started YuzplusApplication` bor, qizil `ERROR` yoʻq.
4. Shundan keyin `/admin` → **Yangi kompaniya** → nomi, STIR, Direktor ismi → dastur Direktor logini va vaqtinchalik parolni **bir marta** koʻrsatadi (nusxa olib, yangi kompaniya direktoriga oʻzingiz berasiz).

## Orqaga qaytarish (muammo boʻlsa)

| Muammo | Nima qilinadi |
|---|---|
| 3-qadamdan keyin biror sahifa xato bersa | `YUZPLUS_TENANT_DB_ROLES` va/yoki `YUZPLUS_TENANT_STRICT` ni `false` qiling → **Deploy**. Bazadagi rollar qoladi, lekin ishlatilmaydi (zararsiz). Claude’ga xato vaqtini yozing. |
| Super admin kira olmasa | `YUZPLUS_PLATFORM_OWNER_LOGIN` dagi login toʻgʻrimi tekshiring. Kompaniyalar ishiga taʼsiri yoʻq. |
| Butun reliz muammoli boʻlsa | Railway → backend → **Deployments** → oldingi deploy → **Redeploy**. Kerak boʻlsa 1-qadamdagi zaxiradan tiklash (MON tartibi). |

Batafsil texnik tavsif: `docs/RAILWAY.md` → «V2: bir nechta kompaniya», `docs/v2/SA0-reja.md` (3-boʻlim).
