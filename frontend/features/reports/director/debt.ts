import { toCents } from "@/features/home/director-view";
import type { components } from "@/lib/api/schema";

export type DebtCollectionView = components["schemas"]["DebtCollectionView"];
export type DebtCustomer = components["schemas"]["DebtCustomer"];
export type DebtInsight = components["schemas"]["DebtInsight"];
export type DebtSources = components["schemas"]["DebtSources"];

export type AgingKey = "notDue" | "d1to30" | "d31to60" | "d61to90" | "d90plus";
export const AGING_KEYS: readonly AgingKey[] = ["notDue", "d1to30", "d31to60", "d61to90", "d90plus"];

/** Ulush foizda (butun, HALF_UP); jami 0 — 0. */
export function pctOf(part: string, whole: string): number {
  const w = toCents(whole);
  if (w <= 0n) return 0;
  const p = toCents(part);
  if (p <= 0n) return 0;
  return Number((p * 100n + w / 2n) / w);
}

/** Chiziq kengligi ulushi (0–1) — faqat koʻrinish uchun. */
export function widthOf(part: string, whole: string): number {
  const w = toCents(whole);
  if (w <= 0n) return 0;
  const p = toCents(part);
  if (p <= 0n) return 0;
  return Number((p * 10000n) / w) / 10000;
}

export function hasAmount(v: string): boolean {
  return /[1-9]/.test(v);
}

/** Manba boʻyicha hujjatlar soni. */
export function docCount(people: readonly { docs: number }[]): number {
  return people.reduce((s, p) => s + p.docs, 0);
}

/** Ikki summani tiyinda qoʻshadi (float ishlatilmaydi): "1.50" + "2.75" → "4.25". */
export function addMoney(a: string, b: string): string {
  const c = toCents(a) + toCents(b);
  const neg = c < 0n;
  const abs = (neg ? -c : c).toString().padStart(3, "0");
  return `${neg ? "-" : ""}${abs.slice(0, -2)}.${abs.slice(-2)}`;
}
