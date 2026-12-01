-- HD (egasi 01.12.2026): haydovchi ilovasi yakuni.
-- HD1: yuklashda farq bo'lsa — haqiqiy joylar soni va sabab (belgilangan bo'lsa).
ALTER TABLE trip_stop
    ADD COLUMN loaded_places INTEGER CHECK (loaded_places IS NULL OR loaded_places >= 0),
    ADD COLUMN load_note     VARCHAR(300),
    ADD CONSTRAINT trip_stop_load_note_chk CHECK (loaded_places IS NULL OR load_note IS NOT NULL);

-- HD5: online to'lov chek rasmi (ixtiyoriy)
ALTER TABLE delivery_photo DROP CONSTRAINT delivery_photo_kind_check;
ALTER TABLE delivery_photo ADD CONSTRAINT delivery_photo_kind_check CHECK (kind IN ('PHOTO', 'SIGNATURE', 'RECEIPT'));

-- HD5: bekatda online to'lov (karta, Click, Payme, bank). Qarz FAQAT Kassir/Hisobchi tasdig'idan keyin (MT) kamayadi;
-- rad etilsa — summa mijoz qarzida qoladi. Bitta bekatga bitta yozuv.
CREATE TABLE trip_online_payment (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    stop_id      BIGINT        NOT NULL UNIQUE REFERENCES trip_stop (id),
    trip_id      BIGINT        NOT NULL REFERENCES trip (id),
    branch_id    BIGINT        NOT NULL REFERENCES branch (id),
    customer_id  BIGINT        NOT NULL REFERENCES counterparty (id),
    amount       NUMERIC(18,2) NOT NULL CHECK (amount > 0),
    method       VARCHAR(10)   NOT NULL CHECK (method IN ('CARD', 'CLICK', 'PAYME', 'BANK')),
    status       VARCHAR(10)   NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'CONFIRMED', 'REJECTED')),
    payment_id   BIGINT,
    created_by   BIGINT        NOT NULL REFERENCES employee (id),
    created_at   TIMESTAMPTZ   NOT NULL DEFAULT now(),
    decided_by   BIGINT        REFERENCES employee (id),
    decided_at   TIMESTAMPTZ,
    reason       VARCHAR(300),
    CONSTRAINT trip_online_payment_decision_chk CHECK ((status = 'PENDING') = (decided_at IS NULL)
        AND (status <> 'CONFIRMED' OR payment_id IS NOT NULL)
        AND (status <> 'REJECTED' OR reason IS NOT NULL))
);
CREATE INDEX trip_online_payment_pending_idx ON trip_online_payment (branch_id) WHERE status = 'PENDING';

-- Qaror bir marta: tasdiqlangan/rad etilgan yozuv o'zgarmaydi, o'chirilmaydi
CREATE FUNCTION yuzplus_online_payment_final() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    IF TG_OP = 'DELETE' OR OLD.status <> 'PENDING' OR NEW.amount <> OLD.amount OR NEW.stop_id <> OLD.stop_id
        OR NEW.customer_id <> OLD.customer_id OR NEW.method <> OLD.method THEN
        RAISE EXCEPTION 'Online toʻlov yozuvi oʻzgartirilmaydi' USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER trip_online_payment_final BEFORE UPDATE OR DELETE ON trip_online_payment
    FOR EACH ROW EXECUTE FUNCTION yuzplus_online_payment_final();

-- HD4: «Toʻliq qarzga» naqd buyurtmada — menejer ruxsati (soʻrov → tasdiq/rad)
CREATE TABLE trip_debt_request (
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    stop_id       BIGINT        NOT NULL REFERENCES trip_stop (id),
    trip_id       BIGINT        NOT NULL REFERENCES trip (id),
    branch_id     BIGINT        NOT NULL REFERENCES branch (id),
    status        VARCHAR(10)   NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED')),
    note          VARCHAR(300),
    requested_by  BIGINT        NOT NULL REFERENCES employee (id),
    requested_at  TIMESTAMPTZ   NOT NULL DEFAULT now(),
    decided_by    BIGINT        REFERENCES employee (id),
    decided_at    TIMESTAMPTZ,
    reason        VARCHAR(300),
    CONSTRAINT trip_debt_request_decision_chk CHECK ((status = 'PENDING') = (decided_at IS NULL)
        AND (status <> 'REJECTED' OR reason IS NOT NULL))
);
-- Bekatda bir vaqtda bitta ochiq yoki tasdiqlangan so'rov
CREATE UNIQUE INDEX trip_debt_request_open_uq ON trip_debt_request (stop_id) WHERE status IN ('PENDING', 'APPROVED');
CREATE INDEX trip_debt_request_pending_idx ON trip_debt_request (branch_id) WHERE status = 'PENDING';
