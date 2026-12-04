"use client";

import { useQuery } from "@tanstack/react-query";
import { AlertCircle, ArrowLeft, Check, ChevronRight, CircleDot, Minus, Target, TrendingDown, type LucideIcon } from "lucide-react";
import Link from "next/link";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Spinner } from "@/components/ui/spinner";
import { EmptyState, ErrorState, ForbiddenState } from "@/components/ui/system-states";
import { can } from "@/features/auth/can";
import { useMe } from "@/features/auth/session";
import { toCents } from "@/features/home/director-view";
import { useBranchList } from "@/features/organization/api";
import { api, unwrap } from "@/lib/api/client";
import { cn } from "@/lib/cn";
import { useBranchStore } from "@/lib/stores/branch";
import { widthOf } from "./debt";
import { formatScaled, type PnlUnit, pickUnit } from "./pnl";
import {
  changePct,
  chartSeries,
  PLAN_BY,
  type PlanBy,
  type PlanFactRow,
  type PlanFactView,
  type PlanStatus,
  type Pt,
  statusTone,
} from "./plan";

const TONE_TEXT = { success: "text-success", warning: "text-warning", danger: "text-danger", muted: "text-text-secondary" } as const;
const TONE_BAR = { success: "bg-success", warning: "bg-warning", danger: "bg-danger", muted: "bg-primary" } as const;
const TONE_ICON: Record<PlanStatus, LucideIcon> = {
  DONE: Check,
  ON_TRACK: Check,
  NEAR: CircleDot,
  BEHIND: TrendingDown,
  NO_PLAN: Minus,
};

/** DH5 · R3 Reja va fakt (dizayn `design/direktor-hisobotlari/Reja-fakt.html`). */
export function PlanFactPage() {
  const t = useTranslations("director");
  const me = useMe();
  const allowed = can(me.data, "reports.all") || can(me.data, "reports.view");
  const selectedBranch = useBranchStore((s) => s.branchId);
  const scopeBranch = me.data?.allBranches ? (selectedBranch ?? null) : (me.data?.branchId ?? null);
  const [drill, setDrill] = useState<number | null>(null);
  const branchId = drill ?? scopeBranch;
  const [byChoice, setBy] = useState<PlanBy | null>(null);
  const by: PlanBy = byChoice ?? (branchId == null ? "BRANCH" : "OPERATOR");
  const branches = useBranchList();
  const report = useQuery({
    queryKey: ["reports", "director", "plan-fact", branchId, by],
    queryFn: () => unwrap(api.GET("/api/reports/director/plan-fact", { params: { query: { branchId: branchId ?? undefined, by } } })),
    enabled: allowed,
  });

  if (me.data && !allowed) return <ForbiddenState description={t("plan.forbidden")} />;
  const r = report.data;
  const branchLabel = branchId == null ? t("allBranches") : (branches.data?.find((b) => b.id === branchId)?.name ?? t("branch"));
  const month = r ? t(`months.m${Number(r.month.slice(5, 7))}` as "months.m1") : "";

  return (
    <div className="mx-auto max-w-[1280px]">
      <nav aria-label={t("crumbs")} className="mb-1 flex items-center gap-1 text-caption text-text-secondary print:hidden">
        <Link href="/reports/director" className="text-link hover:underline">
          {t("title")}
        </Link>
        <ChevronRight size={14} strokeWidth={1.5} aria-hidden />
        <span aria-current="page">R3</span>
      </nav>
      <div className="mb-4 flex flex-wrap items-end justify-between gap-4">
        <div>
          <h1 className="text-page-title">{t("plan.title")}</h1>
          <p className="mt-1 text-body text-text-secondary">
            {r ? t("plan.subtitle", { month, year: r.month.slice(0, 4), day: r.elapsed, days: r.days }) : " "}
            {" · "}
            {branchLabel}
          </p>
        </div>
        <div className="flex flex-wrap items-center gap-2 print:hidden" role="group" aria-label={t("plan.by.label")}>
          {drill != null ? (
            <button
              type="button"
              onClick={() => {
                setDrill(null);
                setBy(null);
              }}
              className="inline-flex h-10 items-center gap-1.5 rounded-control px-3 text-body text-link hover:underline"
            >
              <ArrowLeft size={16} strokeWidth={1.5} aria-hidden />
              {t("plan.back")}
            </button>
          ) : null}
          {PLAN_BY.map((k) => (
            <button
              key={k}
              type="button"
              aria-pressed={by === k}
              onClick={() => setBy(k)}
              className={cn(
                "inline-flex h-10 items-center rounded-control border px-4 text-body font-medium",
                by === k ? "border-primary bg-primary-soft text-link" : "border-border bg-surface text-text-primary hover:bg-table-header",
              )}
            >
              {t(`plan.by.${k}`)}
            </button>
          ))}
        </div>
      </div>
      {report.error ? (
        <ErrorState onRetry={() => report.refetch()} />
      ) : !r ? (
        <div className="flex justify-center py-16">
          <Spinner />
        </div>
      ) : (
        <PlanBody
          r={r}
          onOpenBranch={(id) => {
            setDrill(id);
            setBy("OPERATOR");
          }}
        />
      )}
    </div>
  );
}

function StatusText({ status, behind }: { status: PlanStatus; behind?: number }) {
  const t = useTranslations("director");
  const tone = statusTone(status);
  const Icon = TONE_ICON[status];
  return (
    <span className={cn("inline-flex items-center gap-1.5 whitespace-nowrap", TONE_TEXT[tone])}>
      <Icon size={16} strokeWidth={1.5} aria-hidden />
      {t(`plan.status.${status}`)}
      {status === "BEHIND" && behind ? ` · ${t("plan.table.behind", { n: behind })}` : null}
    </span>
  );
}

function PlanBody({ r, onOpenBranch }: { r: PlanFactView; onOpenBranch: (id: number) => void }) {
  const t = useTranslations("director");
  const tot = r.total;
  const unit: PnlUnit = pickUnit([tot.plan ?? "0.00", tot.fact, tot.forecast]);
  const fmt = (v: string) => formatScaled(v, unit);
  const u = t(`unit.${unit}`);
  const tone = statusTone(tot.status);
  const badgeBox = {
    success: "bg-success-bg text-success",
    warning: "bg-warning-bg text-warning",
    danger: "bg-danger-bg text-danger",
    muted: "bg-table-header text-text-secondary",
  }[tone];
  const BadgeIcon = tone === "success" ? Check : tone === "muted" ? Minus : AlertCircle;
  const scale = tot.plan && widthOf(tot.forecast, tot.plan) <= 1 ? tot.plan : tot.forecast;
  const factW = Math.min(1, widthOf(tot.fact, scale));
  const fcW = Math.min(1, widthOf(tot.forecast, scale));

  return (
    <>
      <section className="mb-4 grid gap-6 rounded-card border border-border bg-surface p-5 lg:grid-cols-[minmax(0,1fr)_minmax(0,2fr)]">
        <div>
          <div className="text-body text-text-secondary">{t("plan.monthPlan")}</div>
          <div className="mt-1 text-[34px] leading-10 font-semibold tabular-nums">
            {tot.plan ? `${fmt(tot.plan)} ${u}` : t("plan.noPlan")}
          </div>
          <p className="mt-2 text-body">
            {tot.plan
              ? t("plan.factLine", { fact: fmt(tot.fact), unit: u, pct: `${tot.factPct ?? 0}%`, time: tot.timePct })
              : t("plan.factLineNoPlan", { fact: fmt(tot.fact), unit: u, time: tot.timePct })}
          </p>
          <span className={cn("mt-3 inline-flex items-center gap-1.5 rounded-full px-3 py-1 text-body", badgeBox)}>
            <BadgeIcon size={16} strokeWidth={1.5} aria-hidden />
            {t(`plan.badge.${tot.status}`)}
          </span>
          {!tot.plan ? (
            <p className="mt-3 text-caption text-text-secondary">
              {t("plan.noPlanHint")}{" "}
              <Link href="/kpi" className="text-link hover:underline">
                {t("plan.setPlan")}
              </Link>
            </p>
          ) : null}
        </div>
        <div>
          <div className="relative h-10 overflow-hidden rounded-full bg-border" aria-hidden>
            <div
              className="absolute inset-y-0 left-0 bg-primary/30 [background-image:repeating-linear-gradient(135deg,transparent_0_8px,var(--color-surface)_8px_12px)]"
              style={{ width: `${fcW * 100}%` }}
            />
            <div className="absolute inset-y-0 left-0 rounded-full bg-primary" style={{ width: `${factW * 100}%` }} />
            {tot.plan ? (
              <div className="absolute inset-y-[-4px] w-0.5 bg-text-primary" style={{ left: `${Math.min(100, tot.timePct)}%` }} />
            ) : null}
          </div>
          <div className="relative mt-2 h-5 text-caption text-text-secondary">
            <span className="absolute left-0">0</span>
            {tot.plan ? (
              <span className="absolute -translate-x-1/2" style={{ left: `${Math.min(90, Math.max(10, tot.timePct))}%` }}>
                {t("plan.today", { pct: tot.timePct })}
              </span>
            ) : null}
            <span className="absolute right-0">{tot.plan ? t("plan.planEnd", { plan: fmt(tot.plan) }) : `${fmt(tot.forecast)} ${u}`}</span>
          </div>
          <dl className="mt-4 grid gap-4 sm:grid-cols-2 xl:grid-cols-4">
            <Stat
              label={t("plan.kpi.forecast")}
              value={`${fmt(tot.forecast)} ${u}${tot.forecastPct != null ? ` · ${tot.forecastPct}%` : ""}`}
              hint={r.hasHistory ? t("plan.range", { low: fmt(tot.forecastLow), high: fmt(tot.forecastHigh), unit: u }) : undefined}
            />
            <Stat
              label={t("plan.kpi.left")}
              value={tot.left == null ? "—" : tot.left === "0.00" ? t("plan.kpi.done") : `${fmt(tot.left)} ${u}`}
            />
            <Stat
              label={t("plan.kpi.needed")}
              value={tot.neededPerDay ? t("plan.kpi.perDay", { v: fmt(tot.neededPerDay), unit: u }) : "—"}
            />
            <Stat
              label={t("plan.kpi.current")}
              value={tot.currentPerDay ? t("plan.kpi.perDay", { v: fmt(tot.currentPerDay), unit: u }) : "—"}
            />
          </dl>
        </div>
      </section>

      <section className="mb-4 rounded-card border border-border bg-surface p-5">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <h2 className="text-subtitle font-semibold">{t("plan.chart.title", { unit: t(`unitLong.${unit}`) })}</h2>
          <Legend prevLabel={t(`months.m${Number(r.prevMonth.slice(5, 7))}` as "months.m1")} hasPlan={!!tot.plan} />
        </div>
        <Chart r={r} fmt={fmt} u={u} />
      </section>

      <section className="overflow-hidden rounded-card border border-border bg-surface">
        <h2 className="px-5 py-4 text-subtitle font-semibold">{t("plan.table.title", { by: t(`plan.by.${r.by}`) })}</h2>
        {r.rows.length === 0 ? (
          <EmptyState icon={Target} title={t("plan.table.empty")} description={t("plan.table.emptyHint")} />
        ) : (
          <PlanTable r={r} fmt={fmt} onOpenBranch={onOpenBranch} />
        )}
        <p className="border-t border-border px-5 py-3 text-caption text-text-secondary">
          {t("plan.note")}
          {r.by === "BRANCH" ? t("plan.noteBranch") : null}
          {r.by === "ZONE" || r.by === "MANUFACTURER" ? t("plan.noteNoPlan") : null}
        </p>
      </section>
    </>
  );
}

function Stat({ label, value, hint }: { label: string; value: string; hint?: string }) {
  return (
    <div>
      <dt className="text-caption text-text-secondary">{label}</dt>
      <dd className="mt-0.5 text-[20px] leading-7 font-semibold tabular-nums">{value}</dd>
      {hint ? <dd className="text-caption text-text-secondary">{hint}</dd> : null}
    </div>
  );
}

function Legend({ prevLabel, hasPlan }: { prevLabel: string; hasPlan: boolean }) {
  const t = useTranslations("director");
  const item = (cls: string, label: string) => (
    <span className="inline-flex items-center gap-1.5">
      <span className={cn("inline-block w-5 border-t-2", cls)} aria-hidden />
      {label}
    </span>
  );
  return (
    <div className="flex flex-wrap items-center gap-4 text-caption text-text-secondary">
      {hasPlan ? item("border-dashed border-text-secondary", t("plan.chart.plan")) : null}
      {item("border-primary", t("plan.chart.fact"))}
      {item("border-dotted border-primary", t("plan.chart.forecast"))}
      {item("border-border", prevLabel)}
    </div>
  );
}

function Chart({ r, fmt, u }: { r: PlanFactView; fmt: (v: string) => string; u: string }) {
  const t = useTranslations("director");
  const s = chartSeries(r);
  const W = 1000;
  const H = 300;
  const L = 64;
  const R = 24;
  const T = 24;
  const B = 36;
  const all = [...s.plan, ...s.fact, ...s.forecast, ...s.prev].map((p) => p.v);
  const max = Math.max(1, ...all) * 1.05;
  const x = (day: number) => L + ((day - 1) * (W - L - R)) / Math.max(1, r.days - 1);
  const y = (v: number) => T + ((max - v) * (H - T - B)) / max;
  const path = (pts: Pt[]) => pts.map((p, i) => `${i ? "L" : "M"}${x(p.day).toFixed(1)},${y(p.v).toFixed(1)}`).join(" ");
  const lastFact = s.fact.length ? s.fact[s.fact.length - 1] : null;
  const fcEnd = s.forecast.length ? s.forecast[s.forecast.length - 1] : null;
  const ticks = [0, max / 2 / 1.05, max / 1.05];
  const scaleLabel = (v: number) => fmt((Math.round(v * 100) / 100).toFixed(2));
  const days = [1, 10, r.elapsed, r.days].filter((d, i, a) => a.indexOf(d) === i).sort((a, b) => a - b);
  return (
    <svg
      viewBox={`0 0 ${W} ${H}`}
      className="mt-4 h-auto w-full"
      role="img"
      aria-label={t("plan.chart.aria", { fact: fmt(r.total.fact), forecast: fmt(r.total.forecast), unit: u })}
    >
      {ticks.map((v, k) => (
        <g key={k}>
          <line x1={L} x2={W - R} y1={y(v)} y2={y(v)} className="stroke-border" strokeWidth={1} />
          <text x={L - 8} y={y(v) + 4} textAnchor="end" className="fill-text-secondary text-[12px]">
            {scaleLabel(v)}
          </text>
        </g>
      ))}
      {s.prev.length > 1 ? <path d={path(s.prev)} fill="none" className="stroke-border" strokeWidth={2} /> : null}
      {s.plan.length ? (
        <path d={path(s.plan)} fill="none" className="stroke-text-secondary" strokeWidth={1.5} strokeDasharray="6 4" />
      ) : null}
      {s.forecast.length ? (
        <path d={path(s.forecast)} fill="none" className="stroke-primary" strokeWidth={2} strokeDasharray="2 4" />
      ) : null}
      {s.fact.length > 1 ? <path d={path(s.fact)} fill="none" className="stroke-primary" strokeWidth={2.5} strokeLinejoin="round" /> : null}
      {lastFact ? (
        <g>
          <circle cx={x(lastFact.day)} cy={y(lastFact.v)} r={5} className="fill-primary" />
          <text x={x(lastFact.day)} y={y(lastFact.v) - 12} textAnchor="middle" className="fill-text-primary text-[13px]">
            {fmt(r.total.fact)}
          </text>
        </g>
      ) : null}
      {fcEnd ? (
        <text x={x(fcEnd.day) - 4} y={y(fcEnd.v) + 20} textAnchor="end" className="fill-primary text-[13px]">
          {fmt(r.total.forecast)}
          {r.total.forecastPct != null ? ` (${r.total.forecastPct}%)` : ""}
        </text>
      ) : null}
      {days.map((d) => (
        <text key={d} x={x(d)} y={H - 10} textAnchor="middle" className="fill-text-secondary text-[12px]">
          {d}
        </text>
      ))}
    </svg>
  );
}

function PlanTable({ r, fmt, onOpenBranch }: { r: PlanFactView; fmt: (v: string) => string; onOpenBranch: (id: number) => void }) {
  const t = useTranslations("director");
  const withPlan = r.by === "BRANCH" || r.by === "OPERATOR";
  const name = (row: PlanFactRow) =>
    row.key == null ? t(`plan.table.none.${r.by}`) : `${row.name ?? "—"}${row.code && r.by === "BRANCH" ? ` (${row.code})` : ""}`;
  const maxFact = r.rows.reduce((m, x) => (toCents(x.fact) > toCents(m) ? x.fact : m), "0.00");
  const th = "px-4 py-2.5 text-caption font-medium text-text-secondary";
  return (
    <div className="overflow-x-auto">
      <table className="w-full min-w-[860px] text-body">
        <thead className="border-y border-border bg-table-header">
          <tr>
            <th className={cn(th, "pl-5 text-left")}>{t(`plan.table.name.${r.by}`)}</th>
            {withPlan ? <th className={cn(th, "text-right")}>{t("plan.table.plan")}</th> : null}
            <th className={cn(th, "text-right")}>{t("plan.table.fact")}</th>
            <th className={cn(th, "text-left")}>{t("plan.table.progress")}</th>
            <th className={cn(th, "text-right")}>{t("plan.table.forecast")}</th>
            {withPlan ? (
              <th className={cn(th, "text-right")}>{t("plan.table.needed")}</th>
            ) : (
              <>
                <th className={cn(th, "text-right")}>{t("plan.table.prev")}</th>
                <th className={cn(th, "text-right")}>{t("plan.table.change")}</th>
              </>
            )}
            {withPlan ? <th className={cn(th, "pr-5 text-left")}>{t("plan.table.status")}</th> : null}
          </tr>
        </thead>
        <tbody>
          {r.rows.map((row) => {
            const tone = statusTone(row.status);
            const clickable = r.by === "BRANCH" && row.key != null;
            const ch = changePct(row.fact, row.prevToDate);
            const bar = row.plan ? Math.min(1, widthOf(row.fact, row.plan)) : widthOf(row.fact, maxFact);
            return (
              <tr
                key={row.key ?? "none"}
                className={cn(
                  "border-b border-border last:border-b-0",
                  row.status === "BEHIND" && "bg-danger-bg",
                  clickable && "cursor-pointer hover:bg-table-header",
                )}
                onClick={clickable ? () => onOpenBranch(row.key as number) : undefined}
              >
                <td className={cn("py-3 pr-4 pl-5", row.status === "BEHIND" && "font-semibold")}>
                  {clickable ? (
                    <button
                      type="button"
                      className="text-left hover:underline"
                      aria-label={t("plan.table.open", { name: name(row) })}
                      onClick={(e) => {
                        e.stopPropagation();
                        onOpenBranch(row.key as number);
                      }}
                    >
                      {name(row)}
                    </button>
                  ) : (
                    name(row)
                  )}
                </td>
                {withPlan ? <td className="px-4 py-3 text-right font-mono tabular-nums">{row.plan ? fmt(row.plan) : "—"}</td> : null}
                <td className="px-4 py-3 text-right font-mono tabular-nums">{fmt(row.fact)}</td>
                <td className="px-4 py-3">
                  <div className="h-2 w-44 overflow-hidden rounded-full bg-border" aria-hidden>
                    <div className={cn("h-full rounded-full", TONE_BAR[tone])} style={{ width: `${bar * 100}%` }} />
                  </div>
                </td>
                <td className="px-4 py-3 text-right font-mono whitespace-nowrap tabular-nums">
                  {fmt(row.forecast)}
                  {row.forecastPct != null ? ` · ${row.forecastPct}%` : ""}
                </td>
                {withPlan ? (
                  <td className="px-4 py-3 text-right font-mono tabular-nums">{row.neededPerDay ? fmt(row.neededPerDay) : "—"}</td>
                ) : (
                  <>
                    <td className="px-4 py-3 text-right font-mono tabular-nums">{fmt(row.prevToDate)}</td>
                    <td
                      className={cn(
                        "px-4 py-3 text-right tabular-nums",
                        ch == null ? "text-text-secondary" : ch < 0 ? "text-danger" : "text-success",
                      )}
                    >
                      {ch == null ? "—" : `${ch > 0 ? "+" : ch < 0 ? "−" : ""}${Math.abs(ch)}%`}
                    </td>
                  </>
                )}
                {withPlan ? (
                  <td className="py-3 pr-5 pl-4">
                    <StatusText status={row.status} behind={row.behindOperators} />
                  </td>
                ) : null}
              </tr>
            );
          })}
        </tbody>
      </table>
    </div>
  );
}
