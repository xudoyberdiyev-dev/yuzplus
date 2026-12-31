const MONEY_RE = /^\d{1,3}(\.\d{3})*(,\d{1,2})?$|^\d+([.,]\d{1,2})?$/;

/**
 * «100.000.000» / «100000000,50» → «100000000.50». Butun qismi 16 xonadan uzun boʻlsa (bazadagi NUMERIC(18,2) ga sigʻmaydi) — null.
 */
export function moneyInput(v: string): string | null {
  const s = v.replace(/\s/g, "");
  if (!MONEY_RE.test(s)) return null;
  const c = s.includes(",") ? s.replace(/\./g, "").replace(",", ".") : /^\d{1,3}(\.\d{3})+$/.test(s) ? s.replace(/\./g, "") : s;
  const whole = c.split(".")[0].replace(/^0+(?=\d)/, "");
  if (whole.length > 16) return null;
  return Number(c) > 0 ? c : null;
}
