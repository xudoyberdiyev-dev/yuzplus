-- IO tasdig'i: kassadan kassa bo'lmagan hisobga katta o'tkazma — katta kassa chiqimi kabi «Tasdiqlashda» (cashBranchApprove).
-- PENDING — pul harakati yo'q; POSTED — o'tkazilgan; REJECTED — rad etilgan (sabab bilan); CANCELLED — bekor (teskari).
ALTER TABLE money_transfer DROP CONSTRAINT money_transfer_status_check;
ALTER TABLE money_transfer ADD CONSTRAINT money_transfer_status_check CHECK (status IN ('PENDING', 'POSTED', 'REJECTED', 'CANCELLED'));
ALTER TABLE money_transfer ADD CONSTRAINT money_transfer_rejected_reason CHECK (status <> 'REJECTED' OR cancel_reason IS NOT NULL);
ALTER TABLE money_transfer ADD COLUMN approved_by BIGINT REFERENCES employee (id);
ALTER TABLE money_transfer ADD COLUMN approved_at TIMESTAMPTZ;

CREATE INDEX money_transfer_pending_idx ON money_transfer (branch_id) WHERE status = 'PENDING';

-- Yakunlangan (rad etilgan / bekor) o'zgarmaydi; holat faqat PENDING → POSTED / REJECTED va POSTED → CANCELLED.
CREATE OR REPLACE FUNCTION yuzplus_money_transfer_locked() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'Oʻtkazma oʻchirilmaydi' USING ERRCODE = 'restrict_violation';
    END IF;
    IF OLD.status IN ('CANCELLED', 'REJECTED') OR NEW.amount <> OLD.amount OR NEW.from_account_id <> OLD.from_account_id
        OR NEW.to_account_id <> OLD.to_account_id OR NEW.transfer_date <> OLD.transfer_date OR NEW.number <> OLD.number
        OR NEW.branch_id <> OLD.branch_id
        OR (OLD.status = 'PENDING' AND NEW.status NOT IN ('PENDING', 'POSTED', 'REJECTED'))
        OR (OLD.status = 'POSTED' AND NEW.status NOT IN ('POSTED', 'CANCELLED')) THEN
        RAISE EXCEPTION 'Oʻtkazma % oʻzgarmaydi', OLD.number USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN NEW;
END;
$$;
