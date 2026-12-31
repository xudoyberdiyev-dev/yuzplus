-- KS5-3: kasr miqdorli qator summasi SQL’da. Bazadagi miqdor butun «kichik birlik»da (haqiqiy × 10^scale),
-- summa = narx × miqdor / 10^scale, HALF_UP tiyingacha (Java: Money.times(qty, scale) bilan bir xil).
-- scale 0 (hozirgi hamma birlik) — natija oldingi price * qty bilan aynan bir xil.

-- Aniqlik maʼlum boʻlsa (soʻrovda JOIN unit) — IMMUTABLE, soʻrov ichiga joylanadi (katta roʻyxatlar uchun).
CREATE FUNCTION yuzplus_scaled_amount(price NUMERIC, qty BIGINT, scale SMALLINT) RETURNS NUMERIC
    LANGUAGE sql IMMUTABLE PARALLEL SAFE AS $$
    SELECT CASE WHEN scale IS NULL OR scale = 0 THEN price * qty ELSE round(price * qty / (10::numeric ^ scale), 2) END
$$;

-- Mahsulot boʻyicha (bitta hujjat ichidagi kichik yigʻindilar uchun): aniqlik mahsulot birligidan olinadi.
CREATE FUNCTION yuzplus_qty_amount(price NUMERIC, qty BIGINT, pid BIGINT) RETURNS NUMERIC
    LANGUAGE sql STABLE PARALLEL SAFE AS $$
    SELECT yuzplus_scaled_amount(price, qty, (SELECT u.scale FROM product p JOIN unit u ON u.id = p.unit_id WHERE p.id = pid))
$$;
COMMENT ON FUNCTION yuzplus_scaled_amount(NUMERIC, BIGINT, SMALLINT) IS 'KS5: narx × miqdor / 10^aniqlik, HALF_UP 2 xona';
COMMENT ON FUNCTION yuzplus_qty_amount(NUMERIC, BIGINT, BIGINT) IS 'KS5: narx × miqdor / 10^(mahsulot birligi aniqligi), HALF_UP 2 xona';
