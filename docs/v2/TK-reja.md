# TK★ — pilotdan oldingi takliflar (egasi 21.12.2026 00:10: TK-7, TK-4, TK-1, TK-2, TK-5 tasdiqlandi)

Tartib: TK-7 → TK-4 → TK-1 → TK-2 → TK-5. Hammasi «Yangi imkoniyatlar» kaliti ortida (backend `Feature.NEW_FEATURES`, frontend `useFeature`), kalit oʻchiq — hozirgi dastur oʻzgarmaydi. Pul/qoldiq kodi — faqat testlar bilan.

## TK-7 Kassa kunini yopish — ✅ ALLAQACHON BOR (Q12-3, 12.12.2026)
Taklif kartasi (`design/takliflar-20/taklif-3-pul.png`): tizim boʻyicha / kassir sanadi / farq / sabab majburiy / «Kunni yopish».
Hammasi Q12-3 da qilingan: `cash_day_close` (V146), `finance/cash/DayCloses.java`, `frontend/features/cash/close-page.tsx`; farq `cashCloseTolerance` (standart 0 — har qanday farqqa izoh majburiy), tasdiq Direktor/Bosh admin (dasturda va Telegram), yopilgan kunga pul harakati yozilmaydi (trigger), `CashIT`. Yangi kod kerak emas.

## TK-4 Seriyani qaytarib olish (rekolkatsiya)
Maʼlumot: seriya = `batch.number` (har kirim qatori — alohida `batch`); qoldiq `stock_balance(zone_id, batch_id)`; mijozga ketgani `sale_line.batch_id` (`sale.status='POSTED'`), qaytgani `customer_return_line.batch_id`; zahira `stock_reservation(ACTIVE)`. Karantin — har omborda bitta `QUARANTINE` zona (sotuvga yopiq).
- ✅ (21.12 06:00 oyna) **TK-4/1 Seriya izi (faqat oʻqish):** `GET /api/recalls/trace?productId=&series=` — mos partiyalar (seriya, muddat, kirim), qoldiq ombor/zona boʻyicha, faol zahiralar (buyurtma raqami), mijozlar (sotuv raqami, sana, sotilgan − qaytgan, mijoz telefoni). Ruxsat `recall.manage` (Direktor, Bosh admin, Ombor mudiri, Filial rahbari — filial filtri). Frontend: Ombor → «Seriyani qaytarib olish» sahifasi (qidiruv → iz). Excel/PDF — keyin. **Qilindi:** `inventory/recall/` (`Recalls`, `RecallController`), V166 `recall.manage` (modul `expiry`), `OrderIT.recallTraceShowsStockAndCustomersOfSeries`, sahifa `/recall` («Muddat nazorati» sarlavhasidagi havola, kalit + ruxsat bilan), rasm `reports/img/2026-12-21-tk4-seriya-izi.png` (mock). Kichik qoldiq: direktor uchun filial tanlagich hisobga olinmaydi (hamma filiallar), partiyalar roʻyxati filial boʻyicha filtrlanmaydi (maʼlumotnoma).
- **TK-4/2 Rekolkatsiya hujjati:** `batch_recall` (seriya, sabab, holat ACTIVE/CLOSED, kim/qachon, audit). Yaratilganda bir tranzaksiyada: (a) partiya sotuvdan bloklanadi — FEFO zahira va mavjudlik soʻrovlari (`StockReservations`, `StockAvailability`, `Orders`) `NOT EXISTS batch_recall ACTIVE`; (b) faol zahiralar boʻshatiladi, buyurtmalarga muammo yoziladi (operator boshqa seriyani tanlaydi); (c) sotuv zonalaridagi qoldiq Karantinga ZK hujjati bilan (har ombor uchun); (d) operator/ombor mudirlariga bildirishnoma. Testlar: parallel buyurtma zahirasi bilan, ZK jurnali, qoldiq ≥ 0.
- **TK-4/3 Mijozlardan qaytarish:** iz roʻyxatidan har sotuv uchun QM loyihasi (`CustomerReturns.create`, yangi sabab `RECALL`), «Qaytdi» holati; mijozlarga xabar — hozir telefon roʻyxati (mijozda Telegram yoʻq), Telegram — B2B dan keyin.
- **TK-4/4 Yopish:** hammasi qaytgach yoki taʼminotchiga QY bilan qaytarilgach — «Yopildi»; hisobot.

## TK-1, TK-2, TK-5 — TK-4 dan keyin batafsil yoziladi.
