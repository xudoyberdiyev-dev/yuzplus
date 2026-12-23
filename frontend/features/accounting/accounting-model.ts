import type { components } from "@/lib/api/schema";

export type AccountingSummary = components["schemas"]["AccountingSummaryView"];

/** Sahifa ruxsati (backend `/api/accounting/summary` bilan bir xil). */
export const ACCOUNTING_VIEW = "invoices.view";

const YM = /^(\d{4})-(\d{2})$/;

/** «YYYY-MM» toʻgʻrimi (oy 01–12). */
export function isMonth(v: string | null | undefined): v is string {
  const m = v ? YM.exec(v) : null;
  return !!m && Number(m[2]) >= 1 && Number(m[2]) <= 12;
}

/** Joriy oy Asia/Tashkent boʻyicha (`now` — sinov uchun). */
export function currentMonth(now = new Date()): string {
  return new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Tashkent", year: "numeric", month: "2-digit" }).format(now).slice(0, 7);
}

/** Oyni siljitish: shiftMonth("2026-01", -1) → "2025-12". */
export function shiftMonth(month: string, delta: number): string {
  const [y, m] = month.split("-").map(Number);
  const idx = y * 12 + (m - 1) + delta;
  const ny = Math.floor(idx / 12);
  const nm = (idx % 12) + 1;
  return `${String(ny).padStart(4, "0")}-${String(nm).padStart(2, "0")}`;
}

/** Oy chegaralari (ISO kunlar): birinchi va oxirgi kun. */
export function monthRange(month: string): { from: string; to: string } {
  const [y, m] = month.split("-").map(Number);
  const last = new Date(Date.UTC(y, m, 0)).getUTCDate();
  return { from: `${month}-01`, to: `${month}-${String(last).padStart(2, "0")}` };
}

/** Oy nomi lugʻat kaliti (`director.months.m1..m12`) va yil. */
export function monthParts(month: string): { key: `m${number}`; year: number } {
  const [y, m] = month.split("-").map(Number);
  return { key: `m${m}`, year: y };
}

/** Kartalardan mavjud roʻyxatlarga oʻtish (filtrlar URL'da; shu oy oraligʻi bilan). */
export function accountingLinks(month: string) {
  const { from, to } = monthRange(month);
  const range = `from=${from}&to=${to}`;
  return {
    receipts: `/receipts?status=posted&${range}`,
    supplierReturns: "/supplier-returns",
    sales: `/reports/sales?${range}`,
    salesReturns: `/reports/returns?${range}`,
    invoicesPending: `/invoices?status=pending&${range}`,
    invoicesSent: `/invoices?status=sent&${range}`,
    invoicesPendingAll: "/invoices?status=pending",
  } as const;
}

/** Oyda hech qanday hujjat yoʻqmi (boʻsh holat). Hozir kutilayotgan fakturalar oyga bogʻliq emas — hisobga olinmaydi. */
export function isEmptyMonth(s: AccountingSummary): boolean {
  return (
    s.receipts.count === 0 &&
    s.supplierReturns.count === 0 &&
    s.sales.count === 0 &&
    s.salesReturns.count === 0 &&
    s.invoices.pending === 0 &&
    s.invoices.sent === 0
  );
}
