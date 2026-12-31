-- SA4-1: platforma xabar shablonlari (docs/v2/SA4-reja.md; dizayn «Sozlamalar 12b» → Shablonlar).
-- Hodisa va vaqt kodda qatʼiy (MessageTemplate); bazada — kanal yoqilgani va matnlar. Standart matn — default_* ustunlarida,
-- tahrirlangani — body_*/subject_* (NULL = standart). uz-Cyrl NULL boʻlsa — lotinchadan avtomatik (oʻzgaruvchilar tegilmaydi).
CREATE TABLE platform.message_template (
    code        VARCHAR(40)  PRIMARY KEY CHECK (code ~ '^[A-Z_]{3,40}$'),
    group_code  VARCHAR(16)  NOT NULL CHECK (group_code IN ('BILLING', 'TRIAL', 'INVITES', 'PLATFORM')),
    sort_order  INTEGER      NOT NULL,
    updated_at  TIMESTAMPTZ,
    updated_by  BIGINT       REFERENCES platform.account (id),
    version     BIGINT       NOT NULL DEFAULT 0
);
COMMENT ON TABLE platform.message_template IS 'SA4: platformadan kompaniyalarga avtomatik xabar shablonlari (hodisa — kodda)';

CREATE TABLE platform.message_template_text (
    template_code         VARCHAR(40)   NOT NULL REFERENCES platform.message_template (code),
    channel               VARCHAR(16)   NOT NULL CHECK (channel IN ('EMAIL', 'SMS', 'TELEGRAM')),
    enabled               BOOLEAN       NOT NULL,
    default_subject_latn  VARCHAR(200),
    default_subject_ru    VARCHAR(200),
    default_body_latn     VARCHAR(4000) NOT NULL CHECK (btrim(default_body_latn) <> ''),
    default_body_ru       VARCHAR(4000) NOT NULL CHECK (btrim(default_body_ru) <> ''),
    subject_latn          VARCHAR(200)  CHECK (btrim(subject_latn) <> ''),
    subject_cyrl          VARCHAR(200)  CHECK (btrim(subject_cyrl) <> ''),
    subject_ru            VARCHAR(200)  CHECK (btrim(subject_ru) <> ''),
    body_latn             VARCHAR(4000) CHECK (btrim(body_latn) <> ''),
    body_cyrl             VARCHAR(4000) CHECK (btrim(body_cyrl) <> ''),
    body_ru               VARCHAR(4000) CHECK (btrim(body_ru) <> ''),
    PRIMARY KEY (template_code, channel),
    -- Email — mavzu majburiy, boshqa kanallarda mavzu yoʻq
    CHECK ((channel = 'EMAIL') = (default_subject_latn IS NOT NULL AND default_subject_ru IS NOT NULL)),
    CHECK (channel = 'EMAIL' OR (subject_latn IS NULL AND subject_cyrl IS NULL AND subject_ru IS NULL))
);
COMMENT ON TABLE platform.message_template_text IS 'SA4: shablon matni kanal boʻyicha; NULL — standart (default_*), uz-Cyrl NULL — avtomatik';

INSERT INTO platform.message_template (code, group_code, sort_order) VALUES
    ('INVOICE_ISSUED', 'BILLING', 1),
    ('PAYMENT_REMINDER', 'BILLING', 2),
    ('PAYMENT_OVERDUE', 'BILLING', 3),
    ('SUSPEND_WARNING', 'BILLING', 4),
    ('COMPANY_SUSPENDED', 'BILLING', 5),
    ('TRIAL_ENDING', 'TRIAL', 6),
    ('TARIFF_CHANGE', 'TRIAL', 7),
    ('COMPANY_ADMIN_INVITE', 'INVITES', 8),
    ('STAFF_INVITE', 'INVITES', 9),
    ('MAINTENANCE', 'PLATFORM', 10),
    ('DOC_VERSION', 'PLATFORM', 11);

INSERT INTO platform.message_template_text
    (template_code, channel, enabled, default_subject_latn, default_subject_ru, default_body_latn, default_body_ru) VALUES
    ('INVOICE_ISSUED', 'EMAIL', true, 'Hisob-faktura {hisob_faktura_raqami}', 'Счёт {hisob_faktura_raqami}',
        '{kompaniya_nomi}, sizga {hisob_faktura_raqami} hisob-fakturasi chiqarildi: {summa} soʻm. Toʻlov muddati — {tolov_muddati}. Toʻlash: {tolov_havolasi}',
        '{kompaniya_nomi}, вам выставлен счёт {hisob_faktura_raqami} на {summa} сум. Срок оплаты — {tolov_muddati}. Оплатить: {tolov_havolasi}'),
    ('INVOICE_ISSUED', 'SMS', false, NULL, NULL,
        '{kompaniya_nomi}: hisob-faktura {hisob_faktura_raqami}, {summa} soʻm, muddat {tolov_muddati}. {tolov_havolasi}',
        '{kompaniya_nomi}: счёт {hisob_faktura_raqami}, {summa} сум, срок {tolov_muddati}. {tolov_havolasi}'),
    ('INVOICE_ISSUED', 'TELEGRAM', true, NULL, NULL,
        '{kompaniya_nomi}, sizga {hisob_faktura_raqami} hisob-fakturasi chiqarildi: {summa} soʻm. Toʻlov muddati — {tolov_muddati}. Toʻlash: {tolov_havolasi}',
        '{kompaniya_nomi}, вам выставлен счёт {hisob_faktura_raqami} на {summa} сум. Срок оплаты — {tolov_muddati}. Оплатить: {tolov_havolasi}'),

    ('PAYMENT_REMINDER', 'SMS', true, NULL, NULL,
        '{kompaniya_nomi}: ertaga {tolov_muddati} — {hisob_faktura_raqami} boʻyicha {summa} soʻm toʻlov muddati. {tolov_havolasi}',
        '{kompaniya_nomi}: завтра {tolov_muddati} — срок оплаты {summa} сум по счёту {hisob_faktura_raqami}. {tolov_havolasi}'),
    ('PAYMENT_REMINDER', 'TELEGRAM', true, NULL, NULL,
        '{kompaniya_nomi}, eslatma: {hisob_faktura_raqami} hisob-fakturasi boʻyicha {summa} soʻm toʻlov muddati — {tolov_muddati}. Toʻlash: {tolov_havolasi}',
        '{kompaniya_nomi}, напоминание: срок оплаты {summa} сум по счёту {hisob_faktura_raqami} — {tolov_muddati}. Оплатить: {tolov_havolasi}'),

    ('PAYMENT_OVERDUE', 'EMAIL', true, 'Toʻlov muddati oʻtdi: {hisob_faktura_raqami}', 'Просрочена оплата: {hisob_faktura_raqami}',
        '{kompaniya_nomi}, {hisob_faktura_raqami} hisob-fakturasi boʻyicha {summa} soʻm toʻlov muddati ({tolov_muddati}) oʻtdi. {toxtatish_sanasi} gacha toʻlanmasa, ERP toʻxtatiladi. Toʻlash: {tolov_havolasi}',
        '{kompaniya_nomi}, срок оплаты {summa} сум по счёту {hisob_faktura_raqami} ({tolov_muddati}) прошёл. Без оплаты до {toxtatish_sanasi} доступ к ERP будет приостановлен. Оплатить: {tolov_havolasi}'),
    ('PAYMENT_OVERDUE', 'SMS', true, NULL, NULL,
        '{kompaniya_nomi}: {summa} soʻm toʻlov muddati oʻtdi. {toxtatish_sanasi} kuni ERP toʻxtatiladi. {tolov_havolasi}',
        '{kompaniya_nomi}: оплата {summa} сум просрочена. {toxtatish_sanasi} ERP будет приостановлен. {tolov_havolasi}'),
    ('PAYMENT_OVERDUE', 'TELEGRAM', true, NULL, NULL,
        '{kompaniya_nomi}, {hisob_faktura_raqami} hisob-fakturasi boʻyicha {summa} soʻm toʻlov muddati oʻtdi. {toxtatish_sanasi} gacha toʻlanmasa, ERP toʻxtatiladi. Toʻlash: {tolov_havolasi}',
        '{kompaniya_nomi}, оплата {summa} сум по счёту {hisob_faktura_raqami} просрочена. Без оплаты до {toxtatish_sanasi} доступ к ERP будет приостановлен. Оплатить: {tolov_havolasi}'),

    ('SUSPEND_WARNING', 'SMS', true, NULL, NULL,
        '{kompaniya_nomi}: qarz {summa} soʻm. {toxtatish_sanasi} kuni ERP toʻxtatiladi. Hoziroq toʻlang: {tolov_havolasi}.',
        '{kompaniya_nomi}: долг {summa} сум. {toxtatish_sanasi} ERP будет приостановлен. Оплатите сейчас: {tolov_havolasi}.'),
    ('SUSPEND_WARNING', 'TELEGRAM', true, NULL, NULL,
        '{kompaniya_nomi}, {hisob_faktura_raqami} hisob-fakturasi boʻyicha {summa} soʻm qarzingiz bor. {toxtatish_sanasi} kuni ERP toʻxtatiladi ({qolgan_kun} kun qoldi). Ishni davom ettirish uchun toʻlang: {tolov_havolasi}',
        '{kompaniya_nomi}, у вас задолженность {summa} сум по счёту {hisob_faktura_raqami}. {toxtatish_sanasi} доступ к ERP будет приостановлен (осталось {qolgan_kun} дн.). Оплатите, чтобы продолжить работу: {tolov_havolasi}'),

    ('COMPANY_SUSPENDED', 'EMAIL', true, '{kompaniya_nomi}: ERP toʻxtatildi', '{kompaniya_nomi}: ERP приостановлен',
        '{kompaniya_nomi}, {summa} soʻm qarz toʻlanmagani uchun ERP toʻxtatildi. Maʼlumotlaringiz saqlanadi. Toʻlovdan keyin kirish qayta ochiladi: {tolov_havolasi}',
        '{kompaniya_nomi}, доступ к ERP приостановлен из-за неоплаченного долга {summa} сум. Данные сохранены. После оплаты доступ откроется: {tolov_havolasi}'),
    ('COMPANY_SUSPENDED', 'SMS', true, NULL, NULL,
        '{kompaniya_nomi}: {summa} soʻm qarz sababli ERP toʻxtatildi. Toʻlang: {tolov_havolasi}',
        '{kompaniya_nomi}: ERP приостановлен из-за долга {summa} сум. Оплатить: {tolov_havolasi}'),
    ('COMPANY_SUSPENDED', 'TELEGRAM', true, NULL, NULL,
        '{kompaniya_nomi}, {summa} soʻm qarz toʻlanmagani uchun ERP toʻxtatildi. Maʼlumotlaringiz saqlanadi. Toʻlovdan keyin kirish qayta ochiladi: {tolov_havolasi}',
        '{kompaniya_nomi}, доступ к ERP приостановлен из-за неоплаченного долга {summa} сум. Данные сохранены. После оплаты доступ откроется: {tolov_havolasi}'),

    ('TRIAL_ENDING', 'EMAIL', true, 'Sinov muddati {qolgan_kun} kundan keyin tugaydi', 'Пробный период закончится через {qolgan_kun} дн.',
        '{kompaniya_nomi}, 100+ sinov muddati {sinov_tugash_sanasi} kuni tugaydi ({qolgan_kun} kun qoldi). Ishni toʻxtatmaslik uchun tarif tanlang: {tarif_havolasi}',
        '{kompaniya_nomi}, пробный период 100+ закончится {sinov_tugash_sanasi} (осталось {qolgan_kun} дн.). Чтобы не прерывать работу, выберите тариф: {tarif_havolasi}'),
    ('TRIAL_ENDING', 'TELEGRAM', true, NULL, NULL,
        '{kompaniya_nomi}, 100+ sinov muddati {sinov_tugash_sanasi} kuni tugaydi ({qolgan_kun} kun qoldi). Tarif tanlang: {tarif_havolasi}',
        '{kompaniya_nomi}, пробный период 100+ закончится {sinov_tugash_sanasi} (осталось {qolgan_kun} дн.). Выберите тариф: {tarif_havolasi}'),

    ('TARIFF_CHANGE', 'EMAIL', true, '«{tarif_nomi}» tarifi {kuchga_kirish_sanasi} dan oʻzgaradi', 'Тариф «{tarif_nomi}» меняется с {kuchga_kirish_sanasi}',
        '{kompaniya_nomi}, «{tarif_nomi}» tarifi {kuchga_kirish_sanasi} dan oʻzgaradi: {ozgarish}. Savollar boʻlsa, qoʻllab-quvvatlashga yozing.',
        '{kompaniya_nomi}, тариф «{tarif_nomi}» меняется с {kuchga_kirish_sanasi}: {ozgarish}. Если есть вопросы, напишите в поддержку.'),
    ('TARIFF_CHANGE', 'SMS', true, NULL, NULL,
        '{kompaniya_nomi}: «{tarif_nomi}» tarifi {kuchga_kirish_sanasi} dan oʻzgaradi: {ozgarish}',
        '{kompaniya_nomi}: тариф «{tarif_nomi}» с {kuchga_kirish_sanasi}: {ozgarish}'),
    ('TARIFF_CHANGE', 'TELEGRAM', true, NULL, NULL,
        '{kompaniya_nomi}, «{tarif_nomi}» tarifi {kuchga_kirish_sanasi} dan oʻzgaradi: {ozgarish}. Savollar boʻlsa, qoʻllab-quvvatlashga yozing.',
        '{kompaniya_nomi}, тариф «{tarif_nomi}» меняется с {kuchga_kirish_sanasi}: {ozgarish}. Если есть вопросы, напишите в поддержку.'),

    ('COMPANY_ADMIN_INVITE', 'SMS', true, NULL, NULL,
        '100+: {kompaniya_nomi} uchun ERP tayyor. Kirish: {kirish_havolasi} ({amal_muddati} soat amal qiladi)',
        '100+: ERP для {kompaniya_nomi} готов. Вход: {kirish_havolasi} (действует {amal_muddati} ч)'),
    ('COMPANY_ADMIN_INVITE', 'TELEGRAM', true, NULL, NULL,
        '{kompaniya_nomi} uchun 100+ ERP tayyor. Administrator sifatida kiring: {kirish_havolasi}. Havola {amal_muddati} soat amal qiladi.',
        'ERP 100+ для {kompaniya_nomi} готов. Войдите как администратор: {kirish_havolasi}. Ссылка действует {amal_muddati} ч.'),

    ('STAFF_INVITE', 'EMAIL', true, '100+ platformasiga taklif', 'Приглашение в платформу 100+',
        '{xodim_ismi}, sizni 100+ platforma paneliga taklif qilishdi. Kirish: {kirish_havolasi}. Havola {amal_muddati} soat amal qiladi.',
        '{xodim_ismi}, вас пригласили в панель платформы 100+. Вход: {kirish_havolasi}. Ссылка действует {amal_muddati} ч.'),

    ('MAINTENANCE', 'TELEGRAM', true, NULL, NULL,
        '100+: {sana} kuni {boshlanish}–{tugash} texnik ishlar olib boriladi. Bu vaqtda ERP ishlamaydi.',
        '100+: {sana} с {boshlanish} до {tugash} проводятся технические работы. В это время ERP недоступен.'),

    ('DOC_VERSION', 'EMAIL', true, '«{hujjat_nomi}» {versiya} versiyasi', '«{hujjat_nomi}», версия {versiya}',
        '{kompaniya_nomi}, «{hujjat_nomi}» yangilandi ({versiya} versiya), {kuchga_kirish_sanasi} dan kuchga kiradi. Administrator ERPʼga kirganda yangi shartlarni qabul qiladi.',
        '{kompaniya_nomi}, документ «{hujjat_nomi}» обновлён (версия {versiya}), вступает в силу с {kuchga_kirish_sanasi}. Администратор примет новые условия при входе в ERP.'),
    ('DOC_VERSION', 'TELEGRAM', true, NULL, NULL,
        '{kompaniya_nomi}, «{hujjat_nomi}» yangilandi ({versiya} versiya), {kuchga_kirish_sanasi} dan kuchga kiradi.',
        '{kompaniya_nomi}, документ «{hujjat_nomi}» обновлён (версия {versiya}), вступает в силу с {kuchga_kirish_sanasi}.');
