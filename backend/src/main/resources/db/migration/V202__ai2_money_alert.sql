-- AI2-1 (egasi 23.12.2026 12:34): Qarz va pul nazorati — oddiy qoidalar bilan ogohlantirish. Faqat koʻrsatadi: hech narsani
-- toʻxtatmaydi va oʻzgartirmaydi. Bir holat — bir marta (UNIQUE kalit). Orqaga mos: yangi jadval, sozlamalar va ruxsat — eski kod bilmaydi.

CREATE TABLE money_alert (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    branch_id    BIGINT        NOT NULL REFERENCES branch (id),
    kind         VARCHAR(16)   NOT NULL CHECK (kind IN ('DEBT_OVERDUE', 'CASH_UNHANDED', 'BIG_DISCOUNT', 'PRICE_OFF')),
    subject_type VARCHAR(10)   NOT NULL CHECK (subject_type IN ('CUSTOMER', 'DRIVER', 'ORDER')),
    subject_id   BIGINT        NOT NULL,
    ref_key      VARCHAR(64)   NOT NULL,
    amount       NUMERIC(18, 2) CHECK (amount >= 0),
    days         INTEGER       CHECK (days >= 0),
    pct          NUMERIC(5, 2) CHECK (pct >= 0 AND pct <= 100),
    doc_number   VARCHAR(32),
    detected_at  TIMESTAMPTZ   NOT NULL DEFAULT now(),
    seen_at      TIMESTAMPTZ,
    seen_by      BIGINT        REFERENCES employee (id),
    closed_at    TIMESTAMPTZ,
    CONSTRAINT money_alert_once UNIQUE (branch_id, kind, subject_type, subject_id, ref_key),
    CONSTRAINT money_alert_seen_ck CHECK ((seen_at IS NULL) = (seen_by IS NULL))
);
CREATE INDEX money_alert_branch_idx ON money_alert (branch_id, detected_at DESC, id DESC);
CREATE INDEX money_alert_new_idx ON money_alert (branch_id, kind) WHERE seen_at IS NULL;
-- Holat (qarz, naqd) uzluksiz davom etar ekan — bitta ochiq yozuv (mijoz × filial / haydovchi); parallel tekshiruvda ham ikkinchisi yozilmaydi
CREATE UNIQUE INDEX money_alert_open_once ON money_alert (branch_id, kind, subject_type, subject_id)
    WHERE closed_at IS NULL AND kind IN ('DEBT_OVERDUE', 'CASH_UNHANDED');
-- Katta chegirma qoidasi: oxirgi 30 kunda yuborilgan buyurtmalar (butun jadvalni oʻqimaslik uchun)
CREATE INDEX sales_order_submitted_idx ON sales_order (submitted_at)
    WHERE status NOT IN ('DRAFT', 'CANCELLED', 'REJECTED') AND submitted_at IS NOT NULL;
COMMENT ON TABLE money_alert IS 'AI2: qarz va pul nazorati ogohlantirishlari — bir holat bir marta (money_alert_once); faqat koʻrsatadi';
COMMENT ON COLUMN money_alert.ref_key IS 'Holat kaliti: DEBT_OVERDUE, CASH_UNHANDED — «ep:<holat boshlangan vaqt, ms>» (holat davri), BIG_DISCOUNT — order';
COMMENT ON COLUMN money_alert.closed_at IS 'Holat tugagan vaqt (qarz yopildi / naqd toʻliq topshirildi); NULL — davom etmoqda, summa va kunlar har tekshiruvda yangilanadi';

-- Oʻchirish yoʻq. Oʻzgartirish: «Koʻrildi» belgisi bir marta (NULL → qiymat); davom etayotgan holatning (closed_at IS NULL)
-- joriy summa/kun/hujjat raqami va bir marta yopilishi (closed_at NULL → qiymat). Kalit ustunlari hech qachon oʻzgarmaydi.
CREATE FUNCTION yuzplus_money_alert_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'UPDATE'
       AND (NEW.id, NEW.branch_id, NEW.kind, NEW.subject_type, NEW.subject_id, NEW.ref_key, NEW.pct, NEW.detected_at)
           IS NOT DISTINCT FROM (OLD.id, OLD.branch_id, OLD.kind, OLD.subject_type, OLD.subject_id, OLD.ref_key, OLD.pct, OLD.detected_at)
       AND ((NEW.seen_at, NEW.seen_by) IS NOT DISTINCT FROM (OLD.seen_at, OLD.seen_by) OR (OLD.seen_at IS NULL AND NEW.seen_at IS NOT NULL))
       AND (NEW.closed_at IS NOT DISTINCT FROM OLD.closed_at OR OLD.closed_at IS NULL)
       AND ((NEW.amount, NEW.days, NEW.doc_number) IS NOT DISTINCT FROM (OLD.amount, OLD.days, OLD.doc_number)
            OR (OLD.closed_at IS NULL AND OLD.kind IN ('DEBT_OVERDUE', 'CASH_UNHANDED'))) THEN
        RETURN NEW;
    END IF;
    RAISE EXCEPTION 'money_alert: ogohlantirishni oʻzgartirib yoki oʻchirib boʻlmaydi (faqat «Koʻrildi» va davom etayotgan holat summasi)';
END $$;
CREATE TRIGGER money_alert_guard BEFORE UPDATE OR DELETE ON money_alert FOR EACH ROW EXECUTE FUNCTION yuzplus_money_alert_guard();
CREATE TRIGGER money_alert_no_truncate BEFORE TRUNCATE ON money_alert FOR EACH STATEMENT EXECUTE FUNCTION yuzplus_money_alert_guard();

-- Chegaralar (Sozlamalar → Pul): standartlar — docs/v2/AI2-reja.md
INSERT INTO app_setting (key, value) VALUES
    ('aiDebtOverdueDays', 30),
    ('aiCashHoldDays', 1),
    ('aiDiscountPct', 10)
ON CONFLICT (key) DO NOTHING;

-- Ruxsat: faqat Direktor va Bosh administrator («top» qulf)
INSERT INTO permission (key, module, description, grp, kind, page, lock_kind) VALUES
    ('alerts.money', 'cdebt', 'Pul nazorati: qarz va pul ogohlantirishlari (faqat Direktor va Bosh administrator)', 'money', 'special',
     'cdebt', 'top');

INSERT INTO role_permission (role_id, permission_key)
SELECT r.id, 'alerts.money' FROM role r WHERE r.code IN ('DIRECTOR', 'ADMIN')
ON CONFLICT DO NOTHING;
INSERT INTO role_permission_default (role_id, permission_key)
SELECT r.id, 'alerts.money' FROM role r WHERE r.code IN ('DIRECTOR', 'ADMIN')
ON CONFLICT DO NOTHING;

UPDATE role SET perm_version = perm_version + 1
WHERE id IN (SELECT role_id FROM role_permission WHERE permission_key = 'alerts.money');
