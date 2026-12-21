-- KS5-1: kasr miqdor — birlik aniqligi (butun sonli «kichik birlik»). Bazada miqdor = haqiqiy miqdor × 10^scale
-- (butun son qoladi: qoldiq CHECK ≥ 0, jurnal, FEFO, zahira, FOR UPDATE — oʻzgarmaydi). 0 — dona (hozirgi hamma maʼlumot),
-- 3 — kg → g, l → ml. scale > 0 faqat «Kasr miqdor» moduli (mod_fractional_qty) yoqiq boʻlsa — dastur tekshiradi.
ALTER TABLE unit ADD COLUMN scale SMALLINT NOT NULL DEFAULT 0 CHECK (scale BETWEEN 0 AND 3);
COMMENT ON COLUMN unit.scale IS 'KS5: kasr xonalari soni (0 — butun). Bazadagi miqdor = haqiqiy × 10^scale';

-- Mahsulotda ishlatilgan birlikning aniqligini oʻzgartirish taqiqlanadi: eski qoldiq va hujjatlar boshqa maʼnoni oladi.
CREATE FUNCTION yuzplus_unit_scale_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.scale IS DISTINCT FROM OLD.scale AND EXISTS (SELECT 1 FROM product WHERE unit_id = OLD.id) THEN
        RAISE EXCEPTION 'unit % is used by products: scale cannot change', OLD.id USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER unit_scale_guard BEFORE UPDATE OF scale ON unit
    FOR EACH ROW EXECUTE FUNCTION yuzplus_unit_scale_guard();
