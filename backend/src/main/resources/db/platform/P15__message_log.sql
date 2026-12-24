-- SA4-2: platforma xabarlari yuborish jurnali (docs/v2/SA4-reja.md). Har urinish — bitta yozuv: shablon, kanal, kompaniya, qabul qiluvchi
-- (faqat turi va ichki id — telefon, chat id, pochta manzili YOZILMAYDI), holat SENT/FAILED/SKIPPED va sabab.
-- Qoʻshiladigan jurnal: yozuv oʻzgartirilmaydi va oʻchirilmaydi. Avtomatik hodisa (event_key) har kanal va qabul qiluvchiga — koʻpi bilan bir marta.

CREATE TABLE platform.message_log (
    id             BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    template_code  VARCHAR(40)  NOT NULL REFERENCES platform.message_template (code),
    channel        VARCHAR(16)  NOT NULL CHECK (channel IN ('EMAIL', 'SMS', 'TELEGRAM')),
    company_id     BIGINT       REFERENCES platform.company (id),
    recipient_kind VARCHAR(16)  NOT NULL CHECK (recipient_kind IN ('ACCOUNT', 'EMPLOYEE', 'COMPANY')),
    recipient_id   BIGINT,
    status         VARCHAR(16)  NOT NULL CHECK (status IN ('SENT', 'FAILED', 'SKIPPED')),
    reason         VARCHAR(32)  CHECK (reason IN ('NOT_CONNECTED', 'NOT_CONFIGURED', 'NOT_LINKED', 'NO_RECIPIENT', 'SEND_ERROR')),
    test           BOOLEAN      NOT NULL DEFAULT false,
    event_key      VARCHAR(120),
    created_by     BIGINT       REFERENCES platform.account (id),
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    -- yuborilgan — sababsiz; yuborilmagan — sabab majburiy
    CHECK ((status = 'SENT') = (reason IS NULL)),
    -- sinov xabari — platforma xodimiga, hodisasiz; avtomatik — kompaniyaga, hodisa kaliti bilan
    CHECK (NOT test OR (event_key IS NULL AND created_by IS NOT NULL)),
    CHECK (test OR (event_key IS NOT NULL AND company_id IS NOT NULL)),
    CHECK (recipient_kind = 'COMPANY' OR recipient_id IS NOT NULL)
);
CREATE UNIQUE INDEX message_log_event_uq ON platform.message_log (event_key, channel, recipient_kind, recipient_id) NULLS NOT DISTINCT
    WHERE event_key IS NOT NULL;
CREATE INDEX message_log_template_idx ON platform.message_log (template_code, id DESC);
CREATE INDEX message_log_company_idx ON platform.message_log (company_id) WHERE company_id IS NOT NULL;
COMMENT ON TABLE platform.message_log IS 'SA4-2: platforma xabarlari yuborish jurnali (faqat qoʻshiladi; maxfiy maʼlumotsiz)';
COMMENT ON COLUMN platform.message_log.event_key IS 'Avtomatik hodisa kaliti (masalan INVOICE_ISSUED:123) — takroriy hodisa qayta yuborilmaydi';

CREATE TRIGGER message_log_append_only BEFORE UPDATE OR DELETE ON platform.message_log
    FOR EACH ROW EXECUTE FUNCTION platform.billing_append_only();
