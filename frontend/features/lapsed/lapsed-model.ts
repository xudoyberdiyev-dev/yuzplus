import type { components } from "@/lib/api/schema";

export type LapsedRow = components["schemas"]["LapsedRow"];
export type LapsedCall = components["schemas"]["LapsedCall"];

/** TK-1: roʻyxat ikki qismga — bugun qoʻngʻiroq qilish kerak (server tartibida) va qoʻngʻiroq qilinganlar. */
export function splitLapsed(rows: LapsedRow[]): { due: LapsedRow[]; done: LapsedRow[] } {
  return { due: rows.filter((r) => r.due), done: rows.filter((r) => !r.due) };
}

/** Qatorning kaliti (bir mijoz bir necha filialda boʻlishi mumkin). */
export const lapsedKey = (r: Pick<LapsedRow, "branchId" | "customerId">) => `${r.branchId}:${r.customerId}`;

/** `tel:` havolasi: birinchi raqam (vergul/nuqtali vergul/«/» bilan ajratilgan boʻlsa), faqat raqamlar va boshidagi «+». */
export function telHref(phone: string | undefined): string | null {
  if (!phone) return null;
  const digits = (phone.split(/[,;/]/)[0] ?? "").replace(/[^\d+]/g, "").replace(/(?!^)\+/g, "");
  return digits.replace(/\D/g, "").length >= 5 ? `tel:${digits}` : null;
}
