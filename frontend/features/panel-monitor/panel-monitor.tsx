"use client";

import { useQuery } from "@tanstack/react-query";
import { AlarmClock, CircleCheck, CircleDashed, Clock, Eye, Inbox, Loader, Truck, UsersRound, type LucideIcon } from "lucide-react";
import Link from "next/link";
import { usePathname, useRouter, useSearchParams } from "next/navigation";
import { useTranslations } from "next-intl";
import { useEffect, useState, type ReactNode } from "react";
import { Badge } from "@/components/ui/badge";
import { Card, KpiCard } from "@/components/ui/card";
import { EmptyState, ErrorState, ForbiddenState } from "@/components/ui/system-states";
import { Table, type TableColumn } from "@/components/ui/table";
import { Tabs } from "@/components/ui/tabs";
import { can } from "@/features/auth/can";
import { useMe } from "@/features/auth/session";
import { QueueBadges, waitText } from "@/features/orders/queue";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { formatQuantity, formatTime } from "@/lib/format";
import { useLive, useLivePoll } from "@/lib/live";
import { useBranchStore } from "@/lib/stores/branch";
import { isLate, lateCount, minutesSince } from "./model";

/** V1Y-3 (K3): rahbar uchun Markirovka / Yigʻish / Haydovchi panellari kuzatuvi — faqat koʻrish (panels.monitor). */
export const PANEL_KINDS = ["marking", "picking", "delivery"] as const;
export type PanelKind = (typeof PANEL_KINDS)[number];
export const MONITOR_PERMISSION = "panels.monitor";

type MarkingMonitor = components["schemas"]["MarkingMonitor"];
type PickingMonitor = components["schemas"]["PickingMonitor"];
type DeliveryMonitor = components["schemas"]["DeliveryMonitor"];
type PanelStaff = components["schemas"]["PanelStaff"];
type PanelDriver = components["schemas"]["PanelDriver"];
type PanelTrip = components["schemas"]["PanelTrip"];
type PanelReady = components["schemas"]["PanelReady"];
type MarkItem = components["schemas"]["MarkQueueItem"];
type PickItem = components["schemas"]["PickQueueItem"];

/** Jarayondagi ish: boshlangan payt va berilgan vaqt tugashi (taymer) — kechikish faqat shu chegaradan. */
interface WorkRow {
  id: number;
  number: string;
  customer: string;
  worker: string | null | undefined;
  startedAt: string | null | undefined;
  deadline: string | null | undefined;
  lines: number;
  qty: number;
}

interface WaitRow {
  id: number;
  number: string;
  customer: string;
  lines: number;
  qty: number;
  queue: MarkItem["queue"];
  since: string;
}

function useNow(): number {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const id = setInterval(() => setNow(Date.now()), 30_000);
    return () => clearInterval(id);
  }, []);
  return now;
}

function useScopeBranch(): number | undefined {
  const me = useMe();
  const selected = useBranchStore((s) => s.branchId);
  return me.data?.allBranches ? (selected ?? undefined) : undefined;
}

function fromMark(o: MarkItem): WorkRow {
  return {
    id: o.id,
    number: o.number,
    customer: o.customer,
    worker: o.marker,
    startedAt: o.markStartedAt,
    deadline: o.deadline,
    lines: o.lines,
    qty: o.totalQty,
  };
}

function fromPick(o: PickItem): WorkRow {
  return {
    id: o.id,
    number: o.number,
    customer: o.customer,
    worker: o.picker,
    startedAt: o.pickStartedAt,
    deadline: o.deadline,
    lines: o.lines,
    qty: o.totalQty,
  };
}

function markWait(o: MarkItem): WaitRow {
  return {
    id: o.id,
    number: o.number,
    customer: o.customer,
    lines: o.lines,
    qty: o.totalQty,
    queue: o.queue,
    since: o.queue?.waitingSince ?? o.statusChangedAt,
  };
}

function pickWait(o: PickItem): WaitRow {
  return {
    id: o.id,
    number: o.number,
    customer: o.customer,
    lines: o.lines,
    qty: o.totalQty,
    queue: o.queue,
    since: o.queue?.waitingSince ?? o.queuedAt,
  };
}

/** Kuzatuv sahifasi (/panel-monitor): uch panel yorliqlarda; yorliq URL'da (?tab=). */
export function PanelMonitorPage() {
  const t = useTranslations("panelMonitor");
  const me = useMe();
  const router = useRouter();
  const pathname = usePathname();
  const raw = useSearchParams().get("tab");
  const tab: PanelKind = (PANEL_KINDS as readonly string[]).includes(raw ?? "") ? (raw as PanelKind) : "marking";
  if (me.data && !can(me.data, MONITOR_PERMISSION)) return <ForbiddenState description={t("forbidden")} />;
  return (
    <>
      <h1 className="text-page-title">{t("title")}</h1>
      <p className="mt-1 mb-4 text-text-secondary">{t("subtitle")}</p>
      <div className="mb-4">
        <Tabs
          aria-label={t("tabsAria")}
          value={tab}
          onChange={(k) => router.replace(`${pathname}?tab=${k}`, { scroll: false })}
          items={PANEL_KINDS.map((k) => ({ key: k, label: t(`tab.${k}`) }))}
        />
      </div>
      <PanelMonitor kind={tab} />
    </>
  );
}

/** Panel sahifasida (/marking, /picking, /driver) ishlamaydigan rahbar uchun — «Ruxsat yoʻq» oʻrniga kuzatuv. */
export function PanelMonitorFallback({ kind }: { kind: PanelKind }) {
  const t = useTranslations("panelMonitor");
  return (
    <>
      <div className="flex flex-wrap items-center gap-2">
        <h1 className="text-page-title">{t(`heading.${kind}`)}</h1>
        <Badge tone="info" icon={Eye}>
          {t("readOnly")}
        </Badge>
      </div>
      <p className="mt-1 mb-4 text-text-secondary">
        {t("fallbackHint")}{" "}
        <Link className="text-primary underline-offset-2 hover:underline" href={`/panel-monitor?tab=${kind}`}>
          {t("openAll")}
        </Link>
      </p>
      <PanelMonitor kind={kind} />
    </>
  );
}

export function PanelMonitor({ kind }: { kind: PanelKind }) {
  if (kind === "delivery") return <DeliveryView />;
  return kind === "marking" ? <MarkingView /> : <PickingView />;
}

function useMonitor<T>(kind: PanelKind, path: "/api/marking/monitor" | "/api/orders/pick-monitor" | "/api/trips/monitor") {
  const me = useMe();
  const branchId = useScopeBranch();
  const enabled = can(me.data, MONITOR_PERMISSION);
  const poll = useLivePoll(15_000);
  const q = useQuery({
    queryKey: ["panel-monitor", kind, branchId ?? null],
    queryFn: async () => (await unwrap(api.GET(path, { params: { query: { branchId } } }))) as T,
    enabled,
    refetchInterval: poll,
  });
  useLive(kind === "delivery" ? ["trips", "orders"] : ["orders"], () => void q.refetch(), enabled);
  return { q, showBranch: Boolean(me.data?.allBranches) && branchId === undefined };
}

function MarkingView() {
  const { q, showBranch } = useMonitor<MarkingMonitor>("marking", "/api/marking/monitor");
  return (
    <WarehouseView
      kind="marking"
      error={q.error}
      onRetry={() => void q.refetch()}
      loading={q.isPending}
      updatedAt={q.dataUpdatedAt}
      staff={q.data?.staff ?? []}
      work={(q.data?.inProgress ?? []).map(fromMark)}
      waiting={(q.data?.waiting ?? []).map(markWait)}
      showBranch={showBranch}
    />
  );
}

function PickingView() {
  const { q, showBranch } = useMonitor<PickingMonitor>("picking", "/api/orders/pick-monitor");
  return (
    <WarehouseView
      kind="picking"
      error={q.error}
      onRetry={() => void q.refetch()}
      loading={q.isPending}
      updatedAt={q.dataUpdatedAt}
      staff={q.data?.staff ?? []}
      work={(q.data?.inProgress ?? []).map(fromPick)}
      waiting={(q.data?.waiting ?? []).map(pickWait)}
      showBranch={showBranch}
    />
  );
}

function Kpis({ items, updatedAt }: { items: { label: string; icon: LucideIcon; value: string; warn?: boolean }[]; updatedAt: number }) {
  const t = useTranslations("panelMonitor");
  const note = updatedAt ? t("updated", { time: formatTime(new Date(updatedAt)) }) : undefined;
  return (
    <div className="mb-4 grid grid-cols-2 gap-3 lg:grid-cols-4">
      {items.map((k) => (
        <KpiCard key={k.label} label={k.label} icon={k.icon} value={k.value} note={note} tone={k.warn ? "warning" : "default"} />
      ))}
    </div>
  );
}

function Elapsed({ iso, now }: { iso: string | null | undefined; now: number }) {
  const o = useTranslations("orders");
  if (!iso) return <span className="text-text-secondary">—</span>;
  return <span className="tabular-nums">{waitText(minutesSince(iso, now), o)}</span>;
}

function StaffState({ busy }: { busy: boolean }) {
  const t = useTranslations("panelMonitor");
  return busy ? (
    <Badge tone="success" icon={Loader}>
      {t("state.busy")}
    </Badge>
  ) : (
    <Badge tone="neutral" icon={CircleDashed}>
      {t("state.free")}
    </Badge>
  );
}

function Section({ title, children }: { title: string; children: ReactNode }) {
  return (
    <div className="mb-4">
      <Card title={title} flush>
        {children}
      </Card>
    </div>
  );
}

function WarehouseView(props: {
  kind: "marking" | "picking";
  error: unknown;
  onRetry: () => void;
  loading: boolean;
  updatedAt: number;
  staff: PanelStaff[];
  work: WorkRow[];
  waiting: WaitRow[];
  showBranch: boolean;
}) {
  const t = useTranslations("panelMonitor");
  const o = useTranslations("orders");
  const now = useNow();
  if (props.error) return <ErrorState onRetry={props.onRetry} error={props.error} />;
  const busy = props.staff.filter((s) => s.orderId != null).length;
  const late = lateCount(props.work, props.waiting, now);

  const staffCols: TableColumn<PanelStaff>[] = [
    { key: "name", title: t("col.employee") },
    ...(props.showBranch ? [{ key: "branch", title: t("col.branch"), render: (s: PanelStaff) => s.branch ?? "—" }] : []),
    { key: "state", title: t("col.state"), render: (s) => <StaffState busy={s.orderId != null} /> },
    { key: "order", title: t("col.order"), mono: true, render: (s) => s.orderNumber ?? "—" },
    { key: "since", title: t("col.since"), render: (s) => <Elapsed iso={s.since} now={now} /> },
    { key: "done", title: t("col.doneToday"), align: "right", render: (s) => formatQuantity(s.doneToday) },
  ];
  const workCols: TableColumn<WorkRow>[] = [
    { key: "number", title: t("col.order"), mono: true },
    { key: "customer", title: t("col.customer"), wrap: true },
    { key: "worker", title: t("col.employee"), render: (w) => w.worker ?? "—" },
    { key: "started", title: t("col.started"), render: (w) => (w.startedAt ? formatTime(new Date(w.startedAt)) : "—") },
    { key: "elapsed", title: t("col.since"), render: (w) => <Elapsed iso={w.startedAt} now={now} /> },
    {
      key: "state",
      title: t("col.state"),
      render: (w) =>
        !w.deadline ? (
          <Badge tone="neutral" icon={Clock}>
            {t("noTime")}
          </Badge>
        ) : isLate(w.deadline, now) ? (
          <Badge tone="danger" icon={AlarmClock}>
            {t("lateBy", { time: waitText(minutesSince(w.deadline, now), o) })}
          </Badge>
        ) : (
          <Badge tone="success" icon={CircleCheck}>
            {t("onTime", { time: formatTime(new Date(w.deadline)) })}
          </Badge>
        ),
    },
    { key: "lines", title: t("col.lines"), align: "right", hideBelow: "xl", render: (w) => formatQuantity(w.lines) },
  ];
  const waitCols: TableColumn<WaitRow>[] = [
    { key: "number", title: t("col.order"), mono: true },
    { key: "customer", title: t("col.customer"), wrap: true },
    {
      key: "wait",
      title: t("col.wait"),
      render: (w) => (w.queue ? <QueueBadges q={w.queue} compact /> : <Elapsed iso={w.since} now={now} />),
    },
    { key: "lines", title: t("col.lines"), align: "right", render: (w) => formatQuantity(w.lines) },
    { key: "qty", title: t("col.qty"), align: "right", hideBelow: "xl", render: (w) => formatQuantity(w.qty) },
  ];

  return (
    <div data-testid={`panel-monitor-${props.kind}`}>
      <Kpis
        updatedAt={props.updatedAt}
        items={[
          { label: t("kpi.staff"), icon: UsersRound, value: `${formatQuantity(busy)} / ${formatQuantity(props.staff.length)}` },
          { label: t("kpi.waiting"), icon: Inbox, value: formatQuantity(props.waiting.length) },
          { label: t("kpi.inProgress"), icon: Loader, value: formatQuantity(props.work.length) },
          { label: t("kpi.late"), icon: AlarmClock, value: formatQuantity(late), warn: late > 0 },
        ]}
      />
      <Section title={t("inProgress")}>
        <Table
          caption={t("inProgress")}
          density="compact"
          columns={workCols}
          rows={props.work}
          rowKey={(w) => String(w.id)}
          loading={props.loading}
          emptyState={<EmptyState icon={Loader} title={t("empty.inProgress")} description={t("empty.inProgressHint")} />}
        />
      </Section>
      <Section title={t("waiting")}>
        <Table
          caption={t("waiting")}
          density="compact"
          columns={waitCols}
          rows={props.waiting}
          rowKey={(w) => String(w.id)}
          loading={props.loading}
          emptyState={<EmptyState icon={Inbox} title={t("empty.waiting")} description={t("empty.waitingHint")} />}
        />
      </Section>
      <Section title={t("staff")}>
        <Table
          caption={t("staff")}
          density="compact"
          columns={staffCols}
          rows={props.staff}
          rowKey={(s) => String(s.id)}
          loading={props.loading}
          emptyState={<EmptyState icon={UsersRound} title={t("empty.staff")} description={t("empty.staffHint")} />}
        />
      </Section>
    </div>
  );
}

function DeliveryView() {
  const t = useTranslations("panelMonitor");
  const now = useNow();
  const { q, showBranch } = useMonitor<DeliveryMonitor>("delivery", "/api/trips/monitor");
  if (q.error) return <ErrorState onRetry={() => void q.refetch()} error={q.error} />;
  const staff = q.data?.staff ?? [];
  const trips = q.data?.trips ?? [];
  const waiting = q.data?.waiting ?? [];
  const hours = q.data?.returnWaitHours ?? 0;
  const busy = staff.filter((s) => s.tripId != null).length;
  const late = trips.filter((tr) => tr.late).length;

  const tripCols: TableColumn<PanelTrip>[] = [
    { key: "number", title: t("col.trip"), mono: true },
    { key: "driver", title: t("col.driver") },
    { key: "plateNumber", title: t("col.vehicle"), mono: true, hideBelow: "xl" },
    {
      key: "status",
      title: t("col.state"),
      render: (tr) =>
        tr.late ? (
          <Badge tone="danger" icon={AlarmClock}>
            {t("returnLate", { h: hours })}
          </Badge>
        ) : (
          <Badge tone={tr.status === "IN_TRANSIT" ? "info" : "neutral"} icon={tr.status === "IN_TRANSIT" ? Truck : Clock}>
            {t(`tripStatus.${tr.status}`)}
          </Badge>
        ),
    },
    {
      key: "stops",
      title: t("col.stops"),
      align: "right",
      render: (tr) => t("stopsValue", { done: formatQuantity(tr.marked), total: formatQuantity(tr.stops) }),
    },
    { key: "since", title: t("col.since"), render: (tr) => <Elapsed iso={tr.since} now={now} /> },
  ];
  const readyCols: TableColumn<PanelReady>[] = [
    { key: "number", title: t("col.order"), mono: true },
    { key: "customer", title: t("col.customer"), wrap: true },
    { key: "region", title: t("col.region"), render: (r) => r.region ?? "—", hideBelow: "xl" },
    { key: "places", title: t("col.places"), align: "right", render: (r) => formatQuantity(r.places) },
    { key: "wait", title: t("col.wait"), render: (r) => <Elapsed iso={r.readyAt} now={now} /> },
  ];
  const staffCols: TableColumn<PanelDriver>[] = [
    { key: "name", title: t("col.driver") },
    ...(showBranch ? [{ key: "branch", title: t("col.branch"), render: (s: PanelDriver) => s.branch ?? "—" }] : []),
    {
      key: "state",
      title: t("col.state"),
      render: (s) =>
        s.tripStatus ? (
          <Badge tone={s.tripStatus === "IN_TRANSIT" ? "info" : "neutral"} icon={s.tripStatus === "IN_TRANSIT" ? Truck : Clock}>
            {t(`tripStatus.${s.tripStatus}`)}
          </Badge>
        ) : (
          <StaffState busy={false} />
        ),
    },
    { key: "trip", title: t("col.trip"), mono: true, render: (s) => s.tripNumber ?? "—" },
    { key: "since", title: t("col.since"), render: (s) => <Elapsed iso={s.since} now={now} /> },
    { key: "done", title: t("col.doneTrips"), align: "right", render: (s) => formatQuantity(s.doneToday) },
  ];

  return (
    <div data-testid="panel-monitor-delivery">
      <Kpis
        updatedAt={q.dataUpdatedAt}
        items={[
          { label: t("kpi.drivers"), icon: UsersRound, value: `${formatQuantity(busy)} / ${formatQuantity(staff.length)}` },
          { label: t("kpi.ready"), icon: Inbox, value: formatQuantity(waiting.length) },
          { label: t("kpi.trips"), icon: Truck, value: formatQuantity(trips.length) },
          { label: t("kpi.late"), icon: AlarmClock, value: formatQuantity(late), warn: late > 0 },
        ]}
      />
      <Section title={t("trips")}>
        <Table
          caption={t("trips")}
          density="compact"
          columns={tripCols}
          rows={trips}
          rowKey={(tr) => String(tr.id)}
          loading={q.isPending}
          emptyState={<EmptyState icon={Truck} title={t("empty.trips")} description={t("empty.tripsHint")} />}
        />
      </Section>
      <Section title={t("ready")}>
        <Table
          caption={t("ready")}
          density="compact"
          columns={readyCols}
          rows={waiting}
          rowKey={(r) => String(r.id)}
          loading={q.isPending}
          emptyState={<EmptyState icon={Inbox} title={t("empty.ready")} description={t("empty.readyHint")} />}
        />
      </Section>
      <Section title={t("drivers")}>
        <Table
          caption={t("drivers")}
          density="compact"
          columns={staffCols}
          rows={staff}
          rowKey={(s) => String(s.id)}
          loading={q.isPending}
          emptyState={<EmptyState icon={UsersRound} title={t("empty.drivers")} description={t("empty.staffHint")} />}
        />
      </Section>
      <p className="text-caption text-text-secondary">{t("deliveryNote", { h: hours })}</p>
    </div>
  );
}
