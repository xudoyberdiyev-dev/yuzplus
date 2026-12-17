-- SA0-2: kirishdan OLDIN qaysi kompaniya ekanini bilish uchun yoʻnaltirish jadvallari (kompaniya sxemasidagi asl
-- maʼlumotning nusxasi; manba — kompaniya sxemasi, ishga tushishda va SA0-3 dan boshlab yozishda sinxronlanadi).

-- Haydovchi (keyin agent) mobil qurilma tokeni xeshi → kompaniya
CREATE TABLE platform.device_route (
    token_hash  CHAR(64)    PRIMARY KEY,
    company_id  BIGINT      NOT NULL REFERENCES platform.company (id),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Telegram chat → kompaniya + xodim (bitta bot hamma kompaniyaga; bitta chat bir nechta kompaniyada boʻlishi mumkin — 7a-15)
CREATE TABLE platform.telegram_route (
    chat_id     BIGINT      NOT NULL,
    company_id  BIGINT      NOT NULL REFERENCES platform.company (id),
    employee_id BIGINT      NOT NULL,
    linked_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (chat_id, company_id)
);
