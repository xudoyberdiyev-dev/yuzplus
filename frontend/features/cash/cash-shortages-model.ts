import { fromCents, toCents } from "./api";

/** KASSA-KAM: oy jami oldingi oyga nisbatan. `diff` — farq moduli (soʻm, "123.45"). */
export type ShortageTrend = { kind: "up"; diff: string } | { kind: "down"; diff: string } | { kind: "same" } | { kind: "none" };

/** Joriy va oldingi oy kamomadi (tiyinlarda solishtiriladi, float yoʻq). Ikkalasi ham 0 — «none». */
export function shortageTrend(current: string, previous: string): ShortageTrend {
  const c = toCents(current);
  const p = toCents(previous);
  if (c === 0n && p === 0n) return { kind: "none" };
  if (c === p) return { kind: "same" };
  return c > p ? { kind: "up", diff: fromCents(c - p) } : { kind: "down", diff: fromCents(p - c) };
}

/** Excel fayl nomi — server bilan bir xil: «kassa-kamomad-2026-12.xlsx». */
export function cashShortagesFileName(month: string): string {
  return `kassa-kamomad-${month}.xlsx`;
}

/** Ish kuni (ISO «2026-12-31», vaqt zonasisiz) → «31.12.2026»; brauzer vaqt zonasi kunni surmaydi. */
export function dayLabel(iso: string): string {
  const [y, m, d] = iso.split("-");
  return `${d}.${m}.${y}`;
}
