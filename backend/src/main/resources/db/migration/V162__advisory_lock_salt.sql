-- SA0-4 (7a-14): bir vaqtda ishlash qulflari (pg_advisory_xact_lock) butun baza boʻyicha — kompaniyalar bir-birini
-- keraksiz kuttirmasin. Kalitga kompaniya «tuzi» qoʻshiladi (XOR). 1-kompaniya (public) uchun tuz = 0: kalitlar avvalgidek
-- (reliz paytida eski va yangi kod bir vaqtda ishlasa ham qulflar mos keladi).
CREATE FUNCTION yuzplus_lock_salt() RETURNS bigint LANGUAGE sql STABLE AS $$
    SELECT CASE WHEN current_schema() = 'public' THEN 0::bigint ELSE hashtextextended(current_schema(), 0) END
$$;
