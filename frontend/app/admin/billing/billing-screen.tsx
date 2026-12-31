"use client";

import { CircleAlert, CircleCheck, Clock, FileDown, FileText, Info, Plus, Sparkles, Users, Wallet } from "lucide-react";
import { useTranslations } from "next-intl";
import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { DayField } from "@/components/ui/day-field";
import { Icon } from "@/components/ui/icon";
import { EmptyState, ErrorState, ForbiddenState, NoResultsState, Skeleton } from "@/components/ui/system-states";
import { Table, type TableColumn } from "@/components/ui/table";
import { Tabs } from "@/components/ui/tabs";
import { toast } from "@/components/ui/toast";
import { formatIsoDate } from "@/features/counterparties/api";
import { hasPlatformPermission, useBillingDebtors, useBillingOverview, usePlatformMe, useTariffs } from "@/features/platform/api";
import { InvoiceDrawer, PaymentDialog, PaymentDrawer } from "@/features/platform/billing-dialogs";
import {
  DEBTOR_STAGE,
  EMPTY_BILLING_FILTER,
  INVOICE_STATUS,
  PAYMENT_METHOD,
  companyNames,
  paymentInvoices,
  filterDebtors,
  filterInvoices,
  filterPayments,
  monthRange,
  wholeMonth,
  type BillingDebtor,
  type BillingFilter,
  type BillingInvoice,
  type BillingPayment,
  type BillingRefundResult,
  type BillingTab,
  type DebtorStage,
  type InvoiceStatus,
  type PaymentMethod,
  billingExportHref,
  tariffLabel,
} from "@/features/platform/billing";
import { AppliedFilters, FilterMenu, FilterPopover, type AppliedFilter } from "@/features/platform/filter-menu";
import { MonthPicker } from "@/features/platform/month-picker";
import { PlatformPage } from "@/features/platform/platform-shell";
import { ApiError } from "@/lib/api/client";
import { toApiError } from "@/lib/api/errors";
import { formatMoney, formatQuantity } from "@/lib/format";
import { fileNameFrom } from "@/lib/files";

const LIMIT = 500;

const METHODS = Object.keys(PAYMENT_METHOD) as PaymentMethod[];
const INVOICE_STATUSES = Object.keys(INVOICE_STATUS) as InvoiceStatus[];
const STAGES = Object.keys(DEBTOR_STAGE) as DebtorStage[];

/**
 * SA3-3: «Toʻlovlar va hisob-fakturalar» — KPI, hisob-fakturalar, toʻlovlar, qarzdorlar; Egasi/Buxgalter (`billing.manage`) — toʻlovni qoʻlda
 * kiritish, hisob-fakturani bekor qilish, toʻlovni qaytarish; Sotuv — faqat koʻrish; Excel eksport (davr boʻyicha).
 */
export function BillingScreen() {
  const t = useTranslations("platform");
  const router = useRouter();
  const me = usePlatformMe();
  const unauthorized = me.error instanceof ApiError && me.error.isUnauthorized;
  const canView = me.data ? hasPlatformPermission(me.data, "billing.view") : false;
  const canManage = me.data ? hasPlatformPermission(me.data, "billing.manage") : false;
  const [range, setRange] = useState<{ from: string; to: string } | null>(null);
  // Dizayn: birinchi va standart tab — «Toʻlovlar»
  const [tab, setTab] = useState<BillingTab>("payments");
  const overview = useBillingOverview(range, me.isSuccess && canView);
  const debtors = useBillingDebtors(me.isSuccess && canView);
  const [paying, setPaying] = useState(false);
  const [invoiceId, setInvoiceId] = useState<number | null>(null);
  const [paymentId, setPaymentId] = useState<number | null>(null);
  const [reopened, setReopened] = useState<BillingRefundResult | null>(null);
  const [exporting, setExporting] = useState(false);
  const tariffs = useTariffs(me.isSuccess && canView);
  const [filter, setFilter] = useState<BillingFilter>(EMPTY_BILLING_FILTER);

  useEffect(() => {
    if (unauthorized) router.replace("/admin/login");
  }, [unauthorized, router]);

  const data = overview.data;
  const current = range ?? (data ? { from: data.from, to: data.to } : null);
  const name = companyNames(data);
  const openInvoice = data?.invoices.find((i) => i.id === invoiceId) ?? null;
  const openPayment = data?.payments.find((p) => p.id === paymentId) ?? null;
  const forbidden = (me.isSuccess && !canView) || (overview.error instanceof ApiError && overview.error.isForbidden);

  /** Eksport: fetch → fayl; xato (403, 400 …) brauzerda fayl boʻlib yuklanmaydi — toast bilan koʻrsatiladi. */
  async function downloadExport() {
    setExporting(true);
    try {
      const res = await fetch(billingExportHref(current), { credentials: "same-origin" });
      if (!res.ok) throw toApiError(res.status, await res.json().catch(() => undefined));
      const url = URL.createObjectURL(await res.blob());
      const a = document.createElement("a");
      a.href = url;
      a.download = fileNameFrom(res.headers.get("Content-Disposition"), "100plus-tolovlar.xlsx");
      // Firefox/Safari: havola hujjatda boʻlishi kerak; URL yuklab olish boshlangach (keyingi tsiklda) boʻshatiladi
      a.style.display = "none";
      document.body.appendChild(a);
      a.click();
      a.remove();
      setTimeout(() => URL.revokeObjectURL(url), 0);
    } catch (e) {
      toast({ tone: "danger", title: t("blExportFailed"), description: e instanceof ApiError ? e.message : t("blTryAgain") });
    } finally {
      setExporting(false);
    }
  }

  // Dizayn tartibi: Tushgan · Kechikkan · Kutilmoqda · (4-karta); rang — ikonkada, summa asosiy matn rangida
  const kpis = [
    {
      key: "received",
      label: t("blKpiReceived"),
      hint: t("blKpiReceivedHint"),
      value: data?.received,
      icon: CircleCheck,
      tone: "text-success",
    },
    { key: "debt", label: t("blKpiDebt"), hint: t("blKpiDebtHint"), value: data?.debt, icon: CircleAlert, tone: "text-danger" },
    { key: "expected", label: t("blKpiExpected"), hint: t("blKpiExpectedHint"), value: data?.expected, icon: Clock, tone: "text-info" },
    {
      key: "advance",
      label: t("blKpiAdvance"),
      hint: t("blKpiAdvanceHint"),
      value: data?.advance,
      icon: Wallet,
      tone: "text-text-secondary",
    },
  ];

  const invoiceColumns: TableColumn<BillingInvoice>[] = [
    { key: "number", title: t("blColNumber"), mono: true, width: 150 },
    { key: "company", title: t("blColCompany"), wrap: true, render: (r) => name(r.companyId) },
    {
      key: "period",
      title: t("blColPeriod"),
      hideBelow: "xl",
      render: (r) => `${formatIsoDate(r.periodStart)} – ${formatIsoDate(r.periodEnd)}`,
    },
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
    { key: "company", title: t("blColCompany"), wrap: true, render: (r) => name(r.companyId) },
    {
      key: "invoices",
      title: t("blColNumber"),
      mono: true,
      hideBelow: "xl",
      render: (r) => paymentInvoices(r).join(", ") || "—",
    },
    { key: "amount", title: t("blColAmount"), align: "right", render: (r) => formatMoney(r.amount) },
    { key: "method", title: t("blColMethod"), render: (r) => t(PAYMENT_METHOD[r.method]) },
    { key: "reference", title: t("blColReference"), mono: true, hideBelow: "xl", render: (r) => r.reference ?? "—" },
    { key: "unallocated", title: t("blColUnallocated"), align: "right", render: (r) => formatMoney(r.unallocated) },
    { key: "refunded", title: t("blColRefunded"), align: "right", hideBelow: "2xl", render: (r) => formatMoney(r.refunded) },
  ];

  const debtorColumns: TableColumn<BillingDebtor>[] = [
    { key: "company", title: t("blColCompany"), wrap: true, render: (r) => r.companyName },
    {
      key: "stage",
      title: t("blColStatus"),
      render: (r) => {
        const s = DEBTOR_STAGE[r.stage];
        return (
          <Badge tone={s.tone} icon={s.icon}>
            {t(s.label)}
          </Badge>
        );
      },
    },
    { key: "debt", title: t("blColDebt"), align: "right", render: (r) => formatMoney(r.debt) },
    { key: "overdue", title: t("blColOverdue"), align: "right", hideBelow: "xl", render: (r) => formatMoney(r.overdueDebt) },
    { key: "invoice", title: t("blColNumber"), mono: true, hideBelow: "xl", render: (r) => r.oldestInvoiceNumber },
    { key: "days", title: t("blColDays"), align: "right", render: (r) => t("blDays", { n: r.daysOverdue }) },
    {
      key: "suspendOn",
      title: t("blColSuspendOn"),
      render: (r) => (r.suspendOn ? formatIsoDate(r.suspendOn) : t("blNoSuspend")),
    },
  ];

  const payments = filterPayments(data?.payments ?? [], filter);
  const invoices = filterInvoices(data?.invoices ?? [], filter);
  const debtorRows = filterDebtors(debtors.data?.debtors ?? [], filter);
  const clearFilters = () => setFilter(EMPTY_BILLING_FILTER);
  const noResults = <NoResultsState onClearFilters={clearFilters} />;
  const customRange = current !== null && wholeMonth(current) === null;
  const listed = data?.companies ?? [];
  // Tanlangan kompaniya bu davrda boʻlmasa ham roʻyxatda qoladi (nomi bilan) — filtrni koʻrish va olib tashlash mumkin
  const picked = filter.company;
  const companies = picked && !listed.some((c) => c.id === picked.id) ? [picked, ...listed] : listed;
  const companyOptions = companies.map((c) => ({ value: String(c.id), label: c.name }));
  // Tab filtri yoqilgan: nechta qator koʻrinayotgani (davr va KPI — filtrsiz)
  const narrowed =
    tab === "payments"
      ? data && (filter.methods.length > 0 || picked)
        ? { shown: payments.length, total: data.payments.length }
        : null
      : tab === "invoices"
        ? data && (filter.invoiceStatuses.length > 0 || picked)
          ? { shown: invoices.length, total: data.invoices.length }
          : null
        : debtors.data && filter.stages.length > 0
          ? { shown: debtorRows.length, total: debtors.data.debtors.length }
          : null;

  // Tanlangan filtrlar — faqat shu tabga tegishlilari
  const applied: AppliedFilter[] = [];
  if (tab === "payments" && filter.methods.length > 0)
    applied.push({
      key: "method",
      label: t("blColMethod"),
      value: filter.methods.map((m) => t(PAYMENT_METHOD[m])).join(", "),
      onClear: () => setFilter((f) => ({ ...f, methods: [] })),
    });
  if (tab === "invoices" && filter.invoiceStatuses.length > 0)
    applied.push({
      key: "status",
      label: t("blColStatus"),
      value: filter.invoiceStatuses.map((s) => t(INVOICE_STATUS[s].label)).join(", "),
      onClear: () => setFilter((f) => ({ ...f, invoiceStatuses: [] })),
    });
  if (tab === "debtors" && filter.stages.length > 0)
    applied.push({
      key: "stage",
      label: t("blColStatus"),
      value: filter.stages.map((s) => t(DEBTOR_STAGE[s].label)).join(", "),
      onClear: () => setFilter((f) => ({ ...f, stages: [] })),
    });
  if (tab !== "debtors" && picked)
    applied.push({
      key: "company",
      label: t("blColCompany"),
      value: picked.name,
      onClear: () => setFilter((f) => ({ ...f, company: null })),
    });
  if (tab !== "debtors" && customRange && current)
    applied.push({
      key: "range",
      label: t("filterDate"),
      value: `${formatIsoDate(current.from)} – ${formatIsoDate(current.to)}`,
      onClear: () => setRange(monthRange(current.from)),
    });

  const loadingRows = (
    <div className="flex flex-col gap-[8px] p-[16px]" aria-busy>
      {[0, 1, 2, 3, 4].map((i) => (
        <Skeleton key={i} className="h-[40px] w-full" />
      ))}
    </div>
  );

  function body() {
    if (tab === "debtors") {
      if (debtors.isError) return <ErrorState error={debtors.error} onRetry={() => void debtors.refetch()} />;
      if (!debtors.data) return loadingRows;
      if (debtors.data.debtors.length > 0 && debtorRows.length === 0) return noResults;
      return (
        <Table
          caption={t("blTabDebtors")}
          columns={debtorColumns}
          rows={debtorRows}
          rowKey={(r) => String(r.companyId)}
          emptyState={<EmptyState icon={Users} title={t("blEmptyDebtors")} description={t("blEmptyDebtorsText")} />}
        />
      );
    }
    if (overview.isError) return <ErrorState error={overview.error} onRetry={() => void overview.refetch()} />;
    if (!data) return loadingRows;
    if (tab === "invoices" ? data.invoices.length > 0 && invoices.length === 0 : data.payments.length > 0 && payments.length === 0)
      return noResults;
    return tab === "invoices" ? (
      <Table
        caption={t("blTabInvoices")}
        columns={invoiceColumns}
        rows={invoices}
        rowKey={(r) => String(r.id)}
        onRowClick={(r) => setInvoiceId(r.id)}
        activeKey={invoiceId == null ? undefined : String(invoiceId)}
        emptyState={<EmptyState icon={FileText} title={t("blEmptyInvoices")} description={t("blEmptyInvoicesText")} />}
      />
    ) : (
      <Table
        caption={t("blTabPayments")}
        columns={paymentColumns}
        rows={payments}
        rowKey={(r) => String(r.id)}
        onRowClick={(r) => setPaymentId(r.id)}
        activeKey={paymentId == null ? undefined : String(paymentId)}
        emptyState={<EmptyState icon={Wallet} title={t("blEmptyPayments")} description={t("blEmptyPaymentsText")} />}
      />
    );
  }

  const shown = tab === "invoices" ? data?.invoices.length : tab === "payments" ? data?.payments.length : undefined;

  return (
    <PlatformPage login={me.data?.login} active="billing">
      <div className="mx-auto flex w-full max-w-[1280px] flex-col gap-[20px] p-[16px] md:p-[24px]">
        <div className="flex flex-wrap items-start justify-between gap-[12px]">
          <h1 className="min-w-0 text-page-title">{t("blTitle")}</h1>
          {me.isSuccess && canView && !forbidden ? (
            <div className="flex flex-wrap items-center gap-[8px]">
              <MonthPicker range={current} onChange={setRange} />
              <Button variant="secondary" icon={FileDown} loading={exporting} onClick={() => void downloadExport()}>
                {t("blExport")}
              </Button>
              {canManage ? (
                <Button icon={Plus} disabled={!data} onClick={() => setPaying(true)}>
                  {t("blAddPayment")}
                </Button>
              ) : null}
            </div>
          ) : null}
        </div>
        {me.isError && !unauthorized ? (
          <ErrorState error={me.error} onRetry={() => void me.refetch()} />
        ) : forbidden ? (
          <div className="rounded-card border border-border bg-surface">
            <ForbiddenState description={t("blForbidden")} />
          </div>
        ) : (
          <>
            {me.isSuccess && !canManage ? (
              <p className="flex items-start gap-[8px] rounded-card bg-info-bg px-[12px] py-[10px] text-table text-info">
                <Icon icon={Info} size={16} className="mt-[2px] shrink-0" />
                {t("blViewOnly")}
              </p>
            ) : null}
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
            <p className="flex flex-wrap items-center gap-[8px] text-table text-text-secondary" data-testid="billing-soon">
              <Badge tone="neutral" icon={Sparkles}>
                {t("blSoon")}
              </Badge>
              {t("blSoonText")}
            </p>
            <div className="grid grid-cols-1 gap-[12px] sm:grid-cols-2 lg:grid-cols-4">
              {kpis.map((k) => (
                <div key={k.key} className="flex flex-col gap-[4px] rounded-card border border-border bg-surface p-[16px]">
                  <span className="flex items-center gap-[6px] text-table text-text-secondary">
                    <Icon icon={k.icon} size={16} className={k.tone} />
                    {k.label}
                  </span>
                  {overview.isError ? (
                    <span className="text-section-title text-text-secondary">—</span>
                  ) : k.value === undefined ? (
                    <Skeleton className="h-[36px] w-[180px]" />
                  ) : (
                    <span className="whitespace-nowrap text-kpi text-text-primary tabular-nums">
                      {formatMoney(k.value)} <span className="text-table text-text-secondary">{t("blSum")}</span>
                    </span>
                  )}
                  <span className="text-caption text-text-secondary">{k.hint}</span>
                </div>
              ))}
            </div>
            <Tabs
              aria-label={t("blTitle")}
              value={tab}
              onChange={(k) => setTab(k as BillingTab)}
              items={[
                { key: "payments", label: t("blTabPayments"), count: data?.payments.length },
                { key: "invoices", label: t("blTabInvoices"), count: data?.invoices.length },
                { key: "debtors", label: t("blTabDebtors"), alert: debtors.data?.debtors.length },
              ]}
            />
            <div className="flex flex-col gap-[12px]">
              <div className="flex flex-wrap items-center gap-[8px]">
                {tab === "payments" ? (
                  <FilterMenu
                    multiple
                    label={t("blColMethod")}
                    options={METHODS.map((m) => ({ value: m, label: t(PAYMENT_METHOD[m]) }))}
                    value={filter.methods}
                    onChange={(v) => setFilter((f) => ({ ...f, methods: METHODS.filter((m) => v.includes(m)) }))}
                  />
                ) : tab === "invoices" ? (
                  <FilterMenu
                    multiple
                    label={t("blColStatus")}
                    options={INVOICE_STATUSES.map((s) => ({ value: s, label: t(INVOICE_STATUS[s].label) }))}
                    value={filter.invoiceStatuses}
                    onChange={(v) => setFilter((f) => ({ ...f, invoiceStatuses: INVOICE_STATUSES.filter((s) => v.includes(s)) }))}
                  />
                ) : (
                  <FilterMenu
                    multiple
                    label={t("blColStatus")}
                    options={STAGES.map((s) => ({ value: s, label: t(DEBTOR_STAGE[s].label) }))}
                    value={filter.stages}
                    onChange={(v) => setFilter((f) => ({ ...f, stages: STAGES.filter((s) => v.includes(s)) }))}
                  />
                )}
                {tab !== "debtors" ? (
                  <>
                    <FilterMenu
                      label={t("blColCompany")}
                      options={companyOptions}
                      value={picked ? [String(picked.id)] : []}
                      onChange={(v) => setFilter((f) => ({ ...f, company: companies.find((c) => String(c.id) === v[0]) ?? null }))}
                      loading={!data}
                    />
                    <FilterPopover label={t("filterDateRange")} active={customRange} disabled={!current}>
                      {() => (
                        <div className="flex flex-wrap gap-[8px] p-[12px]">
                          <div className="w-[132px]">
                            <DayField
                              label={t("blFrom")}
                              value={current?.from ?? null}
                              invalid={t("blDateInvalid")}
                              onApply={(iso) => iso && current && setRange({ from: iso, to: current.to < iso ? iso : current.to })}
                            />
                          </div>
                          <div className="w-[132px]">
                            <DayField
                              label={t("blTo")}
                              value={current?.to ?? null}
                              invalid={t("blDateInvalid")}
                              onApply={(iso) => iso && current && setRange({ from: current.from > iso ? iso : current.from, to: iso })}
                            />
                          </div>
                        </div>
                      )}
                    </FilterPopover>
                  </>
                ) : null}
              </div>
              <AppliedFilters
                items={applied}
                onClearAll={() => {
                  clearFilters();
                  if (customRange && current) setRange(monthRange(current.from));
                }}
              />
              {narrowed ? (
                <p className="text-caption text-text-secondary tabular-nums" role="status" data-testid="billing-narrowed">
                  {t("blShown", { shown: formatQuantity(narrowed.shown), total: formatQuantity(narrowed.total) })} · {t("blShownNote")}
                </p>
              ) : null}
            </div>
            <div className="overflow-x-auto rounded-card border border-border bg-surface">{body()}</div>
            {shown !== undefined && shown >= LIMIT ? (
              <p className="text-caption text-text-secondary">{t("blLimit", { n: LIMIT })}</p>
            ) : null}
          </>
        )}
      </div>
      {paying && data ? <PaymentDialog today={data.today} onClose={() => setPaying(false)} /> : null}
      {openInvoice ? (
        <InvoiceDrawer
          invoice={openInvoice}
          companyName={name(openInvoice.companyId)}
          tariffName={tariffLabel(openInvoice.tariff, tariffs.data)}
          canManage={canManage}
          onClose={() => setInvoiceId(null)}
        />
      ) : null}
      {openPayment ? (
        <PaymentDrawer
          payment={openPayment}
          companyName={name(openPayment.companyId)}
          canManage={canManage}
          onClose={() => setPaymentId(null)}
          onRefunded={(r) => {
            setReopened(r);
            setPaymentId(null);
          }}
        />
      ) : null}
    </PlatformPage>
  );
}
