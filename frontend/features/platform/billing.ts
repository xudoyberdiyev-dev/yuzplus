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

/** Kompaniya nomi: javobdagi `companies` roʻyxatidan; topilmasa — «#id». */
export function companyNames(overview: Pick<BillingOverview, "companies"> | undefined): (id: number) => string {
  const map = new Map((overview?.companies ?? []).map((c) => [c.id, c.name]));
  return (id) => map.get(id) ?? `#${id}`;
}

/** Toʻlov ortidagi hisob-faktura raqamlari (taqsimotlar; teskari yozuvlar emas), takrorsiz. */
export function paymentInvoices(p: Pick<BillingPayment, "allocations">): string[] {
  return [...new Set(p.allocations.filter((a) => !a.amount.startsWith("-")).map((a) => a.invoiceNumber))];
}
