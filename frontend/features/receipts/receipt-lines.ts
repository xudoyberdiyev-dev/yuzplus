import { parseMoneyInput, parseUzDate } from "@/features/counterparties/api";
import { formatQuantity, parseQuantity } from "@/lib/format";

/** Kirim qatorlar jadvali (prototip `DocumentLinesGrid` + `Receipts`) — sof hisob-kitoblar. */

export type GridMode = "edit" | "accept" | "read";

export type GridKey = "product" | "batch" | "mfg" | "exp" | "zone" | "qty" | "fact" | "diff" | "bonusQty" | "price" | "sum";

const PRICE_KEYS: GridKey[] = ["price", "sum"];

/** Ustunlar tartibi — prototip `KEYS` (vat, vatSum yashirin; «Ishlab chiq.» ixtiyoriy ustun — egasi 13.11, O4). */
export function gridKeys(mode: GridMode, hasFact: boolean, pricesVisible: boolean, expiryOn = true): GridKey[] {
  const keys: GridKey[] =
    mode === "edit"
      ? ["product", "batch", "mfg", "exp", "zone", "qty", "bonusQty", "price", "sum"]
      : hasFact
        ? ["product", "batch", "mfg", "exp", "zone", "qty", "fact", "diff", "bonusQty", "price", "sum"]
        : ["product", "batch", "mfg", "exp", "zone", "qty", "bonusQty", "price", "sum"];
  // KS4: «Partiya va muddat» moduli oʻchiq — yaroqlilik ustuni yoʻq (partiya muddatsiz)
  const visible = expiryOn ? keys : keys.filter((k) => k !== "exp");
  return pricesVisible ? visible : visible.filter((k) => !PRICE_KEYS.includes(k));
}

/** Tahrirlanadigan ustunlar (Enter/Tab shu tartibda yuradi). */
export const EDIT_KEYS: GridKey[] = ["batch", "mfg", "exp", "zone", "qty", "bonusQty", "price"];

/**
 * Qator summasi tiyinda: narx × miqdor (BigInt). KS5: `qty` — kiritilgan matn («1,25»), `scale` — birlik aniqligi;
 * summa = narx × kichik birlik / 10^scale, HALF_UP (server bilan bir xil). Narx yoki miqdor xato — null.
 */
export function lineCents(price: string, qty: string, scale = 0): bigint | null {
  const p = parseMoneyInput(price);
  const q = parseQuantity(qty, scale);
  if (!p || q === null) return null;
  const [w, f = ""] = p.split(".");
  const raw = (BigInt(w) * 100n + BigInt((f + "00").slice(0, 2))) * BigInt(q);
  if (scale === 0) return raw;
  const div = 10n ** BigInt(scale);
  return (raw * 2n + div) / (2n * div); // HALF_UP (manfiy emas)
}

function centsToMoney(cents: bigint): string {
  return `${(cents / 100n).toString()}.${(cents % 100n).toString().padStart(2, "0")}`;
}

/** Pul satri × miqdor → «123.45» (tiyingacha aniq, BigInt). Narx yoki miqdor xato — null. */
export function lineSum(price: string, qty: string, scale = 0): string | null {
  const c = lineCents(price, qty, scale);
  return c === null ? null : centsToMoney(c);
}

/** KS5: serverdagi kichik birlik → tahrir maydoni matni (butun birlikda «12», kgda «1,250»). */
export function qtyText(qty: number, scale = 0): string {
  return scale === 0 ? String(qty) : formatQuantity(qty, scale).replace(/\u00a0/g, "");
}

/** Yaroqlilik belgisi: muddati oʻtgan / N kun qoldi (ogohlantirish chegarasi ichida) / yoʻq. */
export function expiryFlag(expiry: string, today: string, warnDays: number): { kind: "expired" } | { kind: "soon"; days: number } | null {
  const iso = parseUzDate(expiry);
  if (!iso) return null;
  const days = Math.round((Date.parse(`${iso}T00:00:00Z`) - Date.parse(`${today}T00:00:00Z`)) / 86_400_000);
  if (days < 0) return { kind: "expired" };
  return days < warnDays ? { kind: "soon", days } : null;
}

/** Enter/Tab: keyingi tahrirlanadigan katak; oxirgi qatordan keyin — null (Enter boʻlsa yangi qator). */
export function nextCell(keys: GridKey[], rows: number, row: number, key: GridKey, dir: 1 | -1): { row: number; key: GridKey } | null {
  let r = row;
  let k = keys.indexOf(key) + dir;
  if (k >= keys.length) {
    k = 0;
    r++;
  } else if (k < 0) {
    k = keys.length - 1;
    r--;
  }
  if (r < 0 || r >= rows) return null;
  return { row: r, key: keys[k] };
}
