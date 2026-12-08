-- T8-1 (egasi 08.12.2026): haydovchi xarajati reyssiz ham yoziladi (reys ixtiyoriy).
-- Reyssiz xarajat: haydovchi va filial xarajatning o'zida; manba faqat «o'z pulidan» (OWN); tasdiq — kassir (KO chiqim) yoki rad (sabab bilan),
-- naqd qabulisiz (accept_id yo'q). Hal qilingach o'zgarmaydi (trigger kengaytirildi).

ALTER TABLE trip_expense ADD COLUMN driver_id BIGINT REFERENCES employee (id);
ALTER TABLE trip_expense ADD COLUMN branch_id BIGINT REFERENCES branch (id);

-- Mavjud yozuvlar reysdan to'ldiriladi (qabul qilinganlari ham — himoya triggeri vaqtincha o'chiriladi, faqat shu ikki ustun)
ALTER TABLE trip_expense DISABLE TRIGGER trip_expense_guard;
UPDATE trip_expense x SET driver_id = t.driver_id, branch_id = t.branch_id FROM trip t WHERE t.id = x.trip_id;
ALTER TABLE trip_expense ENABLE TRIGGER trip_expense_guard;

ALTER TABLE trip_expense ALTER COLUMN driver_id SET NOT NULL;
ALTER TABLE trip_expense ALTER COLUMN branch_id SET NOT NULL;
ALTER TABLE trip_expense ALTER COLUMN trip_id DROP NOT NULL;

ALTER TABLE trip_expense ADD CONSTRAINT trip_expense_no_trip_own CHECK (trip_id IS NOT NULL OR source = 'OWN');

-- Hal qilingan: reysli — naqd qabulida (accept_id), reyssiz — kassir alohida (accept_id yo'q)
DO $$
DECLARE c text;
BEGIN
    FOR c IN SELECT conname FROM pg_constraint
             WHERE conrelid = 'trip_expense'::regclass AND contype = 'c' AND pg_get_constraintdef(oid) LIKE '%accept_id IS NOT NULL%'
    LOOP
        EXECUTE format('ALTER TABLE trip_expense DROP CONSTRAINT %I', c);
    END LOOP;
END $$;
ALTER TABLE trip_expense ADD CONSTRAINT trip_expense_decided
    CHECK (status = 'PENDING' OR (decided_by IS NOT NULL AND (accept_id IS NOT NULL OR trip_id IS NULL)));

CREATE INDEX trip_expense_driver_idx ON trip_expense (driver_id, spent_at DESC);
CREATE INDEX trip_expense_branch_pending_idx ON trip_expense (branch_id) WHERE trip_id IS NULL AND status = 'PENDING';

-- Himoya: qabul qilingan (reysli) yoki hal qilingan (reyssiz) xarajat o'zgarmaydi; o'chirish yo'q
CREATE OR REPLACE FUNCTION yuzplus_trip_expense_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' OR OLD.accept_id IS NOT NULL THEN
        RAISE EXCEPTION 'Yoʻl xarajati / avans qabul qilingan — oʻzgartirib boʻlmaydi (faqat qoʻshiladi)';
    END IF;
    IF TG_TABLE_NAME = 'trip_expense' THEN
        IF OLD.trip_id IS NULL AND OLD.status <> 'PENDING' THEN
            RAISE EXCEPTION 'Reyssiz xarajat hal qilingan — oʻzgartirib boʻlmaydi';
        END IF;
    END IF;
    RETURN NEW;
END $$;
