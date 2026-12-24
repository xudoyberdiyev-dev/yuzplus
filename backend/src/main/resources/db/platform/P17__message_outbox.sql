-- SA4-2 (kichik): avtomatik platforma xabarlari navbati. Hodisa (hisob-faktura yaratildi, kompaniya toʻxtatildi …) billing tranzaksiyasi bilan
-- birga yoziladi; fon oqimi yuborgach (jurnal yozuvi bilan bitta tranzaksiyada) qator oʻchiriladi. Xotiradagi navbat toʻlsa, dastur toʻxtasa
-- yoki yuborish xato bilan tugasa — qator qoladi va keyinroq qayta yuboriladi. Takror yuborishdan message_log (event_key) himoya qiladi.
-- Maxfiy maʼlumot yoʻq: vals — shablon oʻzgaruvchilari (raqam, summa, sana).

CREATE TABLE platform.message_outbox (
    event_key       VARCHAR(120) PRIMARY KEY,
    template_code   VARCHAR(40)  NOT NULL,
    company_id      BIGINT       NOT NULL,
    vals            JSONB        NOT NULL DEFAULT '{}'::jsonb,
    attempts        INT          NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX message_outbox_due_idx ON platform.message_outbox (next_attempt_at);
COMMENT ON TABLE platform.message_outbox IS 'SA4-2: yuborilishi kutilayotgan avtomatik xabarlar (yuborilgach oʻchiriladi)';
