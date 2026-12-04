"use client";

import { useQuery } from "@tanstack/react-query";
import { ArrowDown, ArrowUp, ChevronRight, TriangleAlert } from "lucide-react";
import Link from "next/link";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Spinner } from "@/components/ui/spinner";
import { ErrorState, ForbiddenState } from "@/components/ui/system-states";
import { can } from "@/features/auth/can";
import { useMe } from "@/features/auth/session";
import { toCents } from "@/features/home/director-view";
import { useBranchList } from "@/features/organization/api";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { cn } from "@/lib/cn";
import { useBranchStore } from "@/lib/stores/branch";
import { Kpi } from "./debt-collection";
import { formatScaled, isNegative, type PnlUnit, pickUnit } from "./pnl";

type CashFlowView = components["schemas"]["CashFlowView"];
type CfEvent = components["schemas"]["CfEvent"];
type CfPoint = components["schemas"]["CfPoint"];

const WINDOWS = [30, 60, 90] as const;
type Window = (typeof WINDOWS)[number];

/** "2026-12-24" → "24.12". */
function dayMonth(iso: string): string {
  return `${iso.slice(8, 10)}.${iso.slice(5, 7)}`;
}

/** DH3 · R2 Pul oqimi prognozi (dizayn `design/direktor-hisobotlari/Pul-oqimi.html`). */
export function CashFlowPage() {
  const t = useTranslations("director");
  const me = useMe();
  const allowed =
    (can(me.data, "reports.all") || can(me.data, "reports.view")) &&
    can(me.data, "cdebt.view") &&
    can(me.data, "sdebt.view") &&
    can(me.data, "cash.view");
  const selectedBranch = useBranchStore((s) => s.branchId);
  const branchId = me.data?.allBranches ? (selectedBranch ?? null) : (me.data?.branchId ?? null);
  const branches = useBranchList();
  const [days, setDays] = useState<Window>(30);
  const report = useQuery({
    queryKey: ["reports", "director", "cash-flow", branchId, days],
    queryFn: () => unwrap(api.GET("/api/reports/director/cash-flow", { params: { query: { branchId: branchId ?? undefined, days } } })),
    enabled: allowed,
  });

  if (me.data && !allowed) return <ForbiddenState description={t("cash.forbidden")} />;
  const r = report.data;
  const branchLabel = branchId == null ? t("allBranches") : (branches.data?.find((b) => b.id === branchId)?.name ?? t("branch"));

  return (
    <div className="mx-auto max-w-[1280px]">
      <nav aria-label={t("crumbs")} className="mb-1 flex items-center gap-1 text-caption text-text-secondary print:hidden">
        <Link href="/reports/director" className="text-link hover:underline">
          {t("title")}
        </Link>
        <ChevronRight size={14} strokeWidth={1.5} aria-hidden />
        <span aria-current="page">R2</span>
      </nav>
      <div className="mb-4 flex flex-wrap items-end justify-between gap-4">
        <div>
          <h1 className="text-page-title">{t("cash.title")}</h1>
          <p className="mt-1 text-body text-text-secondary">{t("cash.subtitle")}</p>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          <div role="group" aria-label={t("cash.title")} className="flex gap-2 print:hidden">
            {WINDOWS.map((w) => (
              <button
                key={w}
                type="button"
                aria-pressed={days === w}
                onClick={() => setDays(w)}
                className={cn(
                  "h-10 rounded-control border px-4 text-body",
                  days === w ? "border-primary bg-primary-soft font-medium text-primary-button" : "border-border bg-surface",
                )}
              >
                {t("cash.window", { n: w })}
              </button>
            ))}
          </div>
          <span className="inline-flex h-10 items-center rounded-control border border-border bg-surface px-3 text-body">
            {branchLabel}
          </span>
        </div>
      </div>
      {report.error ? (
        <ErrorState onRetry={() => report.refetch()} />
      ) : !r ? (
        <div className="flex justify-center py-16">
          <Spinner />
        </div>
      ) : (
        <CashBody r={r} />
      )}
    </div>
  );
}

function CashBody({ r }: { r: CashFlowView }) {
  const t = useTranslations("director");
  const unit: PnlUnit = pickUnit([r.money, r.inflow, r.outflow, r.lowest]);
  const fmt = (v: string) => formatScaled(v, unit);
  const u = t(`unit.${unit}`);
  const s = r.shortfall;
  const signed = (v: string) => (isNegative(v) ? fmt(v) : `+${fmt(v)}`);

  return (
    <>
      {s ? (
        <section
          className="mb-4 flex flex-wrap items-center justify-between gap-4 rounded-card border border-danger/40 bg-danger-bg p-4"
          role="alert"
        >
          <div className="flex gap-3">
            <TriangleAlert size={24} strokeWidth={1.5} className="mt-0.5 shrink-0 text-danger" aria-hidden />
            <div className="text-body">
              <p>
                <strong className="text-danger">{t("cash.alert.title", { date: dayMonth(s.date), amount: fmt(s.amount), unit: u })}</strong>{" "}
                {s.causeName && s.causeAmount
                  ? t("cash.alert.cause", { name: s.causeName, pay: fmt(s.causeAmount), inflow: fmt(s.inflowUntil), unit: u })
                  : t("cash.alert.causeNoName", { inflow: fmt(s.inflowUntil), unit: u })}
              </p>
              <p className="mt-1">
                {t("cash.alert.fixes")}{" "}
                {[
                  s.recoverDate ? t("cash.alert.postpone", { date: dayMonth(s.recoverDate) }) : t("cash.alert.postponeAny"),
                  ...(s.collectName && s.collectAmount
                    ? [t("cash.alert.collect", { name: s.collectName, amount: fmt(s.collectAmount), unit: u })]
                    : []),
                ].join(" · ")}
              </p>
            </div>
          </div>
          <Link
            href="/debts/suppliers"
            className="inline-flex h-10 shrink-0 items-center rounded-control bg-primary-button px-4 text-body font-medium text-white hover:bg-primary-button-hover print:hidden"
          >
            {t("cash.schedule")}
          </Link>
        </section>
      ) : (
        <p className="mb-4 rounded-card border border-border bg-success-bg px-4 py-3 text-body text-success">
          {t("cash.ok", { n: r.days })}
        </p>
      )}

      <section className="mb-4 grid gap-4 sm:grid-cols-2 xl:grid-cols-4" aria-label={t("cash.kpis")}>
        <Kpi label={t("cash.kpi.now")} value={`${fmt(r.money)} ${u}`}>
          {t("cash.kpi.nowHint", { cash: fmt(r.cash), bank: fmt(r.bank), terminal: fmt(r.terminal) })}
        </Kpi>
        <Kpi label={t("cash.kpi.in", { n: r.days })} value={`+${fmt(r.inflow)} ${u}`} tone="success">
          {t("cash.kpi.inHint")}
        </Kpi>
        <Kpi label={t("cash.kpi.out", { n: r.days })} value={`−${fmt(r.outflow)} ${u}`} tone="danger-text">
          {t("cash.kpi.outHint", { sup: fmt(r.outSuppliers), salary: fmt(r.outSalary), other: fmt(r.outOther) })}
        </Kpi>
        <Kpi label={t("cash.kpi.end", { n: r.days })} value={`${fmt(r.endMid)} ${u}`}>
          <span className={cn(isNegative(r.lowest) && "text-danger")}>
            {t("cash.kpi.lowest", { date: dayMonth(r.lowestDate), amount: `${fmt(r.lowest)} ${u}` })}
          </span>
        </Kpi>
      </section>

      <section className="mb-4 rounded-card border border-border bg-surface p-5" aria-labelledby="cash-chart">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <h2 id="cash-chart" className="text-section-title">
            {t("cash.chart.title", { unit: t(`unitLong.${unit}`) })}
          </h2>
          <div className="flex flex-wrap items-center gap-4 text-caption text-text-secondary">
            <span className="flex items-center gap-1.5">
              <span className="h-0.5 w-4 bg-primary" aria-hidden />
              {t("cash.chart.expected")}
            </span>
            <span className="flex items-center gap-1.5">
              <span className="h-2.5 w-4 bg-primary-soft" aria-hidden />
              {t("cash.chart.range")}
            </span>
            <span className="flex items-center gap-1.5">
              <span className="w-4 border-t border-dashed border-danger" aria-hidden />
              {t("cash.chart.zero")}
            </span>
          </div>
        </div>
        <Chart points={r.points} lowestDate={r.lowestDate} fmt={fmt} u={u} />
      </section>

      <section className="rounded-card border border-border bg-surface" aria-labelledby="cash-table">
        <div className="border-b border-border p-5">
          <h2 id="cash-table" className="text-section-title">
            {t("cash.table.title")}
          </h2>
          <p className="mt-1 text-body text-text-secondary">
            {r.events.some((e) => toCents(e.amount.replace("-", "")) >= toCents(r.bigFrom))
              ? t("cash.table.hint", { amount: fmt(r.bigFrom), unit: u })
              : t("cash.table.hintTop")}
          </p>
        </div>
        <div className="overflow-x-auto">
          <table className="w-full min-w-[900px] text-body">
            <thead className="bg-table-header text-left text-text-secondary">
              <tr>
                <th className="px-5 py-3 font-medium">{t("cash.table.date")}</th>
                <th className="px-3 py-3 font-medium">{t("cash.table.what")}</th>
                <th className="px-3 py-3 font-medium">{t("cash.table.who")}</th>
                <th className="px-3 py-3 font-medium">{t("cash.table.sure")}</th>
                <th className="px-3 py-3 text-right font-medium">{t("cash.table.amount")}</th>
                <th className="px-5 py-3 text-right font-medium">{t("cash.table.left")}</th>
              </tr>
            </thead>
            <tbody>
              <tr className="border-t border-border bg-background/60">
                <td className="px-5 py-3 font-medium">{t("cash.table.today", { date: dayMonth(r.today) })}</td>
                <td className="px-3 py-3 text-text-secondary" colSpan={4}>
                  {t("cash.table.nowMoney")}
                </td>
                <td className="px-5 py-3 text-right font-semibold tabular-nums">
                  {fmt(r.money)} {u}
                </td>
              </tr>
              {r.events.length === 0 ? (
                <tr className="border-t border-border">
                  <td colSpan={6} className="px-5 py-6 text-center text-text-secondary">
                    {t("cash.table.empty")}
                  </td>
                </tr>
              ) : (
                r.events.map((e, i) => <EventRow key={i} e={e} fmt={fmt} signed={signed} u={u} />)
              )}
            </tbody>
          </table>
        </div>
        <p className="border-t border-border px-5 py-3 text-caption text-text-secondary">{t("cash.table.note")}</p>
      </section>
    </>
  );
}

function EventRow({ e, fmt, signed, u }: { e: CfEvent; fmt: (v: string) => string; signed: (v: string) => string; u: string }) {
  const t = useTranslations("director");
  const out = isNegative(e.amount);
  const short = isNegative(e.balanceAfter);
  const who =
    e.kind === "SALARY"
      ? t("cash.table.salary", { n: e.docs })
      : e.kind === "PAY_SUPPLIER"
        ? t("cash.table.supplier", { name: e.name ?? "—" })
        : e.docs > 1
          ? t("cash.table.customerDocs", { name: e.name ?? "—", n: e.docs })
          : (e.name ?? "—");
  const sure =
    e.certainty === "DOUBTFUL" && e.silentDays != null && e.silentDays > 0
      ? t("cash.sure.DOUBTFUL_DAYS", { n: e.silentDays })
      : t(`cash.sure.${e.certainty}`);
  const dot =
    e.certainty === "LIKELY" ? "bg-success" : e.certainty === "MAYBE" ? "bg-warning" : e.certainty === "DOUBTFUL" ? "bg-danger" : null;
  return (
    <tr className={cn("border-t border-border", short && "bg-danger-bg")}>
      <td className={cn("px-5 py-3 tabular-nums", short && "font-semibold")}>
        {dayMonth(e.date)}
        {e.overdue ? <span className="text-text-secondary">*</span> : null}
      </td>
      <td className={cn("px-3 py-3 font-medium", out ? "text-danger" : "text-success")}>
        <span className="inline-flex items-center gap-1">
          {out ? <ArrowUp size={16} strokeWidth={1.5} aria-hidden /> : <ArrowDown size={16} strokeWidth={1.5} aria-hidden />}
          {out ? t("cash.table.pay") : t("cash.table.receive")}
        </span>
      </td>
      <td className="px-3 py-3">{who}</td>
      <td className="px-3 py-3">
        <span className="inline-flex items-center gap-2">
          {dot ? <span className={cn("size-2.5 rounded-full", dot)} aria-hidden /> : null}
          {sure}
        </span>
      </td>
      <td className={cn("px-3 py-3 text-right font-medium tabular-nums", out ? "text-danger" : "text-success")}>
        {signed(e.amount)} {u}
      </td>
      <td className={cn("px-5 py-3 text-right tabular-nums", short && "font-semibold text-danger")}>
        {fmt(e.balanceAfter)} {u}
        {short ? (
          <span className="flex items-center justify-end gap-1 text-caption font-medium">
            <TriangleAlert size={12} strokeWidth={1.5} aria-hidden />
            {t("cash.table.short")}
          </span>
        ) : null}
      </td>
    </tr>
  );
}

/** Faqat chizish uchun: tiyindan son (pul hisobiga ishlatilmaydi). */
function plot(v: string): number {
  return Number(toCents(v)) / 100;
}

function Chart({ points, lowestDate, fmt, u }: { points: CfPoint[]; lowestDate: string; fmt: (v: string) => string; u: string }) {
  const t = useTranslations("director");
  if (points.length < 2) return null;
  const W = 1000;
  const H = 300;
  const L = 64;
  const R = 16;
  const T = 16;
  const B = 40;
  const lows = points.map((p) => plot(p.low));
  const highs = points.map((p) => plot(p.high));
  let min = Math.min(0, ...lows);
  let max = Math.max(0, ...highs);
  if (max === min) max = min + 1;
  const pad = (max - min) * 0.08;
  min -= pad;
  max += pad;
  const x = (i: number) => L + (i * (W - L - R)) / (points.length - 1);
  const y = (v: number) => T + ((max - v) * (H - T - B)) / (max - min);
  const line = points.map((p, i) => `${i ? "L" : "M"}${x(i).toFixed(1)},${y(plot(p.mid)).toFixed(1)}`).join(" ");
  const band =
    points.map((p, i) => `${i ? "L" : "M"}${x(i).toFixed(1)},${y(plot(p.high)).toFixed(1)}`).join(" ") +
    " " +
    [...points]
      .reverse()
      .map((p, i) => `L${x(points.length - 1 - i).toFixed(1)},${y(plot(p.low)).toFixed(1)}`)
      .join(" ") +
    " Z";
  const ticks = [0, 1, 2, 3, 4].map((k) => min + pad + ((max - pad - (min + pad)) * k) / 4);
  const step = Math.max(1, Math.round((points.length - 1) / 5));
  const li = points.findIndex((p) => p.date === lowestDate);
  const lp = li >= 0 ? points[li] : null;
  const scaleLabel = (v: number) => fmt((Math.round(v * 100) / 100).toFixed(2));
  return (
    <svg
      viewBox={`0 0 ${W} ${H}`}
      className="mt-4 h-auto w-full"
      role="img"
      aria-label={t("cash.chart.aria", {
        from: dayMonth(points[0].date),
        to: dayMonth(points[points.length - 1].date),
        date: dayMonth(lowestDate),
        amount: lp ? `${fmt(lp.mid)} ${u}` : "—",
      })}
    >
      {ticks.map((v, k) => (
        <g key={k}>
          <line x1={L} x2={W - R} y1={y(v)} y2={y(v)} className="stroke-border" strokeWidth={1} />
          <text x={L - 8} y={y(v) + 4} textAnchor="end" className="fill-text-secondary text-[12px]">
            {scaleLabel(v)}
          </text>
        </g>
      ))}
      <line x1={L} x2={W - R} y1={y(0)} y2={y(0)} className="stroke-danger" strokeWidth={1} strokeDasharray="6 4" />
      <path d={band} className="fill-primary-soft" />
      <path d={line} fill="none" className="stroke-primary" strokeWidth={2.5} strokeLinejoin="round" />
      {points.map((p, i) =>
        i % step === 0 ? (
          <text key={p.date} x={x(i)} y={H - 12} textAnchor="middle" className="fill-text-secondary text-[12px]">
            {dayMonth(p.date)}
          </text>
        ) : null,
      )}
      {lp ? (
        <g>
          <circle cx={x(li)} cy={y(plot(lp.mid))} r={6} className={isNegative(lp.mid) ? "fill-danger" : "fill-primary"} />
          <text
            x={x(li)}
            y={y(plot(lp.mid)) + (y(plot(lp.mid)) > H - B - 24 ? -12 : 22)}
            textAnchor="middle"
            className={cn("text-[13px] font-semibold", isNegative(lp.mid) ? "fill-danger" : "fill-text-primary")}
          >
            {dayMonth(lp.date)} · {fmt(lp.mid)} {u}
          </text>
        </g>
      ) : null}
    </svg>
  );
}
