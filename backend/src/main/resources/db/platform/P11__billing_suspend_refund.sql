-- SA3-2: avto-toʻxtatish yozuvi va toʻlovni qaytarish (docs/v2/SA3-reja.md).
-- Bitta hisob-faktura uchun avto-toʻxtatish — koʻpi bilan bir marta (UNIQUE): vazifa ikki marta (yoki ikki nusxada) ishlasa ham bitta yozuv
-- va bitta audit; egasi/buxgalter qarz toʻlanmasdan qoʻlda qayta yoqsa — shu hisob-faktura uchun qayta toʻxtatilmaydi (keyingisi uchun — ha).
-- Qoʻshiladigan jurnal: yozuv oʻzgartirilmaydi va oʻchirilmaydi.

CREATE TABLE platform.billing_auto_suspend (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    company_id BIGINT        NOT NULL REFERENCES platform.company (id),
    invoice_id BIGINT        NOT NULL UNIQUE REFERENCES platform.billing_invoice (id),
    due_date   DATE          NOT NULL,
    debt       NUMERIC(18,2) NOT NULL CHECK (debt > 0),
    run_on     DATE          NOT NULL CHECK (run_on >= due_date + 14),
    created_at TIMESTAMPTZ   NOT NULL DEFAULT now()
);
CREATE INDEX billing_auto_suspend_company_idx ON platform.billing_auto_suspend (company_id);
COMMENT ON TABLE platform.billing_auto_suspend IS 'SA3-2: muddatdan 14 kun oʻtgan hisob-faktura sababli avto-toʻxtatish (bir hisob-faktura — bir marta)';

-- yozuv hisob-faktura kompaniyasiga tegishli boʻlsin
CREATE FUNCTION platform.billing_auto_suspend_check() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM platform.billing_invoice i WHERE i.id = NEW.invoice_id AND i.company_id = NEW.company_id
                   AND i.due_date = NEW.due_date) THEN
        RAISE EXCEPTION 'billing_auto_suspend: hisob-faktura % kompaniya % ga tegishli emas yoki muddat mos emas', NEW.invoice_id, NEW.company_id;
    END IF;
    RETURN NEW;
END
$$;
CREATE TRIGGER billing_auto_suspend_check BEFORE INSERT ON platform.billing_auto_suspend
    FOR EACH ROW EXECUTE FUNCTION platform.billing_auto_suspend_check();
CREATE TRIGGER billing_auto_suspend_append_only BEFORE UPDATE OR DELETE ON platform.billing_auto_suspend
    FOR EACH ROW EXECUTE FUNCTION platform.billing_append_only();

-- ===== SA3-2: toʻlovni qaytarish =====
-- Qaytarish — alohida yozuv (sabab majburiy); jurnalga «+» (pul kompaniyaga qaytdi — balans oshadi). Toʻlovning taqsimlanmagan qismi yetmasa,
-- uning taqsimotlari teskari yozuv bilan qaytariladi (billing_allocation.refund_id) va qolgani shu tranzaksiyada qayta taqsimlanadi.
CREATE TABLE platform.billing_refund (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    payment_id  BIGINT        NOT NULL REFERENCES platform.billing_payment (id),
    company_id  BIGINT        NOT NULL REFERENCES platform.company (id),
    amount      NUMERIC(18,2) NOT NULL CHECK (amount > 0),
    refunded_on DATE          NOT NULL,
    reason      VARCHAR(500)  NOT NULL CHECK (btrim(reason) <> ''),
    created_by  BIGINT        REFERENCES platform.account (id),
    created_at  TIMESTAMPTZ   NOT NULL DEFAULT now()
);
CREATE INDEX billing_refund_payment_idx ON platform.billing_refund (payment_id);
CREATE INDEX billing_refund_company_idx ON platform.billing_refund (company_id);
COMMENT ON TABLE platform.billing_refund IS 'SA3-2: toʻlovni qaytarish (qisman yoki toʻliq); toʻlov oʻzgarmaydi';
CREATE TRIGGER billing_refund_append_only BEFORE UPDATE OR DELETE ON platform.billing_refund
    FOR EACH ROW EXECUTE FUNCTION platform.billing_append_only();

-- qaytarish: kompaniya — toʻlov kompaniyasi; qaytarilganlar yigʻindisi toʻlovdan oshmaydi (toʻlov qatori qulflanadi)
CREATE FUNCTION platform.billing_refund_check() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    p platform.billing_payment%ROWTYPE;
BEGIN
    SELECT * INTO p FROM platform.billing_payment WHERE id = NEW.payment_id FOR NO KEY UPDATE;
    IF p.id IS NULL OR p.company_id <> NEW.company_id THEN
        RAISE EXCEPTION 'billing_refund: toʻlov topilmadi yoki boshqa kompaniyaniki';
    END IF;
    IF (SELECT coalesce(sum(amount), 0) FROM platform.billing_refund WHERE payment_id = NEW.payment_id) + NEW.amount > p.amount THEN
        RAISE EXCEPTION 'billing_refund: toʻlov summasidan oshdi';
    END IF;
    RETURN NEW;
END
$$;
CREATE TRIGGER billing_refund_check BEFORE INSERT ON platform.billing_refund
    FOR EACH ROW EXECUTE FUNCTION platform.billing_refund_check();

-- tranzaksiya oxirida: toʻlov taqsimoti + qaytarilgani ≤ toʻlov summasi (avval qaytarish yozuvi, soʻng teskari taqsimotlar)
CREATE FUNCTION platform.billing_refund_settled() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF (SELECT coalesce(sum(amount), 0) FROM platform.billing_allocation WHERE payment_id = NEW.payment_id)
            + (SELECT coalesce(sum(amount), 0) FROM platform.billing_refund WHERE payment_id = NEW.payment_id)
            > (SELECT amount FROM platform.billing_payment WHERE id = NEW.payment_id) THEN
        RAISE EXCEPTION 'billing_refund: qaytarilgan summa taqsimotdan boʻshatilmagan';
    END IF;
    RETURN NULL;
END
$$;
CREATE CONSTRAINT TRIGGER billing_refund_settled AFTER INSERT ON platform.billing_refund
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION platform.billing_refund_settled();

-- taqsimot: teskari yozuv — bekor qilingan hisob-fakturaga YOKI shu toʻlovning qaytarilishiga (refund_id) bogʻlangan
ALTER TABLE platform.billing_allocation ADD COLUMN refund_id BIGINT REFERENCES platform.billing_refund (id);
ALTER TABLE platform.billing_allocation ADD CONSTRAINT billing_allocation_refund_check CHECK (refund_id IS NULL OR reverses_id IS NOT NULL);

CREATE OR REPLACE FUNCTION platform.billing_allocation_check() RETURNS trigger LANGUAGE plpgsql AS $$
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
        IF (SELECT coalesce(sum(amount), 0) FROM platform.billing_allocation WHERE payment_id = NEW.payment_id)
                + (SELECT coalesce(sum(amount), 0) FROM platform.billing_refund WHERE payment_id = NEW.payment_id)
                + NEW.amount > p.amount THEN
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
        IF NEW.refund_id IS NOT NULL THEN
            IF NOT EXISTS (SELECT 1 FROM platform.billing_refund r WHERE r.id = NEW.refund_id AND r.payment_id = NEW.payment_id) THEN
                RAISE EXCEPTION 'billing_allocation: qaytarish yozuvi shu toʻlovniki emas';
            END IF;
        ELSIF NOT cancelled THEN
            RAISE EXCEPTION 'billing_allocation: faqat bekor qilingan hisob-faktura taqsimoti qaytariladi';
        END IF;
    END IF;
    RETURN NEW;
END
$$;

-- jurnal: «REFUND» — «+» qaytarilgan summa (payment_id — qaysi toʻlov, refund_id — qaytarish yozuvi)
ALTER TABLE platform.billing_ledger ADD COLUMN refund_id BIGINT REFERENCES platform.billing_refund (id);
ALTER TABLE platform.billing_ledger DROP CONSTRAINT billing_ledger_kind_check;
ALTER TABLE platform.billing_ledger ADD CONSTRAINT billing_ledger_kind_check CHECK (kind IN ('INVOICE', 'INVOICE_CANCEL', 'PAYMENT', 'REFUND'));
ALTER TABLE platform.billing_ledger DROP CONSTRAINT billing_ledger_check;
ALTER TABLE platform.billing_ledger ADD CONSTRAINT billing_ledger_check CHECK (
       (kind = 'INVOICE' AND amount > 0 AND invoice_id IS NOT NULL AND payment_id IS NULL AND refund_id IS NULL)
    OR (kind = 'INVOICE_CANCEL' AND amount < 0 AND invoice_id IS NOT NULL AND payment_id IS NULL AND refund_id IS NULL)
    OR (kind = 'PAYMENT' AND amount < 0 AND payment_id IS NOT NULL AND invoice_id IS NULL AND refund_id IS NULL)
    OR (kind = 'REFUND' AND amount > 0 AND refund_id IS NOT NULL AND payment_id IS NOT NULL AND invoice_id IS NULL));
DROP INDEX platform.billing_ledger_once_idx;
CREATE UNIQUE INDEX billing_ledger_once_idx ON platform.billing_ledger (kind, coalesce(invoice_id, 0), coalesce(payment_id, 0), coalesce(refund_id, 0));

CREATE OR REPLACE FUNCTION platform.billing_ledger_check() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    doc_company BIGINT;
    doc_amount  NUMERIC(18,2);
BEGIN
    IF NEW.kind = 'PAYMENT' THEN
        SELECT company_id, -amount INTO doc_company, doc_amount FROM platform.billing_payment WHERE id = NEW.payment_id;
    ELSIF NEW.kind = 'REFUND' THEN
        SELECT company_id, amount INTO doc_company, doc_amount FROM platform.billing_refund
        WHERE id = NEW.refund_id AND payment_id = NEW.payment_id;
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
    IF doc_amount IS DISTINCT FROM NEW.amount THEN
        RAISE EXCEPTION 'billing_ledger: summa hujjat summasiga mos emas';
    END IF;
    RETURN NEW;
END
$$;

-- ===== SA3-2 tekshiruv tuzatishlari =====
-- Avtomatik chiqarilgan hisob-faktura belgisi: avto-faktura faqat kamida bitta qoʻlda (auto = false) chiqarilgan kompaniyaga.
-- (Ustun qoʻshish triggerlarni ishga tushirmaydi; mavjud hisob-fakturalar — qoʻlda.)
ALTER TABLE platform.billing_invoice ADD COLUMN auto BOOLEAN NOT NULL DEFAULT false;
COMMENT ON COLUMN platform.billing_invoice.auto IS 'SA3-2: oylik avtomatik chiqarilgan (BillingAutoInvoices); false — xodim qoʻlda';

-- Avto-toʻxtatish imtiyozi: shu sanadan oldin avtomatik toʻxtatilmaydi. Qoʻlda qayta yoqilganda (SUSPENDED → ACTIVE) va toʻlovni qaytarish
-- toʻlangan hisob-fakturani qayta ochganda — bugun + 14 kun (Qoidalar: toʻxtatishgacha 14 kun ogohlantirish muddati).
ALTER TABLE platform.company ADD COLUMN billing_suspend_not_before DATE;
COMMENT ON COLUMN platform.company.billing_suspend_not_before IS
    'SA3-2: avto-toʻxtatish shu sanadan oldin emas (qayta yoqish / qaytarish imtiyozi — bugun + 14 kun)';
