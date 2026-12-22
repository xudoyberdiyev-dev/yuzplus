-- KS5-3: kasr miqdorli qator summasi SQL’da. Bazadagi miqdor butun «kichik birlik»da (haqiqiy × 10^scale),
-- summa = narx × miqdor / 10^scale, HALF_UP tiyingacha (Java: Money.times(qty, scale) bilan bir xil).
-- scale 0 (hozirgi hamma birlik) — natija oldingi price * qty bilan aynan bir xil.
CREATE FUNCTION yuzplus_qty_amount(price NUMERIC, qty BIGINT, pid BIGINT) RETURNS NUMERIC
    LANGUAGE sql STABLE PARALLEL SAFE AS $$
    SELECT CASE WHEN s.scale IS NULL OR s.scale = 0 THEN price * qty
                ELSE round(price * qty / (10::numeric ^ s.scale), 2) END
    FROM (SELECT (SELECT u.scale FROM product p JOIN unit u ON u.id = p.unit_id WHERE p.id = pid) AS scale) s
$$;
COMMENT ON FUNCTION yuzplus_qty_amount(NUMERIC, BIGINT, BIGINT) IS 'KS5: narx × miqdor / 10^(birlik aniqligi), HALF_UP 2 xona';
