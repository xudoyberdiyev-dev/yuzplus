"use client";

import { useQuery } from "@tanstack/react-query";
import {
  ChevronLeft,
  ChevronRight,
  CircleCheck,
  FileClock,
  FileX2,
  Hourglass,
  type LucideIcon,
  PackageMinus,
  PackagePlus,
  Send,
  ShoppingCart,
  ToggleLeft,
  TrendingUp,
  Undo2,
} from "lucide-react";
import Link from "next/link";
import { useRouter, useSearchParams } from "next/navigation";
import { useTranslations } from "next-intl";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { Icon } from "@/components/ui/icon";
import { EmptyState, ErrorState, ForbiddenState, Skeleton } from "@/components/ui/system-states";
import { can } from "@/features/auth/can";
import { useMe } from "@/features/auth/session";
import { useFeature } from "@/features/auth/use-feature";
import { api, unwrap } from "@/lib/api/client";
import { cn } from "@/lib/cn";
import { formatMoney, formatQuantity } from "@/lib/format";
import { useBranchStore } from "@/lib/stores/branch";
import {
  ACCOUNTING_VIEW,
  type AccountingSummary,
  accountingLinks,
  currentMonth,
  isEmptyMonth,
  isMonth,
  monthParts,
  shiftMonth,
} from "./accounting-model";

/**
 * V2-M3 «Buxgalteriya» (egasi 23.12.2026): oy boʻyicha oʻtkazilgan kirim va sotuv summalari, qaytarishlar, yuborilishi kerak va
 * yuborilgan hisob-fakturalar. Faqat oʻqish — har karta mavjud roʻyxatga olib boradi. Faqat «Yangi imkoniyatlar» kaliti yoqilganda.
 */
export function AccountingPage() {
  const t = useTranslations("accounting");
  const tm = useTranslations("director.months");
  const me = useMe();
  const v2 = useFeature("new_features");
  const router = useRouter();
  const params = useSearchParams();
  const selected = useBranchStore((s) => s.branchId);
  const allowed = !!me.data && v2 && can(me.data, ACCOUNTING_VIEW);
  const branchId = me.data?.allBranches ? (selected ?? null) : (me.data?.branchId ?? null);
  const now = currentMonth();
  const raw = params.get("month");
  const month = isMonth(raw) && raw <= now ? raw : now;
  const q = useQuery({
    queryKey: ["accounting", "summary", month, branchId],
    queryFn: () => unwrap(api.GET("/api/accounting/summary", { params: { query: { month, branchId: branchId ?? undefined } } })),
    enabled: allowed,
  });

  // Kalit oʻchiq — alohida holat (ruxsat emas): Direktor Sozlamalarda yoqadi
  if (me.data && !v2) return <EmptyState icon={ToggleLeft} title={t("featureOffTitle")} description={t("featureOff")} />;
  if (me.data && !allowed) return <ForbiddenState />;

  const go = (m: string) => router.replace(m === now ? "/accounting" : `/accounting?month=${m}`, { scroll: false });
  const { key, year } = monthParts(month);
  const label = `${tm(key as "m1")} ${year}`;

  return (
    <div className="flex flex-col gap-4">
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div className="flex min-w-0 flex-col gap-1">
          <h1 className="text-page-title">{t("title")}</h1>
          <p className="text-table text-text-secondary">{t("subtitle")}</p>
        </div>
        <div className="flex items-center gap-2" role="group" aria-label={t("month")}>
          <Button variant="secondary" size="sm" icon={ChevronLeft} aria-label={t("prev")} onClick={() => go(shiftMonth(month, -1))} />
          <span className="min-w-32 text-center text-body font-medium tabular-nums" aria-live="polite">
            {label}
          </span>
          <Button
            variant="secondary"
            size="sm"
            icon={ChevronRight}
            aria-label={t("next")}
            disabled={month >= now}
            onClick={() => go(shiftMonth(month, 1))}
          />
        </div>
      </div>
      {!allowed ? null : q.isError ? (
        <Card>
          <ErrorState error={q.error} onRetry={() => void q.refetch()} />
        </Card>
      ) : !q.data ? (
        <Loading />
      ) : (
        <Body s={q.data} month={month} label={label} />
      )}
    </div>
  );
}

function Loading() {
  return (
    <div className="grid grid-cols-1 gap-4 md:grid-cols-2 xl:grid-cols-3" aria-busy="true">
      {Array.from({ length: 8 }, (_, i) => (
        <Skeleton key={i} className="h-28 w-full rounded-card" />
      ))}
    </div>
  );
}

function Body({ s, month, label }: { s: AccountingSummary; month: string; label: string }) {
  const t = useTranslations("accounting");
  const links = accountingLinks(month, s.branchId ?? null);
  const n = (v: number) => formatQuantity(v);
  return (
    <div className="flex flex-col gap-6">
      {isEmptyMonth(s) ? (
        <Card>
          <EmptyState icon={FileX2} title={t("empty", { month: label })} description={t("emptyHint")} />
        </Card>
      ) : null}
      <section className="flex flex-col gap-3" aria-labelledby="acc-docs">
        <h2 id="acc-docs" className="text-subtitle">
          {t("docsTitle")}
        </h2>
        <div className="grid grid-cols-1 gap-4 md:grid-cols-2 xl:grid-cols-3">
          <StatCard
            icon={PackagePlus}
            label={t("receipts")}
            value={s.receipts.amount == null ? null : formatMoney(s.receipts.amount)}
            unit={t("soum")}
            note={s.receipts.amount == null ? t("noCost", { n: n(s.receipts.count) }) : t("receiptsNote", { n: n(s.receipts.count) })}
            href={links.receipts}
          />
          <StatCard
            icon={ShoppingCart}
            label={t("sales")}
            value={s.sales.amount == null ? null : formatMoney(s.sales.amount)}
            unit={t("soum")}
            note={
              s.sales.amount == null || s.salesVat == null
                ? t("noReports", { n: n(s.sales.count) })
                : t("salesNote", { n: n(s.sales.count), vat: formatMoney(s.salesVat) })
            }
            href={links.sales}
          />
          <StatCard
            icon={TrendingUp}
            label={t("netSales")}
            value={s.netSales == null ? null : formatMoney(s.netSales)}
            unit={t("soum")}
            note={s.netSales == null ? t("noReportsShort") : t("netSalesNote")}
            href={links.sales}
          />
          <StatCard
            icon={Undo2}
            label={t("salesReturns")}
            value={s.salesReturns.amount == null ? null : formatMoney(s.salesReturns.amount)}
            unit={t("soum")}
            note={
              s.salesReturns.amount == null ? t("noReports", { n: n(s.salesReturns.count) }) : t("docsNote", { n: n(s.salesReturns.count) })
            }
            href={links.salesReturns}
          />
          <StatCard
            icon={PackageMinus}
            label={t("supplierReturns")}
            value={s.supplierReturns.amount == null ? null : formatMoney(s.supplierReturns.amount)}
            unit={t("soum")}
            note={
              s.supplierReturns.amount == null
                ? t("noCost", { n: n(s.supplierReturns.count) })
                : t("docsNote", { n: n(s.supplierReturns.count) })
            }
            href={links.supplierReturns}
          />
        </div>
      </section>
      <section className="flex flex-col gap-3" aria-labelledby="acc-inv">
        <h2 id="acc-inv" className="text-subtitle">
          {t("invoicesTitle")}
        </h2>
        <div className="grid grid-cols-1 gap-4 md:grid-cols-2 xl:grid-cols-3">
          <StatCard
            icon={Hourglass}
            label={t("invPending")}
            value={n(s.invoices.pending)}
            unit={t("pcs")}
            note={t("invPendingNote")}
            tone={s.invoices.pending > 0 ? "warning" : "default"}
            href={links.invoicesPending}
          />
          <StatCard
            icon={Send}
            label={t("invSent")}
            value={n(s.invoices.sent)}
            unit={t("pcs")}
            note={t("invSentNote")}
            href={links.invoicesSent}
          />
          <StatCard
            icon={s.invoices.pendingAll > 0 ? FileClock : CircleCheck}
            label={t("invPendingAll")}
            value={n(s.invoices.pendingAll)}
            unit={t("pcs")}
            note={s.invoices.overdueAll > 0 ? t("invOverdue", { n: n(s.invoices.overdueAll) }) : t("invNoOverdue")}
            tone={s.invoices.overdueAll > 0 ? "warning" : "default"}
            href={links.invoicesPendingAll}
          />
        </div>
      </section>
    </div>
  );
}

/** Koʻrsatkich kartasi-havola (bosh sahifa KPI uslubi): qiymat `null` — tannarx ruxsati yoʻq («—»). */
function StatCard({
  icon,
  label,
  value,
  unit,
  note,
  href,
  tone = "default",
}: {
  icon: LucideIcon;
  label: string;
  value: string | null;
  unit: string;
  note: string;
  href: string;
  tone?: "default" | "warning";
}) {
  return (
    <Link
      href={href}
      className="flex min-w-0 flex-col gap-1 rounded-card border border-border bg-surface p-4 transition-colors hover:border-primary focus-visible:border-primary"
    >
      <span className="flex items-center gap-2 text-body text-text-secondary">
        <Icon icon={icon} className={tone === "warning" ? "text-warning" : "text-primary"} />
        {label}
      </span>
      <span className="flex flex-wrap items-baseline gap-x-1.5">
        <span className="text-section-title whitespace-nowrap tabular-nums xl:text-[22px]">{value ?? "—"}</span>
        {value == null ? null : <span className="text-caption text-text-secondary">{unit}</span>}
      </span>
      <span className={cn("text-caption", tone === "warning" ? "text-warning" : "text-text-secondary")}>{note}</span>
    </Link>
  );
}
