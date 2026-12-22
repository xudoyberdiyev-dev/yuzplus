"use client";

import { useQuery } from "@tanstack/react-query";
import { ChevronRight, Package } from "lucide-react";
import Link from "next/link";
import { useTranslations } from "next-intl";
import type { ReactNode } from "react";
import { Button } from "@/components/ui/button";
import { Spinner } from "@/components/ui/spinner";
import { EmptyState, ErrorState, ForbiddenState } from "@/components/ui/system-states";
import { can } from "@/features/auth/can";
import { useMe } from "@/features/auth/session";
import { useBranchList } from "@/features/organization/api";
import { useQtyScale } from "@/features/qty/use-qty-scale";
import { formatQuantity } from "@/lib/format";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { cn } from "@/lib/cn";
import { useBranchStore } from "@/lib/stores/branch";
import { Kpi } from "./debt-collection";
import { widthOf } from "./debt";
import { formatDecimal, formatScaled, type PnlUnit, pickUnit } from "./pnl";

type StockHealthView = components["schemas"]["StockHealthView"];
type StockInsight = components["schemas"]["StockInsight"];
type T = ReturnType<typeof useTranslations<"director">>;

const SPEED_COLOR = {
  FAST: "bg-primary",
  MEDIUM: "bg-primary/60",
  SLOW: "bg-warning",
  DEAD: "bg-danger",
} as const;

function dateText(iso: string): string {
  return `${iso.slice(8, 10)}.${iso.slice(5, 7)}.${iso.slice(0, 4)}`;
}

function qty(n: number): string {
  return n.toString().replace(/\B(?=(\d{3})+(?!\d))/g, "\u00a0");
}

/** DH4 · R5 Ombor salomatligi (dizayn `design/direktor-hisobotlari/Ombor.html`). */
export function StockHealthPage() {
  const t = useTranslations("director");
  const me = useMe();
  const allowed = (can(me.data, "reports.all") || can(me.data, "reports.view")) && can(me.data, "prices.cost");
  const selectedBranch = useBranchStore((s) => s.branchId);
  const branchId = me.data?.allBranches ? (selectedBranch ?? null) : (me.data?.branchId ?? null);
  const branches = useBranchList();
  const report = useQuery({
    queryKey: ["reports", "director", "stock-health", branchId],
    queryFn: () => unwrap(api.GET("/api/reports/director/stock-health", { params: { query: { branchId: branchId ?? undefined } } })),
    enabled: allowed,
  });

  if (me.data && !allowed) return <ForbiddenState description={t("stock.forbidden")} />;
  const r = report.data;
  const branchLabel = branchId == null ? t("allBranches") : (branches.data?.find((b) => b.id === branchId)?.name ?? t("branch"));
  const exportHref = `/api/reports/director/stock-health/export${branchId != null ? `?branchId=${branchId}` : ""}`;

  return (
    <div className="mx-auto max-w-[1280px]">
      <nav aria-label={t("crumbs")} className="mb-1 flex items-center gap-1 text-caption text-text-secondary print:hidden">
        <Link href="/reports/director" className="text-link hover:underline">
          {t("title")}
        </Link>
        <ChevronRight size={14} strokeWidth={1.5} aria-hidden />
        <span aria-current="page">R5</span>
      </nav>
      <div className="mb-4 flex flex-wrap items-end justify-between gap-4">
        <div>
          <h1 className="text-page-title">{t("stock.title")}</h1>
          <p className="mt-1 text-body text-text-secondary">{r ? t("stock.subtitle", { date: dateText(r.today) }) : " "}</p>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          <span className="inline-flex h-10 items-center rounded-control border border-border bg-surface px-3 text-body">
            {branchLabel}
          </span>
          <div className="flex items-center gap-2 print:hidden">
            <Button variant="secondary" onClick={() => window.print()}>
              {t("pdf")}
            </Button>
            <Button
              onClick={() => {
                const a = document.createElement("a");
                a.href = exportHref;
                a.download = "";
                a.click();
              }}
            >
              {t("stock.promo")}
            </Button>
          </div>
        </div>
      </div>
      {report.error ? (
        <ErrorState onRetry={() => report.refetch()} />
      ) : !r ? (
        <div className="flex justify-center py-16">
          <Spinner />
        </div>
      ) : r.products === 0 ? (
        <EmptyState icon={Package} title={t("stock.empty")} description={t("stock.emptyHint")} />
      ) : (
        <StockBody r={r} />
      )}
    </div>
  );
}

/** KS5: kunlik sotuv (kichik birlikda, 1 kasr) → haqiqiy birlikda («1,5» kg). */
function dailyText(daily: string, scale: number): string {
  return formatDecimal(scale === 0 ? daily : (Number(daily) / 10 ** scale).toFixed(scale));
}

function StockBody({ r }: { r: StockHealthView }) {
  const scaleOf = useQtyScale().of;
  const t = useTranslations("director");
  const unit: PnlUnit = pickUnit([r.value]);
  const fmt = (v: string) => formatScaled(v, unit);
  const u = t(`unit.${unit}`);
  const maxGroup = r.groups.reduce((m, g) => (BigInt(g.value.replace(".", "")) > BigInt(m.replace(".", "")) ? g.value : m), "0.00");
  return (
    <>
      <section className="mb-4 grid gap-4 sm:grid-cols-2 xl:grid-cols-4" aria-label={t("stock.kpis")}>
        <Kpi label={t("stock.kpi.value")} value={`${fmt(r.value)} ${u}`}>
          {t("stock.kpi.valueHint", { products: qty(r.products), batches: qty(r.batches) })}
        </Kpi>
        <Kpi label={t("stock.kpi.turnover")} value={r.turnoverDays != null ? t("stock.kpi.days", { n: r.turnoverDays }) : "—"}>
          {r.turnoverDays != null ? t("stock.kpi.turnoverHint") : t("stock.kpi.turnoverNone")}
        </Kpi>
        <Kpi label={t("stock.kpi.dead")} value={`${fmt(r.deadValue)} ${u}`} tone={r.deadProducts > 0 ? "warning" : undefined}>
          {t("stock.kpi.deadHint", { n: qty(r.deadProducts), pct: formatDecimal(r.deadPct) })}
        </Kpi>
        <Kpi label={t("stock.kpi.risk")} value={`${fmt(r.atRiskValue)} ${u}`} tone={r.atRiskBatches > 0 ? "danger" : undefined}>
          {t("stock.kpi.riskHint", { n: qty(r.atRiskBatches) })}
        </Kpi>
      </section>

      <div className="mb-4 grid gap-4 lg:grid-cols-[3fr_2fr]">
        <section className="rounded-card border border-border bg-surface p-5" aria-labelledby="stock-groups">
          <h2 id="stock-groups" className="text-section-title">
            {t("stock.groups.title")}
          </h2>
          <ul className="mt-4 space-y-3">
            {r.groups.map((g) => (
              <li key={g.speed} className="grid grid-cols-[180px_1fr_auto] items-center gap-4 text-body">
                <span>{t(`stock.groups.${g.speed}`)}</span>
                <span className="h-3 overflow-hidden rounded-full bg-background" aria-hidden>
                  <span
                    className={cn("block h-full rounded-full", SPEED_COLOR[g.speed])}
                    style={{ width: `${widthOf(g.value, maxGroup) * 100}%` }}
                  />
                </span>
                <span className="w-20 text-right font-mono font-semibold tabular-nums">{fmt(g.value)}</span>
              </li>
            ))}
          </ul>
          <p className="mt-4 text-caption text-text-secondary">{t("stock.groups.note", { unit: t(`unitLong.${unit}`) })}</p>
        </section>
        <section className="rounded-card border border-border bg-surface p-5" aria-labelledby="stock-insights">
          <h2 id="stock-insights" className="text-section-title">
            {t("stock.insights.title")}
          </h2>
          <ul className="mt-3 space-y-2 text-body">
            {r.insights.length === 0 ? (
              <li className="text-text-secondary">{t("stock.insights.none")}</li>
            ) : (
              r.insights.map((x, i) => <li key={i}>• {insightText(t, x, fmt, u)}</li>)
            )}
          </ul>
        </section>
      </div>

      <section className="rounded-card border border-border bg-surface" aria-labelledby="stock-table">
        <div className="flex flex-wrap items-center justify-between gap-3 border-b border-border p-5">
          <h2 id="stock-table" className="text-section-title">
            {t("stock.table.title")}
          </h2>
          <p className="text-caption text-text-secondary">{t("stock.table.method")}</p>
        </div>
        {r.risks.length === 0 ? (
          <p className="px-5 py-6 text-center text-body text-text-secondary">{t("stock.table.empty")}</p>
        ) : (
          <div className="overflow-x-auto">
            <table className="w-full min-w-[960px] text-body">
              <thead className="bg-table-header text-left text-text-secondary">
                <tr>
                  <th className="px-5 py-3 font-medium">{t("stock.table.product")}</th>
                  <th className="px-3 py-3 font-medium">{t("stock.table.expiry")}</th>
                  <th className="px-3 py-3 text-right font-medium">{t("stock.table.qty")}</th>
                  <th className="px-3 py-3 text-right font-medium">{t("stock.table.daily")}</th>
                  <th className="px-3 py-3 text-right font-medium">{t("stock.table.sellable")}</th>
                  <th className="px-3 py-3 text-right font-medium">{t("stock.table.risk")}</th>
                  <th className="px-5 py-3 font-medium">{t("stock.table.advice")}</th>
                </tr>
              </thead>
              <tbody>
                {r.risks.map((b) => (
                  <tr key={`${b.productId}-${b.batch}`} className="border-t border-border">
                    <td className="px-5 py-3">
                      {b.product} · <span className="font-mono">{b.batch}</span>
                    </td>
                    <td className="px-3 py-3 tabular-nums">
                      {b.expiry ? dateText(b.expiry) : "—"} ·{" "}
                      {b.daysLeft > 0 ? (
                        t("stock.table.daysLeft", { n: b.daysLeft })
                      ) : (
                        <span className="text-danger">{t("stock.table.expired")}</span>
                      )}
                    </td>
                    <td className="px-3 py-3 text-right tabular-nums">{formatQuantity(b.qty, scaleOf(b.productId))}</td>
                    <td className="px-3 py-3 text-right tabular-nums">{dailyText(b.daily, scaleOf(b.productId))}</td>
                    <td className="px-3 py-3 text-right tabular-nums">
                      {formatQuantity(b.sellable, scaleOf(b.productId))} ({b.sellablePct}%)
                    </td>
                    <td className="px-3 py-3 text-right font-mono text-danger tabular-nums">
                      {fmt(b.atRisk)} {u}
                    </td>
                    <td className="px-5 py-3">{t(`stock.advice.${b.advice}`)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
        {r.risks.length < r.atRiskBatches ? (
          <p className="border-t border-border px-5 py-3 text-caption text-text-secondary">
            {t("stock.table.shown", { shown: r.risks.length, total: r.atRiskBatches })}
          </p>
        ) : null}
      </section>
    </>
  );
}

function insightText(t: T, x: StockInsight, fmt: (v: string) => string, u: string): ReactNode {
  const b = (c: ReactNode) => <strong>{c}</strong>;
  switch (x.kind) {
    case "DEAD_MAKERS":
      return t.rich("stock.insights.deadMakers", { b, pct: Math.round(Number(x.pct ?? "0")), count: x.count ?? 0, names: x.names ?? "" });
    case "AT_RISK":
      return t.rich("stock.insights.atRisk", { b, count: x.count ?? 0, amount: fmt(x.amount ?? "0"), unit: u });
    case "RUNNING_OUT":
      return t.rich("stock.insights.runningOut", { b, count: x.count ?? 0, days: x.days ?? 7 });
  }
}
