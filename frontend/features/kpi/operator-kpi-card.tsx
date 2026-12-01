"use client";

import { CircleCheck, Target } from "lucide-react";
import Link from "next/link";
import { useTranslations } from "next-intl";
import { EmptyState, ErrorState, Skeleton } from "@/components/ui/system-states";
import { formatIsoDate } from "@/features/counterparties/api";
import { MiniTable, type MiniCol, Panel } from "@/features/home/director-home";
import { cn } from "@/lib/cn";
import { formatMoney } from "@/lib/format";
import { useMyKpi } from "./api";
import { KpiProgress, KpiToneBadge, type KpiTone } from "./kpi-tone";

type Unpaid = { saleId: number; number: string; customerId: number; customer: string; open: string; dueDate?: string; overdueDays: number };

function Stat({ label, value, tone, hint }: { label: string; value: string; tone?: "danger" | "warning" | "success"; hint?: string }) {
  return (
    <div className="flex min-w-0 flex-col gap-0.5">
      <span className="text-caption text-text-secondary">{label}</span>
      <span
        className={cn(
          "text-subtitle tabular-nums",
          tone === "danger" && "text-danger",
          tone === "warning" && "text-warning",
          tone === "success" && "text-success",
        )}
      >
        {value}
      </span>
      {hint ? <span className="text-caption text-text-secondary">{hint}</span> : null}
    </div>
  );
}

/**
 * OK5 (egasi 01.12.2026): operator bosh sahifasi — joriy davr rejasi, savdo, rejagacha qolgan / bajarildi, progress,
 * qolgan kun va kunlik temp; shu davr savdosidan puli tushgan / qarzda / muddati oʻtgan; KPI va «pul tushsa yana»;
 * «Puli tushmagan mijozlar».
 */
export function OperatorKpiCard() {
  const t = useTranslations("kpi.me");
  const tt = useTranslations("kpi.tone");
  const q = useMyKpi(true);

  if (q.error) {
    return (
      <Panel title={t("title")}>
        <ErrorState description={t("loadErr")} onRetry={() => q.refetch()} />
      </Panel>
    );
  }
  const k = q.data;
  if (!k) return <Skeleton className="h-48 w-full" />;
  const tone = k.tone as KpiTone;
  const done = k.plan && Number(k.remaining) === 0;

  const cols: MiniCol<Unpaid>[] = [
    {
      key: "cust",
      title: t("col.customer"),
      render: (r) => (
        <Link href={`/customers/${r.customerId}`} className="line-clamp-1 text-link hover:underline">
          {r.customer}
        </Link>
      ),
    },
    { key: "doc", title: t("col.doc"), render: (r) => <span className="font-mono text-caption">{r.number}</span> },
    { key: "sum", title: t("col.amount"), right: true, render: (r) => formatMoney(r.open) },
    { key: "due", title: t("col.due"), render: (r) => (r.dueDate ? formatIsoDate(r.dueDate) : t("noDue")) },
    {
      key: "days",
      title: t("col.days"),
      render: (r) =>
        !r.dueDate ? (
          <span className="text-text-secondary">—</span>
        ) : r.overdueDays > 0 ? (
          <span className="font-medium text-danger">{t("overdue", { n: r.overdueDays })}</span>
        ) : r.overdueDays === 0 ? (
          <span className="text-warning">{t("dueToday")}</span>
        ) : (
          <span className="text-text-secondary">{t("dueIn", { n: -r.overdueDays })}</span>
        ),
    },
  ];

  return (
    <Panel title={t("title")}>
      <div className="flex flex-col gap-4 px-4 pb-4">
        <div className="flex flex-wrap items-center gap-3">
          <span className="text-body text-text-secondary">{t("period", { from: formatIsoDate(k.from), to: formatIsoDate(k.to) })}</span>
          {done ? (
            <KpiToneBadge tone="DONE" />
          ) : (
            <span aria-label={tt(tone)}>
              <KpiToneBadge tone={tone} />
            </span>
          )}
        </div>
        {k.plan ? (
          <>
            <div className="grid grid-cols-2 gap-4 md:grid-cols-4">
              <Stat label={t("plan")} value={formatMoney(k.plan.planAmount)} />
              <Stat label={t("sales")} value={formatMoney(k.sales)} />
              {done ? (
                <Stat label={t("remaining")} value={t("done", { p: k.percent })} tone="success" />
              ) : (
                <Stat label={t("remaining")} value={formatMoney(k.remaining)} tone={tone === "BEHIND" ? "danger" : "warning"} />
              )}
              <Stat label={t("dailyNeedL")} value={done ? "—" : formatMoney(k.dailyNeed)} hint={t("daysLeft", { n: k.daysLeft })} />
            </div>
            <div className="flex items-center gap-3">
              <KpiProgress percent={k.percent} tone={done ? "DONE" : tone} label={t("progress")} />
              <span className="w-14 shrink-0 text-right text-body font-medium tabular-nums">{k.percent}%</span>
            </div>
          </>
        ) : (
          <EmptyState icon={Target} title={t("noPlan")} description={t("noPlanD")} />
        )}
        <div className="flex flex-col gap-2">
          <span className="text-table font-semibold">{t("fromSales")}</span>
          <div className="grid grid-cols-1 gap-4 sm:grid-cols-3">
            <Stat label={t("paid")} value={formatMoney(k.paid)} tone="success" />
            <Stat label={t("debtCurrent")} value={formatMoney(k.debtCurrent)} tone="warning" />
            <Stat label={t("debtOverdue")} value={formatMoney(k.debtOverdue)} tone={Number(k.debtOverdue) > 0 ? "danger" : undefined} />
          </div>
        </div>
        <div className="grid grid-cols-1 gap-4 border-t border-border pt-4 sm:grid-cols-2">
          <Stat
            label={t("kpi")}
            value={formatMoney(k.kpi)}
            tone="success"
            hint={Number(k.kpiCorrection) !== 0 ? t("kpiCorrection", { v: formatMoney(k.kpiCorrection) }) : t("kpiHint")}
          />
          <Stat label={t("kpiPotential")} value={formatMoney(k.kpiPotential)} />
        </div>
      </div>
      <div className="border-t border-border pt-3">
        <h3 className="px-4 pb-2 text-table font-semibold">{t("unpaidT")}</h3>
        <MiniTable
          caption={t("unpaidT")}
          cols={cols}
          rows={k.unpaid as Unpaid[]}
          rowKey={(r) => String(r.saleId)}
          minWidth="620px"
          empty={<EmptyState icon={CircleCheck} title={t("unpaidEmpty")} description={t("unpaidEmptyD")} />}
        />
      </div>
    </Panel>
  );
}
