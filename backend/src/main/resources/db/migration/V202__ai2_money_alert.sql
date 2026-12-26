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
    CONSTRAINT money_alert_once UNIQUE (branch_id, kind, subject_type, subject_id, ref_key),
    CONSTRAINT money_alert_seen_ck CHECK ((seen_at IS NULL) = (seen_by IS NULL))
);
CREATE INDEX money_alert_branch_idx ON money_alert (branch_id, detected_at DESC, id DESC);
CREATE INDEX money_alert_new_idx ON money_alert (branch_id, kind) WHERE seen_at IS NULL;
COMMENT ON TABLE money_alert IS 'AI2: qarz va pul nazorati ogohlantirishlari — bir holat bir marta (money_alert_once); faqat koʻrsatadi';
COMMENT ON COLUMN money_alert.ref_key IS 'Holat langari: DEBT_OVERDUE — eng eski kechikkan hujjat (TUR:id), CASH_UNHANDED — eng eski topshirilmagan custody_entry id, BIG_DISCOUNT — order';

-- Oʻchirish yoʻq; oʻzgartirish — faqat «Koʻrildi» belgisi, bir marta (NULL → qiymat), qolgan ustunlar oʻzgarmaydi.
CREATE FUNCTION yuzplus_money_alert_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'UPDATE' THEN
        IF OLD.seen_at IS NULL AND NEW.seen_at IS NOT NULL
           AND (NEW.id, NEW.branch_id, NEW.kind, NEW.subject_type, NEW.subject_id, NEW.ref_key, NEW.amount, NEW.days, NEW.pct,
                NEW.doc_number, NEW.detected_at)
               IS NOT DISTINCT FROM
               (OLD.id, OLD.branch_id, OLD.kind, OLD.subject_type, OLD.subject_id, OLD.ref_key, OLD.amount, OLD.days, OLD.pct,
                OLD.doc_number, OLD.detected_at) THEN
            RETURN NEW;
        END IF;
    END IF;
    RAISE EXCEPTION 'money_alert: ogohlantirishni oʻzgartirib yoki oʻchirib boʻlmaydi (faqat bir marta «Koʻrildi»)';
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
