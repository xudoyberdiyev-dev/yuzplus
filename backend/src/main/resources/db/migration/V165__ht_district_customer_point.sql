-- HT-1 (egasi 16.12.2026, «boshla» 19.12.2026): hududiy tahlil asosi — tumanlar maʼlumotnomasi va mijozning xaritadagi nuqtasi.
-- Faqat YANGI jadval va ustunlar: mavjud qiymatlar oʻzgarmaydi (eski kod ham ishlay oladi — orqaga mos).
-- Tumanlar roʻyxati (≈199, SOATO bilan) keyingi migratsiyada, egasi tasdigʻidan keyin toʻldiriladi.

CREATE TABLE district (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    region_id   BIGINT       NOT NULL REFERENCES region (id),
    soato       VARCHAR(10)  UNIQUE,
    name        VARCHAR(200) NOT NULL CHECK (btrim(name) <> ''),
    name_ru     VARCHAR(200),
    active      BOOLEAN      NOT NULL DEFAULT true,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX district_region_name_uq ON district (region_id, lower(name));
COMMENT ON TABLE district IS 'HT-1: tuman / shahar (viloyat ichida) — mijoz manzili va hududiy tahlil uchun';

ALTER TABLE counterparty
    ADD COLUMN district_id BIGINT REFERENCES district (id),
    ADD COLUMN geo_lat     NUMERIC(9, 6) CHECK (geo_lat BETWEEN -90 AND 90),
    ADD COLUMN geo_lng     NUMERIC(9, 6) CHECK (geo_lng BETWEEN -180 AND 180),
    ADD COLUMN geo_source  VARCHAR(8) CHECK (geo_source IN ('DRIVER', 'AGENT', 'MANUAL')),
    ADD COLUMN geo_at      TIMESTAMPTZ,
    ADD CONSTRAINT counterparty_geo_complete CHECK (
        (geo_lat IS NULL AND geo_lng IS NULL AND geo_source IS NULL AND geo_at IS NULL)
        OR (geo_lat IS NOT NULL AND geo_lng IS NOT NULL AND geo_source IS NOT NULL AND geo_at IS NOT NULL));
CREATE INDEX counterparty_district_idx ON counterparty (district_id) WHERE district_id IS NOT NULL;

COMMENT ON COLUMN counterparty.geo_lat IS 'HT: mijoz nuqtasi (kenglik); manba — geo_source, vaqti — geo_at';
COMMENT ON COLUMN counterparty.geo_source IS 'DRIVER — haydovchi yetkazganda GPS (HT-3), AGENT — agent ilovasi, MANUAL — qoʻlda';
