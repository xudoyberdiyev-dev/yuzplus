-- Q12-5 (egasi 12.12.2026): Telegram kunlik hisobot — qabul qiluvchilar (Sozlamalar → Telegram) va yuborilgan kunlar
-- (bir kunda bir marta; bir nechta server nusxasida ham — PRIMARY KEY).
CREATE TABLE telegram_report_recipient (
    employee_id  BIGINT       PRIMARY KEY REFERENCES employee (id),
    added_by     BIGINT       REFERENCES employee (id),
    added_at     TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE telegram_report_sent (
    report_date  DATE         PRIMARY KEY,
    sent_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    recipients   INT          NOT NULL DEFAULT 0 CHECK (recipients >= 0)
);
