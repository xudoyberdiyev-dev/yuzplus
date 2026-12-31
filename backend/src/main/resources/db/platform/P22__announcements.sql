-- SA6-4: platforma eʼlonlari (dizayn «Sozlamalar» A–D, J–M; Qoidalar «Eʼlonlar va texnik ishlar»).
-- Kanal — faqat ERP ichidagi banner (Telegram / kirishdagi oyna / SMS — keyingi qismlarda; SMS provayderi ulanmagan).
-- Qabul qiluvchi — ishlayotgan kompaniyalar (Faol, Toʻlov kutilmoqda — ACTIVE; Sinov — TRIAL); toʻxtatilgan (SUSPENDED) koʻrmaydi.
-- Matn oʻzbekcha (lotin) majburiy, ruscha ixtiyoriy (sarlavha va matn birga); uz-Cyrl — lotinchadan avtomatik.
-- Matn oddiy matn sifatida saqlanadi va koʻrsatiladi (HTML talqin qilinmaydi — frontend matn tugunlari).
-- Holat: draft (published_at NULL) → rejalashtirilgan (starts_at > now) → faol → yakunlangan (ends_at <= now yoki ended_at); oʻchirish — removed_at
-- (yozuv qoladi, tarix va audit uchun). Yaratish, eʼlon qilish, yakunlash, oʻchirish — platform_audit ga (SA6-1 zanjiri).
-- Yangi jadvallar — eski kod ularga tegmaydi (orqaga mos).

CREATE TABLE platform.announcement (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    title_latn   VARCHAR(120)  NOT NULL CHECK (btrim(title_latn) <> ''),
    body_latn    VARCHAR(1000) NOT NULL CHECK (btrim(body_latn) <> ''),
    title_ru     VARCHAR(120)  CHECK (btrim(title_ru) <> ''),
    body_ru      VARCHAR(1000) CHECK (btrim(body_ru) <> ''),
    tone         VARCHAR(8)    NOT NULL CHECK (tone IN ('INFO', 'WARNING', 'DANGER')),
    dismissible  BOOLEAN       NOT NULL DEFAULT true,
    audience     VARCHAR(8)    NOT NULL CHECK (audience IN ('ALL', 'SELECTED')),
    -- NULL — «Darhol» (eʼlon qilingan paytdan)
    starts_at    TIMESTAMPTZ,
    ends_at      TIMESTAMPTZ   NOT NULL,
    published_at TIMESTAMPTZ,
    -- «Yakunlash» bosilgan payt (rejalashtirilganda davr oʻzgarmaydi — holat shu ustun boʻyicha)
    ended_at     TIMESTAMPTZ,
    created_by   BIGINT        NOT NULL REFERENCES platform.account (id),
    created_at   TIMESTAMPTZ   NOT NULL DEFAULT now(),
    removed_at   TIMESTAMPTZ,
    removed_by   BIGINT        REFERENCES platform.account (id),
    version      BIGINT        NOT NULL DEFAULT 0,
    CHECK ((title_ru IS NULL) = (body_ru IS NULL)),
    CHECK (starts_at IS NULL OR ends_at > starts_at),
    -- eʼlon qilinganda boshlanish vaqti doim aniq
    CHECK (published_at IS NULL OR starts_at IS NOT NULL),
    CHECK (ended_at IS NULL OR published_at IS NOT NULL),
    CHECK ((removed_at IS NULL) = (removed_by IS NULL))
);
CREATE INDEX announcement_live_idx ON platform.announcement (ends_at) WHERE published_at IS NOT NULL AND removed_at IS NULL;
COMMENT ON TABLE platform.announcement IS 'SA6-4: platforma eʼlonlari (ERP banneri)';

-- «Tanlangan kompaniyalar»
CREATE TABLE platform.announcement_company (
    announcement_id BIGINT NOT NULL REFERENCES platform.announcement (id),
    company_id      BIGINT NOT NULL REFERENCES platform.company (id),
    PRIMARY KEY (announcement_id, company_id)
);
CREATE INDEX announcement_company_company_idx ON platform.announcement_company (company_id);

-- Foydalanuvchi bannerni yopdi (faqat yopiladigan eʼlonda) — kompaniya + xodim boʻyicha
CREATE TABLE platform.announcement_dismissal (
    announcement_id BIGINT      NOT NULL REFERENCES platform.announcement (id),
    company_id      BIGINT      NOT NULL REFERENCES platform.company (id),
    employee_id     BIGINT      NOT NULL,
    dismissed_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (announcement_id, company_id, employee_id)
);
