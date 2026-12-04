import { toCents } from "@/features/home/director-view";
import type { components } from "@/lib/api/schema";
import { AGING_KEYS, type DebtCollectionView } from "./debt";
import type { PlanFactRow, PlanFactView } from "./plan";

export type DirectorSummaryView = components["schemas"]["DirectorSummaryView"];
export type StockHealthView = components["schemas"]["StockHealthView"];
export type CashFlowView = components["schemas"]["CashFlowView"];

/** Ikki ISO sana orasidagi kunlar (b − a). */
export function daysBetween(a: string, b: string): number {
  const ms = Date.UTC(+b.slice(0, 4), +b.slice(5, 7) - 1, +b.slice(8, 10)) - Date.UTC(+a.slice(0, 4), +a.slice(5, 7) - 1, +a.slice(8, 10));
  return Math.round(ms / 86_400_000);
}

/** "2026-12-24" → "24.12". */
export function dayMonth(iso: string): string {
  return `${iso.slice(8, 10)}.${iso.slice(5, 7)}`;
}

/** Oʻtgan oyning shu kunigacha yigʻma savdosi (prevCum — kunma-kun yigʻma); yoʻq — null. */
export function prevToDate(r: PlanFactView): string | null {
  if (!r.hasHistory || r.prevCum.length === 0) return null;
  return r.prevCum[Math.min(r.elapsed, r.prevCum.length) - 1] ?? null;
}

/** Eng orqada qolgan qator (ortda, eng past prognoz %); yoʻq — null. */
export function worstRow(r: PlanFactView): PlanFactRow | null {
  return r.rows
    .filter((x) => x.status === "BEHIND" && x.forecastPct != null)
    .reduce<PlanFactRow | null>((m, x) => (m == null || (x.forecastPct ?? 0) < (m.forecastPct ?? 0) ? x : m), null);
}

/** Kichik chiziqli grafik (sparkline) uchun SVG yoʻli; 2 tadan kam nuqta — "". Faqat koʻrinish uchun. */
export function sparkPath(values: readonly string[], w: number, h: number): string {
  if (values.length < 2) return "";
  const nums = values.map((v) => Number(toCents(v)) / 100);
  const min = Math.min(...nums);
  const max = Math.max(...nums);
  const span = max - min || 1;
  return nums
    .map((v, i) => {
      const x = (i / (nums.length - 1)) * w;
      const y = h - 2 - ((v - min) / span) * (h - 4);
      return `${i === 0 ? "M" : "L"}${x.toFixed(1)} ${y.toFixed(1)}`;
    })
    .join(" ");
}

export type AttentionKind = "CASH" | "DEBT" | "PLAN" | "STOCK";

export interface Attention {
  kind: AttentionKind;
  tone: "danger" | "warning";
}

/** «Bugun eʼtibor bering»: pul yetishmovchiligi, eng xavfli mijoz, reja ortda, sotilib ulgurmaydigan partiyalar — mavjudlari tartib bilan. */
export function attentionKinds(input: {
  cash?: CashFlowView | null;
  debt?: DebtCollectionView | null;
  plan?: PlanFactView | null;
  stock?: StockHealthView | null;
}): Attention[] {
  const out: Attention[] = [];
  if (input.cash?.shortfall) out.push({ kind: "CASH", tone: "danger" });
  if (input.debt?.rows.some((r) => r.level === "HIGH" && /[1-9]/.test(r.overdue))) out.push({ kind: "DEBT", tone: "danger" });
  if (input.plan && worstRow(input.plan)) out.push({ kind: "PLAN", tone: "warning" });
  if (input.stock && input.stock.atRiskBatches > 0) out.push({ kind: "STOCK", tone: "warning" });
  return out;
}

/** Eng xavfli mijoz (muddati oʻtgan qarzi bor, Yuqori xavf, eng katta ball). */
export function topRisk(d: DebtCollectionView) {
  return d.rows.filter((r) => r.level === "HIGH" && /[1-9]/.test(r.overdue)).sort((a, b) => b.score - a.score)[0] ?? null;
}

/** Muddat guruhlarining eng kattasi (ustunlar balandligi uchun). */
export function agingMax(d: DebtCollectionView): string {
  return AGING_KEYS.map((k) => d.aging[k]).reduce((m, v) => (toCents(v) > toCents(m) ? v : m), "0.00");
}
