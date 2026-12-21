/** V2-M4-5: «Javobgarlik» paneli — sof yordamchilar (test qilinadi). */

export const CUSTODY_TABS = ["drivers", "goods", "unallocated"] as const;
export type CustodyTab = (typeof CUSTODY_TABS)[number];

/** «Necha kundan koʻp turgan» filtri: 0 — hammasi. */
export const MIN_DAYS = [0, 3, 7, 30] as const;

/** Taqsimlanmagan pul necha kun turgani: 0–2 — oddiy, 3–6 — ogohlantirish, 7+ — qizil. */
export function daysTone(days: number): "neutral" | "warning" | "danger" {
  if (days >= 7) return "danger";
  if (days >= 3) return "warning";
  return "neutral";
}

type Side = { fromType: string; fromId: number; toType: string; toId: number };

/** Jurnal yozuvi shu egaga nisbatan: +1 — unga keldi (javobgarligi oshdi), −1 — undan ketdi. */
export function entrySign(e: Side, holderType: string, holderId: number): 1 | -1 {
  return e.toType === holderType && e.toId === holderId ? 1 : -1;
}

/** «2026-12-21» → «21.12.2026» (vaqt mintaqasiga bogʻliq emas). */
export function formatIsoDay(day: string): string {
  const [y, m, d] = day.split("-");
  return y && m && d ? `${d}.${m}.${y}` : day;
}
