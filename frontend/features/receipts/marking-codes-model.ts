import type { components } from "@/lib/api/schema";

export type ReceiptMarkCodes = components["schemas"]["ReceiptMarkCodes"];
export type ReceiptMarkCode = components["schemas"]["ReceiptMarkCode"];
export type ReceiptMarkProduct = components["schemas"]["ReceiptMarkProduct"];
export type MarkCodeImportResult = components["schemas"]["MarkCodeImportResult"];
export type MarkCodeStatus = ReceiptMarkCode["status"];

/** Kod holati koʻrinishi: ikonka + soʻz + rang (design/system). Soʻz — `receipts.markingCodes.status.<STATUS>`. */
export const CODE_STATUS_TONE: Record<MarkCodeStatus, "success" | "primary" | "info" | "neutral" | "warning"> = {
  IN_STOCK: "success",
  RESERVED: "primary",
  SHIPPED_CUSTOMER: "info",
  SHIPPED_RESERVE: "neutral",
  RETURNED: "warning",
};

/** Blok koʻrinadimi: «Yangi imkoniyatlar» kaliti, «Markirovka» moduli va hujjatda markirovkali mahsulot bor. */
export function markingCodesShown(opts: { newFeatures: boolean; markingModule: boolean; lines: { marked?: boolean }[] }): boolean {
  return opts.newFeatures && opts.markingModule && opts.lines.some((l) => l.marked === true);
}

/** Kod qoʻshish mumkinmi: kirimni qabul qilish ruxsati va hujjat bekor qilinmagan (tasdiqlanganiga ham — reyestr qoldiqqa tegmaydi). */
export function canAddCodes(status: string, canAccept: boolean): boolean {
  return canAccept && status !== "CANCELLED";
}

/** Mahsulot boʻyicha jami: kirim miqdori, kiritilgan kodlar va qolgani (manfiy emas). */
export function codesTotals(products: Pick<ReceiptMarkProduct, "qty" | "codes">[]): { qty: number; codes: number; left: number } {
  const qty = products.reduce((s, p) => s + p.qty, 0);
  const codes = products.reduce((s, p) => s + p.codes, 0);
  return { qty, codes, left: Math.max(qty - codes, 0) };
}

/** Skaner maydonidagi matn: chetdagi boʻshliq olib tashlanadi; FNC1 (GS) saqlanadi. Boʻsh — null. */
export function cleanScan(raw: string): string | null {
  const s = raw.replace(/^[\s\r\n]+|[\s\r\n]+$/g, "");
  return s === "" ? null : s;
}

/** Fayl natijasidan faqat xato qatorlar (fayl yiqilmaydi — mos kelganlari saqlangan). */
export function importErrors<R extends { ok: boolean }>(r: { rows: R[] }): R[] {
  return r.rows.filter((x) => !x.ok);
}
