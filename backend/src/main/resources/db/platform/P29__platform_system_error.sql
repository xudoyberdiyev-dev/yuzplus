-- Kompaniyaga bogʻlanmagan server xatolari jurnali: kirishsiz soʻrovlar, super admin (platforma) soʻrovlari, kompaniya kontekstisiz
-- rejali ishlar. Ilgari 1-kompaniya jurnaliga (public.system_error) yozilardi — endi hech qaysi kompaniyaning «Tizim holati» da yoʻq.
-- Ustunlar public.system_error (V102 + V210) bilan bir xil. Kompaniya baza rollariga ruxsat berilmaydi (faqat platforma darajasi).
-- Orqaga mos: yangi jadval; eski kod unga tegmaydi.
CREATE TABLE platform.system_error (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    occurred_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    method      VARCHAR(10)  NOT NULL,
    path        VARCHAR(300) NOT NULL,
    exception   VARCHAR(200) NOT NULL,
    message     VARCHAR(500),
    anonymous   BOOLEAN      NOT NULL DEFAULT false,
    occurrences INT          NOT NULL DEFAULT 1 CHECK (occurrences >= 1)
);

CREATE INDEX system_error_occurred_idx ON platform.system_error (occurred_at DESC);
COMMENT ON TABLE platform.system_error IS 'Kompaniyaga bogʻlanmagan 5xx va rejali ish xatolari (faqat texnik maʼlumot, 30 kun)';
