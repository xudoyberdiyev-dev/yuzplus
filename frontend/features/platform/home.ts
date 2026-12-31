import type { BillingDebtor, BillingInvoice, BillingPayment } from "./billing";
import { MAIN_COMPANY_ID, type CompanyRow, type TariffRow } from "./api";

/**
 * SA-KARKAS: super admin «Bosh sahifa» hisob-kitoblari (design/superadmin «Bosh sahifa» A freym) —
 * faqat mavjud platforma API javoblaridan (kompaniyalar, tariflar, billing, murojaatlar); sof funksiyalar.
 */

const DAY = 86_400_000;

/** Sana → Toshkent boʻyicha ISO kun («2026-12-27»). */
export function tashkentIso(date: Date): string {
  return new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Tashkent", year: "numeric", month: "2-digit", day: "2-digit" }).format(date);
}

/** ISO kunga n kun qoʻshish. */
export function addDays(iso: string, n: number): string {
  const [y, m, d] = iso.split("-").map(Number);
  return new Date(Date.UTC(y, m - 1, d) + n * DAY).toISOString().slice(0, 10);
}

/** Ikki ISO kun orasidagi kunlar (b − a). */
export function daysBetween(a: string, b: string): number {
  const [ay, am, ad] = a.split("-").map(Number);
  const [by, bm, bd] = b.split("-").map(Number);
  return Math.round((Date.UTC(by, bm - 1, bd) - Date.UTC(ay, am - 1, ad)) / DAY);
}

/** «Yaqinlashayotgan toʻlovlar» uchun billing/overview oraligʻi: hisob-faktura davri boshi muddatdan ±31 kun ichida. */
export function upcomingRange(today: string): { from: string; to: string } {
  return { from: addDays(today, -31), to: addDays(today, 38) };
}

/** Mijoz kompaniyalar (asosiy kompaniya — platforma egasining oʻzi — hisobga kirmaydi). */
function clients(rows: readonly CompanyRow[]): CompanyRow[] {
  return rows.filter((c) => c.id !== MAIN_COMPANY_ID);
}

export interface ClientStats {
  active: number;
  trial: number;
  /** Sinov 7 kun ichida (yoki allaqachon) tugaydiganlar. */
  trialEndingSoon: number;
  newThisMonth: number;
  newPrevMonth: number;
  suspended: number;
}

export function clientStats(rows: readonly CompanyRow[], today: string): ClientStats {
  const list = clients(rows);
  const month = today.slice(0, 7);
  const prev = addDays(`${month}-01`, -1).slice(0, 7);
  const created = (c: CompanyRow) => tashkentIso(new Date(c.createdAt)).slice(0, 7);
  return {
    active: list.filter((c) => c.status === "ACTIVE").length,
    trial: list.filter((c) => c.status === "TRIAL").length,
    trialEndingSoon: trialsEnding(list, today).length,
    newThisMonth: list.filter((c) => created(c) === month).length,
    newPrevMonth: list.filter((c) => created(c) === prev).length,
    suspended: list.filter((c) => c.status === "SUSPENDED").length,
  };
}

export interface TrialEnding {
  id: number;
  name: string;
  endsOn: string;
  /** Necha kun qoldi (0 — bugun, manfiy — tugagan). */
  daysLeft: number;
}

/** Sinov muddati 7 kun ichida tugaydigan (yoki tugagan, lekin hali sinovda) kompaniyalar — eng yaqini birinchi. */
export function trialsEnding(rows: readonly CompanyRow[], today: string, withinDays = 7): TrialEnding[] {
  return clients(rows)
    .filter((c) => c.status === "TRIAL" && c.trialEndsAt)
    .map((c) => {
      const endsOn = tashkentIso(new Date(c.trialEndsAt as string));
      return { id: c.id, name: c.name, endsOn, daysLeft: daysBetween(today, endsOn) };
    })
    .filter((t) => t.daysLeft <= withinDays)
    .sort((a, b) => a.daysLeft - b.daysLeft || a.name.localeCompare(b.name));
}

export interface UpcomingPayment {
  invoiceId: number;
  companyId: number;
  dueDate: string;
  remaining: string;
  daysLeft: number;
}

/** Muddati bugundan 7 kun ichida boʻlgan ochiq (toʻlanmagan qismi bor) hisob-fakturalar — muddat boʻyicha. */
export function upcomingPayments(invoices: readonly BillingInvoice[], today: string, withinDays = 7): UpcomingPayment[] {
  return invoices
    .filter((i) => i.status !== "CANCELLED" && i.status !== "PAID" && !isZero(i.remaining))
    .map((i) => ({
      invoiceId: i.id,
      companyId: i.companyId,
      dueDate: i.dueDate,
      remaining: i.remaining,
      daysLeft: daysBetween(today, i.dueDate),
    }))
    .filter((p) => p.daysLeft >= 0 && p.daysLeft <= withinDays)
    .sort((a, b) => a.dueDate.localeCompare(b.dueDate) || a.invoiceId - b.invoiceId);
}

function isZero(amount: string): boolean {
  return !/[1-9]/.test(amount);
}

/** Pul satrlarini aniq qoʻshish (float yoʻq): «1200000.00» koʻrinishidagi satrlar → satr. */
export function sumMoney(amounts: readonly string[]): string {
  let cents = 0n;
  for (const a of amounts) {
    const neg = a.trim().startsWith("-");
    const [int, frac = ""] = a.trim().replace(/^[-+]/, "").split(".");
    const v = BigInt(int || "0") * 100n + BigInt((frac + "00").slice(0, 2));
    cents += neg ? -v : v;
  }
  const neg = cents < 0n;
  const abs = neg ? -cents : cents;
  return `${neg ? "-" : ""}${abs / 100n}.${String(abs % 100n).padStart(2, "0")}`;
}

/** Davrdagi toʻlovlar: soni va nechta kompaniya. */
export function paymentStats(payments: readonly BillingPayment[]): { count: number; companies: number } {
  return { count: payments.length, companies: new Set(payments.map((p) => p.companyId)).size };
}

export interface LimitIssue {
  id: number;
  name: string;
  kind: "users" | "branches";
  used: number;
  limit: number;
}

/** Tarif limitidan oshgan kompaniyalar (foydalanuvchi yoki filial). */
export function limitIssues(rows: readonly CompanyRow[], tariffs: readonly TariffRow[]): LimitIssue[] {
  const byCode = new Map(tariffs.map((t) => [t.code, t]));
  const out: LimitIssue[] = [];
  for (const c of clients(rows)) {
    const t = byCode.get(c.tariff);
    if (!t || c.status === "SUSPENDED") continue;
    if (c.employees > t.maxUsers) out.push({ id: c.id, name: c.name, kind: "users", used: c.employees, limit: t.maxUsers });
    if (c.branches != null && c.branches > t.maxBranches)
      out.push({ id: c.id, name: c.name, kind: "branches", used: c.branches, limit: t.maxBranches });
  }
  return out;
}

export interface OverdueIssue {
  id: number;
  name: string;
  days: number;
  /** Faqat billing.view boʻlsa (qarzdorlar roʻyxatidan). */
  amount: string | null;
}

/** Toʻlov muddati oʻtganlar: billing ruxsati boʻlsa qarzdorlar roʻyxatidan (summa bilan), aks holda kompaniyalar roʻyxatidan (kunlar). */
export function overdueIssues(debtors: readonly BillingDebtor[] | null, rows: readonly CompanyRow[]): OverdueIssue[] {
  const list = debtors
    ? debtors
        .filter((d) => d.daysOverdue > 0)
        .map((d) => ({ id: d.companyId, name: d.companyName, days: d.daysOverdue, amount: d.overdueDebt as string | null }))
    : clients(rows)
        .filter((c) => (c.paymentOverdueDays ?? 0) > 0)
        .map((c) => ({ id: c.id, name: c.name, days: c.paymentOverdueDays ?? 0, amount: null }));
  return list.sort((a, b) => b.days - a.days || a.name.localeCompare(b.name));
}
