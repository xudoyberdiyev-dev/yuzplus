"use client";

import { useQuery } from "@tanstack/react-query";
import { ArrowRight, ChartLine, Printer, TrendingDown, TrendingUp, TriangleAlert, type LucideIcon } from "lucide-react";
import Link from "next/link";
import { useTranslations } from "next-intl";
import type { ReactNode } from "react";
import { Spinner } from "@/components/ui/spinner";
import { ForbiddenState } from "@/components/ui/system-states";
import { can } from "@/features/auth/can";
import { useMe } from "@/features/auth/session";
import { toCents } from "@/features/home/director-view";
import { useBranchList } from "@/features/organization/api";
import { api, unwrap } from "@/lib/api/client";
import { cn } from "@/lib/cn";
import { useBranchStore } from "@/lib/stores/branch";
import { AGING_KEYS, pctOf, widthOf } from "./debt";
import { agingMax, attentionKinds, type CashFlowView, daysBetween, dayMonth, prevToDate, sparkPath, topRisk, worstRow } from "./main";
import { changePct, type PlanFactView } from "./plan";
import { currentMonth, formatDecimal, formatScaled, isNegative, type PnlUnit, pickUnit, previousMonth, type ProfitLossView } from "./pnl";

type Tone = "danger" | "warning" | "success" | "muted";
const TONE_TEXT: Record<Tone, string> = {
  danger: "text-danger",
  warning: "text-warning",
  success: "text-success",
  muted: "text-text-secondary",
};
const TONE_BADGE: Record<Tone, string> = {
  danger: "bg-danger-bg text-danger",
  warning: "bg-warning-bg text-warning",
  success: "bg-success-bg text-success",
  muted: "bg-table-header text-text-secondary",
};
const TONE_DOT: Record<Tone, string> = { danger: "bg-danger", warning: "bg-warning", success: "bg-success", muted: "bg-text-secondary" };

/** DH6 · Direktor analitikasi bosh sahifasi (dizayn `design/direktor-hisobotlari/Main.html`): R1–R5 qisqa koʻrsatkichlari va ogohlantirishlar. */
export function DirectorMainPage() {
  const t = useTranslations("director");
  const me = useMe();
  const allowed = can(me.data, "reports.all") || can(me.data, "reports.view");
  const canCost = allowed && can(me.data, "prices.cost");
  const canDebt = allowed && can(me.data, "cdebt.view");
  const canCash = canDebt && can(me.data, "sdebt.view") && can(me.data, "cash.view");
  const selectedBranch = useBranchStore((s) => s.branchId);
  const branchId = me.data?.allBranches ? (selectedBranch ?? null) : (me.data?.branchId ?? null);
  const b = branchId ?? undefined;
  const by = branchId == null ? "BRANCH" : "OPERATOR";
  const branches = useBranchList();

  const pnl = useQuery({
    queryKey: ["reports", "director", "profit-loss", branchId, 6],
    queryFn: () => unwrap(api.GET("/api/reports/director/profit-loss", { params: { query: { branchId: b, months: 6 } } })),
    enabled: canCost,
  });
  const cash = useQuery({
    queryKey: ["reports", "director", "cash-flow", branchId, 30],
    queryFn: () => unwrap(api.GET("/api/reports/director/cash-flow", { params: { query: { branchId: b, days: 30 } } })),
    enabled: canCash,
  });
  const plan = useQuery({
    queryKey: ["reports", "director", "plan-fact", branchId, by],
    queryFn: () => unwrap(api.GET("/api/reports/director/plan-fact", { params: { query: { branchId: b, by } } })),
    enabled: allowed,
  });
  const debt = useQuery({
    queryKey: ["reports", "director", "debt-collection", branchId],
    queryFn: () => unwrap(api.GET("/api/reports/director/debt-collection", { params: { query: { branchId: b } } })),
    enabled: canDebt,
  });
  const stock = useQuery({
    queryKey: ["reports", "director", "stock-health", branchId],
    queryFn: () => unwrap(api.GET("/api/reports/director/stock-health", { params: { query: { branchId: b } } })),
    enabled: canCost,
  });
  const summary = useQuery({
    queryKey: ["reports", "director", "summary", branchId],
    queryFn: () => unwrap(api.GET("/api/reports/director/summary", { params: { query: { branchId: b } } })),
    enabled: canDebt,
  });

  if (me.data && !allowed) return <ForbiddenState description={t("main.forbidden")} />;

  const p = plan.data;
  const branchLabel = branchId == null ? t("allBranches") : (branches.data?.find((x) => x.id === branchId)?.name ?? t("branch"));
  const monthNo = p ? Number(p.month.slice(5, 7)) : null;
  const month = monthNo ? t(`months.m${monthNo}` as "months.m1") : "";
  const amounts = [
    p?.total.fact,
    pnl.data && currentMonth(pnl.data.months)?.sales,
    cash.data?.money,
    debt.data?.debt,
    stock.data?.value,
    summary.data?.collected,
  ].filter((v): v is string => v != null);
  const unit: PnlUnit = pickUnit(amounts);
  const fmt = (v: string) => formatScaled(v, unit);
  const u = t(`unit.${unit}`);
  const money = (v: string) => `${fmt(v)} ${u}`;

  return (
    <div className="mx-auto max-w-[1280px]">
      <div className="mb-4">
        <h1 className="text-page-title">{t("title")}</h1>
        <p className="mt-1 text-body text-text-secondary">
          {p
            ? p.elapsed < p.days
              ? t("main.subtitle", { month, year: p.month.slice(0, 4), day: p.elapsed, next: p.elapsed + 1, days: p.days })
              : t("main.subtitleDone", { month, year: p.month.slice(0, 4), days: p.days })
            : " "}
        </p>
      </div>
      <div className="mb-4 flex flex-wrap items-center gap-2 print:hidden">
        <span className="inline-flex h-10 items-center rounded-control border border-border bg-surface px-4 text-body">
          {t("main.period", { month, year: p?.month.slice(0, 4) ?? "" })}
        </span>
        <span className="inline-flex h-10 items-center rounded-control border border-border bg-surface px-4 text-body">{branchLabel}</span>
        <span className="inline-flex h-10 items-center rounded-control border border-border bg-surface px-4 text-body">
          {t("main.compare")}
        </span>
        <button
          type="button"
          onClick={() => window.print()}
          className="inline-flex h-10 items-center gap-2 rounded-control bg-primary-button px-4 text-body font-medium text-white hover:bg-primary-button-hover"
        >
          <Printer size={16} strokeWidth={1.5} aria-hidden />
          {t("main.print")}
        </button>
      </div>

      <section className="mb-4 grid gap-3 sm:grid-cols-2 lg:grid-cols-3 2xl:grid-cols-6" aria-label={t("main.kpis")}>
        <SalesCard p={p} loading={plan.isLoading} money={money} />
        {canCost ? <GrossCard pnl={pnl.data} money={money} /> : null}
        {canDebt ? (
          <Card label={t("main.kpi.collected")} value={summary.data ? money(summary.data.collected) : null}>
            {summary.data && p && toCents(p.total.fact) > 0n ? (
              <Line tone="success">{t("main.kpi.collectedPct", { pct: pctOf(summary.data.collected, p.total.fact) })}</Line>
            ) : null}
            {debt.data ? <Line label={t("main.kpi.expected30")}>{money(debt.data.expected30.mid)}</Line> : null}
          </Card>
        ) : null}
        {canCash ? <CashCard c={cash.data} money={money} /> : null}
        {canDebt ? (
          <Card label={t("main.kpi.debt")} value={debt.data ? money(debt.data.debt) : null}>
            {debt.data ? (
              <>
                <Line tone={/[1-9]/.test(debt.data.overdue) ? "danger" : "muted"}>
                  {t("main.kpi.overdue", { amount: money(debt.data.overdue), pct: formatDecimal(debt.data.overduePct) })}
                </Line>
                {debt.data.dso != null ? <Line label={t("main.kpi.dso")}>{t("main.days", { n: debt.data.dso })}</Line> : null}
              </>
            ) : null}
          </Card>
        ) : null}
        {canCost ? (
          <Card label={t("main.kpi.stock")} value={stock.data ? money(stock.data.value) : null}>
            {stock.data ? (
              <>
                {stock.data.turnoverDays != null ? (
                  <Line tone="warning">{t("main.kpi.turnover", { n: stock.data.turnoverDays })}</Line>
                ) : null}
                <Line label={t("main.kpi.atRisk")} tone={/[1-9]/.test(stock.data.atRiskValue) ? "danger" : undefined}>
                  {money(stock.data.atRiskValue)}
                </Line>
              </>
            ) : null}
          </Card>
        ) : null}
      </section>

      <Insights p={p} pnl={pnl.data} c={cash.data} money={money} />

      <div className="mt-6 mb-3 flex items-center justify-between gap-4">
        <h2 className="text-section-title">{t("main.reports")}</h2>
        <Link href="/reports" className="inline-flex items-center gap-1 text-body text-link hover:underline">
          {t("main.allReports")}
          <ArrowRight size={16} strokeWidth={1.5} aria-hidden />
        </Link>
      </div>
      <section className="grid gap-4 md:grid-cols-2 xl:grid-cols-3" aria-label={t("main.reports")}>
        {canCost ? <PnlTile pnl={pnl.data} money={money} /> : null}
        {canCash ? <CashTile c={cash.data} money={money} /> : null}
        <PlanTile p={p} money={money} u={u} fmt={fmt} />
        {canDebt && debt.data ? (
          <Tile
            code="R4"
            href="/reports/director/debt-collection"
            title={t("main.r4.title")}
            hint={t("main.r4.hint")}
            badge={(() => {
              const n = debt.data.rows.filter((r) => r.level === "HIGH").length;
              return n > 0 ? { tone: "danger" as Tone, text: t("main.r4.badge", { n }) } : null;
            })()}
            label={t("main.r4.label")}
            value={money(debt.data.overdue)}
          >
            <div className="flex h-8 items-end gap-1" aria-hidden>
              {AGING_KEYS.map((k, i) => (
                <span
                  key={k}
                  className={cn("w-4", i < 2 ? "bg-primary" : i === 2 ? "bg-warning" : "bg-danger")}
                  style={{ height: `${Math.max(8, Math.round(widthOf(debt.data.aging[k], agingMax(debt.data)) * 100))}%` }}
                />
              ))}
            </div>
          </Tile>
        ) : null}
        {canCost && stock.data ? (
          <Tile
            code="R5"
            href="/reports/director/stock-health"
            title={t("main.r5.title")}
            hint={t("main.r5.hint")}
            badge={
              /[1-9]/.test(stock.data.deadValue)
                ? { tone: "warning", text: t("main.r5.badge", { amount: money(stock.data.deadValue) }) }
                : null
            }
            label={t("main.r5.label")}
            value={money(stock.data.atRiskValue)}
            valueTone={/[1-9]/.test(stock.data.atRiskValue) ? "danger" : undefined}
          >
            <div className="flex h-2.5 w-28 overflow-hidden rounded-full bg-table-header" aria-hidden>
              <span
                className="bg-primary"
                style={{ width: `${Math.round((1 - widthOf(stock.data.deadValue, stock.data.value)) * 100)}%` }}
              />
              <span className="bg-warning" style={{ width: `${Math.round(widthOf(stock.data.deadValue, stock.data.value) * 100)}%` }} />
              <span className="bg-danger" style={{ width: `${Math.round(widthOf(stock.data.atRiskValue, stock.data.value) * 100)}%` }} />
            </div>
          </Tile>
        ) : null}
        <div className="rounded-card border border-dashed border-border bg-surface p-5">
          <div className="flex items-center justify-between gap-2 text-caption text-text-secondary">
            <span>R6 · R7</span>
            <span className={cn("rounded-full px-2 py-0.5", TONE_BADGE.muted)}>{t("main.r6.badge")}</span>
          </div>
          <h3 className="mt-2 text-section-title">{t("main.r6.title")}</h3>
          <p className="mt-1 text-body text-text-secondary">{t("main.r6.hint")}</p>
        </div>
      </section>

      <AttentionList p={p} c={cash.data} debt={debt.data} stock={stock.data} money={money} />
    </div>
  );
}

function Card({ label, value, tone, children }: { label: string; value: string | null; tone?: "danger"; children?: ReactNode }) {
  return (
    <div className={cn("rounded-card border bg-surface p-4", tone === "danger" ? "border-danger/40 bg-danger-bg" : "border-border")}>
      <div className={cn("text-body", tone === "danger" ? "text-danger" : "text-text-secondary")}>{label}</div>
      {value == null ? (
        <div className="py-2">
          <Spinner />
        </div>
      ) : (
        <div className={cn("mt-1 text-[28px] leading-9 font-semibold tabular-nums", tone === "danger" && "text-danger")}>{value}</div>
      )}
      <div className="mt-1 space-y-0.5 text-caption">{children}</div>
    </div>
  );
}

function Line({ tone, label, icon: Icon, children }: { tone?: Tone; label?: string; icon?: LucideIcon; children: ReactNode }) {
  if (label) {
    return (
      <div className="text-text-secondary">
        {label}: <strong className={cn("font-semibold", tone ? TONE_TEXT[tone] : "text-text-primary")}>{children}</strong>
      </div>
    );
  }
  return (
    <div className={cn("flex items-start gap-1", TONE_TEXT[tone ?? "muted"])}>
      {Icon ? <Icon size={14} strokeWidth={1.5} className="mt-0.5 shrink-0" aria-hidden /> : null}
      <span>{children}</span>
    </div>
  );
}

function SalesCard({ p, loading, money }: { p: PlanFactView | undefined; loading: boolean; money: (v: string) => string }) {
  const t = useTranslations("director");
  if (!p && !loading) return null;
  const prev = p ? prevToDate(p) : null;
  const ch = p && prev ? changePct(p.total.fact, prev) : null;
  return (
    <Card label={t("main.kpi.sales")} value={p ? money(p.total.fact) : null}>
      {ch != null ? (
        <Line tone={ch >= 0 ? "success" : "danger"} icon={ch >= 0 ? TrendingUp : TrendingDown}>
          {t("main.kpi.vsPrev", { pct: Math.abs(ch) })}
        </Line>
      ) : null}
      {p && p.elapsed < p.days ? (
        <Line label={t("main.kpi.forecast")}>{`${money(p.total.forecastLow)}–${money(p.total.forecastHigh)}`.replace(/ \S+–/, "–")}</Line>
      ) : null}
    </Card>
  );
}

function GrossCard({ pnl, money }: { pnl: ProfitLossView | undefined; money: (v: string) => string }) {
  const t = useTranslations("director");
  const cur = pnl ? currentMonth(pnl.months) : null;
  const prev = pnl ? previousMonth(pnl.months) : null;
  const down = cur?.grossPer100 != null && prev?.grossPer100 != null && Number(cur.grossPer100) < Number(prev.grossPer100);
  return (
    <Card label={t("main.kpi.gross")} value={pnl ? money(cur?.gross ?? "0") : null}>
      {cur?.grossPer100 != null ? (
        <Line tone={down ? "warning" : "success"} icon={down ? TrendingDown : TrendingUp}>
          {prev?.grossPer100 != null
            ? t("main.kpi.per100Vs", {
                v: formatDecimal(cur.grossPer100),
                month: t(`months.m${Number(prev.month.slice(5, 7))}` as "months.m1"),
                prev: formatDecimal(prev.grossPer100),
              })
            : t("main.kpi.per100", { v: formatDecimal(cur.grossPer100) })}
        </Line>
      ) : null}
      {pnl?.forecast ? (
        <Line label={t("main.kpi.forecast")}>
          {`${money(pnl.forecast.gross.low)}–${money(pnl.forecast.gross.high)}`.replace(/ \S+–/, "–")}
        </Line>
      ) : null}
    </Card>
  );
}

function CashCard({ c, money }: { c: CashFlowView | undefined; money: (v: string) => string }) {
  const t = useTranslations("director");
  const s = c?.shortfall;
  return (
    <Card
      label={t("main.kpi.cash")}
      tone={s ? "danger" : undefined}
      value={c ? (s ? t("main.days", { n: daysBetween(c.today, s.date) }) : t("main.daysPlus", { n: c.days })) : null}
    >
      {s ? (
        <Line tone="danger" icon={TriangleAlert}>
          {t("main.kpi.short", { date: dayMonth(s.date), amount: money(s.amount) })}
        </Line>
      ) : c ? (
        <Line tone="success">{t("main.kpi.enough", { n: c.days })}</Line>
      ) : null}
      {c ? <Line label={t("main.kpi.money")}>{money(c.money)}</Line> : null}
    </Card>
  );
}

function Insights({
  p,
  pnl,
  c,
  money,
}: {
  p: PlanFactView | undefined;
  pnl: ProfitLossView | undefined;
  c: CashFlowView | undefined;
  money: (v: string) => string;
}) {
  const t = useTranslations("director");
  const b = (x: ReactNode) => <strong>{x}</strong>;
  const r = (x: ReactNode) => <strong className="text-danger">{x}</strong>;
  const items: ReactNode[] = [];
  if (p && p.total.status !== "NO_PLAN") {
    const w = worstRow(p);
    const fp = p.total.forecastPct ?? 0;
    const ahead = fp >= 100;
    items.push(
      <>
        {t.rich(ahead ? "main.insights.planAhead" : "main.insights.planBehind", { b, pct: Math.abs(100 - fp) })}
        {w ? t.rich("main.insights.planCause", { b, name: w.name ?? w.code ?? "", pct: 100 - (w.forecastPct ?? 0) }) : null}
        {". "}
        {p.elapsed < p.days ? t.rich("main.insights.planEnd", { b, pct: fp }) : null}
      </>,
    );
  }
  const cur = pnl ? currentMonth(pnl.months) : null;
  const prev = pnl ? previousMonth(pnl.months) : null;
  if (cur?.grossPer100 != null && prev?.grossPer100 != null && cur.grossPer100 !== prev.grossPer100) {
    const down = Number(cur.grossPer100) < Number(prev.grossPer100);
    items.push(
      t.rich(down ? "pnl.insights.marginDown" : "pnl.insights.marginUp", {
        b,
        from: formatDecimal(prev.grossPer100),
        to: formatDecimal(cur.grossPer100),
      }),
    );
  }
  const s = c?.shortfall;
  if (s) {
    items.push(
      s.causeName && s.causeAmount
        ? t.rich("main.insights.cash", {
            r,
            date: dayMonth(s.date),
            name: s.causeName,
            pay: money(s.causeAmount),
            inflow: money(s.inflowUntil),
          })
        : t.rich("main.insights.cashNoName", { r, date: dayMonth(s.date), inflow: money(s.inflowUntil) }),
    );
  }
  return (
    <section className="flex gap-4 rounded-card border border-border bg-surface p-5" aria-labelledby="dm-insights">
      <span className="flex size-12 shrink-0 items-center justify-center rounded-control bg-primary-soft text-link" aria-hidden>
        <ChartLine size={22} strokeWidth={1.5} />
      </span>
      <div className="min-w-0">
        <h2 id="dm-insights" className="text-section-title">
          {t("main.insights.title")}
        </h2>
        {items.length ? (
          <ul className="mt-2 list-disc space-y-1.5 pl-5 text-body">
            {items.map((x, i) => (
              <li key={i}>{x}</li>
            ))}
          </ul>
        ) : (
          <p className="mt-2 text-body text-text-secondary">{t("main.insights.none")}</p>
        )}
        <p className="mt-3 text-caption text-text-secondary">{t("main.insights.note")}</p>
      </div>
    </section>
  );
}

function Tile({
  code,
  href,
  title,
  hint,
  badge,
  label,
  value,
  valueTone,
  danger,
  children,
}: {
  code: string;
  href: string;
  title: string;
  hint: string;
  badge: { tone: Tone; text: string; icon?: LucideIcon } | null;
  label: string;
  value: string;
  valueTone?: Tone;
  danger?: boolean;
  children?: ReactNode;
}) {
  const BadgeIcon = badge?.icon;
  return (
    <Link
      href={href}
      className={cn(
        "block rounded-card border bg-surface p-5 hover:border-primary focus-visible:outline-2 focus-visible:outline-primary",
        danger ? "border-danger/40" : "border-border",
      )}
    >
      <div className="flex items-center justify-between gap-2 text-caption text-text-secondary">
        <span>{code}</span>
        {badge ? (
          <span className={cn("inline-flex items-center gap-1 rounded-full px-2 py-0.5", TONE_BADGE[badge.tone])}>
            {BadgeIcon ? <BadgeIcon size={14} strokeWidth={1.5} aria-hidden /> : null}
            {badge.text}
          </span>
        ) : null}
      </div>
      <h3 className="mt-2 text-section-title">{title}</h3>
      <p className="mt-1 text-body text-text-secondary">{hint}</p>
      <div className="mt-3 flex items-end justify-between gap-3">
        <div>
          <div className="text-caption text-text-secondary">{label}</div>
          <div className={cn("text-[24px] leading-8 font-semibold tabular-nums", valueTone && TONE_TEXT[valueTone])}>{value}</div>
        </div>
        {children}
      </div>
    </Link>
  );
}

function Spark({ values, dashedZero }: { values: string[]; dashedZero?: boolean }) {
  const d = sparkPath(values, 112, 36);
  if (!d) return null;
  return (
    <svg width="112" height="36" viewBox="0 0 112 36" aria-hidden className="shrink-0 text-primary">
      {dashedZero ? <line x1="0" x2="112" y1="30" y2="30" className="stroke-danger/40" strokeDasharray="3 3" /> : null}
      <path d={d} fill="none" stroke="currentColor" strokeWidth="1.5" />
    </svg>
  );
}

function PnlTile({ pnl, money }: { pnl: ProfitLossView | undefined; money: (v: string) => string }) {
  const t = useTranslations("director");
  if (!pnl) return null;
  const cur = currentMonth(pnl.months);
  const prev = previousMonth(pnl.months);
  const down = cur?.grossPer100 != null && prev?.grossPer100 != null && Number(cur.grossPer100) < Number(prev.grossPer100);
  const f = pnl.forecast;
  return (
    <Tile
      code="R1"
      href="/reports/director/profit-loss"
      title={t("main.r1.title")}
      hint={t("main.r1.hint")}
      badge={down ? { tone: "warning", text: t("main.r1.badge"), icon: TrendingDown } : null}
      label={f ? t("main.r1.label") : t("main.r1.labelNow")}
      value={f ? `${money(f.net.low)}–${money(f.net.high)}`.replace(/ \S+–/, "–") : money(cur?.net ?? "0")}
      valueTone={f && isNegative(f.net.mid) ? "danger" : undefined}
    >
      <Spark values={pnl.months.map((m) => m.net)} />
    </Tile>
  );
}

function CashTile({ c, money }: { c: CashFlowView | undefined; money: (v: string) => string }) {
  const t = useTranslations("director");
  if (!c) return null;
  const s = c.shortfall;
  return (
    <Tile
      code="R2"
      href="/reports/director/cash-flow"
      title={t("main.r2.title")}
      hint={t("main.r2.hint")}
      danger={!!s}
      badge={
        s
          ? { tone: "danger", text: t("main.r2.badge", { date: dayMonth(s.date) }), icon: TriangleAlert }
          : { tone: "success", text: t("main.r2.ok") }
      }
      label={t("main.r2.label")}
      value={money(c.lowest)}
      valueTone={isNegative(c.lowest) ? "danger" : undefined}
    >
      <Spark values={c.points.map((x) => x.mid)} dashedZero={!!s} />
    </Tile>
  );
}

function PlanTile({
  p,
  money,
  u,
  fmt,
}: {
  p: PlanFactView | undefined;
  money: (v: string) => string;
  u: string;
  fmt: (v: string) => string;
}) {
  const t = useTranslations("director");
  if (!p) return null;
  const noPlan = p.total.status === "NO_PLAN";
  const tone: Tone = p.total.status === "BEHIND" ? "warning" : p.total.status === "NEAR" ? "warning" : noPlan ? "muted" : "success";
  return (
    <Tile
      code="R3"
      href="/reports/director/plan-fact"
      title={t("main.r3.title")}
      hint={t("main.r3.hint")}
      badge={{
        tone,
        text: noPlan
          ? t("plan.status.NO_PLAN")
          : t("main.r3.badge", { status: t(`plan.status.${p.total.status}`), pct: p.total.forecastPct ?? 0 }),
      }}
      label={noPlan ? t("main.r3.labelFact") : t("main.r3.label")}
      value={noPlan ? money(p.total.fact) : t("main.r3.perDay", { v: fmt(p.total.neededPerDay ?? "0"), unit: u })}
    >
      {noPlan ? null : (
        <div className="relative h-2.5 w-28 rounded-full bg-table-header" aria-hidden>
          <span
            className="absolute inset-y-0 left-0 rounded-full bg-primary"
            style={{ width: `${Math.min(100, p.total.factPct ?? 0)}%` }}
          />
          <span className="absolute -top-1 -bottom-1 w-0.5 bg-text-primary" style={{ left: `${Math.min(100, p.total.timePct)}%` }} />
        </div>
      )}
    </Tile>
  );
}

function AttentionList({
  p,
  c,
  debt,
  stock,
  money,
}: {
  p: PlanFactView | undefined;
  c: CashFlowView | undefined;
  debt: Parameters<typeof attentionKinds>[0]["debt"];
  stock: Parameters<typeof attentionKinds>[0]["stock"];
  money: (v: string) => string;
}) {
  const t = useTranslations("director");
  const list = attentionKinds({ cash: c, debt, plan: p, stock });
  const rows = list.map((a) => {
    switch (a.kind) {
      case "CASH": {
        const s = c!.shortfall!;
        return {
          ...a,
          text:
            s.causeName && s.causeAmount
              ? t("main.attention.cash", { date: dayMonth(s.date), name: s.causeName, pay: money(s.causeAmount), amount: money(s.amount) })
              : t("main.attention.cashNoName", { date: dayMonth(s.date), amount: money(s.amount) }),
          href: "/reports/director/cash-flow",
          link: t("main.attention.openCash"),
        };
      }
      case "DEBT": {
        const r = topRisk(debt!)!;
        return {
          ...a,
          text: t("main.attention.debt", {
            name: r.name,
            days: r.maxOverdueDays,
            amount: money(r.overdue),
            advice: t(`debt.advice.${r.advice}`),
          }),
          href: "/reports/director/debt-collection",
          link: t("main.attention.openDebt"),
        };
      }
      case "PLAN": {
        const w = worstRow(p!)!;
        return {
          ...a,
          text: t("main.attention.plan", { name: w.name ?? w.code ?? "", pct: w.forecastPct ?? 0 }),
          href: "/reports/director/plan-fact",
          link: t("main.attention.openPlan"),
        };
      }
      case "STOCK":
        return {
          ...a,
          text: t("main.attention.stock", { n: stock!.atRiskBatches, amount: money(stock!.atRiskValue) }),
          href: "/reports/director/stock-health",
          link: t("main.attention.openStock"),
        };
    }
  });
  return (
    <section className="mt-6 rounded-card border border-border bg-surface" aria-labelledby="dm-attention">
      <h2 id="dm-attention" className="border-b border-border px-5 py-4 text-section-title">
        {t("main.attention.title")}
      </h2>
      {rows.length ? (
        <ul>
          {rows.map((r) => (
            <li key={r.kind} className="flex flex-wrap items-center justify-between gap-3 border-b border-border px-5 py-3 last:border-b-0">
              <span className="flex items-center gap-2 text-body">
                <span className={cn("size-2.5 shrink-0 rounded-full", TONE_DOT[r.tone])} aria-hidden />
                <span className="sr-only">{t(`main.attention.tone.${r.tone}`)}</span>
                {r.text}
              </span>
              <Link href={r.href} className="text-body text-link hover:underline print:hidden">
                {r.link}
              </Link>
            </li>
          ))}
        </ul>
      ) : (
        <p className="px-5 py-4 text-body text-text-secondary">{t("main.attention.none")}</p>
      )}
    </section>
  );
}
