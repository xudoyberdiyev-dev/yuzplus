-- Qayta relizdan OLDIN (faqat oʻqiydi): rollback bilan qayta reliz orasida 27.12 kodi yozgan, lekin yangi jurnallarga tushmagan
-- harakatlar soni. 27.12 kodi custody_entry (naqd javobgarligi), custody_goods_entry (qaytgan tovar) va marking_code (kodlar
-- holati) ga YOZMAYDI, V174/V175 boshlangʻich yozuvlari esa qayta bajarilmaydi.
-- Hammasi 0 — jurnallar toʻliq. Birortasi > 0 — «Javobgarlik paneli» yoki kodlar qoldigʻi NOTOʻGʻRI koʻrsatadi: «Yangi
-- imkoniyatlar» yoqilmaydi, moslash tartibini egasi bilan kelishib alohida ish qilinadi (bu yerda avtomatik tuzatish yoʻq).
-- Pul, qarz, qoldiq va kassa jurnallariga taʼsiri yoʻq — ular ikkala versiyada ham yoziladi.
-- Ishlatish: psql "$DATABASE_URL" -X -At -v ON_ERROR_STOP=1 -v dan='2027-01-02 01:10+05' -v gacha='2027-01-02 09:00+05' \
--              -f scripts/sa0/oraliq-tekshiruv.sql
--   dan — rollback uchun yangi backend toʻxtatilgan vaqt; gacha — rollforward uchun 27.12 backend toʻxtatilgan vaqt
BEGIN TRANSACTION READ ONLY;
SELECT 'naqd: oʻzgargan reyslar ' || count(*) FROM trip WHERE status <> 'PLANNED' AND updated_at BETWEEN :'dan' AND :'gacha';
SELECT 'naqd: bekatda olingan ' || count(*) FROM trip_stop WHERE cash_collected > 0 AND outcome_at BETWEEN :'dan' AND :'gacha';
SELECT 'naqd: kassaga topshirish ' || count(*) FROM trip_cash_accept WHERE accepted_at BETWEEN :'dan' AND :'gacha';
SELECT 'naqd: online toʻlov ' || count(*) FROM trip_online_payment
    WHERE created_at BETWEEN :'dan' AND :'gacha' OR decided_at BETWEEN :'dan' AND :'gacha';
SELECT 'naqd: haydovchi kamomadi ' || count(*) FROM employee_shortage WHERE created_at BETWEEN :'dan' AND :'gacha';
SELECT 'tovar: haydovchidagi qaytarish ' || count(*) FROM sales_return_pending
    WHERE created_at BETWEEN :'dan' AND :'gacha' OR received_at BETWEEN :'dan' AND :'gacha';
SELECT 'kodlar: skanerlangan yoki yopilgan ' || count(*) FROM sales_order_mark
    WHERE scanned_at BETWEEN :'dan' AND :'gacha' OR closed_at BETWEEN :'dan' AND :'gacha';
SELECT 'kodlar: bekor qilingan, kodli kirim ' || count(*) FROM receipt r
    WHERE r.cancelled_at BETWEEN :'dan' AND :'gacha' AND EXISTS (SELECT 1 FROM marking_code m WHERE m.receipt_id = r.id);
COMMIT;
