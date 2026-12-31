-- V2-M4-1 (egasi 21.12.2026 00:10, NAVBAT 2): bekatda qarzga berilgan summa — mijoz tasdigʻi holati.
-- Haydovchi bekatni yopganda qarz qolsa yoziladi: mijoz imzosi bor — CONFIRMED (dalil SIGNATURE), faqat rasm — UNCONFIRMED (PHOTO).
-- Tasdiqlanmagan qarzni Filial rahbari / Direktor koʻrib chiqadi: mijoz tasdiqladi (CONFIRMED, MANAGER) yoki
-- «mijoz haydovchiga toʻladim dedi» (CUSTOMER_CLAIMS_PAID — haydovchi javobgarligi). Qaror bir marta; yozuv oʻchirilmaydi.
-- Qarz (PartyLedger) bu yerda oʻzgarmaydi — bu dalil va javobgarlik qatlami.
CREATE TABLE debt_confirmation (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    branch_id   BIGINT        NOT NULL REFERENCES branch (id),
    stop_id     BIGINT        NOT NULL UNIQUE REFERENCES trip_stop (id),
    trip_id     BIGINT        NOT NULL REFERENCES trip (id),
    order_id    BIGINT        NOT NULL REFERENCES sales_order (id),
    customer_id BIGINT        NOT NULL REFERENCES counterparty (id),
    driver_id   BIGINT        NOT NULL REFERENCES employee (id),
    amount      NUMERIC(18, 2) NOT NULL CHECK (amount > 0),
    status      VARCHAR(24)   NOT NULL CHECK (status IN ('CONFIRMED', 'UNCONFIRMED', 'CUSTOMER_CLAIMS_PAID')),
    evidence    VARCHAR(16)   NOT NULL CHECK (evidence IN ('SIGNATURE', 'PHOTO', 'MANAGER')),
    note        VARCHAR(300)  CHECK (note IS NULL OR btrim(note) <> ''),
    created_at  TIMESTAMPTZ   NOT NULL DEFAULT now(),
    decided_by  BIGINT        REFERENCES employee (id),
    decided_at  TIMESTAMPTZ,
    CHECK ((decided_at IS NULL) = (decided_by IS NULL)),
    CHECK (status <> 'CUSTOMER_CLAIMS_PAID' OR (decided_at IS NOT NULL AND note IS NOT NULL))
);
CREATE INDEX debt_confirmation_status_idx ON debt_confirmation (branch_id, status, created_at);
CREATE INDEX debt_confirmation_driver_idx ON debt_confirmation (driver_id, status);

-- Faqat bitta oʻtish: UNCONFIRMED → CONFIRMED (MANAGER) | CUSTOMER_CLAIMS_PAID; boshqa ustunlar oʻzgarmaydi; oʻchirish yoʻq.
CREATE FUNCTION yuzplus_debt_confirmation_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'debt_confirmation: oʻchirilmaydi' USING ERRCODE = 'check_violation';
    END IF;
    IF OLD.status <> 'UNCONFIRMED' OR NEW.status = 'UNCONFIRMED'
       OR (NEW.status = 'CONFIRMED' AND NEW.evidence <> 'MANAGER')
       OR NEW.branch_id <> OLD.branch_id OR NEW.stop_id <> OLD.stop_id OR NEW.trip_id <> OLD.trip_id OR NEW.order_id <> OLD.order_id
       OR NEW.customer_id <> OLD.customer_id OR NEW.driver_id <> OLD.driver_id OR NEW.amount <> OLD.amount
       OR NEW.created_at <> OLD.created_at OR NEW.decided_at IS NULL THEN
        RAISE EXCEPTION 'debt_confirmation: qaror bir marta, yozuv oʻzgartirilmaydi' USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER debt_confirmation_guard BEFORE UPDATE OR DELETE ON debt_confirmation
    FOR EACH ROW EXECUTE FUNCTION yuzplus_debt_confirmation_guard();
