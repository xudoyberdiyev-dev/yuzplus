import { parseQuantity } from "@/lib/format";

/** QM sabablari — prototip `QM_REASONS` tartibida; nomlari lugʻatda `customerReturns.reason.*`. */
export const QM_REASONS = ["EXPIRING", "DAMAGED", "WRONG_ITEM", "REFUSED", "OTHER"] as const;
export type QmReason = (typeof QM_REASONS)[number];

export interface QmRow {
  saleLineId: number;
  productName: string;
  /** KS5-4: birlik aniqligi (0 — butun; 3 — «1,250» kg). */
  scale?: number;
  left: number;
  price: string;
}

export interface QmInput {
  qty: Record<number, string>;
  reason: Record<number, QmReason | undefined>;
}

/** Qator xatosi: nima va qaysi qator (prototip: «1. Mahsulot: Qaytarish mumkin: 2»). */
export type QmLineError =
  | { kind: "qty"; line: number; product: string }
  | { kind: "left"; line: number; product: string; left: number; scale?: number }
  | { kind: "reason"; line: number; product: string };

/** Kiritilgan qatorlar: miqdor 0/boʻsh — oʻtkaziladi; butun son ≤ qoldi; sabab majburiy. */
export function qmLinesFrom(
  rows: QmRow[],
  input: QmInput,
): { lines: { saleLineId: number; qty: number; reason: QmReason }[]; errors: QmLineError[] } {
  const lines: { saleLineId: number; qty: number; reason: QmReason }[] = [];
  const errors: QmLineError[] = [];
  rows.forEach((row, i) => {
    const raw = (input.qty[row.saleLineId] ?? "").trim();
    if (raw === "" || raw === "0") return;
    const line = i + 1;
    const product = row.productName;
    const sc = row.scale ?? 0;
    const qty = parseQuantity(raw, sc);
    if (qty === null || qty <= 0) return void errors.push({ kind: "qty", line, product });
    if (qty > row.left) return void errors.push({ kind: "left", line, product, left: row.left, ...(sc ? { scale: sc } : {}) });
    const reason = input.reason[row.saleLineId];
    if (!reason) return void errors.push({ kind: "reason", line, product });
    lines.push({ saleLineId: row.saleLineId, qty, reason });
  });
  return { lines, errors };
}

/** Qaytarish summasi (sotuv narxida): tiyinlarda hisoblanadi — float xatosiz. */
export function qmTotal(rows: QmRow[], qty: Record<number, string>): string {
  let cents = 0n;
  for (const r of rows) {
    const sc = r.scale ?? 0;
    const n = parseQuantity((qty[r.saleLineId] ?? "").trim(), sc);
    if (n === null || n === 0 || n > r.left) continue;
    const [whole, frac = ""] = r.price.split(".");
    const raw = (BigInt(whole) * 100n + BigInt((frac + "00").slice(0, 2))) * BigInt(n);
    // KS5: qator summasi HALF_UP (server bilan bir xil)
    const div = 10n ** BigInt(sc);
    cents += sc === 0 ? raw : (raw * 2n + div) / (2n * div);
  }
  const s = cents.toString().padStart(3, "0");
  return `${s.slice(0, -2)}.${s.slice(-2)}`;
}
