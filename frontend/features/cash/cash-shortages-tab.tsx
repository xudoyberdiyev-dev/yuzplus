"use client";

import { useQuery } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { ChevronLeft, ChevronRight, CircleCheck, Coins, Download, Hourglass, TrendingDown, TrendingUp, TriangleAlert } from "lucide-react";
import { useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { Icon } from "@/components/ui/icon";
import { EmptyState, ErrorState } from "@/components/ui/system-states";
import { Table, type TableColumn } from "@/components/ui/table";
import { toast } from "@/components/ui/toast";
import { currentMonth, monthParts, shiftMonth } from "@/features/accounting/accounting-model";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { formatMoney, formatQuantity } from "@/lib/format";
import { toCents } from "./api";
import { cashShortagesFileName, dayLabel, shortageTrend } from "./cash-shortages-model";

type Report = components["schemas"]["CashShortageReport"];
type Day = components["schemas"]["CashShortageDay"];
type CashierTotal = components["schemas"]["CashShortageCashier"];

function save(blob: Blob, name: string) {
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = name;
  a.click();
  URL.revokeObjectURL(url);
}

/**
 * KASSA-KAM (egasi 26.12.2026): Kamomadlar → «Kassalar» — kunni yopishdagi kassa farqlari oy boʻyicha. Faqat aniqlash (qarz,
 * «Qaytardi» yoʻq). Ortiqcha alohida ustunda; «Tasdiq kutilmoqda» kunlar jamiga kirmaydi. «Yangi imkoniyatlar» kaliti ortida.
 */
export function CashShortagesTab({ branchId }: { branchId: number | null }) {
  const t = useTranslations("cash.shortages.byKassa");
  const tm = useTranslations("director.months");
  const now = currentMonth();
  const [month, setMonth] = useState(now);
  const [busy, setBusy] = useState(false);
  const q = useQuery({
    queryKey: ["cash-shortages", month, branchId],
    queryFn: () => unwrap(api.GET("/api/shortages/cash", { params: { query: { month, branchId: branchId ?? undefined } } })),
  });
  const { key, year } = monthParts(month);
  const label = `${tm(key as "m1")} ${year}`;

  async function download() {
    setBusy(true);
    try {
      const { data, error } = await api.GET("/api/shortages/cash/export", {
        params: { query: { month, branchId: branchId ?? undefined } },
        parseAs: "blob",
      });
      if (error !== undefined || !data) throw new Error("export");
      save(data, cashShortagesFileName(month));
    } catch {
      toast({ tone: "danger", title: t("exportError"), description: t("exportErrorHint") });
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="flex flex-col gap-4">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="flex items-center gap-2" role="group" aria-label={t("month")}>
          <Button variant="secondary" size="sm" icon={ChevronLeft} aria-label={t("prev")} onClick={() => setMonth(shiftMonth(month, -1))} />
          <span className="min-w-32 text-center text-body font-medium tabular-nums" aria-live="polite">
            {label}
          </span>
          <Button
            variant="secondary"
            size="sm"
            icon={ChevronRight}
            aria-label={t("next")}
            disabled={month >= now}
            onClick={() => setMonth(shiftMonth(month, 1))}
          />
        </div>
        <Button variant="secondary" size="sm" icon={Download} loading={busy} disabled={!q.data} onClick={() => void download()}>
          {t("excel")}
        </Button>
      </div>
      {q.isError ? (
        <Card>
          <ErrorState error={q.error} onRetry={() => void q.refetch()} />
        </Card>
      ) : (
        <Body report={q.data} loading={q.isLoading} label={label} showBranch={branchId === null} />
      )}
    </div>
  );
}

function Body({
  report,
  loading,
  label,
  showBranch,
}: {
  report: Report | undefined;
  loading: boolean;
  label: string;
  showBranch: boolean;
}) {
  const t = useTranslations("cash.shortages.byKassa");
  const days = report?.days ?? [];
  const dayCols: TableColumn<Day>[] = [
    { key: "date", title: t("cDate"), render: (r) => dayLabel(r.date) },
    ...(showBranch ? [{ key: "branch", title: t("cBranch"), wrap: true } satisfies TableColumn<Day>] : []),
    { key: "account", title: t("cAccount"), wrap: true },
    { key: "cashier", title: t("cCashier"), wrap: true },
    { key: "expected", title: t("cExpected"), align: "right", hideBelow: "xl", render: (r) => formatMoney(r.expected) },
    { key: "counted", title: t("cCounted"), align: "right", hideBelow: "xl", render: (r) => formatMoney(r.counted) },
    {
      key: "shortage",
      title: t("cShortage"),
      align: "right",
      render: (r) => (toCents(r.shortage) > 0n ? <span className="font-semibold text-danger">{formatMoney(r.shortage)}</span> : "—"),
    },
    { key: "surplus", title: t("cSurplus"), align: "right", render: (r) => (toCents(r.surplus) > 0n ? formatMoney(r.surplus) : "—") },
    {
      key: "status",
      title: t("cStatus"),
      render: (r) =>
        r.status === "PENDING" ? (
          <Badge tone="warning" icon={Hourglass}>
            {t("pendingBadge")}
          </Badge>
        ) : (
          <Badge tone="success" icon={CircleCheck}>
            {t("closedBadge")}
          </Badge>
        ),
    },
    { key: "note", title: t("cNote"), wrap: true, hideBelow: "2xl", render: (r) => r.note ?? "" },
  ];
  const cashierCols: TableColumn<CashierTotal>[] = [
    { key: "cashier", title: t("cCashier"), wrap: true },
    {
      key: "shortage",
      title: t("cShortageTotal"),
      align: "right",
      render: (r) => <span className={toCents(r.shortage) > 0n ? "font-semibold text-danger" : undefined}>{formatMoney(r.shortage)}</span>,
    },
    { key: "times", title: t("cTimes"), align: "right", render: (r) => formatQuantity(r.times) },
    { key: "surplus", title: t("cSurplusTotal"), align: "right", render: (r) => formatMoney(r.surplus) },
    { key: "pending", title: t("cPending"), align: "right", render: (r) => (r.pending > 0 ? formatQuantity(r.pending) : "—") },
  ];

  return (
    <div className="flex flex-col gap-6">
      {report ? <Summary report={report} /> : null}
      {report?.ownOnly ? <p className="text-caption text-text-secondary">{t("ownOnly")}</p> : null}
      {report?.truncated ? <Alert tone="warning" title={t("truncated", { n: formatQuantity(days.length) })} /> : null}
      <section className="flex flex-col gap-2">
        <h2 className="text-subtitle">{t("days")}</h2>
        <Table
          caption={t("days")}
          columns={dayCols}
          rows={days}
          rowKey={(r) => String(r.id)}
          loading={loading}
          density="compact"
          emptyState={<EmptyState icon={CircleCheck} title={t("emptyTitle", { month: label })} description={t("emptyDescription")} />}
        />
      </section>
      <section className="flex flex-col gap-2">
        <h2 className="text-subtitle">{t("cashiers")}</h2>
        <Table
          caption={t("cashiers")}
          columns={cashierCols}
          rows={report?.cashiers ?? []}
          rowKey={(r) => String(r.cashierId)}
          loading={loading}
          emptyState={<EmptyState icon={Coins} title={t("cashiersEmpty")} description={t("emptyDescription")} />}
        />
      </section>
    </div>
  );
}

function Summary({ report }: { report: Report }) {
  const t = useTranslations("cash.shortages.byKassa");
  const trend = shortageTrend(report.shortage, report.previousShortage);
  const trendText =
    trend.kind === "up"
      ? t("trendUp", { s: formatMoney(trend.diff) })
      : trend.kind === "down"
        ? t("trendDown", { s: formatMoney(trend.diff) })
        : trend.kind === "same"
          ? t("trendSame")
          : t("trendNone");
  return (
    <div className="grid grid-cols-1 gap-4 md:grid-cols-3">
      <div className="flex min-w-0 flex-col gap-1 rounded-card border border-border bg-surface p-4">
        <span className="flex items-center gap-2 text-body text-text-secondary">
          <Icon icon={TriangleAlert} className="text-danger" />
          {t("total")}
        </span>
        <span className="flex flex-wrap items-baseline gap-x-1.5">
          <span className="text-section-title whitespace-nowrap tabular-nums">{formatMoney(report.shortage)}</span>
          <span className="text-caption text-text-secondary">{t("soum")}</span>
        </span>
        <span className="flex items-center gap-1 text-caption text-text-secondary">
          {trend.kind === "up" ? <Icon icon={TrendingUp} className="text-danger" /> : null}
          {trend.kind === "down" ? <Icon icon={TrendingDown} className="text-success" /> : null}
          {trendText}
        </span>
      </div>
      <div className="flex min-w-0 flex-col gap-1 rounded-card border border-border bg-surface p-4">
        <span className="flex items-center gap-2 text-body text-text-secondary">
          <Icon icon={CircleCheck} className="text-primary" />
          {t("times")}
        </span>
        <span className="text-section-title tabular-nums">{formatQuantity(report.times)}</span>
        <span className="text-caption text-text-secondary">
          {t("previous", { s: formatMoney(report.previousShortage), n: formatQuantity(report.previousTimes) })}
        </span>
      </div>
      <div className="flex min-w-0 flex-col gap-1 rounded-card border border-border bg-surface p-4">
        <span className="flex items-center gap-2 text-body text-text-secondary">
          <Icon icon={Coins} className="text-primary" />
          {t("surplus")}
        </span>
        <span className="flex flex-wrap items-baseline gap-x-1.5">
          <span className="text-section-title whitespace-nowrap tabular-nums">{formatMoney(report.surplus)}</span>
          <span className="text-caption text-text-secondary">{t("soum")}</span>
        </span>
        <span className={report.pending > 0 ? "text-caption text-warning" : "text-caption text-text-secondary"}>
          {report.pending > 0
            ? t("pendingNote", { n: formatQuantity(report.pending), s: formatMoney(report.pendingShortage) })
            : t("surplusNote")}
        </span>
      </div>
    </div>
  );
}
