"use client";

import { KkHomeCard } from "@/features/expected-receipts/kk-home-card";
import { useQuery } from "@tanstack/react-query";
import {
  AlertTriangle,
  ArrowRight,
  Banknote,
  Building2,
  CalendarCheck,
  CalendarClock,
  ChevronDown,
  ChevronRight,
  CircleCheck,
  CircleX,
  ClipboardCheck,
  ClockAlert,
  FilePen,
  FileText,
  FileX,
  Gift,
  HandCoins,
  Hourglass,
  House,
  ListOrdered,
  type LucideIcon,
  PackageCheck,
  PackageX,
  ScanBarcode,
  ScanLine,
  Stamp,
  TrendingDown,
  Truck,
  Undo2,
  Users,
} from "lucide-react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useTranslations } from "next-intl";
import { Fragment, type ReactNode, useState } from "react";
import { MoneyAlertsBadge } from "@/features/money-alerts/money-alerts-badge";
import { Badge } from "@/components/ui/badge";
import { Card } from "@/components/ui/card";
import { EmptyState, ErrorState, ForbiddenState, Skeleton } from "@/components/ui/system-states";
import { Tabs } from "@/components/ui/tabs";
import { can } from "@/features/auth/can";
import { useMe } from "@/features/auth/session";
import { moduleShown } from "@/features/auth/use-feature";
import { formatIsoDate, todayTashkent } from "@/features/counterparties/api";
import { api, unwrap } from "@/lib/api/client";
import type { uzLatn } from "@/i18n/messages.generated";
import type { components } from "@/lib/api/schema";
import { cn } from "@/lib/cn";
import { formatMoney, formatMoneyOrDash } from "@/lib/format";
import { useBranchStore } from "@/lib/stores/branch";
import { axisLabel, firstName, greetKey, maxCents, mergeSuppliers, share, sumMoney, tashkentHour } from "./director-view";
import { Delta } from "./branch-home";
import { SetupChecklistCard } from "./setup-checklist";
import {
  ATTENTION_LIMIT,
  type ApprovalKind,
  approvalsTotal,
  directorAttention,
  type FoldId,
  readFold,
  splitAttention,
  visibleApprovals,
  writeFold,
} from "./director-db2";
import { formatPct, planBar, planTone, type RunwayTone, runwayTone, timeShare } from "./director-db1";
import { PeriodPicker, usePeriodState } from "./period-picker";

type Home = components["schemas"]["Home"];
type ByPayment = components["schemas"]["ByPayment"];
type BranchRow = components["schemas"]["BranchRow"];
type Debtor = components["schemas"]["Debtor"];
type StatusCell = components["schemas"]["StatusCell"];
type OperatorRow = components["schemas"]["OperatorRow"];
type SupplierBlock = components["schemas"]["SupplierBlock"];
type SupplierStat = components["schemas"]["SupplierStat"];
type MonthKpi = components["schemas"]["MonthKpi"];

export type StatusFilter = "all" | "today" | "stale";

/** Buyurtma holati katagi tanlangan filtr bo'yicha (SPEC 8: Hammasi / Bugungi / Kechikkanlar). */
export function cellValue(c: StatusCell, f: StatusFilter): { count: number; amount: string } {
  if (f === "today") return { count: c.todayCount, amount: c.todayAmount };
  if (f === "stale") return { count: c.staleCount, amount: c.staleAmount };
  return { count: c.count, amount: c.amount };
}

export const REPORTS_ALL = "reports.all";
export const REPORTS_VIEW = "reports.view";

/** Summa noldan farqlimi (satr: «0.00», «-12.50», «1250000.00»). */
export function nonZero(v: string): boolean {
  return /[1-9]/.test(v);
}

/** «Diqqat talab qiladi» qatori kaliti = tarjima kaliti `home.attention.rows.<key>`. */
export type AttentionKey = keyof (typeof uzLatn)["home"]["attention"]["rows"];

export interface AttentionRow {
  key: AttentionKey;
  /** Matndagi oʻrinbosarlar (masalan, {count}). */
  values?: Record<string, number>;
  value: string;
  href: string;
  /** Pul bo'lsa — formatMoney, aks holda son. */
  money: boolean;
  danger?: boolean;
}

/** «Diqqat talab qiladi» qatorlari (SPEC 8): har biri tegishli sahifaga filtr bilan olib boradi; nol bo'lganlari yashiriladi. */
export function attentionRows(
  a: Home["attention"],
  perms: { director: boolean; branch: boolean; expiry?: boolean } = { director: true, branch: true },
): AttentionRow[] {
  const rows: AttentionRow[] = [
    { key: "o1", value: a.overdue1to30, href: "/debts/customers", money: true },
    { key: "o2", value: a.overdue31to60, href: "/debts/customers", money: true },
    { key: "o3", value: a.overdue61to90, href: "/debts/customers", money: true, danger: true },
    { key: "o4", value: a.overdue90plus, href: "/debts/customers", money: true, danger: true },
    {
      key: "dir",
      values: { count: a.directorOrders.count },
      value: a.directorOrders.amount,
      href: "/orders?status=PENDING_APPROVAL",
      money: true,
    },
    {
      key: "br",
      values: { count: a.branchOrders.count },
      value: a.branchOrders.amount,
      href: "/orders?status=PENDING_APPROVAL",
      money: true,
    },
    {
      key: "cash",
      values: { count: a.cashApprovals.count },
      value: a.cashApprovals.amount,
      href: "/cash",
      money: true,
    },
    { key: "exp", value: String(a.expiring.expired), href: "/expiry", money: false, danger: true },
    { key: "e1", value: String(a.expiring.d0to30), href: "/expiry", money: false },
    { key: "e2", value: String(a.expiring.d31to60), href: "/expiry", money: false },
    { key: "e3", value: String(a.expiring.d61to90), href: "/expiry", money: false },
    { key: "s0", value: a.supplierOverdue, href: "/debts/suppliers", money: true, danger: true },
    { key: "s1", value: a.supplierToday, href: "/debts/suppliers", money: true },
    { key: "s3", value: a.supplierNext3Days, href: "/debts/suppliers", money: true },
    {
      key: "rcp",
      value: String(a.receiptsToPost),
      href: "/receipts?status=ACCEPTED",
      money: false,
    },
    { key: "bns", value: String(a.bonusDue), href: "/bonuses", money: false },
    {
      key: "zk",
      value: String(a.zoneTransfersPending),
      href: "/zone-transfers?status=PENDING",
      money: false,
    },
    {
      key: "ok",
      value: String(a.transfersInTransit),
      href: "/warehouse-transfers?status=IN_TRANSIT",
      money: false,
    },
    {
      key: "fs",
      value: String(a.branchSalesToReceive),
      href: "/branch-sales?status=IN_TRANSIT",
      money: false,
    },
    {
      key: "hc",
      value: String(a.writeOffsPending),
      href: "/write-offs?status=PENDING",
      money: false,
    },
    {
      key: "qy",
      value: String(a.supplierReturnsPending),
      href: "/supplier-returns?status=PENDING",
      money: false,
    },
    {
      key: "oks",
      value: String(a.transferShortagesOpen),
      href: "/warehouse-transfers?status=RECEIVED",
      money: false,
    },
    {
      // NQ: qizil chegaradan uzoq kutayotgan buyurtmalar
      key: "stk",
      value: String(a.stuckOrders),
      href: "/reports/stuck-orders",
      money: false,
      danger: true,
    },
    {
      key: "fss",
      value: String(a.branchSaleShortagesOpen),
      href: "/branch-sales?status=RECEIVED",
      money: false,
    },
    {
      key: "inc",
      value: String(a.inventoryCheck),
      href: "/inventory-counts?status=CHECK",
      money: false,
    },
    {
      key: "inl",
      value: String(a.inventoryCounting),
      href: "/inventory-counts?status=COUNTING",
      money: false,
    },
    { key: "drv", value: a.driverCash, href: "/cash", money: true },
  ];
  // KS4: «Partiya va muddat» moduli oʻchiq — muddat qatorlari yoʻq («Muddat nazorati» sahifasi ham yopiq)
  const expiryKeys: AttentionKey[] = ["exp", "e1", "e2", "e3"];
  return rows.filter(
    (r) =>
      nonZero(r.value) &&
      (r.key !== "dir" || perms.director) &&
      (r.key !== "br" || perms.branch) &&
      (perms.expiry !== false || !expiryKeys.includes(r.key)),
  );
}

const PT_TABS = ["sales", "customerDebt", "supplierDebt", "expenses"] as const;
type PtTab = (typeof PT_TABS)[number];

/** «Diqqat talab qiladi» ikonkalari (prototip AT_ICON). */
const ATT_ICON: Partial<Record<AttentionKey, LucideIcon>> = {
  o1: HandCoins,
  o2: HandCoins,
  o3: HandCoins,
  o4: HandCoins,
  dir: Stamp,
  br: Stamp,
  cash: Banknote,
  exp: CircleX,
  e1: CalendarClock,
  e2: CalendarClock,
  e3: CalendarClock,
  s0: ClockAlert,
  s1: CalendarClock,
  s3: CalendarClock,
  rcp: PackageCheck,
  bns: Gift,
  ok: Truck,
  fs: Truck,
  drv: Truck,
  inc: ClipboardCheck,
  inl: ClipboardCheck,
  hc: FileX,
  qy: Undo2,
};

/** Direktor / Admin / Buxgalter (barcha filiallar) va Filial rahbari (oʻz filiali) bosh sahifasi — prototip `Home.dc.html` (SPEC 8). */
export function DirectorHome() {
  const t = useTranslations("home");
  const me = useMe();
  const selectedBranch = useBranchStore((s) => s.branchId);
  const allowed = can(me.data, REPORTS_ALL) || can(me.data, REPORTS_VIEW);
  const branchId = me.data?.allBranches ? (selectedBranch ?? null) : (me.data?.branchId ?? null);
  const period = usePeriodState("month");
  const range = period.range;
  const home = useQuery({
    queryKey: ["home", "director", branchId, range.from, range.to],
    queryFn: () =>
      unwrap(
        api.GET("/api/home/director", {
          params: { query: { branchId: branchId ?? undefined, from: range.from ?? undefined, to: range.to ?? undefined } },
        }),
      ),
    enabled: allowed && !!range.from && !!range.to,
    refetchInterval: 120_000,
  });

  if (me.data && !allowed) return <ForbiddenState description={t("forbidden")} />;
  const h = home.data;
  const name = firstName(me.data?.fullName);
  const greet = t(`dir.${greetKey(tashkentHour())}`) + (name ? `, ${name}` : "");
  const branchName = h ? (h.branchId == null ? t("dir.allBr") : (h.branches.find((b) => b.id === h.branchId)?.name ?? "")) : "";

  return (
    <>
      <div className="mb-4 flex flex-wrap items-start justify-between gap-4">
        <div className="min-w-0">
          <h1 className="text-page-title">{greet}</h1>
          <p className="mt-0.5 text-body text-text-secondary">
            {formatIsoDate(h?.today ?? todayTashkent())}
            {branchName ? ` · ${branchName}` : ""}
          </p>
        </div>
        <PeriodPicker state={period} />
      </div>
      {home.error ? <ErrorState onRetry={() => home.refetch()} /> : !h ? <Skeleton className="h-40 w-full" /> : <DirectorBody home={h} />}
    </>
  );
}

function DirectorBody({ home: h }: { home: Home }) {
  const t = useTranslations("home.dir");
  const t2 = useTranslations("home.db2");
  const per = h.from === h.to ? formatIsoDate(h.from) : `${formatIsoDate(h.from)} – ${formatIsoDate(h.to)}`;
  const me = useMe();
  const kinds = h.approvals.map((a) => a.kind);
  const due3 = sumMoney([h.attention.supplierToday, h.attention.supplierNext3Days]);
  const stale = h.orderStatuses.reduce((s, c) => s + (c.status === "DELIVERED" ? 0 : c.staleCount), 0);
  const active = h.orderStatuses.filter((c) => c.count > 0).length;
  const branchFold = h.branchId == null ? null : (h.branches.find((b) => b.id === h.branchId)?.name ?? null);
  return (
    <div className="flex flex-col gap-4">
      <SetupChecklistCard />
      {/* DB2-1: direktorning oʻz ishi — eng tepada */}
      <ApprovalsCard rows={h.approvals} />
      {/* AI2-2: yangi pul nazorati ogohlantirishlari (faqat alerts.money, «Yangi imkoniyatlar») */}
      <MoneyAlertsBadge branchId={h.branchId ?? null} />
      {/* DB2-2 / DB2-6: telefonda 2×2 — Savdo, Kassada hozir, Mijozlar qarzi, Taʼminotchiga qarz; xarajat — keyin */}
      <div className="grid grid-cols-2 gap-3 md:gap-4 xl:grid-cols-5">
        <KpiTile className="order-1" label={t("sales")} value={h.sales.total} href="/shipping">
          <Delta cur={h.sales.total} prev={h.salesPrev} />
        </KpiTile>
        <KpiTile className="order-3 xl:order-2" label={t("customerDebt")} value={h.customerDebt.debt} href="/debts/customers">
          <span className="text-text-secondary">{t2("overdueNote")}</span>{" "}
          <span className={cn("tabular-nums", nonZero(h.customerDebt.overdue) ? "font-semibold text-danger" : "text-text-secondary")}>
            {formatMoney(h.customerDebt.overdue)}
          </span>
        </KpiTile>
        <KpiTile className="order-4 xl:order-3" label={t("supplierDebt")} value={h.supplierDebt.debt} href="/debts/suppliers">
          <span className="text-text-secondary">{t2("due3Note")}</span> <span className="tabular-nums">{formatMoney(due3)}</span>
        </KpiTile>
        <KpiTile className="order-5 xl:order-4" label={t("expenses")} value={h.expenses.total} href="/cash">
          <Delta cur={h.expenses.total} prev={h.expensesPrev} invert />
        </KpiTile>
        <KpiTile className="order-2 xl:order-5" label={t2("cashNow")} value={h.cashNow.total} href="/cash" accent>
          <span className="text-text-secondary">
            {t2("cashNowNote", { cash: formatMoney(h.cashNow.cash), bank: formatMoney(h.cashNow.bank) })}
          </span>
          <Runway k={h.monthKpi} />
        </KpiTile>
      </div>
      {/* V1Y-6 DB1: oy boshidan — reja va prognoz, yalpi foyda, tushgan pul */}
      <MonthKpis k={h.monthKpi} />
      {/* DB2-6: telefonda «Eʼtibor» grafikdan oldin */}
      <div className="grid grid-cols-1 gap-4 xl:grid-cols-12">
        <div className="order-2 min-w-0 xl:order-1 xl:col-span-7">
          <SalesChart home={h} />
        </div>
        <div className="order-1 min-w-0 xl:order-2 xl:col-span-5">
          <Attention home={h} approvalKinds={kinds} />
        </div>
      </div>
      <BranchesTable home={h} />
      {/* DB2-5: yopiq boʻlimlar (holati eslab qolinadi) */}
      <Fold
        id="orders"
        userId={me.data?.id}
        title={t2("fold.orders")}
        summary={t2("fold.ordersSummary", { n: active, d: h.staleDays, s: stale })}
      >
        <OrderStatuses cells={h.orderStatuses} staleDays={h.staleDays} />
      </Fold>
      <Fold id="debtorsOps" userId={me.data?.id} title={t2("fold.debtorsOps")}>
        <div className="grid grid-cols-1 xl:grid-cols-2 xl:divide-x divide-border">
          <TopDebtors rows={h.topDebtors} />
          <Operators rows={h.operators} per={per} />
        </div>
      </Fold>
      {h.supplierStaff && h.supplierCompanies ? (
        <Fold id="suppliers" userId={me.data?.id} title={t2("fold.suppliers")}>
          <div className="grid grid-cols-1 xl:grid-cols-2 xl:divide-x divide-border">
            <Suppliers title={t("supplierStaff")} party={t("employee")} block={h.supplierStaff} href="/reports/supplier-goods" />
            <Suppliers title={t("supplierCompany")} party={t("supplier")} block={h.supplierCompanies} href="/reports/supplier-goods" />
          </div>
        </Fold>
      ) : null}
      <Fold id="kk" userId={me.data?.id} title={t2("fold.kk")} summary={branchFold ?? undefined}>
        <KkHomeCard branchId={null} />
      </Fold>
    </div>
  );
}

const APPROVAL_ICON: Record<ApprovalKind, LucideIcon> = {
  CASH_OUT: Banknote,
  YT: HandCoins,
  DAY_CLOSE: CalendarCheck,
  WRITE_OFF: FileX,
  INVENTORY: ClipboardCheck,
  ORDER: Stamp,
  BELOW_COST: TrendingDown,
};

/** DB2-1 «Tasdigʻingizni kutmoqda»: faqat foydalanuvchi tasdiqlay oladigan turlar; tasdiq huquqi boʻlmasa — blok chiqmaydi. */
function ApprovalsCard({ rows }: { rows: Home["approvals"] }) {
  const t = useTranslations("home.db2");
  if (rows.length === 0) return null;
  const shown = visibleApprovals(rows);
  const total = approvalsTotal(rows);
  return (
    <section
      aria-labelledby="db2-approvals"
      data-testid="director-approvals"
      className={cn("min-w-0 overflow-hidden rounded-card border bg-surface", total > 0 ? "border-warning" : "border-border")}
    >
      <header className="flex flex-wrap items-center justify-between gap-x-3 gap-y-1 px-4 pt-4 pb-3">
        <h2 id="db2-approvals" className="flex items-center gap-2 text-subtitle">
          <Hourglass size={18} strokeWidth={1.5} aria-hidden className={total > 0 ? "text-warning" : "text-text-secondary"} />
          {t("approvals")}
          {total > 0 ? <Badge tone="warning">{t("countN", { n: total })}</Badge> : null}
        </h2>
        {total > 0 ? <span className="hidden text-caption text-text-secondary sm:inline">{t("telegram")}</span> : null}
      </header>
      {total === 0 ? (
        <p className="flex items-center gap-2 border-t border-border px-4 py-3 text-body text-success">
          <CircleCheck size={16} strokeWidth={1.5} aria-hidden /> {t("allApproved")}
        </p>
      ) : (
        <ul className="mx-4 mb-2 divide-y divide-border border-t border-border">
          {shown.map((r) => {
            const kind = r.kind as ApprovalKind;
            const Icon = APPROVAL_ICON[kind];
            const detail =
              kind === "DAY_CLOSE" && r.diff != null
                ? r.branchName
                  ? t("dayCloseOne", { branch: r.branchName, diff: formatMoney(r.diff) })
                  : t("dayCloseMany", { diff: formatMoney(r.diff) })
                : null;
            return (
              <li key={r.kind}>
                <Link href={r.href} className="flex min-h-11 items-center gap-3 py-2 text-body hover:bg-background">
                  <Icon size={16} strokeWidth={1.5} aria-hidden className="shrink-0 text-warning" />
                  <span className="min-w-0 flex-1">
                    {t(`kind.${kind}`)}
                    {detail ? <span className="hidden text-text-secondary md:inline"> — {detail}</span> : null}
                  </span>
                  <span className="shrink-0 font-semibold tabular-nums text-warning">{t("countN", { n: r.count })}</span>
                  <span className="hidden w-44 shrink-0 text-right font-semibold tabular-nums sm:block">
                    {r.amount != null ? formatMoney(r.amount) : ""}
                  </span>
                  <span className="hidden shrink-0 items-center gap-1 text-link sm:inline-flex">{t("open")}</span>
                  <ChevronRight size={16} strokeWidth={1.5} aria-hidden className="shrink-0 text-text-secondary" />
                </Link>
              </li>
            );
          })}
        </ul>
      )}
    </section>
  );
}

/** DB2-2 karta: sarlavha, summa, bir qator izoh (oʻzgarish / muddati oʻtgan / naqd + bank). */
function KpiTile({
  label,
  value,
  href,
  accent,
  className,
  children,
}: {
  label: string;
  value: string;
  href: string;
  accent?: boolean;
  className?: string;
  children?: ReactNode;
}) {
  return (
    <Link
      href={href}
      className={cn(
        "block min-w-0 rounded-card border bg-surface p-3 transition-colors hover:border-primary md:p-4",
        accent ? "border-primary" : "border-border",
        className,
      )}
    >
      <div className="truncate text-caption text-text-secondary md:text-body">{label}</div>
      <div className="mt-1 flex flex-wrap items-baseline gap-x-1.5">
        <span className="text-subtitle whitespace-nowrap tabular-nums md:text-section-title xl:text-[22px]">{formatMoney(value)}</span>
      </div>
      <div className="mt-1 flex flex-wrap items-center gap-x-1 text-caption">{children}</div>
    </Link>
  );
}

const TONE_TEXT: Record<RunwayTone, string> = { danger: "text-danger", warning: "text-warning", ok: "text-success" };
const TONE_BG: Record<RunwayTone, string> = { danger: "bg-danger", warning: "bg-warning", ok: "bg-success" };

/** DB1: pul qoldigʻi necha kunga yetadi (oxirgi 30 kun oʻrtacha chiqimi boʻyicha); ≤ 7 kun — ogohlantirish (ikonka + soʻz + rang). */
function Runway({ k }: { k: MonthKpi }) {
  const t = useTranslations("home.db1");
  const tone = runwayTone(k.cashDays, k.cashWarnDays);
  if (tone == null || k.cashDays == null) return null;
  const warn = tone !== "ok";
  const Icon = warn ? AlertTriangle : CalendarClock;
  return (
    <span
      data-testid="db1-runway"
      title={k.avgDailyOut ? t("avgOut", { sum: formatMoney(k.avgDailyOut) }) : undefined}
      className={cn("flex basis-full items-center gap-1", warn ? cn("font-semibold", TONE_TEXT[tone]) : "text-text-secondary")}
    >
      <Icon size={14} strokeWidth={1.5} aria-hidden className="shrink-0" />
      {warn ? t("runwayWarn", { n: k.cashDays }) : t("runway", { n: k.cashDays })}
    </span>
  );
}

/** DB1: oy boshidan KPI — Savdo (reja chizigʻi + oy oxiri prognozi), Yalpi foyda + marja (faqat tannarx ruxsati bilan), Tushgan pul + inkassatsiya. */
function MonthKpis({ k }: { k: MonthKpi }) {
  const t = useTranslations("home.db1");
  const tone = planTone(k.forecastPct);
  const from = `${k.month}-01`;
  return (
    <section aria-labelledby="db1-title" data-testid="db1-month" className="min-w-0">
      <h2 id="db1-title" className="mb-2 flex items-center gap-2 text-subtitle">
        <CalendarClock size={18} strokeWidth={1.5} aria-hidden className="text-text-secondary" />
        {t("title")}
        <span className="text-body font-normal text-text-secondary">
          {t("days", { from: formatIsoDate(from), n: k.elapsedDays, d: k.monthDays })}
        </span>
      </h2>
      <div className={cn("grid grid-cols-1 gap-3 md:gap-4", k.gross != null ? "sm:grid-cols-3" : "sm:grid-cols-2")}>
        <Link
          href="/reports/director/plan-fact"
          data-testid="db1-sales"
          className="block min-w-0 rounded-card border border-border bg-surface p-3 transition-colors hover:border-primary md:p-4"
        >
          <div className="text-caption text-text-secondary md:text-body">{t("sales")}</div>
          <div className="mt-1 text-subtitle whitespace-nowrap tabular-nums md:text-section-title">{formatMoney(k.sales)}</div>
          {k.plan != null ? (
            <>
              <div className="relative mt-2 h-2 overflow-hidden rounded-full bg-border" aria-hidden>
                <div
                  className={cn("absolute inset-y-0 left-0 rounded-full", tone ? TONE_BG[tone] : "bg-primary")}
                  style={{ width: `${planBar(k.planPct) * 100}%` }}
                />
                <div
                  className="absolute inset-y-0 w-0.5 bg-text-primary"
                  style={{ left: `${timeShare(k.elapsedDays, k.monthDays) * 100}%` }}
                />
              </div>
              <div className="mt-1 flex flex-wrap justify-between gap-x-2 text-caption text-text-secondary">
                <span>{t("planOf", { pct: formatPct(k.planPct), plan: formatMoney(k.plan) })}</span>
              </div>
            </>
          ) : (
            <div className="mt-1 text-caption text-text-secondary">{t("noPlan")}</div>
          )}
          <div className="mt-1 flex flex-wrap items-center gap-x-1 text-caption">
            <span className="text-text-secondary">{t("forecast")}</span>
            <span className="font-semibold tabular-nums">{formatMoney(k.forecast)}</span>
            {tone && k.forecastPct != null ? (
              <span className={cn("flex items-center gap-1", TONE_TEXT[tone])}>
                {tone === "ok" ? (
                  <CircleCheck size={14} strokeWidth={1.5} aria-hidden />
                ) : (
                  <AlertTriangle size={14} strokeWidth={1.5} aria-hidden />
                )}
                {t(`planTone.${tone}`, { pct: formatPct(k.forecastPct) })}
              </span>
            ) : null}
          </div>
        </Link>
        {k.gross != null ? (
          <Link
            href="/reports/director/profit-loss"
            data-testid="db1-gross"
            className="block min-w-0 rounded-card border border-border bg-surface p-3 transition-colors hover:border-primary md:p-4"
          >
            <div className="text-caption text-text-secondary md:text-body">{t("gross")}</div>
            <div className="mt-1 text-subtitle whitespace-nowrap tabular-nums md:text-section-title">{formatMoney(k.gross)}</div>
            <div className="mt-1 text-caption text-text-secondary">
              {t("margin")} <span className="font-semibold text-text-primary tabular-nums">{formatPct(k.marginPct)}</span>
            </div>
            <div className="mt-1 text-caption text-text-secondary">{t("grossNote")}</div>
          </Link>
        ) : null}
        <Link
          href="/reports/director"
          data-testid="db1-collected"
          className="block min-w-0 rounded-card border border-border bg-surface p-3 transition-colors hover:border-primary md:p-4"
        >
          <div className="text-caption text-text-secondary md:text-body">{t("collected")}</div>
          <div className="mt-1 text-subtitle whitespace-nowrap tabular-nums md:text-section-title">{formatMoney(k.collected)}</div>
          <div className="mt-1 text-caption text-text-secondary">
            {t("collection")} <span className="font-semibold text-text-primary tabular-nums">{formatPct(k.collectionPct)}</span>
          </div>
          <div className="mt-1 text-caption text-text-secondary">{t("collectionNote")}</div>
        </Link>
      </div>
    </section>
  );
}

/** DB2-5: yopiq boʻlim — sarlavhani bosganda ochiladi, holati foydalanuvchi boʻyicha eslab qolinadi. */
function Fold({
  id,
  userId,
  title,
  summary,
  children,
}: {
  id: FoldId;
  userId: number | undefined;
  title: string;
  summary?: string;
  children: ReactNode;
}) {
  const t = useTranslations("home.db2");
  const [open, setOpen] = useState(() => (typeof window === "undefined" ? false : readFold(userId, id)));
  const toggle = () => {
    setOpen(!open);
    writeFold(userId, id, !open);
  };
  const bodyId = `fold-${id}`;
  return (
    <section className="min-w-0 overflow-hidden rounded-card border border-border bg-surface" data-testid={`fold-${id}`}>
      <button
        type="button"
        onClick={toggle}
        aria-expanded={open}
        aria-controls={bodyId}
        className="flex min-h-12 w-full items-center gap-2 px-4 py-2 text-left hover:bg-background"
      >
        <ChevronRight size={16} strokeWidth={1.5} aria-hidden className={cn("shrink-0 transition-transform", open && "rotate-90")} />
        <span className="min-w-0 flex-1">
          <span className="text-subtitle">{title}</span>
          {summary ? <span className="text-body text-text-secondary"> — {summary}</span> : null}
        </span>
        <span className="shrink-0 text-caption text-text-secondary">{open ? t("close") : t("open")}</span>
      </button>
      {open ? (
        <div id={bodyId} className="border-t border-border [&_section]:rounded-none [&_section]:border-0">
          {children}
        </div>
      ) : null}
    </section>
  );
}

export function CardTitle({ icon: Icon, title }: { icon: typeof Banknote; title: string }) {
  return (
    <div className="flex items-center gap-2 text-caption text-text-secondary">
      <Icon size={16} strokeWidth={1.5} aria-hidden />
      {title}
    </div>
  );
}

export function PaymentCard({ icon, title, note, value }: { icon: typeof Banknote; title: string; note: string; value: ByPayment }) {
  const t = useTranslations("home.card");
  return (
    <Card>
      <CardTitle icon={icon} title={title} />
      <div className="mt-1 font-mono text-subtitle tabular-nums">{formatMoney(value.total)}</div>
      <dl className="mt-2 grid grid-cols-[auto_1fr] gap-x-3 text-caption text-text-secondary">
        <dt>{t("cash")}</dt>
        <dd className="text-right font-mono tabular-nums">{formatMoneyOrDash(value.cash)}</dd>
        <dt>{t("transfer")}</dt>
        <dd className="text-right font-mono tabular-nums">{formatMoneyOrDash(value.transfer)}</dd>
        <dt>{t("online")}</dt>
        <dd className="text-right font-mono tabular-nums">{formatMoneyOrDash(value.online)}</dd>
      </dl>
      <div className="mt-2 text-caption text-text-secondary">{note}</div>
    </Card>
  );
}

/** Prototip kartasi: sarlavha (+ «Hammasi →» havolasi) va tana. */
export function Panel({ title, href, children, footer }: { title: string; href?: string; children: ReactNode; footer?: ReactNode }) {
  const t = useTranslations("home.dir");
  return (
    <section className="flex min-w-0 flex-col overflow-hidden rounded-card border border-border bg-surface">
      <header className="flex items-center justify-between gap-3 px-4 pt-4 pb-3">
        <h2 className="text-subtitle">{title}</h2>
        {href ? (
          <Link href={href} className="inline-flex items-center gap-1 text-body text-link hover:underline">
            {t("all")} <ArrowRight size={14} strokeWidth={1.5} aria-hidden />
          </Link>
        ) : null}
      </header>
      {children}
      {footer ? <p className="border-t border-border px-4 py-3 text-caption text-text-secondary">{footer}</p> : null}
    </section>
  );
}

export interface MiniCol<T> {
  key: string;
  title: string;
  right?: boolean;
  render: (r: T) => ReactNode;
}

/** Karta ichidagi ixcham jadval (prototip): kulrang sarlavha, 44 px qatorlar, «Jami» qatori. */
export function MiniTable<T>({
  caption,
  cols,
  rows,
  rowKey,
  rowHref,
  onRowClick,
  foot,
  empty,
  minWidth,
}: {
  caption: string;
  cols: MiniCol<T>[];
  rows: T[];
  rowKey: (r: T) => string;
  rowHref?: (r: T) => string;
  /** Havola oʻrniga amal (masalan, filialni tanlash). */
  onRowClick?: (r: T) => void;
  foot?: ReactNode[];
  empty: ReactNode;
  minWidth: string;
}) {
  const router = useRouter();
  if (rows.length === 0) return <div className="border-t border-border">{empty}</div>;
  return (
    <div className="overflow-x-auto">
      <table className="w-full border-collapse text-table" style={{ minWidth }}>
        <caption className="sr-only">{caption}</caption>
        <thead>
          <tr className="bg-table-header text-text-secondary">
            {cols.map((c) => (
              <th
                key={c.key}
                scope="col"
                className={cn("h-10 px-3 font-medium whitespace-nowrap first:pl-4 last:pr-4", c.right ? "text-right" : "text-left")}
              >
                {c.title}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {rows.map((r) => {
            const href = rowHref?.(r);
            const go = href ? () => router.push(href) : onRowClick ? () => onRowClick(r) : undefined;
            return (
              <tr
                key={rowKey(r)}
                className={cn("h-11 border-t border-border", go && "cursor-pointer hover:bg-background")}
                onClick={go}
                onKeyDown={go ? (e) => e.key === "Enter" && go() : undefined}
                tabIndex={go ? 0 : undefined}
              >
                {cols.map((c) => (
                  <td key={c.key} className={cn("px-3 first:pl-4 last:pr-4", c.right ? "text-right tabular-nums" : "text-left")}>
                    {c.render(r)}
                  </td>
                ))}
              </tr>
            );
          })}
        </tbody>
        {foot ? (
          <tfoot>
            <tr className="h-11 border-t border-border bg-table-header font-semibold">
              {foot.map((v, i) => (
                <td
                  key={cols[i]?.key ?? i}
                  className={cn("px-3 first:pl-4 last:pr-4", cols[i]?.right ? "text-right tabular-nums" : "text-left")}
                >
                  {v}
                </td>
              ))}
            </tr>
          </tfoot>
        ) : null}
      </table>
    </div>
  );
}

const mny = (v: string) => <span className={nonZero(v) ? "" : "text-text-secondary"}>{formatMoneyOrDash(v)}</span>;

function SalesChart({ home: h }: { home: Home }) {
  const t = useTranslations("home.dir");
  const [tip, setTip] = useState<number | null>(null);
  const days = h.daily;
  const n = Math.max(1, days.length);
  const W = 600;
  const H = 160;
  const max = maxCents(days.map((d) => d.amount));
  const bw = W / n;
  const barW = Math.min(bw * 0.6, 36);
  const cur = tip == null ? null : days[tip];
  const empty = days.every((d) => !nonZero(d.amount));
  return (
    <Panel title={t("chart")}>
      <div className="grid grid-cols-1 gap-4 px-4 pb-4 sm:grid-cols-[1fr_auto]">
        <div className="relative min-w-0">
          <svg viewBox={`0 0 ${W} ${H}`} preserveAspectRatio="none" className="block h-40 w-full" role="img" aria-label={t("chart")}>
            {[0, 0.25, 0.5, 0.75].map((y) => (
              <line
                key={y}
                x1={0}
                x2={W}
                y1={Math.round(H * y) + 0.5}
                y2={Math.round(H * y) + 0.5}
                className="stroke-border"
                strokeWidth={1}
              />
            ))}
            <line x1={0} x2={W} y1={H - 0.5} y2={H - 0.5} className="stroke-border" strokeWidth={1} />
            {days.map((d, i) => {
              const s = share(d.amount, max);
              const bh = s > 0 ? Math.max(2, s * (H - 8)) : 0;
              return (
                <rect
                  key={d.date}
                  x={i * bw + (bw - barW) / 2}
                  y={H - bh}
                  width={barW}
                  height={bh}
                  rx={2}
                  className={tip === i ? "fill-primary-button" : "fill-primary"}
                  onMouseEnter={() => setTip(i)}
                  onMouseLeave={() => setTip(null)}
                />
              );
            })}
          </svg>
          <div className="mt-1 flex text-caption text-text-secondary">
            {days.map((d, i) => (
              <span key={d.date} className="flex-1 text-center tabular-nums">
                {axisLabel(d.date, i, days.length)}
              </span>
            ))}
          </div>
          {cur ? (
            <div
              className="pointer-events-none absolute top-0 z-10 -translate-x-1/2 rounded-control border border-border bg-surface px-3 py-2 text-caption whitespace-nowrap"
              style={{ left: `${((tip! + 0.5) / n) * 100}%` }}
            >
              <div className="text-text-secondary">{formatIsoDate(cur.date)}</div>
              <div className="font-semibold tabular-nums">
                {formatMoney(cur.amount)} {t("soum")}
              </div>
              <div className="text-text-secondary">{t("docsN", { n: cur.docs })}</div>
            </div>
          ) : null}
          {empty ? <p className="mt-2 text-caption text-text-secondary">{t("noSales")}</p> : null}
        </div>
        <div className="flex flex-col gap-4 border-border sm:min-w-44 sm:border-l sm:pl-4">
          <div>
            <div className="text-caption text-text-secondary">{t("ordersN")}</div>
            <div className="text-section-title tabular-nums">{h.salesDocs}</div>
          </div>
          <div>
            <div className="text-caption text-text-secondary">{t("avgOrder")}</div>
            <div className="text-section-title tabular-nums">{h.salesDocs ? formatMoney(h.avgSale) : "—"}</div>
          </div>
        </div>
      </div>
    </Panel>
  );
}

/**
 * «Diqqat talab qiladi». approvalKinds berilsa — direktor rejimi (DB2-3): DB2-1 ga oʻtgan tasdiq qatorlari va Filial rahbari tasdigʻi
 * chiqmaydi, xavf boʻyicha tartib, koʻpi bilan 6 ta + «Yana N ta». Filial rahbari bosh sahifasi — avvalgidek.
 */
export function Attention({ home, approvalKinds }: { home: Home; approvalKinds?: readonly string[] }) {
  const t = useTranslations("home.attention");
  const td = useTranslations("home.dir");
  const t2 = useTranslations("home.db2");
  const me = useMe();
  const [expanded, setExpanded] = useState(false);
  const all = attentionRows(home.attention, {
    director: can(me.data, "approvals.director"),
    branch: can(me.data, "approvals.branch"),
    expiry: moduleShown(me.data, "mod_batch_expiry"),
  });
  const director = approvalKinds !== undefined;
  const sorted = director ? directorAttention(all, approvalKinds) : all;
  const { shown: rows, more } = director ? splitAttention(sorted, expanded) : { shown: sorted, more: 0 };
  return (
    <Panel
      title={td("attention")}
      footer={
        director && (more > 0 || expanded) && sorted.length > ATTENTION_LIMIT ? (
          <button
            type="button"
            onClick={() => setExpanded(!expanded)}
            aria-expanded={expanded}
            className="inline-flex items-center gap-1 text-body font-medium text-link hover:underline"
          >
            {expanded ? t2("less") : t2("more", { n: more })}
            <ChevronDown size={16} strokeWidth={1.5} aria-hidden className={cn("transition-transform", expanded && "rotate-180")} />
          </button>
        ) : undefined
      }
    >
      {rows.length === 0 ? (
        <EmptyState icon={CircleCheck} title={t("allGood")} description={t("directorEmpty")} />
      ) : (
        <ul className="mx-4 mb-2 divide-y divide-border border-t border-border">
          {rows.map((r) => {
            const Icon = ATT_ICON[r.key] ?? AlertTriangle;
            const tone = r.danger ? "text-danger" : r.key === "ok" || r.key === "fs" ? "text-info" : "text-warning";
            return (
              <li key={r.key}>
                <Link href={r.href} className="flex min-h-11 items-center gap-3 py-2 text-body hover:bg-background">
                  <Icon size={16} strokeWidth={1.5} aria-hidden className={cn("shrink-0", tone)} />
                  <span className="min-w-0 flex-1">{t(`rows.${r.key}`, r.values)}</span>
                  <span className="shrink-0 text-right tabular-nums">{r.money ? formatMoney(r.value) : r.value}</span>
                  <ChevronRight size={16} strokeWidth={1.5} aria-hidden className="shrink-0 text-text-secondary" />
                </Link>
              </li>
            );
          })}
        </ul>
      )}
    </Panel>
  );
}

export const STATUS_ICON: Record<(typeof ORDER_STATUSES)[number], LucideIcon> = {
  DRAFT: FilePen,
  PENDING_APPROVAL: Stamp,
  QUEUED: ListOrdered,
  PICKING: ScanLine,
  MARKING: ScanBarcode,
  CHECKING: ClipboardCheck,
  DOCUMENTING: FileText,
  LOADING: PackageCheck,
  IN_TRANSIT: Truck,
  DELIVERED: House,
  UNDELIVERED: PackageX,
  REJECTED: CircleX,
  CANCELLED: CircleX,
};

const ORDER_STATUSES = [
  "DRAFT",
  "PENDING_APPROVAL",
  "QUEUED",
  "PICKING",
  "MARKING",
  "CHECKING",
  "DOCUMENTING",
  "LOADING",
  "IN_TRANSIT",
  "DELIVERED",
  "UNDELIVERED",
  "REJECTED",
  "CANCELLED",
] as const;

export function isOrderStatus(s: string): s is (typeof ORDER_STATUSES)[number] {
  return (ORDER_STATUSES as readonly string[]).includes(s);
}

/** Buyurtma holatlari (prototip statBlock). hrefSuffix — havolaga qoʻshimcha soʻrov (masalan, Operator uchun «&mine=1»). */
export function OrderStatuses({ cells, staleDays, hrefSuffix = "" }: { cells: StatusCell[]; staleDays: number; hrefSuffix?: string }) {
  const t = useTranslations("home");
  const [filter, setFilter] = useState<StatusFilter>("all");
  return (
    <Panel title={t("director.orderStatuses")} href={`/orders${hrefSuffix ? `?${hrefSuffix.replace(/^&/, "")}` : ""}`}>
      <div className="px-4">
        <Tabs
          aria-label={t("director.ordersFilter")}
          items={[
            { key: "all", label: t("director.filter.all") },
            { key: "today", label: t("director.filter.today") },
            { key: "stale", label: t("director.filter.stale") },
          ]}
          value={filter}
          onChange={(k) => setFilter(k as StatusFilter)}
        />
      </div>
      <ul className="grid grid-cols-2 gap-3 p-4 md:grid-cols-3 xl:grid-cols-4 min-[1610px]:grid-cols-6">
        {cells.map((c) => {
          const v = cellValue(c, filter);
          const delivered = c.status === "DELIVERED";
          const late = !delivered && c.staleCount > 0;
          const Icon = isOrderStatus(c.status) ? STATUS_ICON[c.status] : FileText;
          return (
            <li key={c.status} className="flex min-w-0 flex-col overflow-hidden rounded-control border border-border">
              <Link href={`/orders?status=${c.status}${hrefSuffix}`} className="block flex-1 px-3 pt-2.5 pb-2 hover:bg-background">
                <div className="flex items-center gap-1.5 truncate text-caption text-text-secondary">
                  <Icon size={14} strokeWidth={1.5} aria-hidden className={c.status === "UNDELIVERED" ? "text-danger" : "text-primary"} />
                  {isOrderStatus(c.status) ? t(`orderStatus.${c.status}`) : c.status}
                </div>
                <div className="mt-1 text-section-title tabular-nums">{v.count}</div>
                <div className="text-caption tabular-nums text-text-secondary">{formatMoney(v.amount)}</div>
              </Link>
              {late ? (
                <Link
                  href={`/orders?status=${c.status}&stale=1${hrefSuffix}`}
                  className="border-t border-danger-bg bg-danger-bg px-3 py-1.5 text-caption font-medium text-danger"
                >
                  {t("dir.lateN", { d: staleDays, n: c.staleCount, s: formatMoney(c.staleAmount) })}
                </Link>
              ) : (
                <div className="border-t border-border px-3 py-1.5 text-caption text-text-secondary">
                  {delivered ? t("dir.delivPer") : t("dir.lateN", { d: staleDays, n: 0, s: formatMoney("0") })}
                </div>
              )}
            </li>
          );
        })}
      </ul>
    </Panel>
  );
}

/** Bosilgan qator ostida — toʻlov turlari boʻyicha (avvalgi «Toʻlov turlari boʻyicha» jadvali) va qoʻshimcha koʻrsatkichlar. */
function PaymentBreakdown({
  by,
  overdue,
  stock,
  onPick,
}: {
  by: Record<PtTab, ByPayment>;
  overdue: string;
  stock?: string | null;
  onPick?: () => void;
}) {
  const t = useTranslations("home");
  return (
    <div className="flex flex-col gap-3 bg-background px-4 py-3">
      <div className="overflow-x-auto">
        <table className="w-full border-collapse text-table" style={{ minWidth: "560px" }}>
          <caption className="sr-only">{t("dir.byPayment")}</caption>
          <thead>
            <tr className="text-text-secondary">
              <th scope="col" className="h-9 pr-3 text-left font-medium">
                {t("dir.byPayment")}
              </th>
              <th scope="col" className="h-9 px-3 text-right font-medium">
                {t("card.cash")}
              </th>
              <th scope="col" className="h-9 px-3 text-right font-medium">
                {t("card.transfer")}
              </th>
              <th scope="col" className="h-9 px-3 text-right font-medium">
                {t("card.online")}
              </th>
              <th scope="col" className="h-9 pl-3 text-right font-medium">
                {t("dir.total")}
              </th>
            </tr>
          </thead>
          <tbody>
            {PT_TABS.map((k) => (
              <tr key={k} className="h-9 border-t border-border">
                <th scope="row" className="pr-3 text-left font-normal">
                  {t(`dir.${k}`)}
                </th>
                <td className="px-3 text-right tabular-nums">{mny(by[k].cash)}</td>
                <td className="px-3 text-right tabular-nums">{mny(by[k].transfer)}</td>
                <td className="px-3 text-right tabular-nums">{mny(by[k].online)}</td>
                <td className="pl-3 text-right font-semibold tabular-nums">{formatMoney(by[k].total)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <div className="flex flex-wrap items-center gap-x-6 gap-y-1 text-caption text-text-secondary">
        <span>
          {t("dir.overdue")}:{" "}
          <span className={cn("tabular-nums", nonZero(overdue) ? "text-danger" : "")}>{formatMoneyOrDash(overdue)}</span>
        </span>
        {stock != null ? (
          <span>
            {t("dir.stock")}: <span className="tabular-nums">{formatMoneyOrDash(stock)}</span>
          </span>
        ) : null}
        {onPick ? (
          <button type="button" onClick={onPick} className="inline-flex items-center gap-1 text-link hover:underline">
            {t("db2.pickBranch")} <ArrowRight size={14} strokeWidth={1.5} aria-hidden />
          </button>
        ) : null}
      </div>
    </div>
  );
}

/**
 * DB2-4: filiallar — bitta jadval (savdo, mijozlar qarzi, xarajat, kassada hozir, tasdiq kutmoqda + Jami); qatorga bosilganda
 * toʻlov turlari boʻyicha ochiladi (Jami qatorida — barcha filiallar boʻyicha).
 */
function BranchesTable({ home: h }: { home: Home }) {
  const t = useTranslations("home");
  const setBranch = useBranchStore((s) => s.setBranchId);
  const [openId, setOpenId] = useState<number | "total" | null>(null);
  const cost = h.branches.some((b) => b.stockValue != null);
  const sum = (pick: (b: BranchRow) => string) => sumMoney(h.branches.map(pick));
  const approvals = h.branches.reduce((s, b) => s + b.approvals, 0);
  const totals: Record<PtTab, ByPayment> = {
    sales: h.sales,
    customerDebt: h.customerDebtBy,
    supplierDebt: h.supplierDebtBy,
    expenses: h.expenses,
  };
  const toggle = (id: number | "total") => setOpenId(openId === id ? null : id);
  const COLS = 7;
  const head = [
    { k: "name", title: t("director.branch"), right: false },
    { k: "sales", title: t("dir.sales"), right: true },
    { k: "debt", title: t("dir.customerDebt"), right: true },
    { k: "exp", title: t("dir.expenses"), right: true },
    { k: "money", title: t("db2.cashNow"), right: true },
    { k: "appr", title: t("db2.approvalsCol"), right: true },
  ];
  const cells = (b: { sales: string; debt: string; exp: string; money: string; appr: number }) => [
    formatMoneyOrDash(b.sales),
    formatMoneyOrDash(b.debt),
    formatMoneyOrDash(b.exp),
    formatMoneyOrDash(b.money),
    b.appr > 0 ? (
      <span className="font-semibold text-warning">{t("db2.countN", { n: b.appr })}</span>
    ) : (
      <span className="text-text-secondary">—</span>
    ),
  ];
  return (
    <Panel title={t("director.branches")} footer={`${t("db2.branchHint")} ${t("dir.grpDebt", { v: formatMoney(h.groupDebt) })}`}>
      {h.branches.length === 0 ? (
        <EmptyState icon={Building2} title={t("director.noBranches")} description={t("director.noBranchesHint")} />
      ) : (
        <div className="overflow-x-auto">
          <table className="w-full border-collapse text-table" style={{ minWidth: "760px" }} data-testid="director-branches">
            <caption className="sr-only">{t("director.branches")}</caption>
            <thead>
              <tr className="bg-table-header text-text-secondary">
                <th scope="col" className="w-8 pl-4" aria-hidden />
                {head.map((c) => (
                  <th
                    key={c.k}
                    scope="col"
                    className={cn("h-10 px-3 font-medium whitespace-nowrap last:pr-4", c.right ? "text-right" : "text-left")}
                  >
                    {c.title}
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {h.branches.map((b) => {
                const open = openId === b.id;
                return (
                  <Fragment key={b.id}>
                    <tr
                      className="h-11 cursor-pointer border-t border-border hover:bg-background"
                      onClick={() => toggle(b.id)}
                      onKeyDown={(e) => e.key === "Enter" && toggle(b.id)}
                      tabIndex={0}
                      aria-expanded={open}
                    >
                      <td className="pl-4 text-text-secondary">
                        <ChevronRight size={16} strokeWidth={1.5} aria-hidden className={cn("transition-transform", open && "rotate-90")} />
                      </td>
                      <td className="px-3 text-left">{b.name}</td>
                      {cells({ sales: b.sales, debt: b.customerDebt, exp: b.expenses, money: b.money, appr: b.approvals }).map((v, i) => (
                        <td key={i} className="px-3 text-right tabular-nums last:pr-4">
                          {v}
                        </td>
                      ))}
                    </tr>
                    {open ? (
                      <tr className="border-t border-border">
                        <td colSpan={COLS} className="p-0">
                          <PaymentBreakdown
                            by={{
                              sales: b.salesBy,
                              customerDebt: b.customerDebtBy,
                              supplierDebt: b.supplierDebtBy,
                              expenses: b.expensesBy,
                            }}
                            overdue={b.overdue}
                            stock={cost ? (b.stockValue ?? "0.00") : null}
                            onPick={h.branchId == null ? () => setBranch(b.id) : undefined}
                          />
                        </td>
                      </tr>
                    ) : null}
                  </Fragment>
                );
              })}
            </tbody>
            <tfoot>
              <tr
                className="h-11 cursor-pointer border-t border-border bg-table-header font-semibold"
                onClick={() => toggle("total")}
                onKeyDown={(e) => e.key === "Enter" && toggle("total")}
                tabIndex={0}
                aria-expanded={openId === "total"}
              >
                <td className="pl-4 text-text-secondary">
                  <ChevronRight
                    size={16}
                    strokeWidth={1.5}
                    aria-hidden
                    className={cn("transition-transform", openId === "total" && "rotate-90")}
                  />
                </td>
                <td className="px-3 text-left">{t("dir.total")}</td>
                {cells({
                  sales: sum((b) => b.sales),
                  debt: sum((b) => b.customerDebt),
                  exp: sum((b) => b.expenses),
                  money: sum((b) => b.money),
                  appr: approvals,
                }).map((v, i) => (
                  <td key={i} className="px-3 text-right tabular-nums last:pr-4">
                    {v}
                  </td>
                ))}
              </tr>
              {openId === "total" ? (
                <tr className="border-t border-border">
                  <td colSpan={COLS} className="p-0 font-normal">
                    <PaymentBreakdown
                      by={totals}
                      overdue={sum((b) => b.overdue)}
                      stock={cost ? sum((b) => b.stockValue ?? "0.00") : null}
                    />
                  </td>
                </tr>
              ) : null}
            </tfoot>
          </table>
        </div>
      )}
    </Panel>
  );
}

function TopDebtors({ rows }: { rows: Debtor[] }) {
  const t = useTranslations("home");
  const cols: MiniCol<Debtor>[] = [
    { key: "name", title: t("director.customer"), render: (d) => d.name },
    { key: "branch", title: t("director.branch"), render: (d) => <span className="font-mono text-caption">{d.branches || "—"}</span> },
    { key: "debt", title: t("director.debt"), right: true, render: (d) => formatMoney(d.debt) },
    {
      key: "late",
      title: t("dir.late"),
      right: true,
      render: (d) =>
        d.maxOverdueDays > 0 ? (
          <span className={d.maxOverdueDays > 90 ? "text-danger" : "text-warning"}>{t("dir.daysOver", { n: d.maxOverdueDays })}</span>
        ) : (
          <span className="text-text-secondary">—</span>
        ),
    },
  ];
  return (
    <Panel title={t("director.topDebtors")} href="/debts/customers">
      <MiniTable
        caption={t("director.topDebtorsCaption")}
        cols={cols}
        rows={rows}
        rowKey={(d) => String(d.id)}
        rowHref={() => "/debts/customers"}
        minWidth="460px"
        empty={<EmptyState icon={CircleCheck} title={t("director.noDebtors")} description={t("director.noDebtorsHint")} />}
      />
    </Panel>
  );
}

function StatusWord({ active }: { active: boolean }) {
  const t = useTranslations("home.director");
  return <span className={active ? "text-success" : "text-text-secondary"}>{active ? t("active") : t("passive")}</span>;
}

function Operators({ rows, per }: { rows: OperatorRow[]; per: string }) {
  const t = useTranslations("home");
  const cols: MiniCol<OperatorRow>[] = [
    { key: "name", title: t("dir.employee"), render: (o) => o.name },
    { key: "docs", title: t("dir.orders"), right: true, render: (o) => o.docs },
    { key: "sales", title: t("dir.sales"), right: true, render: (o) => formatMoneyOrDash(o.sales) },
    { key: "st", title: t("dir.status"), render: (o) => <StatusWord active={o.active} /> },
  ];
  return (
    <Panel title={t("dir.operators")} href="/reports/sales" footer={t("dir.opNote", { per })}>
      <MiniTable
        caption={t("director.operatorsCaption")}
        cols={cols}
        rows={rows}
        rowKey={(o) => String(o.id)}
        minWidth="430px"
        empty={<EmptyState icon={Users} title={t("director.noSales")} description={t("director.noSalesHint")} />}
      />
    </Panel>
  );
}

function Suppliers({ title, party, block, href }: { title: string; party: string; block: SupplierBlock; href: string }) {
  const t = useTranslations("home.director");
  const rows = mergeSuppliers<SupplierStat>(block.active, block.passive);
  const cols: MiniCol<SupplierStat & { active: boolean }>[] = [
    { key: "name", title: party, render: (r) => r.name },
    { key: "brought", title: t("brought"), right: true, render: (r) => formatMoneyOrDash(r.brought) },
    { key: "sold", title: t("sold"), right: true, render: (r) => formatMoneyOrDash(r.sold) },
    { key: "left", title: t("left"), right: true, render: (r) => <span className="font-semibold">{formatMoneyOrDash(r.left)}</span> },
    { key: "st", title: t("status"), render: (r) => <StatusWord active={r.active} /> },
  ];
  return (
    <Panel title={title} href={href} footer={t("suppliersNote")}>
      <MiniTable
        caption={t("suppliersCaption", { title })}
        cols={cols}
        rows={rows}
        rowKey={(r) => String(r.id)}
        minWidth="470px"
        empty={<EmptyState icon={Users} title={t("noIncome")} description={t("noIncomeHint")} />}
      />
    </Panel>
  );
}
