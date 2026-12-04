"use client";

import { useQuery } from "@tanstack/react-query";
import { ChevronRight, TrendingUp } from "lucide-react";
import Link from "next/link";
import { useTranslations } from "next-intl";
import { type ReactNode, useState } from "react";
import { Button } from "@/components/ui/button";
import { EmptyState, ErrorState, ForbiddenState } from "@/components/ui/system-states";
import { Spinner } from "@/components/ui/spinner";
import { can } from "@/features/auth/can";
import { useMe } from "@/features/auth/session";
import { useBranchList } from "@/features/organization/api";
import { api, unwrap } from "@/lib/api/client";
import { cn } from "@/lib/cn";
import { useBranchStore } from "@/lib/stores/branch";
import {
  absPct,
  currentMonth,
  drillHref,
  formatDecimal,
  formatScaled,
  isNegative,
  maxCents,
  monthNumber,
  type PnlForecast,
  type PnlInsight,
  type PnlMonth,
  type PnlUnit,
  pickUnit,
  previousMonth,
  type ProfitLossView,
  share,
} from "./pnl";

const WINDOWS = [3, 6, 12] as const;
type Window = (typeof WINDOWS)[number];

/** Jadval qatori: belgi (+ / − / =), nom, izoh, oy qiymati, prognoz qiymati, drill-down sahifasi. */
interface Line {
  key: "sales" | "returns" | "cost" | "gross" | "salary" | "delivery" | "rent" | "other" | "net";
  sign: "+" | "−" | "=";
  month: (m: PnlMonth) => string;
  forecast: (f: PnlForecast) => string;
  drill?: string;
}

const LINES: Line[] = [
  { key: "sales", sign: "+", month: (m) => m.sales, forecast: (f) => f.sales.mid, drill: "/reports/sales" },
  { key: "returns", sign: "−", month: (m) => m.returns, forecast: (f) => f.returns.mid, drill: "/reports/returns" },
  { key: "cost", sign: "−", month: (m) => m.cost, forecast: (f) => f.cost.mid, drill: "/reports/products" },
  { key: "gross", sign: "=", month: (m) => m.gross, forecast: (f) => f.gross.mid },
  { key: "salary", sign: "−", month: (m) => m.salary, forecast: (f) => f.salary.mid, drill: "/reports/expenses" },
  { key: "delivery", sign: "−", month: (m) => m.delivery, forecast: (f) => f.delivery.mid, drill: "/reports/expenses" },
  { key: "rent", sign: "−", month: (m) => m.rent, forecast: (f) => f.rent.mid, drill: "/reports/expenses" },
  { key: "other", sign: "−", month: (m) => m.other, forecast: (f) => f.other.mid, drill: "/reports/expenses" },
  { key: "net", sign: "=", month: (m) => m.net, forecast: (f) => f.net.mid },
];

/** DH1 · R1 Foyda va zarar (dizayn `design/direktor-hisobotlari/Foyda-zarar.html`). */
export function ProfitLossPage() {
  const t = useTranslations("director");
  const me = useMe();
  const allowed = (can(me.data, "reports.all") || can(me.data, "reports.view")) && can(me.data, "prices.cost");
  const selectedBranch = useBranchStore((s) => s.branchId);
  const branchId = me.data?.allBranches ? (selectedBranch ?? null) : (me.data?.branchId ?? null);
  const branches = useBranchList();
  const [months, setMonths] = useState<Window>(6);
  const report = useQuery({
    queryKey: ["reports", "director", "profit-loss", branchId, months],
    queryFn: () => unwrap(api.GET("/api/reports/director/profit-loss", { params: { query: { branchId: branchId ?? undefined, months } } })),
    enabled: allowed,
  });

  if (me.data && !allowed) return <ForbiddenState description={t("pnl.forbidden")} />;
  const r = report.data;
  const branchLabel = branchId == null ? t("allBranches") : (branches.data?.find((b) => b.id === branchId)?.name ?? t("branch"));
  const exportHref = `/api/reports/director/profit-loss/export?${new URLSearchParams({
    ...(branchId != null ? { branchId: String(branchId) } : {}),
    months: String(months),
  }).toString()}`;

  return (
    <div className="mx-auto max-w-[1280px]">
      <nav aria-label={t("crumbs")} className="mb-1 flex items-center gap-1 text-caption text-text-secondary print:hidden">
        <Link href="/reports/director" className="text-link hover:underline">
          {t("title")}
        </Link>
        <ChevronRight size={14} strokeWidth={1.5} aria-hidden />
        <span aria-current="page">R1</span>
      </nav>
      <div className="mb-4 flex flex-wrap items-end justify-between gap-4">
        <div>
          <h1 className="text-page-title">{t("pnl.title")}</h1>
          <p className="mt-1 text-body text-text-secondary">{t("pnl.subtitle")}</p>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          <label className="sr-only" htmlFor="pnl-window">
            {t("pnl.window")}
          </label>
          <select
            id="pnl-window"
            className="h-10 rounded-control border border-border bg-surface px-3 text-body print:hidden"
            value={months}
            onChange={(e) => setMonths(Number(e.target.value) as Window)}
          >
            {WINDOWS.map((w) => (
              <option key={w} value={w}>
                {r ? windowLabel(t, r.today, w) : t("pnl.lastMonths", { n: w })}
              </option>
            ))}
          </select>
          <span className="inline-flex h-10 items-center rounded-control border border-border bg-surface px-3 text-body">
            {branchLabel}
          </span>
          <div className="flex items-center gap-2 print:hidden">
            <Button
              variant="secondary"
              onClick={() => {
                const a = document.createElement("a");
                a.href = exportHref;
                a.download = "";
                a.click();
              }}
            >
              {t("excel")}
            </Button>
            <Button onClick={() => window.print()}>{t("pdf")}</Button>
          </div>
        </div>
      </div>
      {report.error ? (
        <ErrorState onRetry={() => report.refetch()} />
      ) : !r ? (
        <div className="flex justify-center py-16">
          <Spinner />
        </div>
      ) : r.months.every((m) => !/[1-9]/.test(m.sales) && !/[1-9]/.test(m.expenses)) ? (
        <EmptyState icon={TrendingUp} title={t("pnl.empty")} description={t("pnl.emptyHint")} />
      ) : (
        <ProfitLossBody r={r} />
      )}
    </div>
  );
}

type T = ReturnType<typeof useTranslations<"director">>;
type MonthNo = 1 | 2 | 3 | 4 | 5 | 6 | 7 | 8 | 9 | 10 | 11 | 12;

function monthKey(n: number): `months.m${MonthNo}` {
  return `months.m${Math.min(12, Math.max(1, n)) as MonthNo}`;
}

function monthName(t: T, ym: string): string {
  return t(monthKey(monthNumber(ym)));
}

/** «Iyul – Dekabr 2026» (oxirgi N oy, joriy oy bilan). */
function windowLabel(t: T, today: string, n: number): string {
  const y = Number(today.slice(0, 4));
  const m = Number(today.slice(5, 7));
  const startIdx = y * 12 + (m - 1) - (n - 1);
  const sy = Math.floor(startIdx / 12);
  const sm = (startIdx % 12) + 1;
  const start = t(monthKey(sm));
  const end = t(monthKey(m));
  return sy === y ? `${start} – ${end} ${y}` : `${start} ${sy} – ${end} ${y}`;
}

function ProfitLossBody({ r }: { r: ProfitLossView }) {
  const t = useTranslations("director");
  const [allMonths, setAllMonths] = useState(false);
  const cur = currentMonth(r.months);
  const prev = previousMonth(r.months);
  const f = r.forecast;
  const unit: PnlUnit = pickUnit([...r.months.map((m) => m.sales), f.sales.high]);
  const fmt = (v: string) => formatScaled(v, unit);
  const u = t(`unit.${unit}`);
  if (!cur) return null;

  const salesPct = prev ? pctChange(f.sales.mid, prev.sales) : null;
  const expPct = prev ? pctChange(f.expenses.mid, prev.expenses) : null;
  const columns: { key: string; title: ReactNode; month?: PnlMonth; forecast?: boolean }[] = allMonths
    ? [
        ...r.months.map((m) => ({
          key: m.month,
          title: (
            <>
              {monthName(t, m.month)}
              <span className="block text-caption font-normal">{m.partial ? t("pnl.toDate", { d: f.elapsedDays }) : t("pnl.closed")}</span>
            </>
          ),
          month: m,
        })),
        { key: "fc", title: <ForecastTitle t={t} month={cur.month} />, forecast: true },
      ]
    : [
        ...(prev
          ? [
              {
                key: prev.month,
                title: (
                  <>
                    {monthName(t, prev.month)}
                    <span className="block text-caption font-normal">{t("pnl.closed")}</span>
                  </>
                ),
                month: prev,
              },
            ]
          : []),
        {
          key: cur.month,
          title: (
            <>
              {t("pnl.curToDate", { month: monthName(t, cur.month) })}
              <span className="block text-caption font-normal">
                {t("pnl.dayRange", { d: f.elapsedDays, month: monthName(t, cur.month).toLowerCase() })}
              </span>
            </>
          ),
          month: cur,
        },
        { key: "fc", title: <ForecastTitle t={t} month={cur.month} />, forecast: true },
      ];

  return (
    <>
      <section className="mb-4 grid gap-4 sm:grid-cols-2 xl:grid-cols-4" aria-label={t("pnl.kpis")}>
        <Kpi label={t("pnl.kpi.sales", { month: monthName(t, cur.month).toLowerCase() })} value={`${fmt(cur.sales)} ${u}`}>
          {salesPct ? (
            <Trend up={!salesPct.startsWith("-")} good={!salesPct.startsWith("-")}>
              {absPct(salesPct)}% · {t("pnl.forecastRange", { low: fmt(f.sales.low), high: fmt(f.sales.high), unit: u })}
            </Trend>
          ) : (
            <span>{t("pnl.forecastRange", { low: fmt(f.sales.low), high: fmt(f.sales.high), unit: u })}</span>
          )}
        </Kpi>
        <Kpi label={t("pnl.kpi.gross")} value={`${fmt(cur.gross)} ${u}`}>
          {cur.grossPer100 ? (
            prev?.grossPer100 && prev.grossPer100 !== cur.grossPer100 ? (
              <Trend up={Number(cur.grossPer100) > Number(prev.grossPer100)} good={Number(cur.grossPer100) > Number(prev.grossPer100)}>
                {t("pnl.per100Vs", {
                  v: formatDecimal(cur.grossPer100),
                  prev: formatDecimal(prev.grossPer100),
                  month: monthName(t, prev.month).toLowerCase(),
                })}
              </Trend>
            ) : (
              <span>{t("pnl.per100", { v: formatDecimal(cur.grossPer100) })}</span>
            )
          ) : null}
        </Kpi>
        <Kpi label={t("pnl.kpi.expenses")} value={`${fmt(cur.expenses)} ${u}`}>
          {expPct ? (
            <Trend up={!expPct.startsWith("-")} good={expPct.startsWith("-")}>
              {t("pnl.vsPrev", { pct: absPct(expPct) })}
            </Trend>
          ) : null}
        </Kpi>
        <Kpi label={t("pnl.kpi.net")} value={`${fmt(cur.net)} ${u}`}>
          <span>
            {t("pnl.netForecast")} <strong className="text-text-primary">{`${fmt(f.net.low)}–${fmt(f.net.high)} ${u}`}</strong>
          </span>
        </Kpi>
      </section>

      <MonthsChart months={r.months} forecast={f} unit={unit} unitLabel={u} />

      {r.insights.length > 0 ? (
        <section
          className="mb-4 rounded-card border border-border bg-surface p-4 md:p-6 print:break-inside-avoid"
          aria-labelledby="pnl-insights"
        >
          <h2 id="pnl-insights" className="text-section-title">
            {t("pnl.insights.title")}
          </h2>
          <ul className="mt-2 space-y-2 text-body">
            {r.insights.map((x, i) => (
              <li key={i}>• {insightText(t, x, prev, fmt, u)}</li>
            ))}
          </ul>
        </section>
      ) : null}

      <section className="rounded-card border border-border bg-surface print:break-inside-avoid" aria-labelledby="pnl-table">
        <div className="flex flex-wrap items-start justify-between gap-3 p-4 md:px-6">
          <div>
            <h2 id="pnl-table" className="text-section-title">
              {t("pnl.table.title")}
            </h2>
            <p className="mt-1 text-body text-text-secondary">
              {t("pnl.table.hint")} {t.rich("pnl.table.unit", { b: (c) => <strong>{c}</strong>, unit: t(`unitLong.${unit}`) })}
            </p>
          </div>
          <Button variant="tertiary" className="print:hidden" onClick={() => setAllMonths((v) => !v)}>
            {allMonths ? t("pnl.table.short") : t("pnl.table.byMonth")}
          </Button>
        </div>
        <div className="overflow-x-auto">
          <table className="w-full min-w-[640px] border-collapse text-body">
            <caption className="sr-only">{t("pnl.table.title")}</caption>
            <thead>
              <tr className="border-y border-border bg-table-header text-text-secondary">
                <th scope="col" className="px-4 py-3 text-left font-semibold md:px-6">
                  <span className="sr-only">{t("pnl.table.line")}</span>
                </th>
                {columns.map((c) => (
                  <th key={c.key} scope="col" className="px-4 py-3 text-right font-semibold md:px-6">
                    {c.title}
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {LINES.filter((l) => l.key !== "other" || hasOther(r)).map((l) => {
                const total = l.sign === "=";
                const strong = l.key === "net";
                return (
                  <tr key={l.key} className={cn("border-b border-border", total && (strong ? "bg-primary-soft" : "bg-success-bg"))}>
                    <th scope="row" className="px-4 py-3 text-left font-normal md:px-6">
                      <span className="flex items-center gap-3">
                        <SignBadge sign={l.sign} />
                        <span>
                          <span className={cn("block", total && "font-semibold")}>{t(`pnl.lines.${l.key}.title`)}</span>
                          <span className="block text-caption text-text-secondary">{t(`pnl.lines.${l.key}.hint`)}</span>
                        </span>
                      </span>
                    </th>
                    {columns.map((c) => {
                      const v = c.forecast ? l.forecast(f) : l.month(c.month!);
                      const per100 = l.key === "gross" ? (c.forecast ? f.grossPer100 : c.month!.grossPer100) : null;
                      const text = `${c.forecast ? "≈ " : ""}${fmt(v)}`;
                      const red = l.sign === "−" || (total && isNegative(v));
                      const cell = (
                        <span className={cn("tabular-nums", red && "text-danger", total && "font-semibold text-text-primary")}>{text}</span>
                      );
                      return (
                        <td key={c.key} className="px-4 py-3 text-right md:px-6">
                          {l.drill && c.month ? (
                            <Link
                              href={drillHref(l.drill, c.month.from, c.month.to)}
                              className="hover:underline"
                              title={t("pnl.table.drill")}
                            >
                              {cell}
                            </Link>
                          ) : (
                            cell
                          )}
                          {per100 ? (
                            <span className="block text-caption text-text-secondary">{t("pnl.per100", { v: formatDecimal(per100) })}</span>
                          ) : null}
                          {l.key === "net" && c.forecast ? (
                            <span className="block text-caption text-text-secondary">
                              {t("pnl.table.netRange", { low: fmt(f.net.low), high: fmt(f.net.high) })}
                            </span>
                          ) : null}
                        </td>
                      );
                    })}
                  </tr>
                );
              })}
              {(["bonusReceived", "bonusGoodsProfit"] as const).map((k) => (
                <tr key={k} className="border-b border-border">
                  <th scope="row" className="px-4 py-3 text-left font-normal md:px-6">
                    <span className="flex items-center gap-3">
                      <span
                        aria-hidden
                        className="inline-flex size-7 shrink-0 items-center justify-center rounded-control bg-info-bg text-info"
                      >
                        i
                      </span>
                      <span>
                        <span className="block italic">{t(`pnl.info.${k}.title`)}</span>
                        <span className="block text-caption text-text-secondary">{t(`pnl.info.${k}.hint`)}</span>
                      </span>
                    </span>
                  </th>
                  {columns.map((c) => (
                    <td key={c.key} className="px-4 py-3 text-right text-text-secondary italic tabular-nums md:px-6">
                      {c.month ? fmt(c.month[k]) : "—"}
                    </td>
                  ))}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        <p className="px-4 py-3 text-caption text-text-secondary md:px-6">
          {t("pnl.table.note", { d: f.elapsedDays, month: monthName(t, cur.month).toLowerCase(), spread: formatDecimal(f.spreadPct) })}
          {f.history ? "" : ` ${t("pnl.table.noHistory")}`}
        </p>
      </section>
    </>
  );
}

function ForecastTitle({ t, month }: { t: T; month: string }) {
  return (
    <>
      {t("pnl.endOf", { month: monthName(t, month) })}
      <span className="block text-caption font-normal">{t("pnl.approx")}</span>
    </>
  );
}

function hasOther(r: ProfitLossView): boolean {
  return r.months.some((m) => /[1-9]/.test(m.other)) || /[1-9]/.test(r.forecast.other.mid);
}

/** Foiz oʻzgarishi (1 kasr) — faqat koʻrinish uchun; prev = 0 — null. */
function pctChange(cur: string, prev: string): string | null {
  const p = Number(prev);
  if (!p) return null;
  return (((Number(cur) - p) / Math.abs(p)) * 100).toFixed(1);
}

function insightText(t: T, x: PnlInsight, prev: PnlMonth | null, fmt: (v: string) => string, u: string): ReactNode {
  const b = (c: ReactNode) => <strong>{c}</strong>;
  switch (x.kind) {
    case "MARGIN_DOWN":
    case "MARGIN_UP":
      return t.rich(x.kind === "MARGIN_DOWN" ? "pnl.insights.marginDown" : "pnl.insights.marginUp", {
        b,
        from: formatDecimal(x.from ?? ""),
        to: formatDecimal(x.to ?? ""),
      });
    case "EXPENSE_UP":
      return t.rich("pnl.insights.expenseUp", { b, group: t(`pnl.groups.${x.group ?? "OTHER"}`), pct: absPct(x.pct ?? "0") });
    case "NET_FORECAST":
      return x.pct
        ? t.rich(x.pct.startsWith("-") ? "pnl.insights.netLess" : "pnl.insights.netMore", {
            b,
            low: fmt(x.from ?? "0"),
            high: fmt(x.to ?? "0"),
            unit: u,
            pct: absPct(x.pct),
            month: prev ? monthName(t, prev.month).toLowerCase() : "",
          })
        : t.rich("pnl.insights.net", { b, low: fmt(x.from ?? "0"), high: fmt(x.to ?? "0"), unit: u });
  }
}

function Kpi({ label, value, children }: { label: string; value: string; children: ReactNode }) {
  return (
    <div className="rounded-card border border-border bg-surface p-4">
      <div className="text-body text-text-secondary">{label}</div>
      <div className="mt-1 text-[28px] leading-9 font-semibold tabular-nums">{value}</div>
      <div className="mt-1 text-caption text-text-secondary">{children}</div>
    </div>
  );
}

function Trend({ up, good, children }: { up: boolean; good: boolean; children: ReactNode }) {
  return (
    <span className={cn("inline-flex items-center gap-1", good ? "text-success" : "text-warning")}>
      <span aria-hidden>{up ? "▲" : "▼"}</span>
      {children}
    </span>
  );
}

function SignBadge({ sign }: { sign: Line["sign"] }) {
  return (
    <span
      aria-hidden
      className={cn(
        "inline-flex size-7 shrink-0 items-center justify-center rounded-control text-body font-semibold",
        sign === "+" && "bg-success-bg text-success",
        sign === "−" && "bg-danger-bg text-danger",
        sign === "=" && "bg-primary-soft text-primary",
      )}
    >
      {sign}
    </span>
  );
}

/** «Oylar boʻyicha: yalpi foyda va sof foyda» — juft ustunlar; joriy oy prognozi — uzuq chiziqli ramka. */
function MonthsChart({
  months,
  forecast,
  unit,
  unitLabel,
}: {
  months: PnlMonth[];
  forecast: PnlForecast;
  unit: PnlUnit;
  unitLabel: string;
}) {
  const t = useTranslations("director");
  const W = 720;
  const H = 220;
  const values = [...months.flatMap((m) => [m.gross, m.net]), forecast.gross.mid, forecast.net.mid];
  const max = maxCents(values);
  const slot = W / Math.max(1, months.length);
  const bar = Math.min(28, slot / 3.2);
  const h = (v: string) => share(v, max) * (H - 12);
  return (
    <section className="mb-4 rounded-card border border-border bg-surface p-4 md:p-6 print:break-inside-avoid" aria-labelledby="pnl-chart">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <h2 id="pnl-chart" className="text-section-title">
          {t("pnl.chart.title")}
        </h2>
        <div className="flex items-center gap-4 text-caption text-text-secondary">
          <span className="inline-flex items-center gap-1">
            <span className="size-3 rounded-sm bg-primary" aria-hidden />
            {t("pnl.chart.gross")}
          </span>
          <span className="inline-flex items-center gap-1">
            <span className="size-3 rounded-sm bg-brand-900" aria-hidden />
            {t("pnl.chart.net")}
          </span>
          <span className="inline-flex items-center gap-1">
            <span className="size-3 rounded-sm border border-dashed border-primary" aria-hidden />
            {t("pnl.chart.forecast")}
          </span>
        </div>
      </div>
      <svg
        viewBox={`0 0 ${W} ${H}`}
        preserveAspectRatio="none"
        className="mt-4 block h-56 w-full"
        role="img"
        aria-label={`${t("pnl.chart.title")} (${unitLabel})`}
      >
        {[0.25, 0.5, 0.75].map((y) => (
          <line key={y} x1={0} x2={W} y1={H - y * (H - 12)} y2={H - y * (H - 12)} className="stroke-border" strokeWidth={1} />
        ))}
        <line x1={0} x2={W} y1={H - 0.5} y2={H - 0.5} className="stroke-border" strokeWidth={1} />
        {months.map((m, i) => {
          const x = i * slot + slot / 2;
          const g = h(m.gross);
          const n = h(m.net);
          const fg = m.partial ? h(forecast.gross.mid) : 0;
          const fn = m.partial ? h(forecast.net.mid) : 0;
          return (
            <g key={m.month}>
              <title>{`${monthName(t, m.month)}: ${t("pnl.chart.gross")} ${formatScaled(m.gross, unit)} · ${t("pnl.chart.net")} ${formatScaled(m.net, unit)} ${unitLabel}`}</title>
              {fg > g ? (
                <rect x={x - bar - 2} y={H - fg} width={bar} height={fg - g} className="fill-none stroke-primary" strokeDasharray="4 3" />
              ) : null}
              {fn > n ? (
                <rect x={x + 2} y={H - fn} width={bar} height={fn - n} className="fill-none stroke-brand-900" strokeDasharray="4 3" />
              ) : null}
              <rect x={x - bar - 2} y={H - g} width={bar} height={g} className="fill-primary" />
              <rect x={x + 2} y={H - n} width={bar} height={n} className="fill-brand-900" />
            </g>
          );
        })}
      </svg>
      <div className="mt-1 flex text-caption text-text-secondary">
        {months.map((m) => (
          <span key={m.month} className="flex-1 text-center">
            {monthName(t, m.month)}
          </span>
        ))}
      </div>
    </section>
  );
}
