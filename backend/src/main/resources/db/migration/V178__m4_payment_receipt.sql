-- V2-M4-8: mijozdan toʻlov (MT) chek skrinshoti / bank toʻlov hujjati — dalil sifatida.
-- Faqat qoʻshiladi; oʻzgartirish taqiqlangan; oʻchirish — faqat MT qoralama (DRAFT) holatida.
CREATE TABLE customer_payment_receipt (
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    payment_id    BIGINT        NOT NULL REFERENCES customer_payment (id),
    content_type  VARCHAR(40)   NOT NULL CHECK (content_type IN ('image/jpeg', 'image/png', 'image/webp', 'application/pdf')),
    size_bytes    INTEGER       NOT NULL CHECK (size_bytes > 0 AND size_bytes <= 5242880),
    data          BYTEA         NOT NULL,
    created_by    BIGINT        NOT NULL REFERENCES employee (id),
    created_at    TIMESTAMPTZ   NOT NULL DEFAULT now()
);
CREATE INDEX customer_payment_receipt_idx ON customer_payment_receipt (payment_id);

CREATE FUNCTION yuzplus_payment_receipt_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'UPDATE' THEN
        RAISE EXCEPTION 'customer_payment_receipt: oʻzgartirib boʻlmaydi';
    END IF;
    IF TG_OP = 'DELETE' THEN
        IF (SELECT status FROM customer_payment WHERE id = OLD.payment_id) <> 'DRAFT' THEN
            RAISE EXCEPTION 'customer_payment_receipt: faqat qoralama MT da oʻchiriladi';
        END IF;
        RETURN OLD;
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER customer_payment_receipt_guard
    BEFORE UPDATE OR DELETE ON customer_payment_receipt
    FOR EACH ROW EXECUTE FUNCTION yuzplus_payment_receipt_guard();
