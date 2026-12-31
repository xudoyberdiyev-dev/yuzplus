/** TK-5 Harorat jurnali: qiymatlar butun «oʻndan bir» darajada hisoblanadi (float emas) — server bilan bir xil qoida. */

export const DEGREES = /^\s*[-+−]?\d{1,2}([.,]\d)?\s*$/;
export const MIN_TENTHS = -400;
export const MAX_TENTHS = 600;

/** «4,5» → 45, «−18» → −180, «+8.0» → 80; notoʻgʻri yoki −40…+60 dan tashqarida — null. */
export function parseTenths(raw: string): number | null {
  if (!DEGREES.test(raw)) return null;
  const s = raw.trim().replace(",", ".").replace("−", "-").replace("+", "");
  const negative = s.startsWith("-");
  const [int, frac = "0"] = (negative ? s.slice(1) : s).split(".");
  const v = Number(int) * 10 + Number(frac);
  const tenths = negative ? -v : v;
  return tenths < MIN_TENTHS || tenths > MAX_TENTHS ? null : tenths;
}

/** Meʼyordan tashqarimi (chegaralar kiradi: +8,0 — meʼyorda). */
export function outside(tenths: number, minC: string, maxC: string): boolean {
  const min = parseTenths(minC);
  const max = parseTenths(maxC);
  if (min == null || max == null) return false;
  return tenths < min || tenths > max;
}

/** Server qiymati («4.5», «-18.0») → «+4,5», «−18,0», «0,0». */
export function formatDegrees(value: string): string {
  const t = parseTenths(value);
  if (t == null) return value;
  const abs = Math.abs(t);
  const text = `${Math.floor(abs / 10)},${abs % 10}`;
  return t > 0 ? `+${text}` : t < 0 ? `−${text}` : text;
}

/** «+2,0 … +8,0 °C» */
export function rangeLabel(minC: string, maxC: string): string {
  return `${formatDegrees(minC)} … ${formatDegrees(maxC)} °C`;
}

export function exportHref(warehouseId: number, from: string | null, to: string | null): string {
  const p = new URLSearchParams();
  p.set("warehouseId", String(warehouseId));
  if (from) p.set("from", from);
  if (to) p.set("to", to);
  return `/api/temperature/readings/export?${p.toString()}`;
}
