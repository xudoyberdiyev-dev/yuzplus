/** KOʻCH ustasi — tekshirish natijalarini bitta koʻrinishga yigʻish (sof funksiyalar). */
import type { SheetKind } from "./sheet-kind";

export type Tone = "ERROR" | "WARN";

export interface Issue {
  file: string;
  sheet: string;
  /** Excel qatori (maʼlum boʻlsa). */
  row: number | null;
  tone: Tone;
  message: string;
}

/**
 * Katalog tekshiruvi (`/api/products|counterparties/import/check`) natijasi → muammolar. `row` — soʻrovdagi qator raqami, u
 * `records` / `dataRows` dan keladi va allaqachon Excel qatori (sarlavha va boʻsh qatorlar sanalgan) — unga sarlavha qoʻshilmaydi.
 */
export function checkIssues<M extends { tone: Tone }>(
  file: string,
  sheet: string,
  rows: { row: number; messages: M[] }[],
  text: (m: M) => string,
): Issue[] {
  return rows.flatMap((r) => r.messages.map((m) => ({ file, sheet, row: r.row, tone: m.tone, message: text(m) })));
}

/** Boʻlim kartasi: qatorlar holati va (qoldiq/qarz uchun) jami. */
export interface SectionSummary {
  kind: SheetKind;
  rows: number;
  ok: number;
  warn: number;
  error: number;
  /** Kontragent: STIR boʻyicha mavjud karta. */
  existing: number;
  /** Tovar — dona. */
  qty: number;
  /** Tovar — tannarx, qarz/kassa — summa (satr, `formatMoney` uchun). */
  amount: string | null;
}

export function emptySection(kind: SheetKind): SectionSummary {
  return { kind, rows: 0, ok: 0, warn: 0, error: 0, existing: 0, qty: 0, amount: null };
}

/** Pul satrlarini qoʻshish — float ishlatilmaydi (tiyinlarda BigInt). */
export function addMoney(a: string | null, b: string | null | undefined): string | null {
  if (b == null || b === "") return a;
  if (a == null) return normalizeMoney(b);
  const cents = toCents(a) + toCents(b);
  return fromCents(cents);
}

function normalizeMoney(s: string): string {
  return fromCents(toCents(s));
}

function toCents(s: string): bigint {
  const t = s
    .trim()
    .replace(/\s|\u00a0/g, "")
    .replace(",", ".");
  const neg = t.startsWith("-");
  const [int = "0", frac = ""] = (neg ? t.slice(1) : t).split(".");
  const v = BigInt(int || "0") * 100n + BigInt((frac + "00").slice(0, 2));
  return neg ? -v : v;
}

function fromCents(c: bigint): string {
  const neg = c < 0n;
  const a = neg ? -c : c;
  const frac = (a % 100n).toString().padStart(2, "0");
  return `${neg ? "-" : ""}${a / 100n}.${frac}`;
}

/** Bir nechta fayldagi bir xil boʻlimni birlashtirish. */
export function mergeSection(a: SectionSummary, b: SectionSummary): SectionSummary {
  return {
    kind: a.kind,
    rows: a.rows + b.rows,
    ok: a.ok + b.ok,
    warn: a.warn + b.warn,
    error: a.error + b.error,
    existing: a.existing + b.existing,
    qty: a.qty + b.qty,
    amount: addMoney(a.amount, b.amount),
  };
}

/** Xatolar CSV qatorlari: fayl, varaq, qator, turi, sabab. */
export function issueRows(issues: Issue[], toneLabel: (t: Tone) => string): string[][] {
  return issues.map((i) => [i.file, i.sheet, i.row == null ? "" : String(i.row), toneLabel(i.tone), i.message]);
}
