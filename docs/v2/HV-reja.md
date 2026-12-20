# HV — Haydovchi ilovasi qayta dizayni: texnik reja

Manba: dizayn `design/haydovchi-v2/gen.py` (Claude Design https://claude.ai/artifact/FE2QuqHwMZR6iY4Nn5d2RD, tasdiqlangan 17.12.2026),
PLAN.md → «HV». Boshlandi: egasi 20.12.2026 19:31.

## Asosiy tamoyillar
- Ilova `mobile/` (Expo SDK 58, expo-router). **Yangi koʻrinish faqat «Yangi imkoniyatlar» kaliti ortida**: `me.features` ichida `new_features` boʻlsa — v2 ekranlar; boʻlmasa — hozirgi ilova oʻzgarishsiz ishlaydi.
- Hozirgi oqimlarning hammasi saqlanadi (oflayn navbat, toʻlov, qisman, imzo, rasm, xarajat, chat, PIN).
- Biznes qoidalari va API oʻzgarmaydi (backend oʻzgarishi kerak boʻlsa — alohida bosqich, CI bilan).
- Ranglar faqat tokenlardan: `mobile/src/ui/palette.ts` (kunduzgi + tungi, dizayndagi `THEME` bilan bir xil).
- Yangi native modul (barmoq izi, fon joylashuvi) — APK qayta yigʻishni talab qiladi; shu sababli oxirgi bosqichlarga qoʻyilgan.

## Bosqichlar
| № | Nima | Holat |
|---|---|---|
| HV-1 | Poydevor: kunduzgi/tungi palitra, `ThemeProvider` (tizim / kunduzgi / tungi, SecureStore), `useNewUi()` kaliti, v2 sarlavha (100+ Haydovchi + yuborish holati chipi), chip/karta/tugma komponentlari; sof funksiyalar uchun testlar | ✅ 21.12 |
| HV-2 | Yangi pastki menyu (Reys · Xarita · Xarajat · Chat · Yana) kalit yoqilganda; «Yana» (profil kartasi, tarix, yuborish navbati, PIN, til, koʻrinish, yordam → chat, chiqish); «Xarita» oʻrni (HV-6 gacha); SyncChip: Yuborildi / Yuborilmoqda / Internet yoʻq / Navbatda; app.json `automatic` + `expo-system-ui` (kalit oʻchiq — `Appearance` «light», eski ilova oʻzgarmaydi; tungi rejim yangi APK bilan); chiqish/kirishda kalit qayta oʻqiladi (`onSessionChange`) | ✅ 21.12 |
| HV-3 | «Bugun» / «Reys» v2 (`src/ui/home-v2.tsx`): tayinlangan reys kartasi (manzil/quti, naqd olinadigan, «Yuklashni boshlash/davom ettirish»), «Bu hafta» (reys/manzil/yetkazildi), yoʻlda — qoʻldagi naqd / yana olinadi, keyingi manzil (Yoʻl / Qoʻngʻiroq / Yetib keldim), manzillar roʻyxati (avval navbatdagilar), yakunlash. Dizayndagi «Masofa», «Vaqtida %», «Ombor» — API’da yoʻq, qoʻyilmadi | ✅ 21.12 |
| HV-4 | «Yuklash» v2 (`src/ui/load-v2.tsx`): progress, qator holati ✓ / farq / kutilmoqda (`loadRowState`), «Farq bor» → son + sabab, «Hammasi toʻgʻri», bloklangan «Reysni boshlash · N ta qoldi», xarajatlar havolasi; sarlavha izohida reys raqami qoldirildi (eski ekrandagidek) | ✅ 21.12 |
| HV-5 | 🟡 1-qism ✅ 21.12 (`src/ui/stop-v2.tsx`: 4 qadam, «Tarkibi», toʻlov xulosasi `payStepView` → toʻliq ekran oynasi, imzo; «Toʻlov»/«Qisman» oynalari ichida hozircha eski `PaymentCard`/`OutcomeSheet`; qoʻngʻiroq tugmasi foni `primary` — palitrada yarim shaffof oq token yoʻq). 2-qism: «Toʻlov» ✅ 21.12 (`src/ui/payment-v2.tsx`, qisqa rejim yorliqlari, `formatTiyinAuto` — tiyin boʻlsa toʻliq). 3-qism «Qisman/Yetkazilmadi» ✅ 21.12 (`src/ui/outcome-v2.tsx`, `stepReturned`; «Qisman» rejimida sabab chiplari qoʻyilmadi — eski mantiqda sabab qatʼiy `sheet.partialReason`). **HV-5 ✅**. Asl band: «Manzil» 4 qadam (tovar, rasm, toʻlov, imzo ixtiyoriy) + «Toʻlov» (toʻliq/qisman/qarzga × naqd/online/aralash) + «Qisman» | ⏭ |
| HV-6 | «Xarita» (`src/ui/map-v2.tsx`): manzillar sxemasi (SVG, «bu xarita emas» deb yozilgan), `routeOrder`, «Navigatorda ochish», «Yetib keldim»; masofa/vaqt — API’da yoʻq, qoʻyilmadi; ichki xarita — native, keyingi APK. Ochiq: `mapUri` `geo:` iOS’da ishlamaydi (oldindan bor) | ✅ 21.12 |
| HV-7 | 🟡 1-qism ✅ 21.12: «Reys yakuni» v2 (`src/ui/summary-v2.tsx`; yakun vaqti, yoʻl xarajati qatori, ombor mudiri/kassir alohida holati — API’da yoʻq, qoʻyilmadi). 2-qism ✅ 21.12: «Yoʻl xarajatlari»/«Yangi xarajat» v2 (`expenses-v2.tsx`, `expense-new-v2.tsx`; ichma-ich ekran — pastki menyusiz). 3-qism ✅ 21.12: «Tarix» (`history-v2.tsx`; boshlanish–tugash vaqti, «qisman» soni, «Topshirildi» — API’da yoʻq; oʻrniga oy summasi) va «Xarajat» tab (`spend-v2.tsx`: «Shu reys / Oy boʻyicha» — dizaynda yoʻq, eski oylik roʻyxat yoʻqolmasligi uchun). 4-qism ✅ 21.12: «Chat» v2 (`chat-v2.tsx`, `chat-thread-v2.tsx`, `chat-view.ts`; «onlayn» holati — API’da yoʻq). 5-qism ✅ 21.12: «Holatlar» — `states-v2.tsx`, barcha v2 ekranlar birxil holat kartalarida. **HV-7 ✅**. Asl band: «Reys yakuni» (kassirga topshirish, omborga qaytadi), «Yoʻl xarajatlari», «Chat», «Tarix», «Holatlar» v2 koʻrinishi | ⏭ |
| HV-8 | «Kirish» va «PIN» v2 (`login-v2.tsx`, `pin-v2.tsx`); barmoq izi — `expo-local-authentication` (`biometric.ts`: modul yoʻq APK’da tugma yashirin, Android faqat strong; muvaffaqiyat = toʻgʻri PIN yoʻli, urinishlar hisoblagichi tozalanadi); `useFrozenNewUi` — PIN ekrani yozish paytida koʻrinish almashmaydi. Login odatda eski koʻrinishda (chiqishda `me` nusxasi oʻchadi). Telefon raqam/SMS — API’da yoʻq | ✅ 21.12 |
| HV-9 | ⛔ backend kerak (21.12): `TripStop` da mijoz koordinatalari yoʻq (HT-3 nuqtasi faqat `CounterpartyDetail.point`, haydovchida ruxsat yoʻq) → `/api/trips/mine` `TripStop` ga ixtiyoriy `lat`/`lng` (catalog ochiq API orqali) + OpenAPI; CI koʻrinmaguncha qilinmaydi. `expo-location`, `expo-notifications` bor; fon uchun `expo-task-manager` + ruxsat — yangi APK. Asl band: Oʻz vaqtida belgilash eslatmasi: reys faol, mijoz nuqtasidan 100 m ichida 5 daqiqadan koʻp, bekat belgilanmagan → bildirishnoma (HT-3 koordinatalari; fon joylashuvi — yangi APK) | ⏭ |
| HV-10 | Yakuniy tekshiruv: typecheck, testlar, APK (mobile-apk CI), qoʻllanma rasmlari | ⏭ |

## Tekshiruv
`cd mobile && npm ci && npm run typecheck && npm test`. Backend oʻzgarmasa CI faqat `mobile` ishini tekshiradi.
