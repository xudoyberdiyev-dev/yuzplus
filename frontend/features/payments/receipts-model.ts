/** V2-M4-8: MT cheki — server bilan bir xil cheklovlar (`PaymentReceipts`): tur, ≤ 5 MB, bitta MT ga ≤ 5 ta. */
export const RECEIPT_TYPES = ["image/jpeg", "image/png", "image/webp", "application/pdf"] as const;
export const RECEIPT_ACCEPT = RECEIPT_TYPES.join(",");
export const RECEIPT_MAX_BYTES = 5 * 1024 * 1024;
export const RECEIPT_MAX_FILES = 5;

/** Yuklashdan oldin brauzerda tekshirish (server baribir mazmun boʻyicha ham tekshiradi). */
export function receiptProblem(file: { type: string; size: number }): "type" | "size" | null {
  if (!(RECEIPT_TYPES as readonly string[]).includes(file.type)) return "type";
  if (file.size <= 0 || file.size > RECEIPT_MAX_BYTES) return "size";
  return null;
}
