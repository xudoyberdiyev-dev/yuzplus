// KS5-5: kasr birlikli miqdor (kg, l). API dagi miqdor butun «kichik birlik»da: haqiqiy = miqdor / 10^aniqlik.
// Butun birlik (aniqlik 0) — avvalgidek «1 240». Float ishlatilmaydi: matn ↔ butun son.

function groups(digits: string): string {
  return digits.replace(/\B(?=(\d{3})+(?!\d))/g, "\u00a0");
}

/** 1500, 3 → «1,500»; 1240, 0 → «1 240». */
export function formatQty(qty: number, scale = 0): string {
  const sign = qty < 0 ? "-" : "";
  const digits = Math.abs(Math.trunc(qty)).toString();
  if (scale <= 0) return sign + groups(digits);
  const padded = digits.padStart(scale + 1, "0");
  return `${sign}${groups(padded.slice(0, padded.length - scale))},${padded.slice(padded.length - scale)}`;
}

/**
 * Haydovchi kiritgan matn → kichik birlik (0…max). Vergul yoki nuqta; ortiqcha kasr xonalari tashlanadi
 * (yaxlitlanmaydi — qaytgan miqdor yetkazilgandan oshmasin); boshqa belgilar eʼtiborsiz.
 */
export function parseQty(input: string, scale: number, max: number): number {
  const top = Math.max(max, 0);
  if (scale <= 0) return Math.min(Number(input.replace(/\D/g, "") || "0"), top);
  const clean = input.replace(/[^\d.,]/g, "").replace(",", ".");
  const [int = "", frac = ""] = clean.split(".");
  const value = Number((int.replace(/\D/g, "") || "0") + frac.replace(/\D/g, "").slice(0, scale).padEnd(scale, "0"));
  return Math.min(value, top);
}

/** − / + tugmalari: kasr birlikda bitta butun birlikka (1 kg), 0…max oraligʻida. */
export function stepQty(current: number, delta: number, max: number, scale: number): number {
  const unit = scale > 0 ? 10 ** scale : 1;
  return Math.max(0, Math.min(current + delta * unit, Math.max(max, 0)));
}

/** Kasr birlik uchun kiritish matni: oxirgi kiritilgan «1,» yoki «0,5» saqlansin (aks holda vergul yoʻqoladi). */
export function qtyInputText(value: number, scale: number, typed: string | undefined): string {
  if (scale <= 0) return String(value);
  if (typed !== undefined && parseQty(typed, scale, Number.MAX_SAFE_INTEGER) === value) return typed;
  return formatQty(value, scale).replace(/\u00a0/g, "");
}
