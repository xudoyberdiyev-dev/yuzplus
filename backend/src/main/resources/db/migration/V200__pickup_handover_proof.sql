-- OLIB-RASM (egasi 25.12.2026 12:23): «Oʻzi olib ketadi» buyurtmasini mijozga topshirish isboti — kim olib ketdi, telefoni,
-- topshirish rasmlari (kamida 1) va ixtiyoriy imzo. Faqat «Yangi imkoniyatlar» kaliti yoqilganda yoziladi; kalit oʻchiq boʻlsa
-- eski oqim («Mijozga topshirish» — isbotsiz) oʻzgarishsiz ishlaydi. Buyurtmaga bitta isbot (UNIQUE) — ikki marta bosish
-- ikkinchi sotuv/isbot yozmaydi. Isbot va rasmlar faqat qoʻshiladi (oʻzgartirish/oʻchirish trigger bilan taqiqlangan).
CREATE TABLE pickup_handover (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    order_id        BIGINT        NOT NULL UNIQUE REFERENCES sales_order (id),
    sale_id         BIGINT        NOT NULL REFERENCES sale (id),
    branch_id       BIGINT        NOT NULL REFERENCES branch (id),
    receiver_name   VARCHAR(120)  NOT NULL CHECK (btrim(receiver_name) <> ''),
    receiver_phone  VARCHAR(32)   CHECK (receiver_phone IS NULL OR btrim(receiver_phone) <> ''),
    created_by      BIGINT        NOT NULL REFERENCES employee (id),
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT now()
);
CREATE INDEX pickup_handover_branch_idx ON pickup_handover (branch_id, created_at);

CREATE TABLE pickup_handover_photo (
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    handover_id   BIGINT        NOT NULL REFERENCES pickup_handover (id),
    content_type  VARCHAR(40)   NOT NULL CHECK (content_type IN ('image/jpeg', 'image/png', 'image/webp')),
    size_bytes    INTEGER       NOT NULL CHECK (size_bytes > 0 AND size_bytes <= 5242880),
    data          BYTEA         NOT NULL,
    kind          VARCHAR(10)   NOT NULL DEFAULT 'PHOTO' CHECK (kind IN ('PHOTO', 'SIGNATURE')),
    created_by    BIGINT        NOT NULL REFERENCES employee (id),
    created_at    TIMESTAMPTZ   NOT NULL DEFAULT now()
);
CREATE INDEX pickup_handover_photo_handover_idx ON pickup_handover_photo (handover_id, id);

CREATE TRIGGER pickup_handover_append_only BEFORE UPDATE OR DELETE ON pickup_handover
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_modification();
CREATE TRIGGER pickup_handover_photo_append_only BEFORE UPDATE OR DELETE ON pickup_handover_photo
    FOR EACH ROW EXECUTE FUNCTION yuzplus_forbid_modification();
