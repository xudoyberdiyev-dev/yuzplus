import { formatQuantity } from "@/lib/format";
import type { AvgLevel, AvgSalesRow } from "./api";

/** «Necha kunga yetadi» rangi: qizil < 7, sariq 7–20, yashil — yetarli; sotuv yoʻq — neytral. */
export function levelTone(level: AvgLevel): "danger" | "warning" | "success" | "neutral" {
  return level === "RED" ? "danger" : level === "YELLOW" ? "warning" : level === "GREEN" ? "success" : "neutral";
}

/** OS3: «Necha kunga yetadi» 365 kundan oshsa — «1 yildan ortiq» (sana koʻrsatilmaydi). */
export const COVER_YEAR_DAYS = 365;
export function coverOverYear(days: number | null | undefined): boolean {
  return days != null && days > COVER_YEAR_DAYS;
}

/** Kunlik oʻrtacha: 10 dan katta — butun («42»), kichigi — bir xona («0,4», «4,5»). */
export function formatDaily(daily: string): string {
  const n = Number(daily);
  if (!Number.isFinite(n) || n <= 0) return "0";
  if (n >= 10) return formatQuantity(Math.round(n));
  const r = Math.round(n * 10) / 10;
  return Number.isInteger(r) ? String(r) : r.toFixed(1).replace(".", ",");
}

/** Qutilar soni (yuqoriga); qutisiz — null. */
export function boxesOf(qty: number, boxQty: number | null | undefined): number | null {
  if (!boxQty || boxQty <= 1 || qty <= 0) return null;
  return Math.ceil(qty / boxQty);
}

/** Grafik ustunlari balandligi, % (eng kattasi — 100). */
export function barHeights(weeks: number[]): number[] {
  const max = Math.max(0, ...weeks);
  return weeks.map((w) => (max === 0 || w <= 0 ? 0 : Math.max(4, Math.round((w / max) * 100))));
}

/* ── Buyurtma roʻyxati (sahifada, brauzerda saqlanadi) ── */

export type OrderItem = { productId: number; name: string; supplier: string | null; qty: number; boxQty: number | null };

export function addToOrder(list: OrderItem[], row: AvgSalesRow, qty?: number): OrderItem[] {
  const q = Math.max(1, Math.round(qty ?? (row.orderQty > 0 ? row.orderQty : (row.boxQty ?? 1))));
  const item: OrderItem = { productId: row.productId, name: row.name, supplier: row.supplier ?? null, qty: q, boxQty: row.boxQty ?? null };
  const i = list.findIndex((x) => x.productId === row.productId);
  if (i < 0) return [...list, item];
  const next = list.slice();
  next[i] = item;
  return next;
}

export function setOrderQty(list: OrderItem[], productId: number, qty: number): OrderItem[] {
  if (!Number.isFinite(qty)) return list;
  const q = Math.max(0, Math.min(1_000_000, Math.round(qty)));
  return list.map((x) => (x.productId === productId ? { ...x, qty: q } : x));
}

export function removeFromOrder(list: OrderItem[], productId: number): OrderItem[] {
  return list.filter((x) => x.productId !== productId);
}

export function orderStorageKey(branchId: number | null): string {
  return `yuzplus.avgSales.order.${branchId ?? "own"}`;
}

/** Saqlangan roʻyxatni xavfsiz oʻqish (buzilgan maʼlumot — boʻsh roʻyxat). */
export function parseOrder(raw: string | null): OrderItem[] {
  if (!raw) return [];
  try {
    const v: unknown = JSON.parse(raw);
    if (!Array.isArray(v)) return [];
    return v.flatMap((x): OrderItem[] => {
      if (typeof x !== "object" || x === null) return [];
      const o = x as Record<string, unknown>;
      if (typeof o.productId !== "number" || typeof o.name !== "string" || typeof o.qty !== "number") return [];
      return [
        {
          productId: o.productId,
          name: o.name,
          supplier: typeof o.supplier === "string" ? o.supplier : null,
          qty: Math.max(0, Math.round(o.qty)),
          boxQty: typeof o.boxQty === "number" ? o.boxQty : null,
        },
      ];
    });
  } catch {
    return [];
  }
}

/* ── T9 «Oʻrtacha sotuv» v2 ── */

/** Qidiruv chipi: tugagan / kam (qizil-sariq daraja) / yetarli. */
export function stockChipTone(usable: number, level: AvgLevel): "danger" | "warning" | "success" {
  if (usable <= 0) return "danger";
  return level === "RED" || level === "YELLOW" ? "warning" : "success";
}

/** Seriya muddati rangi: ≤ chegara — qizil, ≤ 2 × chegara — sariq, aks holda yashil (muddat nazorati sozlamasi). */
export function expiryTone(expiryIso: string, todayIso: string, warnDays: number): "danger" | "warning" | "success" {
  const days = daysBetween(todayIso, expiryIso);
  if (days <= warnDays) return "danger";
  return days <= warnDays * 2 ? "warning" : "success";
}

/** Muddatgacha toʻliq oylar (≥ 0). */
export function monthsLeft(expiryIso: string, todayIso: string): number {
  return Math.max(0, Math.floor(daysBetween(todayIso, expiryIso) / 30));
}

function daysBetween(fromIso: string, toIso: string): number {
  return Math.round((Date.parse(`${toIso}T00:00:00Z`) - Date.parse(`${fromIso}T00:00:00Z`)) / 86_400_000);
}

/** URL: ?product=ID — bitta dori; ?products=1,2,3 — solishtirish. */
export function parseSelection(product: string | null, products: string | null): { single: number | null; multi: number[] } {
  const id = Number(product);
  const single = product && Number.isInteger(id) && id > 0 ? id : null;
  const multi = (products ?? "")
    .split(",")
    .map((x) => Number(x))
    .filter((x, i, a) => Number.isInteger(x) && x > 0 && a.indexOf(x) === i)
    .slice(0, 50);
  return { single, multi: single ? [] : multi };
}
