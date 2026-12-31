-- TK-10 (egasi 23.12.2026 12:18): ertalabki Telegram xulosa — kechagi kun boʻyicha (savdo, tushum, muddati oʻtgan qarz,
-- tugagan tovar, tasdiq kutayotganlar). Qabul qiluvchilar — kechki hisobot bilan bir xil (telegram_report_recipient).
-- Alohida yoqish (telegramMorningOn: 0 — oʻchiq, standart) va vaqt (telegramMorningTime: 08:00 = 480, Toshkent).
-- Bir kunda bir marta (bir nechta server nusxasida ham): report_date — xulosa qaysi kun haqida (kecha), PRIMARY KEY.

INSERT INTO app_setting (key, value) VALUES
    ('telegramMorningOn', 0),
    ('telegramMorningTime', 480)
ON CONFLICT (key) DO NOTHING;

CREATE TABLE telegram_morning_sent (
    report_date  DATE         PRIMARY KEY,
    sent_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    recipients   INT          NOT NULL DEFAULT 0 CHECK (recipients >= 0)
);

-- «Kecha tugagan tovar»: kun boʻyicha chiqimlar (qty < 0) — vaqt oraligʻi boʻyicha qidiruv uchun
CREATE INDEX stock_move_out_day_idx ON stock_move (occurred_at) WHERE qty < 0;
