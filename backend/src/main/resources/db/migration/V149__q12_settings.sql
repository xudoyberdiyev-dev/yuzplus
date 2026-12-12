-- Q12-5 (V1T-8, egasi 12.12.2026 11:33 «hammasini tasdiqlayman») — yangi sozlamalar (1-qism).
-- Oʻrtacha sotuv: standart davr (oy: 1 — 4 hafta, 3, 6; standart 3), zaxira kunlari (30), standart yetkazish muddati (5 kun).
-- Ish vaqti va jarima (xodimlar hisoboti uchun tayyor turadi): ishga kelish vaqti (daqiqa, 08:00 = 480), kechikish ruxsati (10 daq),
-- xato uchun jarima summasi (0 — oʻchiq). Telegram: kunlik hisobot vaqti (18:30 = 1110).

INSERT INTO app_setting (key, value) VALUES
    ('avgSalesPeriod', 3),
    ('avgSalesReserveDays', 30),
    ('avgSalesLeadDays', 5),
    ('workStart', 480),
    ('lateGraceMin', 10),
    ('errorFine', 0),
    ('telegramReportTime', 1110)
ON CONFLICT (key) DO NOTHING;
