"use client";

import { useQuery } from "@tanstack/react-query";
import { ChevronRight, Hourglass } from "lucide-react";
import Link from "next/link";
import { useTranslations } from "next-intl";
import { Card } from "@/components/ui/card";
import { EmptyState, ErrorState, ForbiddenState } from "@/components/ui/system-states";
import { Table, type TableColumn } from "@/components/ui/table";
import { can } from "@/features/auth/can";
import { useMe } from "@/features/auth/session";
import { OrderStatusBadge } from "@/features/orders/orders-page";
import { LEVEL_STYLE, waitText } from "@/features/orders/queue";
import { QueueSlaCard } from "@/features/orders/queue-sla";
import { Badge } from "@/components/ui/badge";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { formatDateTime } from "@/lib/format";
import { useBranchStore } from "@/lib/stores/branch";

type StuckReport = components["schemas"]["StuckReport"];
type StuckOrder = StuckReport["orders"][number];
type StuckGroup = StuckReport["groups"][number];

/** «1.3» → «1,3» (kasr vergul bilan). */
export function daysText(avg: string): string {
  return avg.replace(".", ",");
}

/** NQ4: «Turib qolgan buyurtmalar» — sabab × soni × oʻrtacha kun va roʻyxat (eng uzoq kutgani birinchi). */
export function StuckOrdersPage() {
  const t = useTranslations("orders");
  const tr = useTranslations("reports");
  const me = useMe();
  const allowed = can(me.data, "reports.all") || can(me.data, "reports.view");
  const selectedBranch = useBranchStore((s) => s.branchId);
  const branchId = me.data?.allBranches ? (selectedBranch ?? null) : (me.data?.branchId ?? null);
  const report = useQuery({
    queryKey: ["reports", "stuck-orders", branchId],
    queryFn: () => unwrap(api.GET("/api/reports/stuck-orders", { params: { query: { branchId: branchId ?? undefined } } })),
    enabled: allowed,
  });
  if (me.data && !allowed) return <ForbiddenState description={t("queue.reportForbidden")} />;
  const r = report.data;
  const reasonText = (g: { reason?: StuckGroup["reason"] | null }) => t(`queue.reason.${g.reason ?? "NONE"}`);

  const groupCols: TableColumn<StuckGroup>[] = [
    { key: "reason", title: t("queue.colReason"), render: (g) => reasonText(g) },
    { key: "count", title: t("queue.colCount"), align: "right", render: (g) => <span className="tabular-nums">{g.count}</span> },
    { key: "avg", title: t("queue.colAvg"), align: "right", render: (g) => <span className="tabular-nums">{daysText(g.avgDays)}</span> },
    {
      key: "max",
      title: t("queue.colMax"),
      align: "right",
      render: (g) => <span className="tabular-nums">{waitText(g.maxHours * 60, t)}</span>,
    },
  ];
  const orderCols: TableColumn<StuckOrder>[] = [
    {
      key: "number",
      title: t("list.col.number"),
      mono: true,
      render: (o) => (
        <Link href={`/orders/${o.id}`} className="text-link hover:underline">
          {o.number}
        </Link>
      ),
    },
    { key: "customer", title: t("queue.colCustomer"), render: (o) => o.customer },
    { key: "branch", title: t("queue.colBranch"), hideBelow: "xl", render: (o) => o.branch },
    { key: "status", title: t("list.col.status"), render: (o) => <OrderStatusBadge status={o.status} /> },
    {
      key: "wait",
      title: t("queue.waitCol"),
      render: (o) => {
        const s = LEVEL_STYLE[o.level];
        return (
          <span className="inline-flex flex-wrap items-center gap-1.5">
            <Badge tone={s.tone} icon={s.icon}>
              {waitText(o.waitingHours * 60, t)}
            </Badge>
            {o.urgent ? <Badge tone="danger">{t("queue.urgent")}</Badge> : null}
          </span>
        );
      },
    },
    { key: "since", title: t("queue.colSince"), hideBelow: "xl", render: (o) => formatDateTime(new Date(o.waitingSince)) },
    {
      key: "reason",
      title: t("queue.colReason"),
      wrap: true,
      render: (o) => (
        <span>
          {reasonText(o)}
          {o.note ? <span className="text-text-secondary"> — {o.note}</span> : null}
        </span>
      ),
    },
  ];

  return (
    <div className="mx-auto flex max-w-[1280px] flex-col gap-4">
      <nav aria-label={tr("catalog.title")} className="flex items-center gap-1 text-caption text-text-secondary">
        <Link href="/reports" className="text-link hover:underline">
          {tr("catalog.title")}
        </Link>
        <ChevronRight size={14} strokeWidth={1.5} aria-hidden />
        <span aria-current="page">{tr("catalog.items.stuck-orders.title")}</span>
      </nav>
      <div>
        <h1 className="text-page-title">{tr("catalog.items.stuck-orders.title")}</h1>
        <p className="mt-1 text-text-secondary">{t("queue.reportHint")}</p>
      </div>
      <QueueSlaCard />
      {report.error ? (
        <ErrorState onRetry={() => report.refetch()} />
      ) : r && r.total === 0 ? (
        <Card>
          <EmptyState icon={Hourglass} title={t("queue.reportEmpty")} description={t("queue.reportEmptyHint")} />
        </Card>
      ) : (
        <>
          <Table
            caption={t("queue.byReason")}
            columns={groupCols}
            rows={r?.groups ?? []}
            rowKey={(g) => g.reason ?? "NONE"}
            loading={report.isPending}
            density="compact"
          />
          <Table
            caption={t("queue.ordersCaption", { n: r?.total ?? 0 })}
            columns={orderCols}
            rows={r?.orders ?? []}
            rowKey={(o) => String(o.id)}
            loading={report.isPending}
          />
        </>
      )}
    </div>
  );
}
