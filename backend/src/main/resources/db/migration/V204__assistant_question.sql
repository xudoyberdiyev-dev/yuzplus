-- YAI (V2): AI yordamchi — savollar jurnali (cheklovlar hisobi va egasi uchun «koʻp soʻralgan va javobsiz savollar»).
-- Savol matni FAQAT yashirilgan holda (STIR, telefon, karta, summa, hujjat raqami → [..]). Orqaga mos: yangi jadval va kalit.
CREATE TABLE assistant_question (
    id            BIGINT       GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    employee_id   bigint       NOT NULL REFERENCES employee (id),
    branch_id     bigint       REFERENCES branch (id), -- xodim filiali (Direktor — NULL)
    role_code     varchar(64)  NOT NULL,
    page          varchar(200) NOT NULL,
    question      varchar(1000) NOT NULL,
    source        varchar(16)  NOT NULL CHECK (source IN ('pending', 'ai', 'manual', 'none', 'error')),
    answered      boolean      NOT NULL DEFAULT false,
    helpful       boolean,
    input_tokens  integer      NOT NULL DEFAULT 0 CHECK (input_tokens >= 0),
    output_tokens integer      NOT NULL DEFAULT 0 CHECK (output_tokens >= 0),
    asked_at      timestamptz  NOT NULL DEFAULT clock_timestamp(),
    answered_at   timestamptz
);

CREATE INDEX assistant_question_employee_idx ON assistant_question (employee_id, asked_at);
CREATE INDEX assistant_question_asked_idx ON assistant_question (asked_at);

-- «AI yordamchi» kaliti — standart OʻCHIQ (Direktor Sozlamalar → «Yangi imkoniyatlar» da yoqadi)
INSERT INTO company_feature (key, enabled) VALUES ('ai_assistant', false) ON CONFLICT (key) DO NOTHING;
