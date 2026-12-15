/**
 * V1Y-6 DB1: direktor bosh sahifasi oy boshidan KPI — sof funksiyalar (vitest). Hisob backendda (`DirectorHome.MonthKpi`), bu yerda faqat
 * koʻrinish: reja chizigʻi kengligi, oy oʻtgan qismi, foiz yozuvi, pul necha kunga yetishi ogohlantirish darajasi.
 */

/** Reja chizigʻi: 0–1 (100 % dan oshsa ham toʻla). */
export function planBar(pct: number | null | undefined): number {
  if (pct == null || !Number.isFinite(pct) || pct <= 0) return 0;
  return Math.min(1, pct / 100);
}

/** Oyning oʻtgan qismi (vaqt belgisi): 0–1. */
export function timeShare(elapsed: number, days: number): number {
  if (days <= 0) return 0;
  return Math.min(1, Math.max(0, elapsed / days));
}

/** Foiz yozuvi: «47 %», «27,3 %» (oʻnli vergul, U+00A0 bilan). */
export function formatPct(v: number | string | null | undefined): string {
  if (v == null || v === "") return "—";
  const s = typeof v === "number" ? String(v) : v;
  return `${s.replace("-", "−").replace(".", ",")} %`;
}

export type RunwayTone = "danger" | "warning" | "ok";

/** Pul qoldigʻi necha kunga yetadi: chegaradan (7 kun) kam — sariq, uning yarmidan kam — qizil; hisoblanmagan — null. */
export function runwayTone(days: number | null | undefined, warnDays: number): RunwayTone | null {
  if (days == null) return null;
  if (days <= Math.floor(warnDays / 2)) return "danger";
  if (days <= warnDays) return "warning";
  return "ok";
}

/** Reja holati: prognoz ≥ 100 % — yetadi (yashil), ≥ 90 % — yaqin (sariq), aks holda — ortda (qizil); reja yoʻq — null. */
export function planTone(forecastPct: number | null | undefined): RunwayTone | null {
  if (forecastPct == null) return null;
  if (forecastPct >= 100) return "ok";
  if (forecastPct >= 90) return "warning";
  return "danger";
}
