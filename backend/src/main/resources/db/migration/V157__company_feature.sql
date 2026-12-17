-- SA0-1 (V2): «Yangi imkoniyatlar» kaliti va keyingi modul kalitlari (KS1) — kompaniya sxemasida.
-- Orqaga mos: yangi jadval; eski kod unga murojaat qilmaydi. Standart — OʻCHIQ (egasi qarori 16.12.2026, CLAUDE.md 6a).
CREATE TABLE company_feature (
    key        varchar(64) PRIMARY KEY CHECK (key ~ '^[a-z][a-z0-9_]{1,63}$'),
    enabled    boolean     NOT NULL DEFAULT false,
    updated_by bigint      REFERENCES employee (id),
    updated_at timestamptz NOT NULL DEFAULT now()
);

INSERT INTO company_feature (key, enabled) VALUES ('new_features', false);
