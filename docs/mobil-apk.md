# 100+ Haydovchi — APK yigʻish va imzolash

APK GitHub Actions'da avtomatik yigʻiladi (`.github/workflows/mobile-apk.yml`):

- `develop` ga `mobile/**` oʻzgarishi push qilinsa → **Releases → «100+ Haydovchi — sinov (develop)»** (`haydovchi-dev`, har safar yangilanadi).
- `main` ga tushsa → **Releases → «100+ Haydovchi 1.0.0 (#N)»** (`haydovchi-v<versiya>-<N>`).
- Qoʻlda: Actions → `mobile-apk` → **Run workflow**.

APK'ni telefonga: Releases sahifasidan `.apk` faylni yuklab oling → oching → «Nomaʼlum manbalardan oʻrnatish»ga ruxsat bering.

## Server manzili (egasi bir marta qiladi)

Ilova qaysi serverga ulanishini yigʻish paytida oladi. Repo → **Settings → Secrets and variables → Actions → Variables → New repository variable**:

| Variable | Qiymat |
|---|---|
| `MOBILE_API_URL` | 100+ veb-sayt manzili, masalan `https://100plus.example.uz` (oxirida `/` siz) |

Veb-sayt `/api/*` soʻrovlarini backendga uzatadi — alohida backend manzili kerak emas. Oʻzgaruvchi qoʻyilmasa ilova «Serverga ulanib boʻlmadi» deydi; qoʻyilgach Actions → `mobile-apk` → **Run workflow**.

## Imzolash kaliti — 5 daqiqalik yoʻriqnoma (egasi bir marta qiladi, V1Y-7)

Hozir Secrets'da kalit yoʻq — APK **vaqtinchalik debug kalit** bilan imzolanadi (fayl nomida `-debugkey`). U ishlaydi, lekin debug kalit hammaga maʼlum: haqiqiy haydovchilarga tarqatish uchun yaramaydi. Kalit **bir marta** yaratiladi va **hech qachon yoʻqotilmasin** — yoʻqolsa, ilovani yangilab boʻlmaydi (hamma qayta oʻrnatadi). Kalitni faqat siz yaratasiz va qoʻyasiz — Claude sessiyalari uni koʻrmaydi va yaratmaydi.

### 1-qadam. Kalit yaratish (1 daqiqa)

Kompyuterda `keytool` kerak — u JDK yoki Android Studio bilan keladi (Windows: `C:\Program Files\Android\Android Studio\jbr\bin\keytool.exe`). Terminal (Windows'da PowerShell) oching:

```bash
keytool -genkeypair -v -storetype PKCS12 -keystore yuzplus-upload.keystore -alias yuzplus -keyalg RSA -keysize 4096 -validity 10000
```

- Parol soʻraladi — **kuchli parol** kiriting (kamida 12 belgi). PKCS12 da keystore va kalit paroli bir xil boʻladi.
- Ism/tashkilot savollariga «100+» deb yozing, qolganini Enter bilan oʻtkazing, oxirida `yes`.

### 2-qadam. Faylni matnga aylantirish (30 soniya)

| Tizim | Buyruq |
|---|---|
| Linux | `base64 -w0 yuzplus-upload.keystore > keystore.txt` |
| macOS | `base64 -i yuzplus-upload.keystore -o keystore.txt` |
| Windows (PowerShell) | `[Convert]::ToBase64String([IO.File]::ReadAllBytes("yuzplus-upload.keystore")) \| Set-Content keystore.txt` |

### 3-qadam. 4 ta secret qoʻyish (2 daqiqa)

GitHub → repo → **Settings → Secrets and variables → Actions → New repository secret**, toʻrttasini bittadan:

| Secret nomi | Qiymat |
|---|---|
| `ANDROID_KEYSTORE_BASE64` | `keystore.txt` ichidagi butun matn |
| `ANDROID_KEYSTORE_PASSWORD` | 1-qadamdagi parol |
| `ANDROID_KEY_ALIAS` | `yuzplus` |
| `ANDROID_KEY_PASSWORD` | 1-qadamdagi parol (oʻsha) |

Soʻng `keystore.txt` ni oʻchiring. `yuzplus-upload.keystore` va parolni **ikki joyda** saqlang (parol menejeri + flesh). Repo'ga qoʻymang (`.gitignore` `*.keystore` ni rad etadi).

### 4-qadam. Imzoli APK yigʻish va tekshirish (1 daqiqa + ~12 daqiqa kutish)

1. GitHub → **Actions → mobile-apk → Run workflow** → branch **main** → Run.
2. Tugagach **Releases** da yangi `100+ Haydovchi 1.0.0 (#N)` chiqadi, fayl nomi **`-release.apk`** bilan tugaydi, izohda «Imzo: egasining kaliti» va sertifikat SHA-256 yozilgan. `/app` sahifasi avtomatik shu relizni beradi.
3. Biror secret xato boʻlsa, yigʻish **qizil** boʻladi va aniq sababni yozadi (masalan, «ANDROID_KEY_ALIAS notoʻgʻri») — debug kalit bilan jimgina chiqmaydi. Secret'ni tuzatib, 1-bandni qaytaring.

### 5-qadam. Haydovchilarga bir martalik qayta oʻrnatish

Android imzo almashganda eski ilovani yangilamaydi («Ilova oʻrnatilmadi» deydi), shu sabab **faqat shu bir marta** har bir haydovchi ilovani qayta oʻrnatadi. Keyingi barcha yangilanishlar odatdagidek ustidan oʻrnatiladi.

1. **Avval navbat boʻsh boʻlsin:** haydovchi internetga ulanib ilovani ochadi → **Profil → «Oflayn navbat»** **0** boʻlguncha kutadi. 0 boʻlmasa — oʻchirmang (yuborilmagan bekat natijalari, toʻlovlar, xarajatlar yoʻqoladi). Eng qulayi — reys yopilgandan keyin, kun oxirida.
2. Telefonda: Sozlamalar → Ilovalar → **100+ Haydovchi** → **Oʻchirish**.
3. `https://<sayt>/app` (yoki omborda osilgan QR) → **APK yuklab olish** → oʻrnatish.
4. Login va parol bilan kiradi (parol oʻzgarmaydi), 4 raqamli PIN ni qayta oʻrnatadi, push va joylashuvga ruxsat beradi.

Rahbar uchun nazorat: Profil ekranining pastida versiya raqami (#N) — hamma haydovchida 4-qadamdagi raqam boʻlsa, oʻtish tugagan.

## Texnik

- `android/` papkasi repoda yoʻq (Expo CNG): CI `expo prebuild` bilan yaratadi.
- Imzolash `mobile/plugins/with-release-signing.js` config plugin orqali: `YUZPLUS_KEYSTORE` env boʻlsa release kalit, aks holda debug (test: `mobile/src/lib/release-signing.test.ts`).
- Workflow kalit qoʻyilgan boʻlsa toʻrttala secret'ni va parol/alias'ni (`keytool -list`) yigʻishdan oldin tekshiradi; yigʻishdan keyin `apksigner verify --print-certs` bilan imzoni tekshiradi (kalit bor, lekin APK debug bilan imzolangan boʻlsa — qizil) va SHA-256 ni Summary va reliz izohiga yozadi.
- `versionCode` = Actions ishga tushirish raqami (har yigʻish oldingisidan katta → yangilash ishlaydi).
- Arxitekturalar: `arm64-v8a`, `armeabi-v7a` (haqiqiy telefonlar; emulyator x86 kirmaydi — hajm kichikroq).

## Haydovchini ilovaga ulash (21.11)

1. Sozlamalar → Xodimlar: haydovchiga login va **vaqtinchalik parol** bering (rol — Haydovchi).
2. Haydovchi APK ni oʻrnatib, shu login va vaqtinchalik parol bilan kiradi → ilova oʻsha ekranning oʻzida **yangi parol** soʻraydi (kamida 8 belgi, harf va raqam) → keyin 4 raqamli PIN oʻrnatadi.
3. Brauzerga kirish shart emas. Yangi parol keyin brauzerda ham ishlaydi.

## Yuklab olish sahifasi va push (HD1, 23.11)

- **Yuklab olish:** `https://<sayt>/app` — ommaviy sahifa (kirishsiz): QR kod, «APK yuklab olish» tugmasi (`/app/apk` → oxirgi barqaror reliz `haydovchi-v…`; sinov — `/app/apk/sinov`), sinov versiyasi havolasi va oʻrnatish yoʻriqnomasi (uz-Latn / uz-Cyrl / ru). QR ni chop etib omborga osib qoʻyish mumkin.
- **GPS:** «Yetib keldim» va bekat natijasi («Yetkazildi», «Qisman», «Yetkazilmadi») bosilganda **bir martalik** joylashuv olinadi (`POST /api/trips/{id}/points`, oflayn navbat bilan). Fon kuzatuvi yoʻq. Ruxsat berilmasa ilova ishlayveradi. Rahbar reys sahifasida «Reys kuzatuvi (GPS)» boʻlimida koʻradi (xaritada ochish havolasi).
- **Push (Expo Notifications):** ilova kirgach qurilma tokenini `POST /api/devices` ga yozadi; chiqishda oʻchiradi. Bildirishnoma (yangi reys, reys oʻzgardi/bekor qilindi, haydovchi kamomadi va boshqalar) yozilganda backend Expo push xizmatiga yuboradi. Oʻchirish: `YUZPLUS_PUSH_ENABLED=false`.
- **Android uchun FCM kaliti (egasi, bir marta):** Firebase konsolida loyiha → Android ilova `uz.yuzplus.haydovchi` → «Service account» JSON kalitini yuklab oling → `expo.dev` → loyiha `diriver-app` → Credentials → Android → «FCM V1 service account key» ga yuklang. Kalit yuklanmaguncha push telefonga yetmaydi, lekin ilova ichidagi va veb bildirishnomalar ishlayveradi. Kalit fayli repoga/chatga **qoʻyilmaydi**.

## Repo yopilganda APK (XH-7, 21.12)
QR va tugmalar endi oʻz saytimizga qaraydi: `https://<sayt>/app/apk` (barqaror) va `/app/apk/sinov` (develop). Server faylni shunday beradi:
1. Vercel env `APK_DOWNLOAD_URL` / `APK_DEV_DOWNLOAD_URL` berilsa — oʻsha manzilga yoʻnaltiradi (oʻz fayl serverimiz boʻlsa).
2. Aks holda `APK_GITHUB_TOKEN` berilsa — yopiq repo relizidagi `.apk` uchun GitHub bergan **qisqa muddatli imzolangan havolaga** yoʻnaltiradi (fayl Vercel orqali oʻtmaydi, token brauzerga chiqmaydi).
3. Hech biri boʻlmasa — ochiq Releases sahifasi (repo public boʻlgan hozirgi holat).

**Egasi repo’ni yopishdan oldin (1 marta, 3 daqiqa):** GitHub → Settings → Developer settings → Fine-grained tokens → yangi token: faqat `yuzplus` repo, **Contents: Read-only**, muddati 1 yil → Vercel → Project → Settings → Environment Variables → `APK_GITHUB_TOKEN` (Production) → Redeploy. Tekshirish: `https://<sayt>/app/apk` APK yuklab olishni boshlaydi. QR’dagi manzil `NEXT_PUBLIC_SITE_URL` dan (standart `https://app.100plus.uz`).
