import { CircleCheck, CircleHelp, TriangleAlert, type LucideIcon } from "lucide-react";

/** MK2 inventarizatsiya kod boʻyicha: skaner natijasi (holat = ikonka + soʻz + rang). */
export type CountCodeResult = "MATCH" | "FOREIGN" | "UNKNOWN";

export const COUNT_CODE_TONE: Record<CountCodeResult, "success" | "warning" | "neutral"> = {
  MATCH: "success",
  FOREIGN: "warning",
  UNKNOWN: "neutral",
};

export const COUNT_CODE_ICON: Record<CountCodeResult, LucideIcon> = {
  MATCH: CircleCheck,
  FOREIGN: TriangleAlert,
  UNKNOWN: CircleHelp,
};

export const countCodesKey = (id: number) => ["inventory-counts", id, "marking-codes"] as const;

/** Blok koʻrinadimi: «Yangi imkoniyatlar» kaliti + «Markirovka» moduli; qoralamada emas (kodlar faqat sanoq ochilgach). */
export function countCodesShown(opts: { newFeatures: boolean; markingModule: boolean; status: string }): boolean {
  return opts.newFeatures && opts.markingModule && opts.status !== "DRAFT";
}

/** Skanerlash mumkinmi: «Sanoq» holati va sanash ruxsati. */
export function canScanCountCodes(opts: { status: string; canCount: boolean }): boolean {
  return opts.status === "COUNTING" && opts.canCount;
}

/**
 * Koʻr sanoq: «Sanoq» holatida inventory.openCount boʻlmasa server kutilgan/topilmagan kodlarni yubormaydi (missingTotal — boʻsh).
 * Shunda «Kutilgan», «Topildi», «Topilmadi» ustunlari va topilmagan kodlar roʻyxati koʻrsatilmaydi.
 */
export function countCodesBlind(data: { missingTotal?: number | null } | undefined): boolean {
  return data != null && data.missingTotal == null;
}

/**
 * Hisob ustunlari («Kutilgan», «Topildi», «Topilmadi») koʻrsatiladimi: faqat javob kelgach va koʻr sanoq boʻlmasa — yuklanayotganda
 * sarlavhalar bir lahza chiqib, keyin yoʻqolmasin.
 */
export function countCodesShowBook(data: { missingTotal?: number | null } | undefined): boolean {
  return data != null && !countCodesBlind(data);
}
