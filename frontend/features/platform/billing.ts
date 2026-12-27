import { CircleAlert, CircleCheck, CircleX, Clock, Hourglass, PauseCircle, type LucideIcon } from "lucide-react";
import type { Tone } from "@/components/ui/badge";
import type { components } from "@/lib/api/schema";

/** SA3-3: «Toʻlovlar va hisob-fakturalar» (super admin) — sof yordamchilar (holat → ikonka + soʻz + rang, davr, kompaniya nomi). */
export type BillingOverview = components["schemas"]["BillingOverview"];
export type BillingInvoice = components["schemas"]["BillingInvoice"];
export type BillingPayment = components["schemas"]["BillingPayment"];
export type BillingDebtor = components["schemas"]["BillingDebtor"];
export type BillingDebtorList = components["schemas"]["BillingDebtorList"];

export type InvoiceStatus = BillingInvoice["status"];
export type DebtorStage = BillingDebtor["stage"];
export type PaymentMethod = BillingPayment["method"];

export type BillingTab = "invoices" | "payments" | "debtors";
export const BILLING_TABS: readonly BillingTab[] = ["invoices", "payments", "debtors"];

interface StatusMeta {
  tone: Tone;
  icon: LucideIcon;
  /** `platform` nomlar fazosidagi kalit. */
  label: string;
}

export const INVOICE_STATUS = {
  ISSUED: { tone: "info", icon: Clock, label: "blStatusIssued" },
  PARTIAL: { tone: "warning", icon: Hourglass, label: "blStatusPartial" },
  PAID: { tone: "success", icon: CircleCheck, label: "blStatusPaid" },
  OVERDUE: { tone: "danger", icon: CircleAlert, label: "blStatusOverdue" },
  CANCELLED: { tone: "neutral", icon: CircleX, label: "blStatusCancelled" },
} as const satisfies Record<InvoiceStatus, StatusMeta>;

export const DEBTOR_STAGE = {
  PAYMENT_AWAITED: { tone: "warning", icon: Hourglass, label: "blStagePaymentAwaited" },
  WARNING: { tone: "warning", icon: CircleAlert, label: "blStageWarning" },
  SUSPEND_DUE: { tone: "danger", icon: CircleAlert, label: "blStageSuspendDue" },
  SUSPENDED: { tone: "danger", icon: PauseCircle, label: "blStageSuspended" },
} as const satisfies Record<DebtorStage, StatusMeta>;

export const PAYMENT_METHOD = {
  BANK: "blMethodBank",
  CASH: "blMethodCash",
  CLICK: "blMethodClick",
  PAYME: "blMethodPayme",
  UZUM: "blMethodUzum",
} as const satisfies Record<PaymentMethod, string>;

/** ISO sana → oy boshi va oxiri (Toshkent sanasi ISO satr sifatida keladi). */
export function monthRange(iso: string): { from: string; to: string } {
  const [y, m] = iso.split("-").map(Number);
  const last = new Date(Date.UTC(y, m, 0)).getUTCDate();
  const mm = String(m).padStart(2, "0");
  return { from: `${y}-${mm}-01`, to: `${y}-${mm}-${String(last).padStart(2, "0")}` };
}

/** Oyni siljitish (−1 — oldingi, +1 — keyingi). */
export function shiftMonth(fromIso: string, delta: number): { from: string; to: string } {
  const [y, m] = fromIso.split("-").map(Number);
  const d = new Date(Date.UTC(y, m - 1 + delta, 1));
  return monthRange(`${d.getUTCFullYear()}-${String(d.getUTCMonth() + 1).padStart(2, "0")}-01`);
}

/** Davr aniq bitta toʻliq oy boʻlsa — oʻsha oy; ixtiyoriy davr — null. */
export function wholeMonth(range: { from: string; to: string }): { year: number; month: number } | null {
  const m = monthRange(range.from);
  if (m.from !== range.from || m.to !== range.to) return null;
  const [year, month] = range.from.split("-").map(Number);
  return { year, month };
}

/** Ekran filtrlari (dizayn chiplari): roʻyxat ichida — davr va summalar (KPI) oʻzgarmaydi. */
export interface BillingFilter {
  methods: PaymentMethod[];
  invoiceStatuses: InvoiceStatus[];
  stages: DebtorStage[];
  /** Nomi bilan saqlanadi: boshqa oyda bu kompaniya javobda boʻlmasligi mumkin. */
  company: { id: number; name: string } | null;
}

export const EMPTY_BILLING_FILTER: BillingFilter = { methods: [], invoiceStatuses: [], stages: [], company: null };

export function filterPayments<T extends Pick<BillingPayment, "method" | "companyId">>(rows: readonly T[], f: BillingFilter): T[] {
  return rows.filter(
    (r) => (f.methods.length === 0 || f.methods.includes(r.method)) && (f.company === null || r.companyId === f.company.id),
  );
}

export function filterInvoices<T extends Pick<BillingInvoice, "status" | "companyId">>(rows: readonly T[], f: BillingFilter): T[] {
  return rows.filter(
    (r) => (f.invoiceStatuses.length === 0 || f.invoiceStatuses.includes(r.status)) && (f.company === null || r.companyId === f.company.id),
  );
}

export function filterDebtors<T extends Pick<BillingDebtor, "stage">>(rows: readonly T[], f: BillingFilter): T[] {
  return rows.filter((r) => f.stages.length === 0 || f.stages.includes(r.stage));
}

/** Kompaniya nomi: javobdagi `companies` roʻyxatidan; topilmasa — «#id». */
export function companyNames(overview: Pick<BillingOverview, "companies"> | undefined): (id: number) => string {
  const map = new Map((overview?.companies ?? []).map((c) => [c.id, c.name]));
  return (id) => map.get(id) ?? `#${id}`;
}

/** Toʻlov ortidagi hisob-faktura raqamlari (taqsimotlar; teskari yozuvlar emas), takrorsiz. */
export function paymentInvoices(p: Pick<BillingPayment, "allocations">): string[] {
  return [...new Set(p.allocations.filter((a) => !a.amount.startsWith("-")).map((a) => a.invoiceNumber))];
}

export type BillingSummary = components["schemas"]["BillingSummary"];
export type BillingRefundResult = components["schemas"]["BillingRefundResult"];

/** Qoʻlda kiritiladigan usullar; Click/Payme/Uzum — integratsiya shartnomasidan keyin (hozir «tez kunda»). */
export const MANUAL_METHODS: readonly PaymentMethod[] = ["BANK", "CASH"];
export const SOON_METHODS: readonly PaymentMethod[] = ["CLICK", "PAYME", "UZUM"];

/** Pul satri → tiyin (float yoʻq). Notoʻgʻri satr — 0. */
export function toCents(s: string): bigint {
  const t = s.trim();
  if (!/^-?\d+(\.\d+)?$/.test(t)) return 0n;
  const [i, f = ""] = t.split(".");
  const neg = i.startsWith("-");
  const v = BigInt(neg ? i.slice(1) : i) * 100n + BigInt((f + "00").slice(0, 2));
  return neg ? -v : v;
}

export function fromCents(v: bigint): string {
  const neg = v < 0n;
  const a = (neg ? -v : v).toString().padStart(3, "0");
  return `${neg ? "-" : ""}${a.slice(0, -2)}.${a.slice(-2)}`;
}

/** Qaytarish mumkin boʻlgan qism: summa − qaytarilgan. */
export function refundable(p: Pick<BillingPayment, "amount" | "refunded">): string {
  const v = toCents(p.amount) - toCents(p.refunded);
  return fromCents(v > 0n ? v : 0n);
}

/** Toʻlov qabul qila oladigan (ochiq) hisob-fakturalar — eng eskisi birinchi (server taqsimoti tartibi). */
export function openInvoices(invoices: readonly BillingInvoice[]): BillingInvoice[] {
  return invoices
    .filter((i) => i.status === "ISSUED" || i.status === "PARTIAL" || i.status === "OVERDUE")
    .sort((a, b) => (a.dueDate === b.dueDate ? a.id - b.id : a.dueDate < b.dueDate ? -1 : 1));
}

export interface InvoicePaymentRow {
  paymentId: number;
  paidOn: string;
  method: PaymentMethod;
  reference?: string | null;
  /** Musbat — hisob-fakturaga yozilgan; manfiy — teskari yozuv (bekor qilish / qaytarish). */
  amount: string;
}

/** Hisob-faktura taqsimoti: qaysi toʻlovdan qancha yozilgan (teskari yozuvlar ham). */
export function invoicePayments(invoiceId: number, payments: readonly BillingPayment[]): InvoicePaymentRow[] {
  return payments.flatMap((p) =>
    p.allocations
      .filter((a) => a.invoiceId === invoiceId)
      .map((a) => ({ paymentId: p.id, paidOn: p.paidOn, method: p.method, reference: p.reference, amount: a.amount })),
  );
}

export interface PaymentForm {
  companyId: number | null;
  /** Kanonik satr («1200000.00») yoki boʻsh. */
  amount: string;
  method: PaymentMethod | null;
  /** KK.OO.YYYY */
  paidOn: string;
  reference: string;
  note: string;
  invoiceId: number | null;
}

export type PaymentErrorKey = "blErrCompany" | "blErrAmount" | "blErrMethod" | "blErrDateRequired" | "blDateInvalid" | "blErrDateFuture";
export type PaymentFormErrors = Partial<Record<"companyId" | "amount" | "method" | "paidOn", PaymentErrorKey>>;
export type RefundErrors = Partial<{ amount: "blErrAmount" | "blErrRefundMax"; reason: "reasonRequired" }>;

/** Validatsiya: xato — `platform` kaliti. `paidOnIso` — `parseUzDate` natijasi. */
export function validatePayment(f: PaymentForm, paidOnIso: string | null | undefined, today: string): PaymentFormErrors {
  const e: PaymentFormErrors = {};
  if (f.companyId == null) e.companyId = "blErrCompany";
  if (!f.amount || toCents(f.amount) <= 0n) e.amount = "blErrAmount";
  if (f.method == null || !MANUAL_METHODS.includes(f.method)) e.method = "blErrMethod";
  if (paidOnIso === undefined) e.paidOn = "blErrDateRequired";
  else if (paidOnIso === null) e.paidOn = "blDateInvalid";
  else if (paidOnIso > today) e.paidOn = "blErrDateFuture";
  return e;
}

/** Qaytarish summasi: > 0 va qaytarish mumkin boʻlganidan oshmaydi; sabab majburiy. */
export function validateRefund(amount: string, reason: string, max: string): RefundErrors {
  const e: RefundErrors = {};
  if (!amount || toCents(amount) <= 0n) e.amount = "blErrAmount";
  else if (toCents(amount) > toCents(max)) e.amount = "blErrRefundMax";
  if (!reason.trim()) e.reason = "reasonRequired";
  return e;
}

/** Excel eksport havolasi (davr boʻyicha). */
export function billingExportHref(range: { from: string; to: string } | null): string {
  return range ? `/api/platform/billing/export?from=${range.from}&to=${range.to}` : "/api/platform/billing/export";
}

// ===== SA3-4: kompaniya kartasidagi «Obuna va toʻlovlar» varagʻi =====

export type AutoInvoiceStatus = components["schemas"]["AutoInvoiceStatus"];

/** Kompaniya balansi: musbat — qarz, manfiy — avans, nol — hisob-kitob yopiq. `amount` — musbat satr. */
export function balanceView(s: Pick<BillingSummary, "balance">): { kind: "debt" | "advance" | "zero"; amount: string } {
  const v = toCents(s.balance);
  if (v > 0n) return { kind: "debt", amount: fromCents(v) };
  if (v < 0n) return { kind: "advance", amount: fromCents(-v) };
  return { kind: "zero", amount: "0.00" };
}

/** Toʻlovlar jami (qaytarilgani ayirilgan) va soni. */
export function paymentsTotal(payments: readonly Pick<BillingPayment, "amount" | "refunded">[]): { count: number; sum: string } {
  const sum = payments.reduce((acc, p) => acc + toCents(p.amount) - toCents(p.refunded), 0n);
  return { count: payments.length, sum: fromCents(sum) };
}

function isoOf(d: Date): string {
  return d.toISOString().slice(0, 10);
}

/** ISO sanaga kun qoʻshish (UTC, vaqt mintaqasiz). */
export function addIsoDays(iso: string, days: number): string {
  const d = new Date(`${iso}T00:00:00Z`);
  d.setUTCDate(d.getUTCDate() + days);
  return isoOf(d);
}

/** ISO sanaga oy qoʻshish; kun oy oxiridan oshsa — oy oxiri (31.01 + 1 oy = 28.02). */
export function addIsoMonths(iso: string, months: number): string {
  const [y, m, day] = iso.split("-").map(Number);
  const last = new Date(Date.UTC(y, m - 1 + months + 1, 0)).getUTCDate();
  return isoOf(new Date(Date.UTC(y, m - 1 + months, Math.min(day, last))));
}

/** Taxminiy davr oxiri: boshi + 1 oy − 1 kun (aniq oxirini server langar boʻyicha hisoblaydi). */
export function periodEndOf(startIso: string): string {
  return addIsoDays(addIsoMonths(startIso, 1), -1);
}

/**
 * Yangi hisob-faktura uchun taklif: avto-faktura keyingi davri → oxirgi (bekor qilinmagan) davrdan keyingi kun → bugun.
 * Muddat — davr boshi (oʻtgan boʻlsa — bugun), davr oxiridan kech emas.
 */
export function suggestInvoice(
  invoices: readonly Pick<BillingInvoice, "status" | "periodEnd">[],
  auto: Pick<AutoInvoiceStatus, "periodStart"> | undefined,
  today: string,
): { periodStart: string; dueDate: string } {
  const lastEnd = invoices
    .filter((i) => i.status !== "CANCELLED")
    .map((i) => i.periodEnd)
    .sort()
    .at(-1);
  const periodStart = auto?.periodStart ?? (lastEnd ? addIsoDays(lastEnd, 1) : today);
  const end = periodEndOf(periodStart);
  const due = periodStart < today ? today : periodStart;
  return { periodStart, dueDate: due > end ? end : due };
}

export type InvoiceErrorKey = "blErrDateRequired" | "blDateInvalid" | "blErrDueRange";
export type InvoiceFormErrors = Partial<Record<"periodStart" | "dueDate", InvoiceErrorKey>>;

/** Validatsiya (`parseUzDate` natijalari): muddat davr boshidan koʻpi bilan 31 kun oldin va davr oxiridan kech emas (server qoidasi). */
export function validateInvoice(startIso: string | null | undefined, dueIso: string | null | undefined): InvoiceFormErrors {
  const e: InvoiceFormErrors = {};
  if (startIso === undefined) e.periodStart = "blErrDateRequired";
  else if (startIso === null) e.periodStart = "blDateInvalid";
  if (dueIso === undefined) e.dueDate = "blErrDateRequired";
  else if (dueIso === null) e.dueDate = "blDateInvalid";
  else if (startIso && dueIso < addIsoDays(startIso, -31)) e.dueDate = "blErrDueRange";
  return e;
}

/**
 * Muddat davr oxiridan kech — faqat maslahat (bloklamaydi): yuqori chegarani server tekshiradi (400/409 → oynadagi Alert),
 * mijozdagi davr oxiri taxminiy boʻlgani uchun uni bu yerda taqiqlamaymiz.
 */
export function dueAfterPeriod(startIso: string | null | undefined, dueIso: string | null | undefined): boolean {
  return Boolean(startIso && dueIso && dueIso > periodEndOf(startIso));
}

/** Tarif kodi → nomi (tariflar roʻyxatidan); topilmasa — kod. */
export function tariffLabel(code: string, tariffs: readonly { code: string; name: string }[] | undefined): string {
  return tariffs?.find((p) => p.code === code)?.name ?? code;
}

/** Fayl nomi `Content-Disposition` sarlavhasidan (filename* yoki filename); boʻlmasa — `fallback`. */
export function fileNameFrom(header: string | null, fallback: string): string {
  if (!header) return fallback;
  const star = /filename\*=UTF-8''([^;]+)/i.exec(header)?.[1];
  if (star) {
    try {
      return decodeURIComponent(star);
    } catch {
      /* notoʻgʻri kodlash — oddiy nomga oʻtamiz */
    }
  }
  return /filename="?([^";]+)"?/i.exec(header)?.[1] ?? fallback;
}
