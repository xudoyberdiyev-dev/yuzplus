import { toCents } from "@/features/home/director-view";
import type { components } from "@/lib/api/schema";

export type PlanFactView = components["schemas"]["PlanFactView"];
export type PlanFactRow = components["schemas"]["PlanFactRow"];
export type PlanBy = PlanFactView["by"];
export type PlanStatus = PlanFactRow["status"];

export const PLAN_BY: readonly PlanBy[] = ["BRANCH", "OPERATOR", "ZONE", "MANUFACTURER"];

/** Grafik uchun (faqat koʻrinish): soʻm, son. */
export function plotValue(v: string): number {
  return Number(toCents(v)) / 100;
}

export type Pt = { day: number; v: number };

/** Yigʻma grafik chiziqlari: reja (0 → reja, teng taqsimlangan), fakt (1..bugun), prognoz (bugun → oy oxiri), oʻtgan oy. */
export function chartSeries(r: PlanFactView): { plan: Pt[]; fact: Pt[]; forecast: Pt[]; prev: Pt[] } {
  const plan = r.total.plan ? plotValue(r.total.plan) : null;
  const fact = r.factCum.map((v, i) => ({ day: i + 1, v: plotValue(v) }));
  const last = fact.length ? fact[fact.length - 1] : { day: 1, v: 0 };
  const forecast = r.elapsed < r.days ? [last, { day: r.days, v: plotValue(r.total.forecast) }] : [];
  const prev = r.prevCum.slice(0, r.days).map((v, i) => ({ day: i + 1, v: plotValue(v) }));
  return {
    plan:
      plan == null
        ? []
        : [
            { day: 1, v: plan / r.days },
            { day: r.days, v: plan },
          ],
    fact,
    forecast,
    prev,
  };
}

/** Oʻzgarish foizi (fakt vs oʻtgan oy shu kungacha), butun; oʻtgan oy 0 — null. */
export function changePct(cur: string, prev: string): number | null {
  const p = toCents(prev);
  if (p <= 0n) return null;
  const c = toCents(cur);
  const d = (c - p) * 100n;
  const q = d >= 0n ? (d + p / 2n) / p : -((-d + p / 2n) / p);
  return Number(q);
}

/** Holat ohangi: ikonka + soʻz + rang. */
export function statusTone(s: PlanStatus): "success" | "warning" | "danger" | "muted" {
  if (s === "DONE" || s === "ON_TRACK") return "success";
  if (s === "NEAR") return "warning";
  if (s === "BEHIND") return "danger";
  return "muted";
}
