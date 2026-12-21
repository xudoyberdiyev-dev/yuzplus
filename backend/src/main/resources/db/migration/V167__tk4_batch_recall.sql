-- TK-4/2 (egasi 21.12.2026 00:10 tasdiqladi): rekolkatsiya hujjati (RQ). Yaratilganda bitta tranzaksiyada: seriya partiyalari
-- sotuvdan bloklanadi (FEFO zahira va mavjudlik soʻrovlari — NOT EXISTS batch_recall_batch.active), faol zahiralar boʻshatiladi
-- (buyurtmaga «Muammo» yoziladi), sotuv zonalaridagi qoldiq Karantinga ZK bilan koʻchiriladi. Yozuvlar oʻchirilmaydi.
CREATE TABLE batch_recall (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    number      VARCHAR(32)   NOT NULL UNIQUE,
    branch_id   BIGINT        NOT NULL REFERENCES branch (id),
    product_id  BIGINT        NOT NULL REFERENCES product (id),
    series      VARCHAR(64)   NOT NULL,
    reason      VARCHAR(500)  NOT NULL CHECK (btrim(reason) <> ''),
    status      VARCHAR(8)    NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'CLOSED')),
    created_by  BIGINT        NOT NULL REFERENCES employee (id),
    created_at  TIMESTAMPTZ   NOT NULL DEFAULT now(),
    closed_by   BIGINT        REFERENCES employee (id),
    closed_at   TIMESTAMPTZ,
    updated_at  TIMESTAMPTZ   NOT NULL DEFAULT now(),
    version     BIGINT        NOT NULL DEFAULT 0,
    CHECK ((status = 'CLOSED') = (closed_at IS NOT NULL AND closed_by IS NOT NULL))
);
CREATE INDEX batch_recall_product_idx ON batch_recall (product_id);

-- Bloklangan partiyalar. active — rekolkatsiya yopilguncha true; bitta partiyada bitta faol rekolkatsiya.
CREATE TABLE batch_recall_batch (
    recall_id  BIGINT   NOT NULL REFERENCES batch_recall (id),
    batch_id   BIGINT   NOT NULL REFERENCES batch (id),
    active     BOOLEAN  NOT NULL DEFAULT true,
    PRIMARY KEY (recall_id, batch_id)
);
CREATE UNIQUE INDEX batch_recall_batch_active_uq ON batch_recall_batch (batch_id) WHERE active;

-- Boʻshatilgan zahiralar (koʻrsatish uchun): qaysi hujjat, qaysi partiyadan qancha.
CREATE TABLE batch_recall_release (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    recall_id    BIGINT       NOT NULL REFERENCES batch_recall (id),
    doc_type     VARCHAR(8)   NOT NULL,
    doc_id       BIGINT       NOT NULL,
    doc_line_id  BIGINT       NOT NULL,
    doc_number   VARCHAR(32)  NOT NULL,
    batch_id     BIGINT       NOT NULL REFERENCES batch (id),
    warehouse_id BIGINT       NOT NULL REFERENCES warehouse (id),
    qty          INT          NOT NULL CHECK (qty > 0)
);
CREATE INDEX batch_recall_release_recall_idx ON batch_recall_release (recall_id);

-- Karantinga koʻchirish hujjatlari (ZK).
CREATE TABLE batch_recall_transfer (
    recall_id         BIGINT  NOT NULL REFERENCES batch_recall (id),
    zone_transfer_id  BIGINT  NOT NULL REFERENCES zone_transfer (id),
    PRIMARY KEY (recall_id, zone_transfer_id)
);

CREATE FUNCTION yuzplus_batch_recall_guard() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'Rekolkatsiya yozuvi oʻchirilmaydi' USING ERRCODE = 'restrict_violation';
    END IF;
    IF OLD.status = 'CLOSED' OR NEW.number <> OLD.number OR NEW.product_id <> OLD.product_id OR NEW.series <> OLD.series
        OR NEW.reason <> OLD.reason OR NEW.created_by <> OLD.created_by OR NEW.created_at <> OLD.created_at
        OR NEW.branch_id <> OLD.branch_id THEN
        RAISE EXCEPTION 'Rekolkatsiya yozuvi oʻzgarmaydi (faqat yopish)' USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER batch_recall_guard BEFORE UPDATE OR DELETE ON batch_recall
    FOR EACH ROW EXECUTE FUNCTION yuzplus_batch_recall_guard();
