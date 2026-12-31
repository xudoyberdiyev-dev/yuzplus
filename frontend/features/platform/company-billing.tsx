"use client";

import { CircleAlert, FilePlus, FileText, Info, Plus, Wallet } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { Icon } from "@/components/ui/icon";
import { EmptyState, ErrorState, ForbiddenState, Skeleton } from "@/components/ui/system-states";
import { Table, type TableColumn } from "@/components/ui/table";
import { formatIsoDate } from "@/features/counterparties/api";
import { ApiError } from "@/lib/api/client";
import { formatMoney } from "@/lib/format";
import { useCompanyAutoInvoice, useCompanyBilling } from "./api";
import { CreateInvoiceDialog, InvoiceDrawer, PaymentDialog, PaymentDrawer } from "./billing-dialogs";
import {
  INVOICE_STATUS,
  PAYMENT_METHOD,
  balanceView,
  paymentInvoices,
  paymentsTotal,
  suggestInvoice,
  type AutoInvoiceStatus,
  type BillingInvoice,
  type BillingPayment,
  type BillingRefundResult,
} from "./billing";
import { tashkentDay } from "./company-card";

type T = ReturnType<typeof useTranslations<"platform">>;

/** Avto-faktura holati → matn (kartadagi «Keyingi hisob-faktura»). */
/** Davr boʻlmasa matn oxirida qolgan « · » ajratgichni olib tashlaydi. */
function trimSep(s: string): string {
  return s.replace(/\s*·\s*$/, "");
}

function autoText(t: T, a: AutoInvoiceStatus): string {
  return trimSep(autoTextRaw(t, a));
}

function autoTextRaw(t: T, a: AutoInvoiceStatus): string {
  const period = a.periodStart && a.periodEnd ? `${formatIsoDate(a.periodStart)} – ${formatIsoDate(a.periodEnd)}` : "";
  if (a.state === "NOT_ELIGIBLE") return t("blAutoNotEligible");
  if (a.state === "STALLED") return t("blAutoStalledShort", { period });
  if (!a.enabled) return t("blAutoOff", { period });
  if (a.state === "DUE") return t("blAutoDue", { period });
  return t("blAutoWaiting", { date: formatIsoDate(a.issueOn), period });
}

/** «Avto-faktura toʻxtagan — davrni qoʻlda chiqaring» (SA3-2 STALLED) — kartaning har varagʻida sarlavha ostida. */
export function AutoInvoiceStalledBar({ status }: { status: AutoInvoiceStatus }) {
  const t = useTranslations("platform");
  const period = status.periodStart && status.periodEnd ? `${formatIsoDate(status.periodStart)} – ${formatIsoDate(status.periodEnd)}` : "";
  return (
    <div
      className="flex items-center gap-[12px] rounded-card bg-warning-bg px-[16px] py-[12px] text-warning"
      role="status"
      data-testid="notice-auto-stalled"
    >
      <Icon icon={CircleAlert} size={16} />
      <span className="text-body font-semibold">{t("blAutoStalled", { period })}</span>
    </div>
  );
}

/**
 * SA3-4: kompaniya kartasidagi «Obuna va toʻlovlar» varagʻi (dizayn `design/superadmin/Kompaniya kartasi.dc.html`, B/J kadrlar):
 * balans (qarz/avans), avto-faktura holati, shu kompaniyaning hisob-fakturalari va toʻlovlari; `billing.manage` — toʻlovni qoʻlda kiritish
 * (SA3-3 oynasi, kompaniya oldindan tanlangan) va hisob-faktura yaratish. Varaq faqat `billing.view` bilan koʻrinadi; server ham 403 beradi.
 */
export function CompanyBilling({
  company,
  canManage,
  currentTariff,
  tariffName,
}: {
  company: { id: number; name: string };
  canManage: boolean;
  /** Kompaniyaning JORIY tarifi (nomi bilan) — yangi hisob-faktura shu tarif boʻyicha hisoblanadi (oxirgi hisob-fakturadagi emas). */
  currentTariff: string;
  tariffName: (code: string) => string;
}) {
  const t = useTranslations("platform");
  const billing = useCompanyBilling(company.id, true);
  const auto = useCompanyAutoInvoice(company.id, true);
  const [today] = useState(() => tashkentDay(new Date()));
  const [dialog, setDialog] = useState<"pay" | "invoice" | null>(null);
  const [invoiceId, setInvoiceId] = useState<number | null>(null);
  const [paymentId, setPaymentId] = useState<number | null>(null);
  const [reopened, setReopened] = useState<BillingRefundResult | null>(null);

  if (billing.error instanceof ApiError && billing.error.isForbidden) {
    return (
      <div className="rounded-card border border-border bg-surface">
        <ForbiddenState description={t("blForbidden")} />
      </div>
    );
  }
  if (billing.isError) return <ErrorState error={billing.error} onRetry={() => void billing.refetch()} />;

  const data = billing.data;
  if (!data) {
    return (
      <div className="flex flex-col gap-[12px]" aria-busy data-testid="company-billing-loading">
        <Skeleton className="h-[96px] w-full" />
        <Skeleton className="h-[200px] w-full" />
        <Skeleton className="h-[200px] w-full" />
      </div>
    );
  }

  const balance = balanceView(data);
  const paid = paymentsTotal(data.payments);
  const openInvoice = data.invoices.find((i) => i.id === invoiceId) ?? null;
  const openPayment = data.payments.find((p) => p.id === paymentId) ?? null;

  const invoiceColumns: TableColumn<BillingInvoice>[] = [
    { key: "number", title: t("blColNumber"), mono: true, width: 150 },
    { key: "period", title: t("blColPeriod"), render: (r) => `${formatIsoDate(r.periodStart)} – ${formatIsoDate(r.periodEnd)}` },
    { key: "amount", title: t("blColAmount"), align: "right", render: (r) => formatMoney(r.amount) },
    { key: "remaining", title: t("blColRemaining"), align: "right", render: (r) => formatMoney(r.remaining) },
    { key: "due", title: t("blColDue"), render: (r) => formatIsoDate(r.dueDate) },
    {
      key: "status",
      title: t("blColStatus"),
      render: (r) => {
        const s = INVOICE_STATUS[r.status];
        return (
          <Badge tone={s.tone} icon={s.icon}>
            {t(s.label)}
          </Badge>
        );
      },
    },
  ];

  const paymentColumns: TableColumn<BillingPayment>[] = [
    { key: "date", title: t("blColDate"), width: 110, render: (r) => formatIsoDate(r.paidOn) },
    { key: "invoices", title: t("blColNumber"), mono: true, render: (r) => paymentInvoices(r).join(", ") || "—" },
    { key: "amount", title: t("blColAmount"), align: "right", render: (r) => formatMoney(r.amount) },
    { key: "unallocated", title: t("blColUnallocated"), align: "right", render: (r) => formatMoney(r.unallocated) },
    { key: "refunded", title: t("blColRefunded"), align: "right", hideBelow: "xl", render: (r) => formatMoney(r.refunded) },
    { key: "method", title: t("blColMethod"), render: (r) => t(PAYMENT_METHOD[r.method]) },
    { key: "reference", title: t("blColReference"), mono: true, hideBelow: "xl", render: (r) => r.reference ?? "—" },
  ];

  const kpis = [
    {
      key: "balance",
      label: t("blBalance"),
      value:
        balance.kind === "zero" ? (
          <span className="text-section-title text-text-primary">{t("blBalanceZero")}</span>
        ) : (
          <span className={`text-section-title tabular-nums ${balance.kind === "debt" ? "text-danger" : "text-success"}`}>
            {formatMoney(balance.amount)} <span className="text-table text-text-secondary">{t("blSum")}</span>
          </span>
        ),
      hint: balance.kind === "debt" ? t("blBalanceDebt") : balance.kind === "advance" ? t("blBalanceAdvance") : t("blBalanceZeroHint"),
    },
    {
      key: "debt",
      label: t("blColDebt"),
      value: (
        <span className="text-section-title tabular-nums">
          {formatMoney(data.debt)} <span className="text-table text-text-secondary">{t("blSum")}</span>
        </span>
      ),
      hint: t("blDebtHint"),
    },
    {
      key: "advance",
      label: t("blKpiAdvance"),
      value: (
        <span className="text-section-title tabular-nums">
          {formatMoney(data.advance)} <span className="text-table text-text-secondary">{t("blSum")}</span>
        </span>
      ),
      hint: t("blKpiAdvanceHint"),
    },
    {
      key: "next",
      label: t("blNextInvoice"),
      value: auto.isError ? (
        <span className="text-section-title text-text-secondary">—</span>
      ) : !auto.data ? (
        <Skeleton className="h-[28px] w-[160px]" />
      ) : (
        <span className={`text-body font-semibold ${auto.data.state === "STALLED" ? "text-warning" : "text-text-primary"}`}>
          {autoText(t, auto.data)}
        </span>
      ),
      hint: t("blNextInvoiceHint"),
    },
  ];

  return (
    <div className="flex flex-col gap-[16px]" data-testid="company-billing">
      <div className="flex flex-wrap items-center justify-between gap-[12px]">
        {canManage ? (
          <p className="text-table text-text-secondary">{t("blCardSub")}</p>
        ) : (
          <p className="flex items-start gap-[8px] rounded-card bg-info-bg px-[12px] py-[10px] text-table text-info">
            <Icon icon={Info} size={16} className="mt-[2px] shrink-0" />
            {t("blViewOnly")}
          </p>
        )}
        {canManage ? (
          <div className="flex flex-wrap items-center gap-[8px]">
            <Button variant="secondary" icon={FilePlus} onClick={() => setDialog("invoice")}>
              {t("blInvCreateAction")}
            </Button>
            <Button icon={Plus} onClick={() => setDialog("pay")}>
              {t("blAddPayment")}
            </Button>
          </div>
        ) : null}
      </div>

      {reopened && reopened.reopenedInvoices.length > 0 ? (
        <Alert
          tone="warning"
          title={t("blReopenedTitle")}
          action={
            <Button variant="tertiary" size="sm" onClick={() => setReopened(null)}>
              {t("blDismiss")}
            </Button>
          }
        >
          {t("billingRefundReopened", {
            numbers: reopened.reopenedInvoices.map((i) => i.number).join(", "),
            date: formatIsoDate(reopened.suspendNotBefore),
          })}
        </Alert>
      ) : null}

      <div className="grid grid-cols-1 gap-[12px] sm:grid-cols-2 lg:grid-cols-4">
        {kpis.map((k) => (
          <div
            key={k.key}
            className="flex flex-col gap-[4px] rounded-card border border-border bg-surface p-[16px]"
            data-testid={`kpi-${k.key}`}
          >
            <span className="text-table text-text-secondary">{k.label}</span>
            {k.value}
            <span className="text-caption text-text-secondary">{k.hint}</span>
          </div>
        ))}
      </div>

      <Card title={t("blTabInvoices")} flush>
        <div className="overflow-x-auto">
          <Table
            caption={t("blTabInvoices")}
            columns={invoiceColumns}
            rows={data.invoices}
            rowKey={(r) => String(r.id)}
            onRowClick={(r) => setInvoiceId(r.id)}
            activeKey={invoiceId == null ? undefined : String(invoiceId)}
            emptyState={
              <EmptyState
                icon={FileText}
                title={t("blCardNoInvoices")}
                description={canManage ? t("blCardNoInvoicesManage") : t("blCardNoInvoicesText")}
              />
            }
          />
        </div>
      </Card>

      <Card
        title={t("blTabPayments")}
        flush
        wrapActions
        actions={
          paid.count > 0 ? (
            <span className="text-table text-text-secondary">{t("blPaidTotal", { n: paid.count, sum: formatMoney(paid.sum) })}</span>
          ) : undefined
        }
      >
        <div className="overflow-x-auto">
          <Table
            caption={t("blTabPayments")}
            columns={paymentColumns}
            rows={data.payments}
            rowKey={(r) => String(r.id)}
            onRowClick={(r) => setPaymentId(r.id)}
            activeKey={paymentId == null ? undefined : String(paymentId)}
            emptyState={<EmptyState icon={Wallet} title={t("blCardNoPayments")} description={t("blCardNoPaymentsText")} />}
          />
        </div>
      </Card>

      {dialog === "pay" ? <PaymentDialog today={today} company={company} onClose={() => setDialog(null)} /> : null}
      {dialog === "invoice" ? (
        <CreateInvoiceDialog
          company={company}
          suggestion={suggestInvoice(data.invoices, auto.data, today)}
          tariffName={currentTariff}
          onClose={() => setDialog(null)}
        />
      ) : null}
      {openInvoice ? (
        <InvoiceDrawer
          invoice={openInvoice}
          companyName={company.name}
          tariffName={tariffName(openInvoice.tariff)}
          canManage={canManage}
          onClose={() => setInvoiceId(null)}
        />
      ) : null}
      {openPayment ? (
        <PaymentDrawer
          payment={openPayment}
          companyName={company.name}
          canManage={canManage}
          onClose={() => setPaymentId(null)}
          onRefunded={(r) => {
            setReopened(r);
            setPaymentId(null);
          }}
        />
      ) : null}
    </div>
  );
}
