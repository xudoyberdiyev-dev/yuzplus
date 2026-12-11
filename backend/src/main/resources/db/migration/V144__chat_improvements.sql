-- CHT (egasi 11.12.2026): ichki chatni yaxshilash — hujjat izohlari, @belgilash, javob, qidiruv, Telegram eslatma.

-- CHT-1: hujjat izohlari — DOC turidagi suhbat, har hujjatga bitta (doc_type + doc_id UNIQUE). Qatnashchilar — izoh yozgan,
-- belgilangan va hujjat egalari (oʻqildi holati uchun); koʻrish huquqi hujjat ruxsatidan (servisda) tekshiriladi.
ALTER TABLE msg_thread DROP CONSTRAINT msg_thread_kind_check;
ALTER TABLE msg_thread ADD CONSTRAINT msg_thread_kind_check CHECK (kind IN ('DIRECT', 'GROUP', 'DOC'));
ALTER TABLE msg_thread DROP CONSTRAINT msg_thread_audience_check;
ALTER TABLE msg_thread ADD CONSTRAINT msg_thread_audience_check CHECK (audience IN ('PERSON', 'PEOPLE', 'ROLE', 'BRANCH', 'DOC'));
ALTER TABLE msg_thread
    ADD COLUMN doc_type       VARCHAR(20) CHECK (doc_type IN ('ORDER', 'RECEIPT', 'EXPECTED_RECEIPT', 'CUSTOMER')),
    ADD COLUMN doc_id         BIGINT,
    ADD COLUMN doc_number     VARCHAR(64),
    ADD COLUMN doc_branch_id  BIGINT REFERENCES branch (id),
    ADD CONSTRAINT msg_thread_doc_check CHECK ((kind = 'DOC') = (doc_type IS NOT NULL AND doc_id IS NOT NULL AND audience = 'DOC')),
    ADD CONSTRAINT msg_thread_doc_key UNIQUE (doc_type, doc_id);

-- CHT-3: javob berish.
ALTER TABLE msg_message ADD COLUMN reply_to_id BIGINT REFERENCES msg_message (id);

-- CHT-2: @belgilash.
CREATE TABLE msg_mention (
    message_id   BIGINT NOT NULL REFERENCES msg_message (id),
    employee_id  BIGINT NOT NULL REFERENCES employee (id),
    PRIMARY KEY (message_id, employee_id)
);
CREATE INDEX msg_mention_employee_idx ON msg_mention (employee_id, message_id DESC);

-- CHT-4: qidiruv (matn va topshiriq sarlavhasi) — trigram indeks, ILIKE '%…%' uchun.
CREATE INDEX msg_message_body_trgm ON msg_message USING gin (lower(body) gin_trgm_ops) WHERE deleted_at IS NULL;
CREATE INDEX msg_message_title_trgm ON msg_message USING gin (lower(task_title) gin_trgm_ops) WHERE task_title IS NOT NULL;

-- CHT-5: Telegram eslatmalari — bir xabar/topshiriq uchun bir xodimga bir marta (idempotent). Jim soatlarda navbatda turadi.
CREATE TABLE msg_reminder (
    kind         VARCHAR(12)  NOT NULL CHECK (kind IN ('UNREAD', 'MENTION', 'DUE_SOON', 'OVERDUE')),
    message_id   BIGINT       NOT NULL REFERENCES msg_message (id),
    employee_id  BIGINT       NOT NULL REFERENCES employee (id),
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    sent_at      TIMESTAMPTZ,
    PRIMARY KEY (kind, message_id, employee_id)
);
CREATE INDEX msg_reminder_pending_idx ON msg_reminder (created_at) WHERE sent_at IS NULL;

-- Oʻqilmagan xabar eslatmasi, daqiqa (standart 30).
INSERT INTO app_setting (key, value) VALUES ('chatRemindMin', 30) ON CONFLICT (key) DO NOTHING;
