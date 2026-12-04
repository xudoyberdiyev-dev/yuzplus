"use client";

import { useQuery } from "@tanstack/react-query";
import { ChevronDown, ChevronRight, CircleCheck, HandCoins } from "lucide-react";
import Link from "next/link";
import { useTranslations } from "next-intl";
import { Fragment, type ReactNode, useState } from "react";
import { Button } from "@/components/ui/button";
import { Spinner } from "@/components/ui/spinner";
import { EmptyState, ErrorState, ForbiddenState } from "@/components/ui/system-states";
import { can } from "@/features/auth/can";
import { useMe } from "@/features/auth/session";
import { useBranchList } from "@/features/organization/api";
import { api, unwrap } from "@/lib/api/client";
import { cn } from "@/lib/cn";
import { useBranchStore } from "@/lib/stores/branch";
import {
  addMoney,
  AGING_KEYS,
  type AgingKey,
  type DebtCollectionView,
  type DebtCustomer,
  type DebtInsight,
  docCount,
  hasAmount,
  pctOf,
  widthOf,
} from "./debt";
import { formatDecimal, formatScaled, type PnlUnit, pickUnit } from "./pnl";

type T = ReturnType<typeof useTranslations<"director">>;

const AGING_COLOR: Record<AgingKey, string> = {
  notDue: "bg-primary",
  d1to30: "bg-warning",
  d31to60: "bg-danger",
  d61to90: "bg-danger brightness-75",
  d90plus: "bg-danger brightness-50",
};

const LEVEL_STYLE: Record<DebtCustomer["level"], string> = {
  HIGH: "bg-danger-bg text-danger",
  MEDIUM: "bg-warning-bg text-warning",
  LOW: "bg-success-bg text-success",
};

/** "2026-12-04" → "04.12.2026". */
function dateText(iso: string): string {
  const [y, m, d] = iso.split("-");
  return `${d}.${m}.${y}`;
}

/** DH2 · R4 Qarz va undirish (dizayn `design/direktor-hisobotlari/Qarz.html`). */
export function DebtCollectionPage() {
  const t = useTranslations("director");
  const me = useMe();
  const allowed = (can(me.data, "reports.all") || can(me.data, "reports.view")) && can(me.data, "cdebt.view");
  const selectedBranch = useBranchStore((s) => s.branchId);
  const branchId = me.data?.allBranches ? (selectedBranch ?? null) : (me.data?.branchId ?? null);
  const branches = useBranchList();
  const report = useQuery({
    queryKey: ["reports", "director", "debt-collection", branchId],
    queryFn: () => unwrap(api.GET("/api/reports/director/debt-collection", { params: { query: { branchId: branchId ?? undefined } } })),
    enabled: allowed,
  });

  if (me.data && !allowed) return <ForbiddenState description={t("debt.forbidden")} />;
  const r = report.data;
  const branchLabel = branchId == null ? t("allBranches") : (branches.data?.find((b) => b.id === branchId)?.name ?? t("branch"));
  const exportHref = `/api/reports/director/debt-collection/export${branchId != null ? `?branchId=${branchId}` : ""}`;

  return (
    <div className="mx-auto max-w-[1280px]">
      <nav aria-label={t("crumbs")} className="mb-1 flex items-center gap-1 text-caption text-text-secondary print:hidden">
        <Link href="/reports/director" className="text-link hover:underline">
          {t("title")}
        </Link>
        <ChevronRight size={14} strokeWidth={1.5} aria-hidden />
        <span aria-current="page">R4</span>
      </nav>
      <div className="mb-4 flex flex-wrap items-end justify-between gap-4">
        <div>
          <h1 className="text-page-title">{t("debt.title")}</h1>
          <p className="mt-1 text-body text-text-secondary">{r ? t("debt.subtitle", { date: dateText(r.today) }) : " "}</p>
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
              {t("debt.remind")}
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
      ) : r.customers === 0 ? (
        <EmptyState icon={HandCoins} title={t("debt.empty")} description={t("debt.emptyHint")} />
      ) : (
        <DebtBody r={r} />
      )}
    </div>
  );
}

function DebtBody({ r }: { r: DebtCollectionView }) {
  const t = useTranslations("director");
  const unit: PnlUnit = pickUnit([r.debt]);
  const fmt = (v: string) => formatScaled(v, unit);
  const u = t(`unit.${unit}`);
  const overdueBad = hasAmount(r.overdue);

  return (
    <>
      <section className="mb-4 grid gap-4 sm:grid-cols-2 xl:grid-cols-4" aria-label={t("debt.kpis")}>
        <Kpi label={t("debt.kpi.debt")} value={`${fmt(r.debt)} ${u}`}>
          {t("debt.kpi.customers", { n: r.customers })}
        </Kpi>
        <Kpi label={t("debt.kpi.overdue")} value={`${fmt(r.overdue)} ${u}`} tone={overdueBad ? "danger" : undefined}>
          {t("debt.kpi.overduePct", { pct: formatDecimal(r.overduePct) })}
        </Kpi>
        <Kpi label={t("debt.kpi.dso")} value={r.dso != null ? t("debt.kpi.days", { n: r.dso }) : "—"}>
          {r.dso == null ? (
            t("debt.kpi.dsoNone")
          ) : r.contractDays != null ? (
            <span className={cn(r.dso > r.contractDays && "text-warning")}>
              {r.dso > r.contractDays ? (
                <>
                  <span aria-hidden>▲ </span>
                  {t("debt.kpi.days", { n: r.dso - r.contractDays })} ·{" "}
                </>
              ) : null}
              {t("debt.kpi.contract", { n: r.contractDays })}
            </span>
          ) : null}
        </Kpi>
        <Kpi label={t("debt.kpi.expected")} value={`${fmt(r.expected30.mid)} ${u}`} tone="success">
          {t("debt.kpi.range", { low: fmt(r.expected30.low), high: fmt(r.expected30.high) })}
        </Kpi>
      </section>

      <div className="mb-4 grid gap-4 lg:grid-cols-2">
        <section className="rounded-card border border-border bg-surface p-5" aria-labelledby="debt-aging">
          <h2 id="debt-aging" className="text-section-title">
            {t("debt.aging.title")}
          </h2>
          <div className="mt-4 flex h-10 overflow-hidden rounded-control bg-background" aria-hidden>
            {AGING_KEYS.map((k) => (
              <div key={k} className={AGING_COLOR[k]} style={{ width: `${widthOf(r.aging[k], r.debt) * 100}%` }} />
            ))}
          </div>
          <ul className="mt-3 space-y-1.5">
            {AGING_KEYS.map((k) => (
              <li key={k} className="flex items-center justify-between gap-3 text-body">
                <span className="flex items-center gap-2">
                  <span className={cn("size-3 rounded-sm", AGING_COLOR[k])} aria-hidden />
                  {t(`debt.aging.${k}`)}
                </span>
                <span className="font-mono tabular-nums">
                  {fmt(r.aging[k])} {u}
                </span>
              </li>
            ))}
          </ul>
        </section>
        <section className="rounded-card border border-border bg-surface p-5" aria-labelledby="debt-insights">
          <h2 id="debt-insights" className="text-section-title">
            {t("debt.insights.title")}
          </h2>
          <ul className="mt-3 space-y-2 text-body">
            {r.insights.length === 0 ? (
              <li className="text-text-secondary">{t("debt.insights.none")}</li>
            ) : (
              r.insights.map((x, i) => <li key={i}>• {insightText(t, x, fmt, u)}</li>)
            )}
          </ul>
        </section>
      </div>

      <section className="rounded-card border border-border bg-surface" aria-labelledby="debt-table">
        <div className="flex flex-wrap items-start justify-between gap-3 border-b border-border p-5">
          <div>
            <h2 id="debt-table" className="text-section-title">
              {t("debt.table.title")}
            </h2>
            <p className="mt-1 text-body text-text-secondary">{t("debt.table.hint")}</p>
          </div>
          <p className="max-w-md text-caption text-text-secondary">{t("debt.table.how")}</p>
        </div>
        <div className="overflow-x-auto">
          <table className="w-full min-w-[960px] text-body">
            <thead className="bg-table-header text-left text-text-secondary">
              <tr>
                <th className="w-10 px-3 py-3" />
                <th className="px-3 py-3 font-medium">{t("debt.table.customer")}</th>
                <th className="px-3 py-3 text-right font-medium">{t("debt.table.debt")}</th>
                <th className="px-3 py-3 text-right font-medium">{t("debt.table.overdue")}</th>
                <th className="px-3 py-3 text-right font-medium">{t("debt.table.silent")}</th>
                <th className="px-3 py-3 font-medium">{t("debt.table.risk")}</th>
                <th className="px-3 py-3 font-medium">{t("debt.table.advice")}</th>
              </tr>
            </thead>
            <tbody>
              {r.rows.map((c, i) => (
                <CustomerRow key={c.counterpartyId} c={c} fmt={fmt} u={u} initiallyOpen={i === 0} />
              ))}
            </tbody>
          </table>
        </div>
        {r.rows.length < r.customers ? (
          <p className="border-t border-border px-5 py-3 text-caption text-text-secondary">
            {t("debt.table.shown", { shown: r.rows.length, total: r.customers })}
          </p>
        ) : null}
      </section>
    </>
  );
}

function CustomerRow({ c, fmt, u, initiallyOpen }: { c: DebtCustomer; fmt: (v: string) => string; u: string; initiallyOpen: boolean }) {
  const t = useTranslations("director");
  const [open, setOpen] = useState(initiallyOpen);
  const Icon = open ? ChevronDown : ChevronRight;
  return (
    <Fragment>
      <tr className={cn("border-t border-border", open && "bg-background/60")}>
        <td className="px-3 py-3 align-top">
          <button
            type="button"
            className="inline-flex size-7 items-center justify-center rounded-control text-text-secondary hover:bg-background"
            aria-expanded={open}
            aria-label={t("debt.table.expand")}
            onClick={() => setOpen((v) => !v)}
          >
            <Icon size={16} strokeWidth={1.5} aria-hidden />
          </button>
        </td>
        <td className="px-3 py-3 align-top font-medium">
          <button type="button" className="text-left hover:underline" onClick={() => setOpen((v) => !v)}>
            {c.name}
          </button>
          <Link
            href={`/customers/${c.counterpartyId}`}
            className="ml-2 text-caption font-normal whitespace-nowrap text-link hover:underline print:hidden"
          >
            {t("debt.table.card")}
          </Link>
        </td>
        <td className="px-3 py-3 text-right align-top tabular-nums">
          {fmt(c.debt)} {u}
        </td>
        <td className={cn("px-3 py-3 text-right align-top tabular-nums", hasAmount(c.overdue) && "text-danger")}>
          {fmt(c.overdue)} {u}
        </td>
        <td className="px-3 py-3 text-right align-top tabular-nums">
          {c.silentDays != null ? t("debt.kpi.days", { n: c.silentDays }) : "—"}
        </td>
        <td className="px-3 py-3 align-top">
          <span className={cn("inline-flex items-center gap-1.5 rounded-full px-2.5 py-0.5 text-body font-medium", LEVEL_STYLE[c.level])}>
            <span className="size-2 rounded-full bg-current" aria-hidden />
            {t(`debt.level.${c.level}`)}
          </span>
        </td>
        <td className="px-3 py-3 align-top">{t(`debt.advice.${c.advice}`)}</td>
      </tr>
      {open ? (
        <tr className="bg-background/60">
          <td />
          <td colSpan={6} className="px-3 pb-5">
            <Sources c={c} fmt={fmt} u={u} />
          </td>
        </tr>
      ) : null}
    </Fragment>
  );
}

function Sources({ c, fmt, u }: { c: DebtCustomer; fmt: (v: string) => string; u: string }) {
  const t = useTranslations("director");
  const s = c.sources;
  const b = (x: ReactNode) => <strong>{x}</strong>;
  const whole = addMoney(s.operatorTotal, s.driverTotal);
  const opPct = pctOf(s.operatorTotal, whole);
  const drPct = hasAmount(s.driverTotal) ? 100 - opPct : 0;
  return (
    <div className="pt-1">
      <p className="text-body">{t.rich("debt.source.title", { b, amount: fmt(c.debt), unit: u })}</p>
      <div className="mt-2 flex h-2.5 overflow-hidden rounded-full bg-border" aria-hidden>
        <div className="bg-primary" style={{ width: `${widthOf(s.operatorTotal, whole) * 100}%` }} />
        <div className="bg-warning" style={{ width: `${widthOf(s.driverTotal, whole) * 100}%` }} />
      </div>
      <div className="mt-1 flex flex-wrap justify-between gap-2 text-body">
        <span>{t.rich("debt.source.opShare", { b, amount: fmt(s.operatorTotal), unit: u, pct: opPct })}</span>
        <span>{t.rich("debt.source.drShare", { b, amount: fmt(s.driverTotal), unit: u, pct: drPct })}</span>
      </div>
      {hasAmount(s.other) ? (
        <p className="mt-1 text-caption text-text-secondary">{t("debt.source.other", { amount: fmt(s.other), unit: u })}</p>
      ) : null}
      <div className="mt-3 grid gap-3 md:grid-cols-2">
        <SourceCard
          dot="bg-primary"
          title={t("debt.source.operators")}
          hint={
            s.operators.length
              ? t("debt.source.operatorsHint", {
                  people: s.operators.length,
                  docs: docCount(s.operators),
                  amount: fmt(s.operatorTotal),
                  unit: u,
                })
              : t("debt.source.none")
          }
          people={s.operators.map((p) => ({
            name: p.name ?? t("debt.source.unknown"),
            what: t("debt.source.orders", { n: p.docs }),
            amount: fmt(p.amount),
          }))}
          empty={t("debt.source.noOperators")}
          u={u}
        />
        <SourceCard
          dot="bg-warning"
          title={t("debt.source.drivers")}
          hint={
            s.drivers.length
              ? t("debt.source.driversHint", { people: s.drivers.length, docs: docCount(s.drivers), amount: fmt(s.driverTotal), unit: u })
              : t("debt.source.none")
          }
          people={s.drivers.map((p) => ({
            name: p.name ?? t("debt.source.unknown"),
            what: t("debt.source.deliveries", { n: p.docs }),
            amount: fmt(p.amount),
          }))}
          empty={t("debt.source.noDrivers")}
          u={u}
        />
      </div>
    </div>
  );
}

function SourceCard({
  dot,
  title,
  hint,
  people,
  empty,
  u,
}: {
  dot: string;
  title: string;
  hint: string;
  people: { name: string; what: string; amount: string }[];
  empty: string;
  u: string;
}) {
  return (
    <div className="rounded-card border border-border bg-surface p-4">
      <div className="flex items-center gap-2 font-medium">
        <span className={cn("size-3 rounded-sm", dot)} aria-hidden />
        {title}
      </div>
      <p className="mt-0.5 text-caption text-text-secondary">{hint}</p>
      {people.length === 0 ? (
        <p className="mt-3 flex items-center gap-2 text-body text-success">
          <CircleCheck size={16} strokeWidth={1.5} aria-hidden />
          {empty}
        </p>
      ) : (
        <ul className="mt-2 divide-y divide-border">
          {people.map((p, i) => (
            <li key={i} className="grid grid-cols-[1fr_auto_auto] items-center gap-4 py-2 text-body">
              <span>{p.name}</span>
              <span className="text-text-secondary">{p.what}</span>
              <span className="text-right font-medium tabular-nums">
                {p.amount} {u}
              </span>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}

function insightText(t: T, x: DebtInsight, fmt: (v: string) => string, u: string): ReactNode {
  const b = (c: ReactNode) => <strong>{c}</strong>;
  switch (x.kind) {
    case "CONCENTRATION":
      return t.rich("debt.insights.concentration", { b, pct: Math.round(Number(x.pct ?? "0")), count: x.count ?? 0 });
    case "ZONE_DSO":
      return t.rich("debt.insights.zoneDso", { b, zone: x.name ?? "", days: x.days ?? 0, diff: x.diff ?? 0 });
    case "TOP_RISK":
      return x.days
        ? t.rich("debt.insights.topRisk", { b, name: x.name ?? "", days: x.days, score: x.score ?? 0 })
        : t.rich("debt.insights.topRiskNoDays", { b, name: x.name ?? "", score: x.score ?? 0 });
    case "DRIVER_SHARE":
      return t.rich("debt.insights.driverShare", { b, pct: Math.round(Number(x.pct ?? "0")), amount: fmt(x.amount ?? "0"), unit: u });
  }
}

export function Kpi({
  label,
  value,
  tone,
  children,
}: {
  label: string;
  value: string;
  tone?: "danger" | "danger-text" | "warning" | "success";
  children: ReactNode;
}) {
  const box =
    tone === "danger" ? "border-danger/40 bg-danger-bg" : tone === "warning" ? "border-warning/40 bg-warning-bg" : "border-border";
  const text = tone === "danger" ? "text-danger" : tone === "warning" ? "text-warning" : "text-text-secondary";
  return (
    <div className={cn("rounded-card border bg-surface p-4", box)}>
      <div className={cn("text-body", text)}>{label}</div>
      <div
        className={cn(
          "mt-1 text-[28px] leading-9 font-semibold tabular-nums",
          (tone === "danger" || tone === "danger-text") && "text-danger",
          tone === "warning" && "text-warning",
          tone === "success" && "text-success",
        )}
      >
        {value}
      </div>
      <div className={cn("mt-1 text-caption", text)}>{children}</div>
    </div>
  );
}
