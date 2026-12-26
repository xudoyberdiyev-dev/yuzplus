import { Banknote, BadgePercent, HandCoins, Tag, type LucideIcon } from "lucide-react";
import { formatPct } from "@/features/orders/discount";

/** AI2: ogohlantirish turlari (backend `MoneyAlerts.Kind` bilan bir xil tartib). */
export const ALERT_KINDS = ["DEBT_OVERDUE", "CASH_UNHANDED", "BIG_DISCOUNT", "PRICE_OFF"] as const;
export type AlertKind = (typeof ALERT_KINDS)[number];

/** Filtr: barcha turlar yoki bitta tur. */
export type KindFilter = "ALL" | AlertKind;
export const KIND_FILTERS: readonly KindFilter[] = ["ALL", ...ALERT_KINDS];

/** Roʻyxat va nishon soʻrovlari kaliti (umumiy — «Koʻrildi» dan keyin ikkalasi yangilanadi). */
export const MONEY_ALERTS_KEY = ["money-alerts"] as const;

/** Koʻrish huquqi — backend bilan bir xil (faqat Direktor va Bosh administrator, `alerts.money`). */
export const MONEY_ALERTS_PERM = "alerts.money";

export const KIND_ICON: Record<AlertKind, LucideIcon> = {
  DEBT_OVERDUE: HandCoins,
  CASH_UNHANDED: Banknote,
  BIG_DISCOUNT: BadgePercent,
  PRICE_OFF: Tag,
};

/** Rang: qarz va naqd — xavf (pul yoʻqolishi mumkin), chegirma va narx — eʼtibor. */
export const KIND_TONE: Record<AlertKind, "danger" | "warning"> = {
  DEBT_OVERDUE: "danger",
  CASH_UNHANDED: "danger",
  BIG_DISCOUNT: "warning",
  PRICE_OFF: "warning",
};

export function isAlertKind(v: string | null | undefined): v is AlertKind {
  return !!v && (ALERT_KINDS as readonly string[]).includes(v);
}

/** URL dagi `?kind=` → filtr (notoʻgʻri qiymat — barchasi). */
export function parseKindFilter(v: string | null | undefined): KindFilter {
  return isAlertKind(v) ? v : "ALL";
}

/** Toʻlov tarixi: kechikib yopilganlar ulushi, butun foiz (HALF_UP); yopilgan hujjat boʻlmasa — null. */
export function lateSharePct(closedTotal: number | null | undefined, lateClosed: number | null | undefined): number | null {
  if (!closedTotal || closedTotal <= 0) return null;
  const late = Math.min(Math.max(lateClosed ?? 0, 0), closedTotal);
  return Math.floor((late * 100) / closedTotal + 0.5);
}

export interface ReasonInput {
  kind: AlertKind;
  days?: number | null;
  pct?: string | null;
  reason?: string | null;
  priorCount: number;
  closedTotal?: number | null;
  lateClosed?: number | null;
}

export type ReasonKey = "debt" | "prior" | "history" | "cash" | "discount" | "priceType" | "priceGap";
export interface ReasonPart {
  key: ReasonKey;
  values?: Record<string, string | number>;
}

/** Sabab matni uchun lugʻat kalitlari va oʻrinbosarlar (`moneyAlerts.reason.*`); matnni sahifa `t()` bilan yigʻadi. */
export function reasonParts(a: ReasonInput): ReasonPart[] {
  switch (a.kind) {
    case "DEBT_OVERDUE": {
      const out: ReasonPart[] = [{ key: "debt", values: { days: a.days ?? 0 } }];
      if (a.priorCount > 0) out.push({ key: "prior", values: { n: a.priorCount } });
      const share = lateSharePct(a.closedTotal, a.lateClosed);
      if (share != null) out.push({ key: "history", values: { late: a.lateClosed ?? 0, total: a.closedTotal ?? 0, pct: share } });
      return out;
    }
    case "CASH_UNHANDED":
      return [{ key: "cash", values: { days: a.days ?? 0 } }];
    case "BIG_DISCOUNT":
      return [{ key: "discount", values: { pct: formatPct(a.pct) } }];
    case "PRICE_OFF": {
      const out: ReasonPart[] = [];
      if (a.reason === "TYPE" || a.reason === "TYPE_PRICE") out.push({ key: "priceType" });
      if (a.reason === "PRICE" || a.reason === "TYPE_PRICE") out.push({ key: "priceGap", values: { pct: formatPct(a.pct) } });
      return out.length ? out : [{ key: "priceType" }];
    }
  }
}

/** Bosh sahifa nishoni: faqat ruxsat, «Yangi imkoniyatlar» va yangi ogohlantirish boʻlsa. */
export function showBadge(allowed: boolean, newTotal: number | null | undefined): boolean {
  return allowed && (newTotal ?? 0) > 0;
}
