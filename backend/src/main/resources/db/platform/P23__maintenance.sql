-- SA6-5: texnik ishlar rejimi (dizayn «Sozlamalar» F–I; Qoidalar «Eʼlonlar va texnik ishlar»).
-- Rejalashtiriladi (boshlanish/tugash) yoki «Hozir yoqish» (favqulodda, tasdiq soʻzi bilan). Boshlanishidan 24 soat oldin ERP’da
-- avtomatik banner (oʻchirib boʻlmaydi). Davomida kompaniyalar ERP va haydovchi ilovasiga kira olmaydi (backend kirish filtri),
-- platforma paneli (/api/platform/**) ishlaydi.
-- Matn (kompaniyalarga) — oʻzbekcha (lotin) majburiy, ruscha ixtiyoriy; ichki sabab — kompaniyalar koʻrmaydi.
-- Holat: rejalashtirilgan (starts_at > now) → yoqilgan → tugagan (ends_at <= now yoki ended_at). Bekor qilish / «Rejimni oʻchirish» —
-- ended_at (yozuv qoladi, tarix va audit uchun). Har amal platform_audit ga (SA6-1 zanjiri).
-- Bir vaqtda faqat bitta ochiq (tugamagan) davr kesishadi — servisda qulf bilan tekshiriladi.
-- Yangi jadval — eski kod unga tegmaydi (orqaga mos).

CREATE TABLE platform.maintenance (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    starts_at    TIMESTAMPTZ  NOT NULL,
    ends_at      TIMESTAMPTZ  NOT NULL,
    message_latn VARCHAR(500) NOT NULL CHECK (btrim(message_latn) <> ''),
    message_ru   VARCHAR(500) CHECK (btrim(message_ru) <> ''),
    reason       VARCHAR(300) CHECK (btrim(reason) <> ''),
    emergency    BOOLEAN      NOT NULL DEFAULT false,
    created_by   BIGINT       NOT NULL REFERENCES platform.account (id),
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    -- Bekor qilingan (boshlanmasdan) yoki muddatidan oldin oʻchirilgan payt
    ended_at     TIMESTAMPTZ,
    ended_by     BIGINT       REFERENCES platform.account (id),
    version      BIGINT       NOT NULL DEFAULT 0,
    CHECK (ends_at > starts_at),
    CHECK ((ended_at IS NULL) = (ended_by IS NULL))
);
CREATE INDEX maintenance_open_idx ON platform.maintenance (starts_at) WHERE ended_at IS NULL;
COMMENT ON TABLE platform.maintenance IS 'SA6-5: texnik ishlar rejimi (ERP va haydovchi ilovasiga kirish yopiladi)';
