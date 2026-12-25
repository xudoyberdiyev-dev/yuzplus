-- SA5-1: Qoʻllab-quvvatlash — kompaniyalardan murojaatlar va SLA (dizayn «Qoʻllab-quvvatlash», Qoidalar «Murojaatlar va SLA»).
-- Holatlar: NEW (Yangi) · IN_PROGRESS (Jarayonda) · WAITING (Mijoz javobi kutilmoqda) · RESOLVED (Hal qilindi) · CLOSED (Yopilgan);
-- «Ochiq» — birinchi uchtasi. Birinchi javob muddati (SLA) yaratilganda ustuvorlikdan hisoblanadi va saqlanadi (keyin qoida oʻzgarsa ham
-- eski murojaat muddati oʻzgarmaydi): Yuqori — 1 soat, Oʻrta — 4 soat, Past — 1 ish kuni (09:00–18:00, du–ju, Toshkent).
-- Xabarlar — faqat qoʻshiladi (oʻzgartirilmaydi, oʻchirilmaydi). Ichki eslatma (NOTE) kompaniyaga koʻrsatilmaydi (server filtri).

CREATE TABLE platform.support_ticket (
    id                    BIGINT GENERATED ALWAYS AS IDENTITY (START WITH 1001) PRIMARY KEY,
    company_id            BIGINT       NOT NULL REFERENCES platform.company (id),
    channel               VARCHAR(16)  NOT NULL CHECK (channel IN ('ERP', 'PHONE', 'EMAIL', 'TELEGRAM', 'OTHER')),
    subject               VARCHAR(200) NOT NULL CHECK (btrim(subject) <> ''),
    priority              VARCHAR(8)   NOT NULL CHECK (priority IN ('HIGH', 'MEDIUM', 'LOW')),
    status                VARCHAR(16)  NOT NULL DEFAULT 'NEW'
                                       CHECK (status IN ('NEW', 'IN_PROGRESS', 'WAITING', 'RESOLVED', 'CLOSED')),
    -- murojaatchi: kompaniya xodimi (ERP orqali) yoki xodim yozib qoʻygan ism (telefon, boshqa kanal)
    requester_employee_id BIGINT,
    requester_name        VARCHAR(200) NOT NULL CHECK (btrim(requester_name) <> ''),
    requester_contact     VARCHAR(64),
    assignee_account_id   BIGINT       REFERENCES platform.account (id),
    first_response_due_at TIMESTAMPTZ  NOT NULL,
    first_response_at     TIMESTAMPTZ,
    waiting_since         TIMESTAMPTZ,
    waiting_reminded_at   TIMESTAMPTZ,
    resolved_at           TIMESTAMPTZ,
    closed_at             TIMESTAMPTZ,
    sla_alerted_at        TIMESTAMPTZ,
    last_message_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    created_by            BIGINT       REFERENCES platform.account (id),
    created_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
    version               BIGINT       NOT NULL DEFAULT 0,
    CHECK (first_response_due_at > created_at),
    CHECK ((status = 'WAITING') = (waiting_since IS NOT NULL)),
    CHECK (status NOT IN ('RESOLVED', 'CLOSED') OR resolved_at IS NOT NULL),
    CHECK ((status = 'CLOSED') = (closed_at IS NOT NULL)),
    -- ERP orqali kelgan murojaat — xodim aniq; xodim yozgan (telefon …) — kim yozgani aniq
    CHECK (channel <> 'ERP' OR requester_employee_id IS NOT NULL),
    CHECK (channel = 'ERP' OR created_by IS NOT NULL)
);
CREATE INDEX support_ticket_company_idx ON platform.support_ticket (company_id, id DESC);
CREATE INDEX support_ticket_open_idx ON platform.support_ticket (first_response_due_at)
    WHERE status IN ('NEW', 'IN_PROGRESS', 'WAITING');
CREATE INDEX support_ticket_assignee_idx ON platform.support_ticket (assignee_account_id) WHERE assignee_account_id IS NOT NULL;
COMMENT ON TABLE platform.support_ticket IS 'SA5-1: kompaniyalardan murojaatlar (tiketlar) va birinchi javob muddati (SLA)';

CREATE TABLE platform.support_message (
    id                 BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    ticket_id          BIGINT        NOT NULL REFERENCES platform.support_ticket (id),
    -- CUSTOMER — kompaniya xodimi, STAFF — platforma xodimi javobi, NOTE — ichki eslatma (mijoz koʻrmaydi), SYSTEM — tizim hodisasi
    kind               VARCHAR(16)   NOT NULL CHECK (kind IN ('CUSTOMER', 'STAFF', 'NOTE', 'SYSTEM')),
    body               VARCHAR(4000) CHECK (btrim(body) <> ''),
    event              VARCHAR(32)   CHECK (event IN ('CREATED', 'ASSIGNED', 'UNASSIGNED', 'STATUS', 'REOPENED', 'PRIORITY',
                                                      'SLA_BREACHED', 'WAITING_REMINDED', 'AUTO_RESOLVED')),
    params             JSONB         NOT NULL DEFAULT '{}'::jsonb,
    author_account_id  BIGINT        REFERENCES platform.account (id),
    author_employee_id BIGINT,
    author_name        VARCHAR(200),
    created_at         TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CHECK ((kind = 'SYSTEM') = (event IS NOT NULL)),
    CHECK (kind = 'SYSTEM' OR body IS NOT NULL),
    CHECK (kind NOT IN ('STAFF', 'NOTE') OR author_account_id IS NOT NULL),
    CHECK (kind <> 'CUSTOMER' OR author_name IS NOT NULL)
);
CREATE INDEX support_message_ticket_idx ON platform.support_message (ticket_id, id);
COMMENT ON TABLE platform.support_message IS 'SA5-1: murojaat suhbati (faqat qoʻshiladi); NOTE — faqat platforma xodimlari koʻradi';

CREATE TRIGGER support_message_append_only BEFORE UPDATE OR DELETE ON platform.support_message
    FOR EACH ROW EXECUTE FUNCTION platform.billing_append_only();

-- SA4 dan qoldirilgan «Murojaatlar» guruhi shablonlari (+ SLA buzilishi — platforma xodimlariga)
ALTER TABLE platform.message_template DROP CONSTRAINT message_template_group_code_check;
ALTER TABLE platform.message_template ADD CONSTRAINT message_template_group_code_check
    CHECK (group_code IN ('BILLING', 'TRIAL', 'INVITES', 'SUPPORT', 'PLATFORM'));

-- maʼlum qabul qiluvchi (murojaatchi yoki masʼul xodim) — boʻlmasa kompaniya direktorlari (SA4-2 dagidek)
ALTER TABLE platform.message_outbox
    ADD COLUMN recipient_company_id  BIGINT,
    ADD COLUMN recipient_employee_id BIGINT,
    ADD CONSTRAINT message_outbox_recipient_check CHECK ((recipient_company_id IS NULL) = (recipient_employee_id IS NULL));

INSERT INTO platform.message_template (code, group_code, sort_order) VALUES
    ('SUPPORT_REPLY', 'SUPPORT', 12),
    ('SUPPORT_WAITING', 'SUPPORT', 13),
    ('SUPPORT_AUTO_RESOLVED', 'SUPPORT', 14),
    ('SUPPORT_SLA_BREACH', 'SUPPORT', 15);
UPDATE platform.message_template SET sort_order = 16 WHERE code = 'MAINTENANCE';
UPDATE platform.message_template SET sort_order = 17 WHERE code = 'DOC_VERSION';

INSERT INTO platform.message_template_text
    (template_code, channel, enabled, default_subject_latn, default_subject_ru, default_body_latn, default_body_ru) VALUES
    ('SUPPORT_REPLY', 'SMS', true, NULL, NULL,
        '100+: #{murojaat_raqami} murojaatingizga javob berildi. ERP «Yordam» boʻlimida koʻring.',
        '100+: на обращение #{murojaat_raqami} дан ответ. Смотрите в разделе «Помощь» ERP.'),
    ('SUPPORT_REPLY', 'TELEGRAM', true, NULL, NULL,
        '{kompaniya_nomi}, #{murojaat_raqami} «{mavzu}» murojaatingizga javob: {javob}',
        '{kompaniya_nomi}, ответ на обращение #{murojaat_raqami} «{mavzu}»: {javob}'),
    ('SUPPORT_WAITING', 'SMS', true, NULL, NULL,
        '100+: #{murojaat_raqami} murojaat boʻyicha javobingizni kutyapmiz. ERP «Yordam» boʻlimiga yozing.',
        '100+: ждём ваш ответ по обращению #{murojaat_raqami}. Напишите в разделе «Помощь» ERP.'),
    ('SUPPORT_WAITING', 'TELEGRAM', true, NULL, NULL,
        '{kompaniya_nomi}, #{murojaat_raqami} «{mavzu}» murojaat boʻyicha javobingizni kutyapmiz. Javob boʻlmasa, 4 kundan keyin murojaat hal qilingan deb yopiladi.',
        '{kompaniya_nomi}, ждём ваш ответ по обращению #{murojaat_raqami} «{mavzu}». Если ответа не будет, через 4 дня обращение будет отмечено как решённое.'),
    ('SUPPORT_AUTO_RESOLVED', 'SMS', true, NULL, NULL,
        '100+: #{murojaat_raqami} murojaat javob boʻlmagani uchun hal qilindi. Savol qolsa, ERP «Yordam»ga yozing.',
        '100+: обращение #{murojaat_raqami} отмечено решённым — ответа не было. Остались вопросы — напишите в «Помощь» ERP.'),
    ('SUPPORT_AUTO_RESOLVED', 'TELEGRAM', true, NULL, NULL,
        '{kompaniya_nomi}, #{murojaat_raqami} «{mavzu}» murojaat 7 kun javob boʻlmagani uchun hal qilindi. Savol qolsa, shu murojaatga yozing — u qayta ochiladi.',
        '{kompaniya_nomi}, обращение #{murojaat_raqami} «{mavzu}» отмечено решённым: 7 дней не было ответа. Остались вопросы — напишите в это обращение, оно откроется снова.'),
    ('SUPPORT_SLA_BREACH', 'TELEGRAM', true, NULL, NULL,
        'Birinchi javob muddati oʻtdi: #{murojaat_raqami} «{mavzu}» · {kompaniya_nomi} · {ustuvorlik} · muddat {muddat}.',
        'Просрочен срок первого ответа: #{murojaat_raqami} «{mavzu}» · {kompaniya_nomi} · {ustuvorlik} · срок {muddat}.');
