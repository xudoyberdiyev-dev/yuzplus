import { toCents } from "@/features/home/director-view";
import type { components } from "@/lib/api/schema";

export type ProfitLossView = components["schemas"]["ProfitLossView"];
export type PnlMonth = components["schemas"]["PnlMonth"];
export type PnlForecast = components["schemas"]["PnlForecast"];
export type PnlInsight = components["schemas"]["PnlInsight"];

/** Jadval/karta birligi: katta summalar — million, kichik filial/sinov — ming soʻm (dizayn: «Hammasi million soʻmda»). */
export type PnlUnit = "mln" | "k";

const MLN = 100_000_000n; // 1 mln soʻm tiyinda
const THOUSAND = 100_000n;

/** Eng katta |savdo| ≥ 10 mln boʻlsa — million, aks holda ming. */
export function pickUnit(values: readonly string[]): PnlUnit {
  const max = values.reduce((m, v) => {
    const c = toCents(v);
    const a = c < 0n ? -c : c;
    return a > m ? a : m;
  }, 0n);
  return max >= 10n * MLN ? "mln" : "k";
}

function groupThousands(digits: string): string {
  return digits.replace(/\B(?=(\d{3})+(?!\d))/g, "\u00a0");
}

/** Summani birlikka boʻlib, butun songa HALF_UP yaxlitlaydi: "3410000000.00", mln → "3.410"; manfiy — "−". */
export function formatScaled(amount: string, unit: PnlUnit): string {
  const c = toCents(amount);
  const div = unit === "mln" ? MLN : THOUSAND;
  const neg = c < 0n;
  const abs = neg ? -c : c;
  const q = (abs + div / 2n) / div;
  return `${neg && q > 0n ? "−" : ""}${groupThousands(q.toString())}`;
}

/** "13.4" → "13,4" (oʻzbekcha oʻnli vergul). */
export function formatDecimal(v: string): string {
  return v.replace(".", ",");
}

/** Foiz modul boʻyicha, vergul bilan: "-4.5" → "4,5". */
export function absPct(v: string): string {
  return formatDecimal(v.startsWith("-") ? v.slice(1) : v);
}

export function isNegative(v: string): boolean {
  return v.trim().startsWith("-") && /[1-9]/.test(v);
}

/** Joriy oydan oldingi tugagan oy (jadvalning 1-ustuni); yoʻq boʻlsa — null. */
export function previousMonth(months: readonly PnlMonth[]): PnlMonth | null {
  const i = months.findIndex((m) => m.partial);
  return i > 0 ? months[i - 1] : null;
}

export function currentMonth(months: readonly PnlMonth[]): PnlMonth | null {
  return months.find((m) => m.partial) ?? null;
}

/** "2026-12" → 12 (1–12). */
export function monthNumber(ym: string): number {
  return Number(ym.slice(5, 7));
}

/** Ustun balandligi ulushi (0–1) — faqat koʻrinish uchun. */
export function share(value: string, max: bigint): number {
  if (max <= 0n) return 0;
  const c = toCents(value);
  if (c <= 0n) return 0;
  return Number((c * 10000n) / max) / 10000;
}

export function maxCents(values: readonly string[]): bigint {
  return values.reduce((m, v) => {
    const c = toCents(v);
    return c > m ? c : m;
  }, 0n);
}

/** Drill-down: hisobot sahifasi shu davr bilan (useReportPeriod `from`/`to` ni qabul qiladi). */
export function drillHref(path: string, from: string, to: string): string {
  const q = new URLSearchParams({ from, to });
  return `${path}?${q.toString()}`;
}
