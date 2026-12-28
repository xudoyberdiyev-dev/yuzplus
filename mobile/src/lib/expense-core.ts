// HD2: yoʻl xarajati — sof qism (testlar bilan). Pul — tiyinda (bigint), float yoʻq.

export type ExpenseKind = "FUEL" | "MEAL" | "TOLL" | "REPAIR" | "OTHER";
export type ExpenseSource = "ADVANCE" | "OWN" | "COLLECTED";

export const EXPENSE_KINDS: readonly ExpenseKind[] = ["FUEL", "MEAL", "TOLL", "REPAIR", "OTHER"];
export const EXPENSE_SOURCES: readonly ExpenseSource[] = ["ADVANCE", "COLLECTED", "OWN"];

export type ExpenseDraft = {
  kind: ExpenseKind;
  amount: bigint;
  source: ExpenseSource;
  note: string;
  photo: string | null;
  liters: string;
  price: bigint;
  odometer: string;
};

export type DraftError = "amount" | "photo" | "note" | "liters" | "odometer";

/** Xato: summa > 0; yoqilgʻida chek rasmi majburiy; «Boshqa» — izoh majburiy; litr va spidometr — ixtiyoriy, lekin toʻgʻri son. */
export function checkDraft(d: ExpenseDraft): DraftError | null {
  if (d.amount <= 0n) return "amount";
  if (d.kind === "FUEL" && !d.photo) return "photo";
  if (d.kind === "OTHER" && !d.note.trim()) return "note";
  if (d.liters.trim() && !/^\d{1,5}([.,]\d{1,2})?$/.test(d.liters.trim())) return "liters";
  if (d.odometer.trim() && !/^\d{1,7}$/.test(d.odometer.trim())) return "odometer";
  return null;
}

/** Avans qoldigʻi: berilgan avans − avansdan qilingan xarajatlar (manfiy boʻlsa — avans yetmadi). */
export function advanceLeft(advance: bigint, expenses: readonly { amount: bigint; source: ExpenseSource; rejected: boolean }[]): bigint {
  return expenses.reduce((left, x) => (x.source === "ADVANCE" && !x.rejected ? left - x.amount : left), advance);
}

/** Boshlangʻich manba: avans qoldigʻi yetsa — avansdan, aks holda yigʻilgan naqddan. */
export function defaultSource(left: bigint, amount: bigint): ExpenseSource {
  return left > 0n && left >= amount ? "ADVANCE" : "COLLECTED";
}

/** HV-7: avans qoldigʻi chizigʻi — berilgan avansning necha foizi qoldi (0–100, butun; avans yoʻq yoki tugagan — 0). */
export function advancePercent(left: bigint, advance: bigint): number {
  if (advance <= 0n || left <= 0n) return 0;
  if (left >= advance) return 100;
  return Number((left * 100n) / advance);
}

/** HV-7: API’dagi litr («30.000», «12.50») — koʻrsatish uchun «30», «12,5». */
export function litersText(liters: string): string {
  const v = liters.trim();
  if (!v.includes(".")) return v;
  return v.replace(/0+$/, "").replace(/\.$/, "").replace(".", ",");
}

/* ── T8-1: «Xarajatlar» boʻlimi ── */

const TASHKENT_MS = 5 * 60 * 60 * 1000;

/** Joriy oy (Asia/Tashkent), «YYYY-MM». */
export function thisMonth(now: Date = new Date()): string {
  return new Date(now.getTime() + TASHKENT_MS).toISOString().slice(0, 7);
}

/** «2026-12» + (−1) → «2026-11». */
export function shiftMonth(month: string, delta: number): string {
  const [y, m] = month.split("-").map(Number);
  const i = y * 12 + (m - 1) + delta;
  return `${Math.floor(i / 12)}-${String((i % 12) + 1).padStart(2, "0")}`;
}

const MONTHS: Record<string, string[]> = {
  "uz-Latn": ["Yanvar", "Fevral", "Mart", "Aprel", "May", "Iyun", "Iyul", "Avgust", "Sentabr", "Oktabr", "Noyabr", "Dekabr"],
  "uz-Cyrl": ["Январ", "Феврал", "Март", "Апрел", "Май", "Июн", "Июл", "Август", "Сентабр", "Октабр", "Ноябр", "Декабр"],
  ru: ["Январь", "Февраль", "Март", "Апрель", "Май", "Июнь", "Июль", "Август", "Сентябрь", "Октябрь", "Ноябрь", "Декабрь"],
};

/** Sarlavha: «Dekabr» (joriy yil) yoki «Dekabr 2025». */
export function monthLabel(month: string, locale: string, now: Date = new Date()): string {
  const [y, m] = month.split("-").map(Number);
  const name = (MONTHS[locale] ?? MONTHS["uz-Latn"])[m - 1];
  return thisMonth(now).slice(0, 4) === String(y) ? name : `${name} ${y}`;
}

/** Reyssiz xarajat — faqat «oʻz pulidan»; reysli — tanlangan manba. */
export function sourceFor(tripId: number | null, chosen: ExpenseSource): ExpenseSource {
  return tripId === null ? "OWN" : chosen;
}

export const MAX_PHOTOS = 10;

/** Rasmlarni qoʻshish: takrorlar tashlanadi, koʻpi bilan 10 ta. */
export function addPhotos(current: readonly string[], more: readonly string[]): string[] {
  return [...new Set([...current, ...more])].slice(0, MAX_PHOTOS);
}
