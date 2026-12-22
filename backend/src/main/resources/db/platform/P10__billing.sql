-- SA3-1: billing — hisob-faktura (HF-YYYY-NNNN), qoʻlda toʻlov, taqsimot, kompaniya balansi (docs/v2/SA3-reja.md).
-- Hammasi qoʻshiladigan jurnal: yozuv oʻzgartirilmaydi va oʻchirilmaydi (bekor qilish — alohida yozuv). Pul — NUMERIC(18,2).

CREATE FUNCTION platform.billing_append_only() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% faqat qoʻshiladi (oʻzgartirish va oʻchirish taqiqlangan)', TG_TABLE_NAME;
END
$$;

-- yil boʻyicha raqam hisoblagichi: INSERT … ON CONFLICT DO UPDATE … RETURNING — parallel holatda ham takrorlanmaydi
CREATE TABLE platform.billing_number (
    year SMALLINT PRIMARY KEY CHECK (year BETWEEN 2000 AND 9999),
    last INTEGER  NOT NULL CHECK (last > 0)
);

CREATE TABLE platform.billing_invoice (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    number       VARCHAR(16)   NOT NULL UNIQUE CHECK (number ~ '^HF-[0-9]{4}-[0-9]{4,6}$'),
    company_id   BIGINT        NOT NULL REFERENCES platform.company (id),
    tariff_id    BIGINT        NOT NULL REFERENCES platform.tariff (id),
    period_start DATE          NOT NULL,
    period_end   DATE          NOT NULL,
    due_date     DATE          NOT NULL,
    amount       NUMERIC(18,2) NOT NULL CHECK (amount > 0),
    note         VARCHAR(500),
    created_by   BIGINT        REFERENCES platform.account (id),
    created_at   TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CHECK (period_end >= period_start)
);
CREATE INDEX billing_invoice_company_idx ON platform.billing_invoice (company_id, due_date);
COMMENT ON TABLE platform.billing_invoice IS 'SA3-1: hisob-faktura; holat (toʻlangan/qisman/muddati oʻtgan/bekor) — taqsimot va bekor qilishdan hisoblanadi';

CREATE TABLE platform.billing_invoice_line (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    invoice_id BIGINT        NOT NULL REFERENCES platform.billing_invoice (id),
    line_no    SMALLINT      NOT NULL CHECK (line_no > 0),
    kind       VARCHAR(16)   NOT NULL CHECK (kind IN ('TARIFF', 'EXTRA_BRANCH', 'EXTRA_USER')),
    qty        INTEGER       NOT NULL CHECK (qty > 0),
    unit_price NUMERIC(18,2) NOT NULL CHECK (unit_price >= 0),
    amount     NUMERIC(18,2) NOT NULL CHECK (amount >= 0),
    UNIQUE (invoice_id, line_no)
);

CREATE TABLE platform.billing_invoice_cancel (
    invoice_id BIGINT       PRIMARY KEY REFERENCES platform.billing_invoice (id),
    reason     VARCHAR(500) NOT NULL CHECK (btrim(reason) <> ''),
    created_by BIGINT       REFERENCES platform.account (id),
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE platform.billing_payment (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    company_id BIGINT        NOT NULL REFERENCES platform.company (id),
    amount     NUMERIC(18,2) NOT NULL CHECK (amount > 0),
    method     VARCHAR(16)   NOT NULL CHECK (method IN ('BANK', 'CASH', 'CLICK', 'PAYME', 'UZUM')),
    source     VARCHAR(16)   NOT NULL DEFAULT 'MANUAL' CHECK (source IN ('MANUAL')),
    paid_on    DATE          NOT NULL,
    reference  VARCHAR(64),
    note       VARCHAR(500),
    created_by BIGINT        REFERENCES platform.account (id),
    created_at TIMESTAMPTZ   NOT NULL DEFAULT now()
);
CREATE INDEX billing_payment_company_idx ON platform.billing_payment (company_id, paid_on);
COMMENT ON COLUMN platform.billing_payment.source IS 'SA3-1: faqat qoʻlda; Click/Payme/Uzum avtomatik — shartnomadan keyin';

CREATE TABLE platform.billing_allocation (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    payment_id BIGINT        NOT NULL REFERENCES platform.billing_payment (id),
    invoice_id BIGINT        NOT NULL REFERENCES platform.billing_invoice (id),
    amount     NUMERIC(18,2) NOT NULL CHECK (amount > 0),
    created_by BIGINT        REFERENCES platform.account (id),
    created_at TIMESTAMPTZ   NOT NULL DEFAULT now()
);
CREATE INDEX billing_allocation_payment_idx ON platform.billing_allocation (payment_id);
CREATE INDEX billing_allocation_invoice_idx ON platform.billing_allocation (invoice_id);

-- kompaniya balansi jurnali: + hisob-faktura, − bekor qilish, − toʻlov. Balans > 0 — qarz, < 0 — avans.
CREATE TABLE platform.billing_ledger (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    company_id BIGINT        NOT NULL REFERENCES platform.company (id),
    kind       VARCHAR(16)   NOT NULL CHECK (kind IN ('INVOICE', 'INVOICE_CANCEL', 'PAYMENT')),
    invoice_id BIGINT        REFERENCES platform.billing_invoice (id),
    payment_id BIGINT        REFERENCES platform.billing_payment (id),
    amount     NUMERIC(18,2) NOT NULL CHECK (amount <> 0),
    created_at TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CHECK ((kind = 'INVOICE' AND amount > 0 AND invoice_id IS NOT NULL AND payment_id IS NULL)
        OR (kind = 'INVOICE_CANCEL' AND amount < 0 AND invoice_id IS NOT NULL AND payment_id IS NULL)
        OR (kind = 'PAYMENT' AND amount < 0 AND payment_id IS NOT NULL AND invoice_id IS NULL))
);
CREATE INDEX billing_ledger_company_idx ON platform.billing_ledger (company_id);
CREATE UNIQUE INDEX billing_ledger_once_idx ON platform.billing_ledger (kind, coalesce(invoice_id, 0), coalesce(payment_id, 0));

-- himoya: taqsimot toʻlov va hisob-faktura summasidan oshmaydi, bekor qilingan hisob-fakturaga taqsimlanmaydi,
-- toʻlov va hisob-faktura bitta kompaniyaniki (asosiy himoya — servisdagi kompaniya qatori qulfi; bu — oxirgi chegara)
CREATE FUNCTION platform.billing_allocation_check() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    p platform.billing_payment%ROWTYPE;
    i platform.billing_invoice%ROWTYPE;
BEGIN
    SELECT * INTO p FROM platform.billing_payment WHERE id = NEW.payment_id;
    SELECT * INTO i FROM platform.billing_invoice WHERE id = NEW.invoice_id;
    IF p.company_id <> i.company_id THEN
        RAISE EXCEPTION 'billing_allocation: toʻlov va hisob-faktura turli kompaniyaniki';
    END IF;
    IF EXISTS (SELECT 1 FROM platform.billing_invoice_cancel c WHERE c.invoice_id = NEW.invoice_id) THEN
        RAISE EXCEPTION 'billing_allocation: hisob-faktura bekor qilingan';
    END IF;
    IF (SELECT coalesce(sum(amount), 0) FROM platform.billing_allocation WHERE payment_id = NEW.payment_id) + NEW.amount > p.amount THEN
        RAISE EXCEPTION 'billing_allocation: toʻlov summasidan oshdi';
    END IF;
    IF (SELECT coalesce(sum(amount), 0) FROM platform.billing_allocation WHERE invoice_id = NEW.invoice_id) + NEW.amount > i.amount THEN
        RAISE EXCEPTION 'billing_allocation: hisob-faktura summasidan oshdi';
    END IF;
    RETURN NEW;
END
$$;
CREATE TRIGGER billing_allocation_check BEFORE INSERT ON platform.billing_allocation
    FOR EACH ROW EXECUTE FUNCTION platform.billing_allocation_check();

CREATE FUNCTION platform.billing_cancel_check() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF EXISTS (SELECT 1 FROM platform.billing_allocation a WHERE a.invoice_id = NEW.invoice_id) THEN
        RAISE EXCEPTION 'billing_invoice_cancel: hisob-fakturaga toʻlov taqsimlangan';
    END IF;
    RETURN NEW;
END
$$;
CREATE TRIGGER billing_cancel_check BEFORE INSERT ON platform.billing_invoice_cancel
    FOR EACH ROW EXECUTE FUNCTION platform.billing_cancel_check();

CREATE TRIGGER billing_invoice_append_only BEFORE UPDATE OR DELETE ON platform.billing_invoice
    FOR EACH ROW EXECUTE FUNCTION platform.billing_append_only();
CREATE TRIGGER billing_invoice_line_append_only BEFORE UPDATE OR DELETE ON platform.billing_invoice_line
    FOR EACH ROW EXECUTE FUNCTION platform.billing_append_only();
CREATE TRIGGER billing_invoice_cancel_append_only BEFORE UPDATE OR DELETE ON platform.billing_invoice_cancel
    FOR EACH ROW EXECUTE FUNCTION platform.billing_append_only();
CREATE TRIGGER billing_payment_append_only BEFORE UPDATE OR DELETE ON platform.billing_payment
    FOR EACH ROW EXECUTE FUNCTION platform.billing_append_only();
CREATE TRIGGER billing_allocation_append_only BEFORE UPDATE OR DELETE ON platform.billing_allocation
    FOR EACH ROW EXECUTE FUNCTION platform.billing_append_only();
CREATE TRIGGER billing_ledger_append_only BEFORE UPDATE OR DELETE ON platform.billing_ledger
    FOR EACH ROW EXECUTE FUNCTION platform.billing_append_only();
