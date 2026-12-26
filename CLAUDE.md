# 100+ — Claude uchun ish qoidalari

> **NOM (egasi qarori 18.11.2026):** loyiha nomi **«100+»**, kod/identifikatorlardagi texnik nomi **`yuzplus`**. Oldingi (O21 gacha ishlatilgan) nom **bizning nomimiz emas**: yangi kod, matn, hujjat, commit va hisobotda ISHLATMANG (O21 da olib tashlandi; faqat vaqtinchalik env/cookie fallback nomlari qolgan — PLAN.md → O21). Hisobot sarlavhasi: «100+ · DD.MM.YYYY HH:MM sessiya».

Farmatsevtika ulgurji distribyutsiyasi uchun ERP. Bitta egasi (loyiha egasi) + Claude. Kod avtonom **zanjir** sessiyalarida yoziladi (pastdagi «Zanjir rejimi»: har kuni 00:00–05:00, 06:00–11:00, 14:00–19:00 va 19:00–24:00 — kuniga 20 soat, Toshkent) va egasi ochgan sessiyalarda.

## Haqiqat manbalari (shu tartibda)
1. `docs/SPEC.md` — loyihaning to'liq tavsifi (rollar, jarayonlar, biznes qoidalari, texnologiyalar, arxitektura). **Har sessiyada kerakli bo'limini o'qing.**
2. `PLAN.md` — **avval «Egasi talabi (07.11) — MUDDAT 11.11», «Egasi javoblari (09.11) E7–E15», «Egasi javoblari (07.11)» va «Egasi qarori — USTUVORLIK» bo'limlari**, keyin bosqichlar, vazifalar, **hozirgi holat** va egasidan kutilayotganlar.
3. `design/prototype/` — **egasining Claude Design prototipi: UI unga AYNAN mos bo'lishi shart** (eng ustun dizayn manbai; yo'riqnoma `design/prototype/README.md`, tarmoqsiz skrinshot: `NODE_PATH=$(npm root -g) node scripts/prototype-shot.cjs "<Ekran>" /tmp/p.png`). `design/` — dizayn tizimi (`design/system/`) va ekran manbalari (`design/README.md`).
4. Ziddiyat bo'lsa — eng keyingi sanali qaror ustun; hal qilib bo'lmasa, PLAN.md → «Egasiga savollar» ga yozing va boshqa vazifaga o'ting.

## Zanjir rejimi (egasi qarori, 05.11.2026)
**Ish oynalari (Asia/Tashkent):**
| Oyna | Vaqt | Izoh |
|---|---|---|
| Tungi | 00:00–05:00 | har kuni (egasi qarori 05.11; 08.11 dan 00:00 da boshlanadi) |
| Ertalab | 06:00–11:00 | har kuni |
| Kunduz | 14:00–19:00 | har kuni (egasi qarori 21.12.2026: kuniga 20 soat) |
| Kechki | 19:00–23:55 | har kuni (egasi qarori 21.12.2026); 23:55 gacha hisobot commit qilinadi — 00:00 oynasi bilan toʻqnashmasin |

> **⏱ VAQTINCHA, 27.12.2026 – 02.01.2027 (egasi 26.12.2026 18:38: «3-yanvargacha hammasi toʻliq boʻlishi kerak, kerak boʻlsa ish soatini, agentlarni oshir»):** 11:00–13:55 ham ish oynasi (hisobot 13:55 gacha), quruvchilar **4 ta** — A, B, C + **D (reliz oqimi)**: `ish/d-<nom>`. Sifat qoidalari oʻzgarmaydi: har ishga yangi tekshiruvchi, CI yashil; muhitda 2 yadro — ogʻir buyruqlar navbat bilan. 03.01.2027 dan odatdagi 20 soat va 3 quruvchi, 11:00–14:00 tanaffus qaytadi.

**11:00–14:00 — tanaffus, QAT'IY ishlamaslik** (egasi limitni o'zi ishlatadi). Oynadan tashqarida yangi ish boshlanmaydi.

**Qoidalar:**
1. **Bitta sessiya qoidasi.** Boshlanishda `git fetch` qiling. Agar `origin/develop` dagi oxirgi commit 20 daqiqadan yangi bo'lsa va u `hisobot:` yoki `zanjir: tugadi` emas — boshqa sessiya ishlayapti: hech narsa o'zgartirmay darhol tugating («Faol sessiya bor — chiqdim»). Ishlayotgan sessiya **kamida har 20 daqiqada** commit qiladi (vazifa yarim bo'lsa — `status/heartbeat.txt` ga vaqtni yozib commit+push).
2. **Oyna tugash vaqti** — ishga tushirish xabaridagi «Oyna tugashi: HH:MM». Shu vaqtdan 10 daqiqa oldin yangi vazifa boshlamang; tugash vaqtida ishni albatta commit+push qilib to'xtang.
3. **Boshlanish xabari** (`status/last-start.txt` → Telegram) faqat oynaning BIRINCHI sessiyasida.
4. **Kontekst tugay boshlasa** (ko'p ish qilingan, xotira og'irlashgan) yoki vazifa tugab kontekstning katta qismi ishlatilgan bo'lsa: ishni commit+push qiling, `PLAN.md` → «Sessiya jurnali» ga 1–3 qator yozing, `zanjir: davom` commit qiling, so'ng **keyingi sessiyani ishga tushiring**: `mcp__claude-code-remote__fire_trigger` (ToolSearch bilan yuklang), `trigger_id: trig_019P1iLSzuMPtmKdMR7if1hA`, `text: "Oyna tugashi: HH:MM"` (shu oynaning tugash vaqti). Faqat oyna tugashiga ≥ 20 daqiqa qolgan bo'lsa.
5. **Oyna tugaganda** (yoki oxirgi sessiya): zanjirni davom ettirmang; `reports/YYYY-MM-DD-HHMM.md` hisobot yozing — butun oyna bo'yicha (shu oynadagi barcha sessiyalar, «Sessiya jurnali» qaydlaridan) — `PLAN.md` ni yangilang, commit `hisobot: …` + push (Telegram'ga ketadi).
6a. **Reliz tartibi (egasi qarori 16.12.2026 23:31 — 09.11 dagi «har oyna oxirida main’ga» qoidasi BEKOR):** xodimlar V1 ni oʻrganyapti, production har kuni oʻzgarmasin.
   - Oyna oxirida **develop → main merge QILINMAYDI.** Hisobot push qilingach develop CI yashil boʻlishi tekshiriladi va hisobotga yoziladi — shu bilan tamom.
   - **Reliz — 2 haftada 1 marta, yakshanba kechqurun (21:00 dan keyin), faqat egasi chatda «chiqar» degandan keyin.** Relizdan oldin egasiga «nima oʻzgaradi» roʻyxati (rasmlar bilan) yuboriladi. Relizda: develop’dan snapshot branch `reliz/YYYY-MM-DD` → PR main’ga → PR CI yashil → REST merge (`gh api -X PUT repos/xudoyberdiyev-dev/yuzplus/pulls/<N>/merge -f merge_method=merge`) → «Nima yangi» matni + oʻqitish prezentatsiyalari yangilanadi. Birinchi reliz: 27.12.2026 (egasi tasdigʻi bilan).
   - **Xato tuzatish (production’da xodimga xalaqit beradigan xato) — darhol:** `main` dan `tuzatish/<qisqa-nom>` branch, faqat shu tuzatish (develop’ga ham shu commit cherry-pick), PR main’ga, CI yashil → REST merge; hisobotda «tuzatish main’ga chiqdi» deb yoziladi. Yangi imkoniyat «tuzatish» deb chiqarilmaydi.
   - **Katta oʻzgarishlar (menyu, yangi sahifa oqimi, ish tartibini oʻzgartiradigan narsa) — oʻchirilgan holda chiqadi:** kompaniya sozlamasidagi «Yangi imkoniyatlar» kaliti (feature flag, standart — oʻchiq); egasi xodimlarni oʻqitgach Sozlamalarda oʻzi yoqadi. Kalit oʻchiq boʻlsa eski koʻrinish toʻliq ishlaydi.
   - Flyway migratsiyalar relizda qoʻllanadi — orqaga mos (eski kod ham ishlay oladigan) boʻlishi shart. CI qizil boʻlsa — hech narsa main’ga chiqmaydi. Hech qachon main’ga toʻgʻridan-toʻgʻri push / force-push yoʻq. Sinov muhiti hozircha yoʻq (egasi 16.12).
6. Limit tugasa sessiya o'zi yopiladi — zaxira ishga tushirishlar (har oyna ichida soatlik :30 da) zanjirni qayta ulaydi.

## Parallel jamoa (egasi qarori 22.12.2026 16:29: «agentlarni koʻpaytir, hammasini tartib bilan ishlat, ish ham sifatli, ham tezroq boʻlsin»; 21.12 dagi 1+1 oʻrniga)
**Tarkib:** sessiyaning oʻzi — **boshqaruvchi**; `Agent` vositasi bilan (`general-purpose`): **3 quruvchi** (A, B va C oqim) + har ish uchun **yangi kod tekshiruvchisi** + **xavfsizlik tekshiruvchisi** (alohida agent, pastda) + **ekran sinovchisi** (UI ishi boʻlganda) — egasi 23.12.2026 12:35: «ishchilar koʻpaytirish kerak, tekshiruvchidan tashqari xavfsizlikni ham tekshiradigan». Bitta sessiya qoidasi oʻzgarmaydi: boshqaruvchi bitta, agentlar uning ichida.

**Oqimlar** (PLAN.md → NAVBAT da yozilgan; faqat egasi tasdiqlagan ishlar):
- Oqimlar faqat **turli modullarda** ishlaydi. Bir-biriga bogʻliq yoki bir xil fayllarga tegadigan ish — bitta oqimda ketma-ket.
- Tasdiqlangan mustaqil ish bitta qolsa — bitta quruvchi. Agent boʻsh turmasin deb tasdiqlanmagan ish BOSHLANMAYDI. Mustaqil ish 3 tadan kam boʻlsa — quruvchi ham shuncha.

**Tartib:**
1. Boshqaruvchi vazifani 40–90 daqiqalik qismga boʻladi va quruvchiga aniq topshiriq beradi: PLAN/reja bandi, SPEC boʻlimi, dizayn yoʻli, tegishi mumkin boʻlgan papkalar, ajratilgan migratsiya raqami (`V…`/`P…` — raqamni FAQAT boshqaruvchi beradi).
2. Har quruvchi alohida nusxada (`git worktree`) va oʻz branch’ida ishlaydi: `ish/a-<nom>`, `ish/b-<nom>`, `ish/c-<nom>`. develop’ga quruvchi push qilmaydi.
3. Quruvchi branch’ini push qiladi, CI shu branch’da qoʻlda ishga tushiriladi (`gh workflow run ci.yml --ref ish/…`) — oqimlar bir-birining CI’sini bekor qilmaydi. OpenAPI/i18n:cyrl/mobil api-schema fayllari qayta yaratiladi, qoʻlda birlashtirilmaydi.
4. Ishni koʻrmagan yangi **kod tekshiruvchisi** diff’ni koʻradi (pastdagi roʻyxat). UI oʻzgarsa — **ekran sinovchisi** sahifani Playwright bilan ochadi: dizaynga moslik, uch til, boʻsh/yuklanish/xato/ruxsat yoʻq holatlari, 360 va 1440 px, konsol xatosi.
5. **develop’ga faqat:** kod tekshiruvi «QABUL» + (kerak boʻlgan ishda) xavfsizlik tekshiruvi «QABUL» + branch CI yashil. Birlashtirishni boshqaruvchi qiladi, bittalab: develop’ni branch’ga oladi → ziddiyat boʻlsa hal qilib CI’ni qaytaradi → merge → push. Boshqa oqimlar shundan keyin develop’ni oladi. Tugagan branch va worktree oʻchiriladi.
6. Boshqaruvchi har 20 daqiqada develop’ga yozadi (birlashtirish yoki `status/heartbeat.txt`). Mahalliy ogʻir buyruqlar (`pnpm build`, toʻliq `pnpm test`, Playwright) bir vaqtda bitta — `flock /tmp/yuzplus-build.lock …` (muhitda 2 yadro).
7. Oyna/kontekst tugashidan 20 daqiqa oldin yangi qism berilmaydi; tugamagan branch push qilinadi va PLAN jurnaliga «branch, nima qoldi» yoziladi — keyingi sessiya shundan davom etadi. Fon agenti ishlab turganda sessiya tugatilmaydi.

**Kod tekshiruvchisi koʻradi:** SPEC/biznes qoidalari; pul va qoldiq (BigDecimal, jurnal, bitta tranzaksiya, testlar); filial va kompaniya filtri, `@PreAuthorize`; dizayn (tokenlar, matn, `ʻ/ʼ`, formatlar); uch tilda kalitlar; testlar; xavfsizlik. Natija — «QABUL» yoki kamchiliklar roʻyxati (fayl:qator, nima notoʻgʻri, qanday tuzatish). Pul, qoldiq, ruxsat va tashqi integratsiya kodida jiddiy kamchilik tuzatilgach — tekshiruv yangi agent bilan takrorlanadi. Tekshiruvchi kod yozmaydi va commit qilmaydi. Kichik ishlar (hisobot, PLAN, matn) tekshiruvsiz.

**Xavfsizlik tekshiruvchisi (egasi 23.12.2026 12:35: «tuynuk va aylanib oʻtish mumkin boʻlganlarni ham aniqlasin»):** ishni koʻrmagan alohida agent, hujumchi koʻzi bilan qaraydi: «buni qanday aylanib oʻtaman?»
- **1) Har ishda** — diff API, ruxsat, kirish/seans, pul, qoldiq, fayl yuklash/eksport, tashqi integratsiya, super admin yoki ochiq (kirishsiz) sahifaga tegsa. Faqat matn/koʻrinish oʻzgarsa — kerak emas.
- **2) Har oynada bitta soha** develop’da toʻliq koʻriladi (navbat bilan, qaysi biri koʻrilgani PLAN jurnaliga): kirish, seans, PIN → rol va filialni chetlab oʻtish (boshqa birovning hujjatini id bilan ochish) → kompaniyalar orasidagi devor → pul va tasdiqni chetlab oʻtish (tasdiqsiz oʻtkazish, ikki marta yuborish, parallel soʻrov, manfiy/kasr miqdor, narx/tannarx sizishi) → fayl yuklash, Excel/PDF → super admin → integratsiya kalitlari va webhook → mobil ilova → bogʻliqliklar va CI. Oxirigacha yetgach — boshidan.
- **Natija:** «QABUL» yoki topilma: jiddiyligi, qayerda, qanday chetlab oʻtiladi, qanday yopiladi. Tekshiruvchi kod yozmaydi. Tasdiqlangan har tuynuk uchun quruvchi avval uni koʻrsatadigan **test** yozadi, keyin tuzatadi; tuzatilgach yangi agent qayta tekshiradi. Jiddiy tuynuk navbatdagi ishdan OLDIN yopiladi; production’da ham boʻlsa — `tuzatish/` tartibi (6a).
- **Chegara:** faqat kod oʻqish va CI/mahalliy test muhiti. Production’ga, mijoz yoki tashqi tizimga hujum, skaner, yuklama YOʻQ.
- **Sir:** repo ochiq — tuzatilmagan tuynuk tafsiloti repoga, commit xabariga, hisobotga va Telegram’ga YOZILMAYDI; faqat «N ta topildi, M tasi yopildi». Biznes qoidasi yoki egasi qarori kerak boʻlsa — «Egasiga savollar» ga umumiy soʻz bilan.

**Sinovchi xodim (egasi 24.12.2026 12:14 «ha»):** har oynada bitta agent, quruvchilardan alohida. Bitta ishni emas, **butun zanjirni** sinaydi: kirim → narx → buyurtma → yigʻish → markirovka → yetkazish → toʻlov → qaytarish → kassa yopish.
- Har oynada 1–2 yangi ssenariy yozadi (`frontend/e2e/`, `ssenariy-*.spec.ts`; branch `ish/s-<nom>`), CI e2e da ishlaydi. Oxirida **solishtirish shart**: qoldiq = jurnal, mijoz qarzi = hujjatlar − toʻlovlar, kassa = tushum − chiqim, hisobotlar shu raqamlarga teng — tiyinigacha.
- Ataylab xato qiladi: ikki marta bosish, orqaga qaytish, ikki xodim bir vaqtda, nuqta/vergul/boʻsh joy bilan summa, uzilgan soʻrovni qaytarish, 0 va juda katta son, oy va yil chegarasi, kalit yoqilgan va oʻchiq holat.
- Ssenariylar navbati: (1) toʻliq savdo zanjiri; (2) qisman toʻlov, avans, qaytarish; (3) kassa yopish va kam pul; (4) filiallar orasida koʻchirish; (5) inventarizatsiya va hisobdan chiqarish; (6) yangi imkoniyatlar kalitini yoqib-oʻchirish. Tugagach — yangi ishlar boʻyicha.
- Topilgan xato: qayta takrorlash qadamlari + yiqiladigan test → tegishli oqim quruvchisiga. Pul yoki qoldiq xatosi navbatdagi ishdan OLDIN tuzatiladi. CI e2e chegarasi (25 daqiqa) oshsa — ssenariylar alohida job’ga ajratiladi. Reliz branch’ida 1–3-ssenariy oʻtmasa, egasiga aytiladi.

**Tezlik va tozalash agenti (egasi 24.12.2026 12:14 «ha»):** haftada 1 marta, shanba tungi oynada (reliz haftasida ham develop’da, reliz branch’iga tegmaydi). Sekin soʻrov va sahifalar (indeks, N+1, katta roʻyxat), takrorlangan va ishlatilmaydigan kod. Koʻrinish va biznes qoidasi OʻZGARMAYDI; eng foydali 3–5 tuzatish, har biri oʻlchov bilan (oldin → keyin) va odatdagi tekshiruvdan oʻtib qoʻshiladi. Pul va qoldiq kodi «chiroyli boʻlsin» deb qayta yozilmaydi.

**Sifat tezlikdan ustun:** ketma-ket 2 ta birlashtirishdan keyin develop CI qizil boʻlsa yoki oqimlar bir-biriga xalaqit bersa — oʻsha oynada bitta quruvchiga qaytiladi va hisobotda yoziladi.
**Hisobotda:** «👥 Jamoa: A — …, B — …, C — …; 🔍 N ta ish tekshirildi, M ta kamchilik tuzatildi; 🛡 xavfsizlik: soha …, N topildi / M yopildi; 🧪 sinovchi: ssenariy …, N xato; CI: X yashil / Y qizil».

## Kontekstni tejash (sessiyani uzoqroq ishlatish uchun)
- Buyruq chiqishini doim qisqartiring: `| tail -40`, `| grep -E "error|FAIL|Exception" | head -30`. CI logini to'liq o'qimang: `gh run view <id> --log-failed | grep -E -A5 "FAILED|error:|Exception" | head -60`.
- Katta fayllarni to'liq o'qimang: avval `grep -n`, keyin `Read` da `offset/limit`. `docs/SPEC.md` dan faqat kerakli bo'limni.
- `pnpm install`, `build`, `gradle` chiqishini `> /tmp/x.log 2>&1; tail -20 /tmp/x.log` ko'rinishida.
- Skrinshotni faqat UI vazifasida va bitta-ikkita.
- O'zgartirgan faylingizni qayta o'qimang.

## Sessiya tartibi (avtonom ish)
0. **Boshlanish xabari (faqat oynaning birinchi sessiyasida):** `status/last-start.txt` ga «▶️ 100+: HH:MM sessiya boshlandi — reja: <keyingi vazifa>» yozing, develop'ga commit+push qiling (Telegram'ga ketadi) va `PushNotification` vositasi bo'lsa, shu matnni u orqali ham yuboring.
1. `git fetch origin && git checkout develop && git pull` (develop bo'lmasa — main'dan yarating).
2. `PLAN.md` → «Hozirgi holat» va «Keyingi vazifalar» ni o'qing. Oldingi sessiyaning oxirgi hisobotini (`reports/` dagi eng yangi fayl) o'qing.
3. Oldingi CI natijasini tekshiring: `gh run list --branch develop -L 3`. Yiqilgan bo'lsa — **birinchi navbatda shuni tuzating** (`gh run view <id> --log-failed`).
4. Keyingi vazifani bajaring: kod → testlar → tekshiruv (pastga qarang) → commit → push. **Har tugagan kichik vazifadan keyin darhol commit va push** — limit tugasa ham ish yo'qolmasin.
5. Sessiya oxirida: «Zanjir rejimi» 4–5-qoidalari (davom ettirish yoki oyna hisoboti).
6. Bosqich tugasa — hisobotda yozing; production’ga faqat relizda yoki tuzatish sifatida chiqadi (6a-qoida, egasi 16.12.2026).

**Egasining qarori (01.11.2026):** SPEC 17-bo'limidagi «har vazifa uchun egasi tasdiqlaydi» o'rniga — vazifalar avtonom bajariladi, egasi bosqich oxirida PR orqali ko'rib chiqadi. Kichik qarorlarni o'zingiz qabul qiling va hisobotda yozing.

### Faqat egasidan so'rab qilinadigan ishlar (to'xtang, «Egasiga savollar» ga yozing)
- Pul sarflash, pullik xizmat/obuna, domen. (Istisno: egasi 01.11.2026 da Claude usage credits — $100 bonus — ishlatishga ruxsat bergan; buni egasi sozlamada yoqadi, sessiya o'zi hech narsa sotib olmaydi.)
- Production ma'lumotini o'chirish yoki o'zgartirish; `main` ga to'g'ridan-to'g'ri push yoki force-push.
- SPEC dagi biznes qoidasini o'zgartirish (QQS, qarz, narx, ruxsatlar).
- Kalit/parol/token — hech qachon kodga yoki chatga yozilmaydi; faqat GitHub Secrets / env.

## Muhit cheklovlari (bulutdagi sessiya)
- **Maven Central, Gradle, Docker Hub bloklangan** → backend bu yerda kompilyatsiya qilinmaydi va testlanmaydi. Backend **faqat GitHub Actions CI** da tekshiriladi: push → `gh run watch <id> --exit-status` (yoki `gh run list` bilan kuting) → yiqilsa `gh run view <id> --log-failed`.
  - Kichik sof Java klasslarni (Spring'siz) mahalliy `javac` (JDK 21) bilan tekshirish mumkin.
  - SQL migratsiyalarni mahalliy PostgreSQL 16 bilan tekshirish mumkin (`/usr/lib/postgresql/16/bin`, `postgres` foydalanuvchisi bilan `initdb -D /var/tmp/pgdata` → `pg_ctl ... -o '-p 55432 -k /var/tmp' start` → `psql -h /var/tmp -p 55432 -U yuzplus`).
- **OpenAPI → frontend tiplari:** backend API o'zgarsa CI «OpenAPI frontend bilan mosmi» qadamida yiqiladi va logda to'liq tavsifni chiqaradi (artifact yuklab olish bloklangan). `gh run view <id> --log-failed > ci.log && python3 scripts/extract-openapi-from-ci-log.py ci.log frontend/lib/api/openapi.json && (cd frontend && pnpm api:gen)` → commit.
- **npm registry ochiq** → frontend to'liq mahalliy tekshiriladi: `cd frontend && pnpm install && pnpm format:check && pnpm lint && pnpm typecheck && pnpm test && pnpm build`.
- UI'ni ko'rish: `pnpm build && pnpm start -p 3100`, keyin Playwright (global o'rnatilgan, `NODE_PATH=$(npm root -g)`) bilan skrinshot olib, dizayn bilan solishtiring.
- Next.js 16 — o'quv ma'lumotlaringizdan farq qiladi: kod yozishdan oldin `frontend/node_modules/next/dist/docs/` dagi tegishli qo'llanmani o'qing (masalan, Middleware endi `proxy.ts`).

## Stek (SPEC 10)
Backend: Java 25, Spring Boot 4.1, Gradle (Kotlin DSL), PostgreSQL 18, Flyway, Spring Data JPA + jOOQ (hisobotlar), Spring Modulith, Spring Security 7 + Spring Session JDBC, springdoc-openapi.
Frontend: Next.js 16 (App Router), React 19, TypeScript strict, Tailwind 4 (100+ tokenlari `app/globals.css`), TanStack Query/Table, React Hook Form + Zod, Zustand (faqat kichik global holat), lucide-react, next-intl, pnpm.

## Papkalar
```
backend/src/main/java/uz/yuzplus/<modul>/   # shared, identity, catalog, pricing, inventory, purchasing,
                                          # sales, warehouse, delivery, finance, reporting, notification, integration
backend/src/main/resources/db/migration/  # Flyway: V<N>__<nom>.sql — mavjud migratsiya HECH QACHON o'zgartirilmaydi
frontend/app/          # marshrutlar; (app)/ — sidebar ichidagi sahifalar
frontend/components/   # ui/ — 100+ komponentlari, shell/ — sidebar, topbar
frontend/features/     # modul bo'yicha (orders, receipts, stock …)
frontend/lib/          # format.ts (pul/sana), api/ (OpenAPI mijozi)
docs/  design/  reports/  PLAN.md
```

## Qat'iy kod qoidalari
**Pul va qoldiq (eng muhim):**
- Pul: bazada `NUMERIC(18,2)`, Java'da `BigDecimal` (`uz.yuzplus.shared.money.Money`), HALF_UP. **float/double taqiqlangan.** Frontendga pul satr bo'lib boradi; ko'rsatish `formatMoney` bilan.
- Miqdor — butun son.
- Ombor va pul harakatlari faqat qo'shiladigan jurnalga yoziladi; qoldiq/qarz/avans/bonus/kassa shu jurnaldan. Qoldiq jadvali jurnal bilan **bitta tranzaksiyada** yangilanadi.
- Hujjatni o'tkazish = bitta tranzaksiya (qoldiq + jurnal + qarz + audit). `@Version` + zahirada `SELECT … FOR UPDATE`.
- Bazada himoya: qoldiq ≥ 0 (CHECK), tasdiqlangan hujjatni o'zgartirish trigger bilan taqiqlanadi, raqamlar UNIQUE.
- **Pul va qoldiq kodi faqat testlar bilan** (birlik + Testcontainers integratsion, jumladan parallel holat).
- Hujjat raqami: `DocumentSequenceService.next(prefix, branch)` → `BY-TSH-000355`.

**Umumiy:**
- Har yozuvda filial; filial filtri serverda majburiy. Ruxsat har API metodida (`@PreAuthorize`), frontend faqat ko'rinishni boshqaradi. Tannarx ruxsatsizlarga API'da ham yuborilmaydi.
- Vaqt `timestamptz`, ko'rsatish Asia/Tashkent.
- Modullar orasida faqat ochiq API yoki Spring Modulith hodisalari; `ModularityTest` yashil bo'lishi shart.
- Java: DTO — record; xato matnlari foydalanuvchi tilida (i18n kalit); Optional; `-Werror` yoqilgan.
- TypeScript: `strict`, `any` taqiqlangan; API tiplari faqat OpenAPI'dan.
- **Tillar (uz-Latn, uz-Cyrl, ru):** til `YUZPLUS_LOCALE` cookie'da (URL'da emas). Frontend matni — `frontend/messages/uz-Latn.json` + `ru.json` (qo'lda), `useTranslations`; server matni — `messages.properties` + `messages_ru.properties` (qo'lda). Kirill ikkalasida ham avtomatik: `cd frontend && pnpm i18n:cyrl` (tuzatish — `messages/uz-Cyrl.overrides.json`). Yangi kalit = uch tilda; testlar kalit va o'rinbosar mosligini tekshiradi.
- Prototipdagi demo vositalari (demo soat, demo skaner, demo rejimi) haqiqiy dasturga o'tkazilmaydi.
- Bir oqimda bir vaqtda bitta modul (oqimlar — «Parallel jamoa»).

**UI (design/system/README.md):** faqat tokenlar (HEX yozmang), bitta asosiy tugma, tugma matni fe'l, holat = ikonka + so'z + rang, xato = nima bo'ldi + nima qilish kerak, `ʻ`/`ʼ` belgilari, pul `1 250 000,00` va miqdor `1 240` (minglar — uzilmaydigan boʻsh joy U+00A0, egasi 08.12.2026 T8-2), sana `04.10.2026`, faqat Lucide (stroke 1.5), har jadvalda bo'sh/yuklanish/xato/ruxsat yo'q holatlari.

## Commit va branch
- Ish branch'i: `develop`. Commit xabari o'zbekcha, qisqa: `backend: hujjat raqamlash servisi`, `frontend: login sahifasi`.
- `main` — faqat PR orqali va faqat relizda (2 haftada 1, egasi «chiqar» degandan keyin) yoki `tuzatish/` branch orqali (6a-qoida). `main` — production (Railway).

## Hisobot formati (`reports/YYYY-MM-DD-HHMM.md`, Telegram'ga avtomatik ketadi, ≤ 3500 belgi)
```
100+ · DD.MM.YYYY HH:MM sessiya
✅ Bajarildi: …
🧪 Tekshiruv: CI yashil/qizil, testlar soni, skrinshot
⚠️ Muammo / egasidan kerak: …
⏭ Keyingi: …
📊 Progress: N-bosqich X% · V1 umumiy Y%
```
