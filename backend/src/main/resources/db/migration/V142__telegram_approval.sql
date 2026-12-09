-- V5-5 (egasi 09.12.2026): muammoli buyurtmani Telegram orqali tasdiqlash.
-- Xodim Telegram akkauntini profildan bogʻlaydi (bir martalik kod, 15 daqiqa) → bot /start <kod>. Tasdiq xabarlari (qaysi chatga,
-- qaysi xabar) natijani hamma tasdiqlovchida tahrirlash uchun saqlanadi.

CREATE TABLE employee_telegram (
    employee_id  BIGINT       PRIMARY KEY REFERENCES employee (id),
    chat_id      BIGINT       NOT NULL UNIQUE,
    username     VARCHAR(64),
    linked_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE telegram_link_code (
    code         VARCHAR(32)  PRIMARY KEY,
    employee_id  BIGINT       NOT NULL REFERENCES employee (id),
    expires_at   TIMESTAMPTZ  NOT NULL
);
CREATE INDEX telegram_link_code_employee_idx ON telegram_link_code (employee_id);

CREATE TABLE telegram_approval_message (
    order_id     BIGINT       NOT NULL REFERENCES sales_order (id),
    chat_id      BIGINT       NOT NULL,
    message_id   BIGINT       NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (order_id, chat_id)
);
