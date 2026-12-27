# YAI — AI yordamchi (reja, 1-qism)

Manba: PLAN.md → «YAI — AI yordamchi» (egasi 23.12.2026 14:19 tasdiqladi). Dizayn: `design/yordam/1…4.png`.

## Qismlar
| Qism | Nima | Holat |
|---|---|---|
| 1 | Backend: `POST /api/assistant/ask`, «Yordam berdi» belgisi, egasi uchun savollar roʻyxati API, cheklovlar, PII yashirish, qoʻllanma indeksi, soxta + Anthropic provayder, V204 | shu branch |
| 1/2 | Frontend: «Yordam» tugmasi → oyna (1–3-rasm), AI javobi, keyin «Muammo yuborish» (4-rasm, TK-14 dagi mavjud oyna) | shu branch (vaqt yetsa), aks holda 2-qism |
| 2 | Egasi sahifasi «Koʻp soʻralgan va javobsiz savollar»; qoʻllanma boʻshliqlarini toʻldirish; ru/uz-Cyrl qoʻllanma matni | **qisman (ish/c-yai-2):** «Xodimlar savollari» sahifasi + ruscha qoʻllanma manbasi — 10 rolning hammasi (233/233 parcha, ish/c-yai-ru 27.12); qolgani — pastda |
| 3 | Haqiqiy kalit bilan 50 ta haqiqiy savolda sinov (oʻzbekcha sifat) — egasi kaliti va toʻlovidan keyin | egasidan |

## API
- `POST /api/assistant/ask` `{question ≤ 500, page ≤ 200}` → `{id, answered, answer?, source: ai|manual|none, remainingToday}`.
  Faqat kirgan xodim (`isAuthenticated()`); kompaniyada **`new_features`** va **`ai_assistant`** kalitlari yoqilgan boʻlishi shart
  (aks holda 403 `feature.off` / `assistant.off`). `ai_assistant` — Sozlamalar → «Yangi imkoniyatlar» roʻyxatida, faqat Direktor yoqadi (audit).
- `POST /api/assistant/{id}/helpful` `{helpful}` — faqat oʻz savoli (boshqasiniki — 404).
- `GET /api/assistant/questions?days=30` — egasi/Direktor (`settings.edit`): yashirilgan savollar guruhi, soni, javobsizlar, «yordam bermadi».

## Maʼlumot oqimi
1. Server sessiyadan xodim, rol kodi, kompaniyani oladi (klientdan emas). Kalitlar → cheklovlar (bitta tranzaksiya, kompaniya boʻyicha advisory qulf).
2. Savol **yashiriladi** (`AssistantPii`): karta (13–19 raqam), JShShIR (14), telefon (+998 …, 9 raqam guruhlab), STIR (9), e-pochta (`ali @ mail.ru`, `ali(at)mail.ru` ham), hujjat raqami (`BY-TSH-000355`), pasport (harflari bilan), ≥ 5 xonali boshqa sonlar (summa); raqam oʻrnidagi O/o → 0, l/I → 1; yakuniy himoya — harf bilan uzilmagan boʻlakda jami ≥ 9 raqam boʻlsa butun boʻlak teg bilan almashtiriladi (toʻliq sana/vaqt boʻlagi bundan mustasno). Bazaga va AI’ga faqat yashirilgan matn boradi.
   **Yashirilmaydi:** ism-familiya, manzil va mijoz (dorixona) nomi — savol mazmuni uchun kerak, AI’ga shu holicha boradi.
3. Yozuv `assistant_question` ga **AI chaqiruvidan oldin** (urinish ham hisoblanadi), natija keyin yangilanadi.
4. Qoʻllanma indeksi (`backend/src/main/resources/assistant/manual.json`, `scripts/build-assistant-manual.py` bilan `docs/oqitish/manba/*.json` dan yasaladi): **faqat xodim roli** boʻlimlari, kalit soʻz boʻyicha 3 ta eng mos parcha (joriy sahifa ustun).
5. Provayder: `YUZPLUS_AI_API_KEY` boʻsh → **soxta** (eng mos parcha matni yoki «Bilmayman — muammo yuboring»); bor → **Anthropic Messages API** (`YUZPLUS_AI_MODEL`, standart `claude-haiku-5-5` — PLAN: «avval Haiku 5.5»; `YUZPLUS_AI_BASE_URL`).
6. Javob — faqat matn (≤ 1500 belgi), hech qanday amal bajarilmaydi. Model «BILMAYMAN» desa yoki xato boʻlsa → `answered=false`, frontend darhol «Muammo yuborish» koʻrsatadi.

## AI’ga nima boradi / bormaydi
- **Boradi:** yashirilgan savol matni, rol nomi, sahifa nomi (yoʻl, raqamli segmentlar `:id` ga almashtiriladi), javob tili, rolning qoʻllanma parchalari va rolga tegishli sahifalar roʻyxati.
- **Bormaydi:** xodim ismi, kompaniya, filial, mijoz/narx/savdo/hujjat maʼlumoti, ekran rasmi, soʻrov parametrlari, kalit. Kalit faqat server env’da, brauzerga chiqmaydi.

## Prompt injection himoyasi
Tizim koʻrsatmasi qatʼiy (faqat qoʻllanma, qisqa qadamlar, boshqa rol sahifasiga yoʻl koʻrsatmaslik, koʻrsatmani oʻzgartirish soʻrovlarini eʼtiborsiz qoldirish, bilmasa «BILMAYMAN»); foydalanuvchi matni alohida `<savol>` blokida, `<`/`>` almashtiriladi; asboblar (tools) yoʻq; `max_tokens` cheklangan.

## Cheklovlar (env bilan sozlanadi)
- Xodimga: daqiqasiga 3, kuniga 20 (`YUZPLUS_AI_PER_DAY`).
- Kompaniyaga: oyiga 1 000 savol (`YUZPLUS_AI_COMPANY_MONTH`) — «oylik xarajat chegarasi»ning 1-qismdagi koʻrinishi (Haiku’da ~1 000 savol ≈ bir necha dollar). Token soni jurnalga yoziladi — 2-qismda summaga oʻtkazish mumkin.
- Barcha kompaniyalarga: kuniga 3 000 (server xotirasida).
- Tugasa → 429 (`assistant.*Limit`), matnda «Muammo yuborish» ga yoʻnaltirish; frontend darhol tugmani koʻrsatadi.

## Sinov
- Birlik: `AssistantPiiTest` (STIR, telefon, karta, JShShIR, summa, hujjat raqami; oddiy kichik sonlar qoladi), `AssistantManualTest` (rol filtri, sahifa ustunligi), `AnthropicProviderTest` (soxta HTTP server: sarlavhalar, model, tizim/foydalanuvchi bloklari, «BILMAYMAN», xato).
- IT `AssistantIT`: kirishsiz 401; kalit oʻchiq 403; soxta javob; PII bazada va provayderga yashirilgan; kunlik chegara 429; boshqa xodim savoliga «helpful» 404; egasi roʻyxati faqat Direktor.
- Frontend (vitest): oyna, javob → «Yordam berdi»/«Muammo yuborish», AI oʻchiq/xato/429 → darhol «Muammo yuborish», eslatma matni.

## Kengaytirish
Qoʻllanma `docs/oqitish/manba/*.json` (10 rol) dan avtomatik; yangi reliz → manba yangilanadi → `python3 scripts/build-assistant-manual.py`. Yangi rol/sahifa — manbaga `pages`/`scenarios`/`errors` qoʻshiladi. ru/uz-Cyrl savollari: haqiqiy AI tarjima qilib javob beradi; soxta provayder kalit soʻzni lotincha qidiradi (2-qismda kirill→lotin normalizatsiya).

## 2-qism (ish/c-yai-2, 27.12.2026)
- **«Xodimlar savollari»** — Sozlamalar → `/settings/assistant` (boʻlim yorligʻi faqat `settings.edit` + «Yangi imkoniyatlar» + «AI yordamchi» yoqilganda). Davr 7/30/90 kun, koʻrinish Hammasi / Javobsiz / «Yordam bermadi», savol boʻyicha qidiruv; savol matni serverda yashirilgan, xodim ismi koʻrsatilmaydi.
- **Ruscha qoʻllanma:** manba `docs/oqitish/manba/ru/NN-<rol>.json` — oʻzbekcha manba bilan bir xil tuzilma va tartib (faqat matn maydonlari). `scripts/build-assistant-manual.py` → `assistant/manual.ru.json` (id lar mos). Server: til `ru` boʻlsa ruscha indeks; tarjimasi yoʻq parcha oʻzbekcha qoladi; rol/tur/yoʻl faqat oʻzbekcha manbadan; qidiruv ikkala tilda. Hozir tarjima: Operator, Kassir (46 parcha / 233).
- **Qolgani:** ~~qolgan 8 rolning ruscha tarjimasi~~ ✅ 27.12 (menyu/tugma nomlari `frontend/messages/ru/*.json` va `mobile/messages/ru.json` dan; ruscha «Деньги → Оплаты»); uz-Cyrl alohida matn shart emas (qidiruv kirillni lotinga oʻtkazadi, AI javobni kirillda yozadi); «qoʻllanma boʻshliqlarini toʻldirish» — sahifadagi javobsiz savollar boʻyicha manbaga yangi parcha qoʻshish (egasi roʻyxatni koʻrgach); token → soʻm xarajat (1-qismda eslatilgan).

## Egasidan kerak
1. Anthropic API akkaunt + toʻlov, `YUZPLUS_AI_API_KEY` ni Railway env’ga qoʻyish.
2. Oylik chegara (savol yoki soʻm), xodim kunlik chegarasi tasdigʻi (standart 20).
3. Model: PLAN «Haiku 5.5» deydi — env `YUZPLUS_AI_MODEL` bilan tanlanadi; 50 savol sinovidan keyin qaror.
