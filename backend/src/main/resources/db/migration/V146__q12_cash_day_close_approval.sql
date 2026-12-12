-- Q12-3 (egasi 12.12.2026, V1T-7 + K5): kassa kunini yopish — Direktor yoki Bosh administrator tasdigʻi bilan (Q12-4).
--
-- Kassir sanagan naqdni kiritadi → dastur farqni koʻrsatadi (sozlamadagi ruxsat etilgan farqdan katta boʻlsa — izoh majburiy) →
-- «Kunni yopish» → kun «Yopilmoqda» (PENDING). Tasdiq — faqat Direktor / Bosh administrator (cash.closeApprove, «top»), dasturda yoki
-- Telegram tugmasi bilan. Tasdiqlansa — farq tuzatuvchi KO bilan yoziladi, kun «Yopilgan» (CLOSED). Rad etilsa — sabab bilan
-- (REJECTED), kassir qayta sanaydi (yangi yozuv). «Yopilmoqda» va «Yopilgan» kunga (va undan oldingi kunlarga) shu kassada pul
-- harakati yozilmaydi — Java tekshiruvi + baza triggeri. Tasdiqdagi tuzatuvchi KO — tranzaksiya sozlamasi
-- yuzplus.day_close_account bilan (faqat oʻsha kassa, faqat oʻsha tranzaksiya).
-- Avvalgi «farqni PIN bilan imzolash» (cash.closeDiff) oʻrniga — tasdiq; kalit oʻchiriladi. Mavjud yozuvlar — CLOSED.

-- Ruxsatlar ------------------------------------------------------------------------------------------------------
INSERT INTO permission (key, module, description, grp, kind, page, lock_kind) VALUES
    ('cash.closeApprove', 'cash', 'Kassa kunini yopishni tasdiqlash / rad etish (faqat Direktor va Bosh administrator)', 'money', 'approve',
     'cash', 'top');
INSERT INTO role_permission (role_id, permission_key)
SELECT id, 'cash.closeApprove' FROM role WHERE code IN ('DIRECTOR', 'ADMIN') ON CONFLICT DO NOTHING;
INSERT INTO role_permission_default (role_id, permission_key)
SELECT id, 'cash.closeApprove' FROM role WHERE code IN ('DIRECTOR', 'ADMIN') ON CONFLICT DO NOTHING;

UPDATE role SET perm_version = perm_version + 1
WHERE code IN ('DIRECTOR', 'ADMIN') OR id IN (SELECT role_id FROM role_permission WHERE permission_key = 'cash.closeDiff');
DELETE FROM role_permission WHERE permission_key = 'cash.closeDiff';
DELETE FROM role_permission_default WHERE permission_key = 'cash.closeDiff';
DELETE FROM permission WHERE key = 'cash.closeDiff';

-- Sozlama: izohsiz ruxsat etilgan kassa farqi (soʻm, 0 — har qanday farqqa izoh; Q12-5 «Kunni yopish») --------------------
INSERT INTO app_setting (key, value) VALUES ('cashCloseTolerance', 0) ON CONFLICT (key) DO NOTHING;

-- Holat ------------------------------------------------------------------------------------------------------------
ALTER TABLE cash_day_close
    ADD COLUMN status         VARCHAR(10)  NOT NULL DEFAULT 'CLOSED' CHECK (status IN ('PENDING', 'CLOSED', 'REJECTED')),
    ADD COLUMN decided_at     TIMESTAMPTZ,
    ADD COLUMN rejected_by    BIGINT       REFERENCES employee (id),
    ADD COLUMN reject_reason  VARCHAR(500);
UPDATE cash_day_close SET decided_at = closed_at;
COMMENT ON COLUMN cash_day_close.status IS 'Q12-3: PENDING — yopilmoqda (tasdiq kutmoqda), CLOSED — yopilgan, REJECTED — rad etilgan (qayta sanash)';
COMMENT ON COLUMN cash_day_close.approved_by IS 'Yopishni tasdiqlagan Direktor / Bosh administrator (eski yozuvlarda — farqni PIN bilan imzolagan)';

ALTER TABLE cash_day_close DROP CONSTRAINT IF EXISTS cash_day_close_account_id_close_date_key;
CREATE UNIQUE INDEX cash_day_close_active_uq ON cash_day_close (account_id, close_date) WHERE status <> 'REJECTED';
-- Bitta kassada bir vaqtda faqat bitta «Yopilmoqda»
CREATE UNIQUE INDEX cash_day_close_pending_uq ON cash_day_close (account_id) WHERE status = 'PENDING';

ALTER TABLE cash_day_close DROP CONSTRAINT IF EXISTS cash_day_close_check1;
ALTER TABLE cash_day_close ADD CONSTRAINT cash_day_close_closed_correction
    CHECK (status <> 'CLOSED' OR diff = 0 OR correction_op_id IS NOT NULL);
ALTER TABLE cash_day_close ADD CONSTRAINT cash_day_close_closed_approved
    CHECK (status <> 'CLOSED' OR approved_by IS NOT NULL OR decided_at IS NOT NULL);
ALTER TABLE cash_day_close ADD CONSTRAINT cash_day_close_rejected_reason
    CHECK (status <> 'REJECTED' OR (reject_reason IS NOT NULL AND rejected_by IS NOT NULL));

-- Faqat qoʻshiladi; yagona ruxsat etilgan oʻzgarish — PENDING → CLOSED / REJECTED (qaror maydonlari), qolgani oʻzgarmaydi.
DROP TRIGGER cash_day_close_append_only ON cash_day_close;
CREATE FUNCTION yuzplus_cash_day_close_guard() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'Kassa kunini yopish yozuvi oʻchirilmaydi' USING ERRCODE = 'check_violation';
    END IF;
    IF OLD.status <> 'PENDING' OR NEW.status = 'PENDING'
       OR NEW.account_id <> OLD.account_id OR NEW.close_date <> OLD.close_date OR NEW.expected <> OLD.expected
       OR NEW.counted <> OLD.counted OR NEW.diff <> OLD.diff OR NEW.denominations <> OLD.denominations
       OR NEW.note IS DISTINCT FROM OLD.note OR NEW.closed_by <> OLD.closed_by OR NEW.closed_at <> OLD.closed_at THEN
        RAISE EXCEPTION 'Kassa kunini yopish yozuvi oʻzgarmaydi (faqat «Yopilmoqda» → tasdiq / rad)' USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END
$$;
CREATE TRIGGER cash_day_close_guard BEFORE UPDATE OR DELETE ON cash_day_close
    FOR EACH ROW EXECUTE FUNCTION yuzplus_cash_day_close_guard();

-- Yopilgan / yopilmoqda kunga pul harakati yozilmaydi (bazada ham) --------------------------------------------------
CREATE FUNCTION yuzplus_money_move_day_lock() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    IF coalesce(current_setting('yuzplus.day_close_account', true), '') = NEW.account_id::text THEN
        RETURN NEW;
    END IF;
    IF EXISTS (SELECT 1 FROM cash_day_close c
               WHERE c.account_id = NEW.account_id AND c.status IN ('PENDING', 'CLOSED') AND c.close_date >= NEW.move_date) THEN
        RAISE EXCEPTION 'Kassa kuni yopilgan yoki yopilmoqda: % sanaga harakat yozilmaydi', NEW.move_date USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END
$$;
CREATE TRIGGER money_move_day_lock BEFORE INSERT ON money_move
    FOR EACH ROW EXECUTE FUNCTION yuzplus_money_move_day_lock();

-- Telegram: tasdiq soʻrovi xabarlari (natija hamma tasdiqlovchida tahrirlanadi) -----------------------------------------
CREATE TABLE telegram_cash_close_message (
    close_id     BIGINT       NOT NULL REFERENCES cash_day_close (id),
    chat_id      BIGINT       NOT NULL,
    message_id   BIGINT       NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (close_id, chat_id)
);
