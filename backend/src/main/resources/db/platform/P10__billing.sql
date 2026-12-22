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
    UNIQUE (invoice_id, line_no),
    CHECK (amount = qty * unit_price)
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

-- taqsimot: musbat — toʻlovdan hisob-fakturaga; manfiy (reverses_id) — bekor qilingan hisob-fakturadan toʻlovga qaytarish (summa avansga qaytadi)
CREATE TABLE platform.billing_allocation (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    payment_id  BIGINT        NOT NULL REFERENCES platform.billing_payment (id),
    invoice_id  BIGINT        NOT NULL REFERENCES platform.billing_invoice (id),
    amount      NUMERIC(18,2) NOT NULL CHECK (amount <> 0),
    reverses_id BIGINT        UNIQUE REFERENCES platform.billing_allocation (id),
    created_by  BIGINT        REFERENCES platform.account (id),
    created_at  TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CHECK ((reverses_id IS NULL AND amount > 0) OR (reverses_id IS NOT NULL AND amount < 0))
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

-- himoya (asosiy — servisdagi kompaniya qatori qulfi; bu — oxirgi chegara). Toʻlov va hisob-faktura qatorlari qulflanadi —
-- parallel taqsimotlar yigʻindini birga oshira olmaydi (FK ning KEY SHARE qulfi bilan toʻqnashmaydi).
CREATE FUNCTION platform.billing_allocation_check() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    p platform.billing_payment%ROWTYPE;
    i platform.billing_invoice%ROWTYPE;
    o platform.billing_allocation%ROWTYPE;
    cancelled BOOLEAN;
BEGIN
    SELECT * INTO p FROM platform.billing_payment WHERE id = NEW.payment_id FOR NO KEY UPDATE;
    SELECT * INTO i FROM platform.billing_invoice WHERE id = NEW.invoice_id FOR NO KEY UPDATE;
    IF p.id IS NULL OR i.id IS NULL THEN
        RAISE EXCEPTION 'billing_allocation: toʻlov yoki hisob-faktura topilmadi';
    END IF;
    IF p.company_id <> i.company_id THEN
        RAISE EXCEPTION 'billing_allocation: toʻlov va hisob-faktura turli kompaniyaniki';
    END IF;
    cancelled := EXISTS (SELECT 1 FROM platform.billing_invoice_cancel c WHERE c.invoice_id = NEW.invoice_id);
    IF NEW.reverses_id IS NULL THEN
        IF cancelled THEN
            RAISE EXCEPTION 'billing_allocation: hisob-faktura bekor qilingan';
        END IF;
        IF (SELECT coalesce(sum(amount), 0) FROM platform.billing_allocation WHERE payment_id = NEW.payment_id) + NEW.amount > p.amount THEN
            RAISE EXCEPTION 'billing_allocation: toʻlov summasidan oshdi';
        END IF;
        IF (SELECT coalesce(sum(amount), 0) FROM platform.billing_allocation WHERE invoice_id = NEW.invoice_id) + NEW.amount > i.amount THEN
            RAISE EXCEPTION 'billing_allocation: hisob-faktura summasidan oshdi';
        END IF;
    ELSE
        SELECT * INTO o FROM platform.billing_allocation WHERE id = NEW.reverses_id;
        IF o.id IS NULL OR o.reverses_id IS NOT NULL OR o.payment_id <> NEW.payment_id OR o.invoice_id <> NEW.invoice_id
                OR o.amount <> -NEW.amount THEN
            RAISE EXCEPTION 'billing_allocation: qaytarish asl taqsimotga mos emas';
        END IF;
        IF NOT cancelled THEN
            RAISE EXCEPTION 'billing_allocation: faqat bekor qilingan hisob-faktura taqsimoti qaytariladi';
        END IF;
    END IF;
    RETURN NEW;
END
$$;
CREATE TRIGGER billing_allocation_check BEFORE INSERT ON platform.billing_allocation
    FOR EACH ROW EXECUTE FUNCTION platform.billing_allocation_check();

-- bekor qilingan hisob-faktura tranzaksiya oxirida toʻliq qaytarilgan boʻladi (taqsimot yigʻindisi 0): avval bekor qilish yozuvi, soʻng qaytarishlar
CREATE FUNCTION platform.billing_cancel_settled() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF (SELECT coalesce(sum(amount), 0) FROM platform.billing_allocation WHERE invoice_id = NEW.invoice_id) <> 0 THEN
        RAISE EXCEPTION 'billing_invoice_cancel: bekor qilingan hisob-faktura taqsimoti qaytarilmagan';
    END IF;
    RETURN NULL;
END
$$;
CREATE CONSTRAINT TRIGGER billing_cancel_settled AFTER INSERT ON platform.billing_invoice_cancel
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION platform.billing_cancel_settled();

-- hisob-faktura summasi = qatorlar yigʻindisi (tranzaksiya oxirida: hisob-faktura, soʻng qatorlari yoziladi)
CREATE FUNCTION platform.billing_invoice_total_check() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    inv_id BIGINT;
BEGIN
    IF TG_TABLE_NAME = 'billing_invoice' THEN
        inv_id := NEW.id;
    ELSE
        inv_id := NEW.invoice_id;
    END IF;
    IF (SELECT amount FROM platform.billing_invoice WHERE id = inv_id)
            <> (SELECT coalesce(sum(amount), 0) FROM platform.billing_invoice_line WHERE invoice_id = inv_id) THEN
        RAISE EXCEPTION 'billing_invoice: summa qatorlar yigʻindisiga teng emas';
    END IF;
    RETURN NULL;
END
$$;
CREATE CONSTRAINT TRIGGER billing_invoice_total AFTER INSERT ON platform.billing_invoice
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION platform.billing_invoice_total_check();
CREATE CONSTRAINT TRIGGER billing_invoice_line_total AFTER INSERT ON platform.billing_invoice_line
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION platform.billing_invoice_total_check();

-- jurnal yozuvi hujjatga mos: kompaniya — hisob-faktura/toʻlov kompaniyasi, summa — hujjat summasi (ishorasi bilan)
CREATE FUNCTION platform.billing_ledger_check() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    doc_company BIGINT;
    doc_amount  NUMERIC(18,2);
BEGIN
    IF NEW.kind = 'PAYMENT' THEN
        SELECT company_id, -amount INTO doc_company, doc_amount FROM platform.billing_payment WHERE id = NEW.payment_id;
    ELSE
        SELECT company_id, CASE WHEN NEW.kind = 'INVOICE' THEN amount ELSE -amount END INTO doc_company, doc_amount
        FROM platform.billing_invoice WHERE id = NEW.invoice_id;
        IF NEW.kind = 'INVOICE_CANCEL' AND NOT EXISTS (SELECT 1 FROM platform.billing_invoice_cancel c WHERE c.invoice_id = NEW.invoice_id) THEN
            RAISE EXCEPTION 'billing_ledger: hisob-faktura bekor qilinmagan';
        END IF;
    END IF;
    IF doc_company IS DISTINCT FROM NEW.company_id THEN
        RAISE EXCEPTION 'billing_ledger: kompaniya hujjat kompaniyasiga mos emas';
    END IF;
    IF doc_amount <> NEW.amount THEN
        RAISE EXCEPTION 'billing_ledger: summa hujjat summasiga mos emas';
    END IF;
    RETURN NEW;
END
$$;
CREATE TRIGGER billing_ledger_check BEFORE INSERT ON platform.billing_ledger
    FOR EACH ROW EXECUTE FUNCTION platform.billing_ledger_check();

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
