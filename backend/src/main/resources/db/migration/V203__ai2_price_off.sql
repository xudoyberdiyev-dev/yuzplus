-- AI2-2 (egasi 23.12.2026 12:34, docs/v2/AI2-reja.md): «Notoʻgʻri narx» (PRICE_OFF) — sabab ustuni va chegara; yopish faqat holat davri
-- boʻlgan turlarda (qarz, naqd). Orqaga mos: yangi ustun NULL boʻlishi mumkin, eski kod uni bilmaydi; yangi sozlama — eski kod oʻqimaydi.

-- Sabab (faqat PRICE_OFF): TYPE — qatordagi narx turi mijozga biriktirilganidan boshqa; PRICE — qator narxi amaldagi narxdan chegaradan
-- koʻp farq qiladi; TYPE_PRICE — ikkalasi
ALTER TABLE money_alert ADD COLUMN reason VARCHAR(16) CHECK (reason IN ('TYPE', 'PRICE', 'TYPE_PRICE'));
COMMENT ON COLUMN money_alert.reason IS 'PRICE_OFF sababi: TYPE (narx turi boshqa), PRICE (narx farqi > aiPriceOffPct), TYPE_PRICE; boshqa turlarda NULL';
COMMENT ON COLUMN money_alert.ref_key IS 'Holat kaliti: DEBT_OVERDUE, CASH_UNHANDED — «ep:<holat boshlangan vaqt, ms>» (holat davri), BIG_DISCOUNT — order, PRICE_OFF — line:<qator id>';

-- Qoʻriqchi: sabab ham kalit kabi oʻzgarmaydi; yopish (closed_at) faqat DEBT_OVERDUE va CASH_UNHANDED da (chegirma va narx holati —
-- buyurtma boʻyicha bir marta, yopilmaydi)
CREATE OR REPLACE FUNCTION yuzplus_money_alert_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'UPDATE'
       AND (NEW.id, NEW.branch_id, NEW.kind, NEW.subject_type, NEW.subject_id, NEW.ref_key, NEW.pct, NEW.detected_at, NEW.reason)
           IS NOT DISTINCT FROM (OLD.id, OLD.branch_id, OLD.kind, OLD.subject_type, OLD.subject_id, OLD.ref_key, OLD.pct, OLD.detected_at, OLD.reason)
       AND ((NEW.seen_at, NEW.seen_by) IS NOT DISTINCT FROM (OLD.seen_at, OLD.seen_by) OR (OLD.seen_at IS NULL AND NEW.seen_at IS NOT NULL))
       AND (NEW.closed_at IS NOT DISTINCT FROM OLD.closed_at
            OR (OLD.closed_at IS NULL AND OLD.kind IN ('DEBT_OVERDUE', 'CASH_UNHANDED')))
       AND ((NEW.amount, NEW.days, NEW.doc_number) IS NOT DISTINCT FROM (OLD.amount, OLD.days, OLD.doc_number)
            OR (OLD.closed_at IS NULL AND OLD.kind IN ('DEBT_OVERDUE', 'CASH_UNHANDED'))) THEN
        RETURN NEW;
    END IF;
    RAISE EXCEPTION 'money_alert: ogohlantirishni oʻzgartirib yoki oʻchirib boʻlmaydi (faqat «Koʻrildi» va davom etayotgan holat summasi)';
END $$;

-- Chegara (Sozlamalar → Pul): standart 5 % (docs/v2/AI2-reja.md)
INSERT INTO app_setting (key, value) VALUES ('aiPriceOffPct', 5) ON CONFLICT (key) DO NOTHING;
