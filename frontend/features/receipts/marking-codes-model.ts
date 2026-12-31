import { CircleX, Lock, PackageCheck, PackageOpen, Truck, Undo2, type LucideIcon } from "lucide-react";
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
  VOID: "neutral",
};

/** Kod holati ikonkasi (holat = ikonka + soʻz + rang). */
export const CODE_STATUS_ICON: Record<MarkCodeStatus, LucideIcon> = {
  IN_STOCK: PackageCheck,
  RESERVED: Lock,
  SHIPPED_CUSTOMER: Truck,
  SHIPPED_RESERVE: PackageOpen,
  RETURNED: Undo2,
  VOID: CircleX,
};

/** Roʻyxat filtri uchun holatlar (bekor qilinganlari roʻyxatda koʻrsatilmaydi). */
export const CODE_FILTER_STATUSES: MarkCodeStatus[] = ["IN_STOCK", "RESERVED", "SHIPPED_CUSTOMER", "SHIPPED_RESERVE", "RETURNED"];

/** Kodlar roʻyxati sahifasi: 1 dan boshlanadigan sahifa → server (0 dan); boʻsh qidiruv va «hammasi» — yuborilmaydi. */
export function codesQuery(opts: { page: number; size: number; q: string; status: string | null }): {
  page: number;
  size: number;
  q?: string;
  status?: MarkCodeStatus;
} {
  const q = opts.q.trim();
  const status = CODE_FILTER_STATUSES.find((s) => s === opts.status);
  return { page: Math.max(opts.page - 1, 0), size: opts.size, ...(q ? { q } : {}), ...(status ? { status } : {}) };
}

/** Blok koʻrinadimi: «Yangi imkoniyatlar» kaliti, «Markirovka» moduli va hujjatda markirovkali mahsulot bor. */
export function markingCodesShown(opts: { newFeatures: boolean; markingModule: boolean; lines: { marked?: boolean }[] }): boolean {
  return opts.newFeatures && opts.markingModule && opts.lines.some((l) => l.marked === true);
}

/**
 * Kod qoʻshish mumkinmi: kirimni qabul qilish ruxsati va hujjat qabul qilingan yoki oʻtkazilgan (qoralama qatorlari hali oʻzgaradi,
 * bekor qilinganiga — yoʻq; reyestr qoldiqqa tegmaydi).
 */
export function canAddCodes(status: string, canAccept: boolean): boolean {
  return canAccept && (status === "ACCEPTED" || status === "POSTED");
}

/**
 * Kodni sabab bilan olib tashlash mumkinmi: qabul qilingan yoki oʻtkazilgan kirim va faqat «Omborda» holatidagi kod (reyestr
 * qoldiqqa tegmaydi).
 */
export function canRemoveCode(receiptStatus: string, codeStatus: string, canAccept: boolean): boolean {
  return canAddCodes(receiptStatus, canAccept) && codeStatus === "IN_STOCK";
}

/** MK1 markirovka ogohlantirishi (server kaliti) → `orders.marking.<kalit>`; nomaʼlum yoki boʻsh — null. */
export function markingWarningKey(w: string | null | undefined): "notInRegistry" | "registryMismatch" | null {
  if (w === "marking.notInRegistry") return "notInRegistry";
  if (w === "marking.registryMismatch") return "registryMismatch";
  return null;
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
