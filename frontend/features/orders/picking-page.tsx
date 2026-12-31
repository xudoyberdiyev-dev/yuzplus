"use client";

import { useQuery, useQueryClient, type UseQueryResult } from "@tanstack/react-query";
import {
  ArrowUpRight,
  CirclePause,
  ListOrdered,
  UserCheck,
  Zap,
  CheckCircle2,
  Inbox,
  Info,
  MapPin,
  PackageCheck,
  PackageOpen,
  Play,
  FileSpreadsheet,
  Printer,
  Replace,
  TriangleAlert,
  Undo2,
} from "lucide-react";
import Link from "next/link";
import { useTranslations } from "next-intl";
import { useEffect, useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { Icon } from "@/components/ui/icon";
import { Checkbox } from "@/components/ui/selection-controls";
import { EmptyState, ErrorState, ForbiddenState, Skeleton } from "@/components/ui/system-states";
import { Tabs } from "@/components/ui/tabs";
import { toast } from "@/components/ui/toast";
import { can } from "@/features/auth/can";
import { MONITOR_PERMISSION, PanelMonitorFallback } from "@/features/panel-monitor/panel-monitor";
import { ensureCsrf, useMe } from "@/features/auth/session";
import { FORM_TYPES } from "@/features/orders/invoice-forms";
import { useBranches } from "@/features/employees/api";
import { describeError } from "@/features/setup/form-error";
import { api, unwrap } from "@/lib/api/client";
import { makeBundle } from "@/lib/api/bundle";
import type { components } from "@/lib/api/schema";
import { MobileActionBar, usePhone } from "@/components/ui/mobile-action-bar";
import { cn } from "@/lib/cn";
import { formatDateTime, formatQuantity, hasExpiry } from "@/lib/format";
import { useQtyScale } from "@/features/qty/use-qty-scale";
import { useOrder } from "./api";
import { IssueButton } from "./issues";
import { batchLabel, OtherBatchModal, type PickBatch } from "./other-batch-modal";
import { useLiveConnected } from "@/lib/live";
import { day } from "./orders-page";
import type { OrdersT } from "./i18n";
import { repickLines, sortByLocation } from "./pick-sheet";
import { QueueBadges } from "./queue";
import { downloadFile, openFile } from "@/lib/files";

/** Qolgan vaqt: musbat — «12:05», manfiy — «Kechikdi: N daqiqa» (SPEC 5.2). */
export function timerText(deadline: Date, now: Date, t: OrdersT): { text: string; late: boolean } {
  const ms = deadline.getTime() - now.getTime();
  if (ms < 0) return { text: t("timer.late", { minutes: Math.ceil(-ms / 60000) }), late: true };
  const total = Math.floor(ms / 1000);
  const m = Math.floor(total / 60);
  const s = total % 60;
  return { text: `${m}:${String(s).padStart(2, "0")}`, late: false };
}

function useNow(): Date {
  const [now, setNow] = useState(() => new Date());
  useEffect(() => {
    const t = setInterval(() => setNow(new Date()), 1000);
    return () => clearInterval(t);
  }, []);
  return now;
}

type PickTab = "queue" | "mine" | "done";
type QueueItem = components["schemas"]["PickQueueItem"];

/** Yigʻuvchi paneli (SPEC 5.4, prototip PickerPanel): «Bugungi natijam», yorliqlar Navbat / Mening yigʻishim / Bugun yakunlanganlar. */
/** TZ5-3: sahifa ochilganda navbat va bugun yakunlanganlar — bitta `GET /api/orders/pick-panel`. */
const pickPanel = makeBundle(() => unwrap(api.GET("/api/orders/pick-panel")));

export function PickingPage() {
  const t = useTranslations("orders");
  const me = useMe();
  const qc = useQueryClient();
  const now = useNow();
  const allowed = can(me.data, "picking.do");
  const live = useLiveConnected();
  const branches = useBranches();
  useEffect(() => () => pickPanel.reset(), []);
  const queue = useQuery({
    queryKey: ["orders", "pick-queue"],
    queryFn: () => pickPanel.take("queue", () => unwrap(api.GET("/api/orders/pick-queue"))),
    enabled: allowed,
    refetchInterval: live ? 60_000 : 15_000,
  });
  const done = useQuery({
    queryKey: ["orders", "pick-done-today"],
    queryFn: () => pickPanel.take("doneToday", () => unwrap(api.GET("/api/orders/pick-done-today"))),
    enabled: allowed,
  });
  const [tab, setTab] = useState<PickTab | null>(null);
  const [pending, setPending] = useState<number | null>(null);
  const [error, setError] = useState<unknown>(null);
  const mine = (queue.data ?? []).find((o) => o.status === "PICKING" && o.pickerId === me.data?.id) ?? null;
  // Navbatda (vaqt berilgan): toʻxtatilmagan va boshqa yigʻuvchiga navbatsiz berilmagan
  const queued = (queue.data ?? []).filter((o) => o.status === "QUEUED");
  const held = queued.filter((o) => o.queue?.stopReason != null);
  const waiting = queued.filter(
    (o) => o.queue?.stopReason == null && (o.queue?.assignedPickerId == null || o.queue.assignedPickerId === me.data?.id),
  );
  const current: PickTab = tab ?? (mine ? "mine" : "queue");

  // V1Y-3 (K3): rahbarga «Ruxsat yoʻq» oʻrniga panel kuzatuvi (faqat koʻrish)
  if (me.data && !allowed)
    return can(me.data, MONITOR_PERMISSION) ? (
      <PanelMonitorFallback kind="picking" />
    ) : (
      <ForbiddenState description={t("picking.forbidden")} />
    );

  // NQ: qatʼiy navbat — yigʻuvchi buyurtma tanlamaydi, «Keyingisini olish» navbat boshini beradi
  async function takeNext() {
    setPending(-1);
    setError(null);
    try {
      await ensureCsrf();
      const d = await unwrap(api.POST("/api/orders/pick/next"));
      await qc.invalidateQueries({ queryKey: ["orders"] });
      toast({ tone: "success", title: t("queue.taken", { number: d.number }) });
      setTab("mine");
    } catch (e) {
      setError(e);
    } finally {
      setPending(null);
    }
  }

  const err = describeError(error);
  const branchName = branches.data?.find((b) => b.id === me.data?.branchId)?.name;
  return (
    <>
      <h1 className="text-page-title">{t("picking.panelTitle")}</h1>
      {me.data ? <p className="mt-1 text-text-secondary">{[me.data.fullName, branchName].filter(Boolean).join(" · ")}</p> : null}
      <TodayStats />
      {err.message ? <Alert tone="danger" title={err.message} className="mb-4" /> : null}
      <Tabs
        aria-label={t("picking.panelTitle")}
        value={current}
        onChange={(k) => setTab(k as PickTab)}
        items={[
          { key: "queue", label: t("picking.queue"), count: waiting.length || undefined },
          { key: "mine", label: t("picking.mine"), count: mine ? 1 : undefined },
          { key: "done", label: t("picking.doneToday"), short: t("picking.doneTodayShort"), count: done.data?.length || undefined },
        ]}
      />
      <div className="mt-4">
        {current === "done" ? (
          <DoneToday query={done} />
        ) : queue.error ? (
          <ErrorState onRetry={() => queue.refetch()} />
        ) : queue.isPending ? (
          <Skeleton className="h-40 w-full" />
        ) : current === "mine" ? (
          mine ? (
            <ActivePick item={mine} now={now} />
          ) : (
            <Card>
              <EmptyState
                icon={PackageOpen}
                title={t("picking.emptyTitle")}
                description={t("picking.emptyHint")}
                action={
                  <Button variant="secondary" onClick={() => setTab("queue")}>
                    {t("picking.toQueue")}
                  </Button>
                }
              />
            </Card>
          )
        ) : (
          <NextPanel
            waiting={waiting}
            held={held}
            meId={me.data?.id ?? null}
            blocked={Boolean(mine)}
            pending={pending === -1}
            onNext={() => void takeNext()}
          />
        )}
      </div>
    </>
  );
}

/** «Bugungi natijam»: 4 ta karta (prototip): yigʻilgan, oʻz vaqtida, kechikkan, oʻrtacha vaqt. */
function TodayStats() {
  const t = useTranslations("orders");
  const today = useQuery({
    queryKey: ["reports", "pickers", "mine"],
    queryFn: () => unwrap(api.GET("/api/reports/pickers/mine")),
    refetchInterval: 60_000,
  });
  if (today.error) return null;
  const r = today.data;
  const items: [string, string, string][] = r
    ? [
        [t("picking.kDone"), formatQuantity(r.orders), ""],
        [t("picking.kOnTime"), formatQuantity(r.onTime), "text-success"],
        [t("picking.kLate"), formatQuantity(r.late), r.late > 0 ? "text-danger" : ""],
        [t("picking.kAvg"), r.orders > 0 ? t("picking.minutes", { n: formatQuantity(r.avgMinutes) }) : "—", ""],
      ]
    : [];
  return <StatCards title={t("myToday.title")} items={r ? items : null} />;
}

/** «Bugungi natijam» kartalari (Yigʻuvchi / Markirovkachi paneli): [nom, qiymat, rang klassi]. */
export function StatCards({ title, items }: { title: string; items: [string, string, string][] | null }) {
  return (
    <section className="mt-6 mb-6" aria-label={title}>
      <h2 className="mb-2 text-table font-semibold text-text-secondary">{title}</h2>
      {items ? (
        <div className={cn("grid grid-cols-2 gap-3", items.length > 4 ? "lg:grid-cols-5" : "lg:grid-cols-4")}>
          {items.map(([label, value, tone]) => (
            <div key={label} className="min-w-0 rounded-card border border-border bg-surface px-4 py-3">
              <div className="text-caption text-text-secondary">{label}</div>
              <div
                className={cn(
                  "mt-1 text-[24px] leading-8 font-semibold break-words tabular-nums max-sm:text-[20px] max-sm:leading-7",
                  tone,
                )}
              >
                {value}
              </div>
            </div>
          ))}
        </div>
      ) : (
        <Skeleton className="h-[72px] w-full" />
      )}
    </section>
  );
}

export function deliveryText(o: { deliveryType: string; deliveryDate?: string | null }, t: OrdersT): string {
  const kind = o.deliveryType === "PICKUP" ? t("list.pickup") : t("picking.deliver");
  return o.deliveryDate ? `${kind} · ${day(o.deliveryDate)}` : kind;
}

/** Navbat kartasi (prototip): raqam, mijoz, belgilar (Band / Yigʻish: N daqiqa / Markirovka), nakladnoy, qatorlar, yetkazish; «Tafsilot» — partiya rejasi. */
/** NQ: navbat paneli — tanlov roʻyxati yoʻq, faqat «Keyingisini olish» va sonlar (navbatda, shoshilinch, sizga berilgan, toʻxtatilgan). */
function NextPanel(props: {
  waiting: QueueItem[];
  held: QueueItem[];
  meId: number | null;
  blocked: boolean;
  pending: boolean;
  onNext: () => void;
}) {
  const t = useTranslations("orders");
  const urgent = props.waiting.filter((o) => o.queue?.urgent).length;
  const mine = props.waiting.filter((o) => o.queue?.assignedPickerId != null && o.queue.assignedPickerId === props.meId).length;
  const oldest = props.waiting.reduce<QueueItem | null>(
    (a, o) => (a == null || (o.queue?.waitingMinutes ?? 0) > (a.queue?.waitingMinutes ?? 0) ? o : a),
    null,
  );
  if (props.waiting.length === 0)
    return (
      <Card>
        <EmptyState
          icon={Inbox}
          title={t("picking.queueEmptyTitle")}
          description={props.held.length > 0 ? t("queue.onHoldCount", { n: props.held.length }) : t("picking.queueEmptyHint")}
        />
      </Card>
    );
  return (
    <Card>
      <div className="flex flex-col items-center gap-4 px-4 py-8 text-center">
        <h2 className="text-section-title">{t("queue.nextTitle")}</h2>
        <p className="max-w-md text-text-secondary">{t("queue.nextHint")}</p>
        <div className="flex flex-wrap justify-center gap-2">
          <Badge tone="info" icon={ListOrdered}>
            {t("queue.inQueue", { n: props.waiting.length })}
          </Badge>
          {urgent > 0 ? (
            <Badge tone="danger" icon={Zap}>
              {t("queue.urgentCount", { n: urgent })}
            </Badge>
          ) : null}
          {mine > 0 ? (
            <Badge tone="primary" icon={UserCheck}>
              {t("queue.assignedToMe", { n: mine })}
            </Badge>
          ) : null}
          {props.held.length > 0 ? (
            <Badge tone="warning" icon={CirclePause}>
              {t("queue.onHoldCount", { n: props.held.length })}
            </Badge>
          ) : null}
          {oldest ? <QueueBadges q={oldest.queue} compact /> : null}
        </div>
        {props.blocked ? (
          <span className="inline-flex items-center gap-1.5 text-table text-text-secondary">
            <Icon icon={Info} size="sm" />
            {t("queue.busyFirst")}
          </span>
        ) : (
          <Button size="lg" icon={Play} loading={props.pending} onClick={props.onNext}>
            {t("queue.next")}
          </Button>
        )}
      </div>
    </Card>
  );
}

type PlanLineData = {
  productId: number;
  location?: string | null;
  productCode: string;
  productName: string;
  qty: number;
  reserved: { batch: string; expiryDate: string; zone: string; qty: number }[];
};

function PlanLine({ line, t }: { line: PlanLineData; t: OrdersT }) {
  // KS5-4: kasr birlikda «dona» yozilmaydi — «1,250»
  const sc = useQtyScale().of(line.productId);
  const qty = (q: number) => (sc > 0 ? formatQuantity(q, sc) : t("picking.qty", { qty: formatQuantity(q) }));
  return (
    <>
      <div className="flex items-start justify-between gap-3">
        <span>
          <span className="font-mono text-text-secondary">{line.productCode}</span> {line.productName}
        </span>
        <span className="font-semibold whitespace-nowrap tabular-nums">{qty(line.qty)}</span>
      </div>
      {line.location ? (
        <div className="mt-1 flex items-center gap-1.5 text-table font-medium text-link">
          <Icon icon={MapPin} size="sm" />
          <span>
            {t("picking.location")}: {line.location}
          </span>
        </div>
      ) : null}
      {line.reserved.map((r) => (
        <div key={`${r.batch}-${r.zone}`} className="mt-1 flex flex-wrap gap-x-3 text-caption text-text-secondary">
          <span className="font-mono">{r.batch}</span>
          {hasExpiry(r.expiryDate) ? <span>{t("picking.exp", { date: day(r.expiryDate) })}</span> : null}
          <span>{r.zone}</span>
          <span className="tabular-nums">{qty(r.qty)}</span>
        </div>
      ))}
    </>
  );
}

const BY_PLACE_KEY = "yuzplus-pick-by-place";

/** «Joy boʻyicha saralash» — yigʻuvchining shaxsiy tanlovi (brauzerda). */
function readByPlace(): boolean {
  try {
    return localStorage.getItem(BY_PLACE_KEY) === "1";
  } catch {
    return false;
  }
}

function saveByPlace(v: boolean) {
  try {
    localStorage.setItem(BY_PLACE_KEY, v ? "1" : "0");
  } catch {
    /* saqlanmasa ham ishlaydi */
  }
}

/** Terish varagʻi yangi oynada ochiladi va oʻzi chop etish oynasini chaqiradi. */
function openPickSheet(ids: number[]) {
  void openFile(`/api/orders/pick-sheet/pdf?ids=${ids.join(",")}`);
}

function ActivePick({ item, now }: { item: QueueItem; now: Date }) {
  const tr = useTranslations("orders");
  const qc = useQueryClient();
  const id = item.id;
  const order = useOrder(id);
  const me = useMe();
  const forms = FORM_TYPES.filter((f) => (f.type === "WAREHOUSE" && can(me.data, "prices.view")) || f.type === "WAREHOUSE2");
  const [taken, setTaken] = useState<Record<number, boolean>>({});
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [other, setOther] = useState<Record<number, PickBatch>>({});
  const [choosing, setChoosing] = useState<{ id: number; name: string; qty: number } | null>(null);
  const [byPlace, setByPlace] = useState(readByPlace);
  const phone = usePhone();
  if (order.error) return <ErrorState error={order.error} onRetry={() => order.refetch()} />;
  if (!order.data) return <Skeleton className="h-40 w-full" />;
  const d = order.data;
  const deadline = item.deadline ? new Date(item.deadline) : null;
  const left = deadline ? clockLeft(deadline, now) : null;
  // Qator boʻyicha «Yigʻishga qaytarish»dan keyin — faqat shu qatorlar (SPEC 188)
  const ordered = repickLines(d);
  const hasPlaces = ordered.some((l) => l.location);
  const lines = byPlace && hasPlaces ? sortByLocation(ordered) : ordered;
  const all = lines.every((l) => taken[l.id]);
  const err = describeError(error);

  async function finish() {
    setPending(true);
    setError(null);
    try {
      await ensureCsrf();
      const r = await unwrap(
        api.POST("/api/orders/{id}/pick/finish", {
          params: { path: { id } },
          body: { lines: Object.entries(other).map(([lineId, b]) => ({ lineId: Number(lineId), batchId: b.batchId })) },
        }),
      );
      toast({ tone: "success", title: tr("picking.finished"), description: tr("picking.finishedHint", { number: r.number }) });
      await qc.invalidateQueries({ queryKey: ["orders"] });
      await qc.invalidateQueries({ queryKey: ["reports", "pickers", "mine"] });
    } catch (e) {
      setError(e);
    } finally {
      setPending(false);
    }
  }

  return (
    <section className={cn("rounded-card border bg-surface p-5", left?.over ? "border-danger" : "border-border")}>
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="min-w-0">
          <div className="font-mono text-table font-semibold">{d.number}</div>
          <div className="mt-0.5 text-subtitle">{d.customer}</div>
          <div className="mt-1 text-table text-text-secondary">
            {tr("picking.linesQty", { lines: formatQuantity(item.lines), qty: formatQuantity(item.totalQty) })} · {deliveryText(item, tr)}
          </div>
        </div>
        <Link
          href={`/orders/${id}`}
          className="inline-flex h-control-sm items-center gap-1.5 rounded-control border border-border px-3 text-table hover:bg-background"
        >
          <Icon icon={ArrowUpRight} size="sm" />
          {tr("picking.card")}
        </Link>
      </div>
      {left ? (
        <div
          role="timer"
          aria-live="off"
          className={cn(
            "mt-4 flex flex-col items-center rounded-card px-4 py-5 text-center",
            left.over ? "bg-danger-bg text-danger" : "bg-primary-soft text-link",
          )}
        >
          <span className="font-mono text-[44px] leading-[52px] font-semibold tabular-nums">{left.text}</span>
          <span className="text-table font-semibold">{left.over ? tr("picking.overT") : tr("picking.leftT")}</span>
          <span className="mt-1 text-caption text-text-secondary">
            {tr("picking.tSub", {
              n: item.pickMinutes ?? 0,
              at: item.pickStartedAt ? formatDateTime(new Date(item.pickStartedAt)).slice(-5) : "—",
            })}
          </span>
        </div>
      ) : null}
      {lines.length < d.lines.length ? (
        <Alert className="mt-3" tone="info" title={tr("picking.repickOnly", { count: lines.length })} />
      ) : null}
      {hasPlaces ? (
        <Checkbox
          className="mt-3"
          label={tr("picking.byPlace")}
          checked={byPlace}
          onChange={(v) => {
            setByPlace(v);
            saveByPlace(v);
          }}
        />
      ) : null}
      <ul className="mt-4 flex flex-col">
        {lines.map((l) => (
          <li key={l.id} className="flex items-start gap-3 border-t border-border py-3">
            <Checkbox
              aria-label={`${tr("picking.taken")}: ${l.productName}`}
              checked={Boolean(taken[l.id])}
              onChange={(v) => setTaken((m) => ({ ...m, [l.id]: v }))}
            />
            <div className="min-w-0 flex-1">
              {other[l.id] ? (
                <>
                  <PlanLine line={{ ...l, reserved: [] }} t={tr} />
                  <div className="mt-1 flex flex-wrap items-center gap-2">
                    <Badge tone="warning" icon={TriangleAlert}>
                      {tr("picking.otherBatch", { batch: batchLabel(other[l.id]) })}
                    </Badge>
                    <Button
                      size="sm"
                      variant="tertiary"
                      icon={Undo2}
                      onClick={() =>
                        setOther((m) => {
                          const next = { ...m };
                          delete next[l.id];
                          return next;
                        })
                      }
                    >
                      {tr("picking.revert")}
                    </Button>
                  </div>
                </>
              ) : (
                <>
                  <PlanLine line={l} t={tr} />
                  <Button
                    size="sm"
                    variant="tertiary"
                    icon={Replace}
                    className="mt-1"
                    onClick={() => setChoosing({ id: l.id, name: l.productName, qty: l.qty })}
                  >
                    {tr("picking.tookOther")}
                  </Button>
                </>
              )}
            </div>
          </li>
        ))}
      </ul>
      {err.message ? <Alert tone="danger" title={err.message} className="mt-3" /> : null}
      <p className="mt-3 text-caption text-text-secondary">
        {Object.keys(other).length > 0
          ? tr("picking.confirmHintOther", { count: formatQuantity(Object.keys(other).length) })
          : tr("picking.confirmHint")}
      </p>
      <div className="mt-3 flex flex-wrap items-center justify-end gap-2">
        <Button variant="secondary" icon={Printer} onClick={() => openPickSheet([id])}>
          {tr("picking.printPickSheet")}
        </Button>
        {forms.map((f) => (
          <Button
            key={f.type}
            variant="tertiary"
            icon={FileSpreadsheet}
            onClick={() => void downloadFile(`/api/orders/${id}/invoice-forms/${f.type}/xlsx`)}
          >
            {f.title}
          </Button>
        ))}
        <IssueButton orderId={id} />
        {phone ? null : (
          <Button icon={PackageCheck} disabled={!all} loading={pending} onClick={() => void finish()}>
            {tr("picking.finish")}
          </Button>
        )}
      </div>
      {phone ? (
        <MobileActionBar>
          <Button size="lg" icon={PackageCheck} disabled={!all} loading={pending} onClick={() => void finish()}>
            {tr("picking.finish")}
          </Button>
        </MobileActionBar>
      ) : null}
      <OtherBatchModal
        orderId={id}
        line={choosing}
        onPick={(b) => choosing && setOther((m) => ({ ...m, [choosing.id]: b }))}
        onClose={() => setChoosing(null)}
      />
    </section>
  );
}

/** Taymer matni (prototip): qolgan «MM:SS» yoki kechikish «+MM:SS». */
export function clockLeft(deadline: Date, now: Date): { text: string; over: boolean } {
  const ms = deadline.getTime() - now.getTime();
  const total = Math.floor(Math.abs(ms) / 1000);
  const m = Math.floor(total / 60);
  const sec = total % 60;
  const text = `${String(m).padStart(2, "0")}:${String(sec).padStart(2, "0")}`;
  return ms < 0 ? { text: `+${text}`, over: true } : { text, over: false };
}

/** «Bugun yakunlanganlar» (prototip): har buyurtma — raqam, mijoz, berilgan va sarflangan vaqt, natija, boshlandi–yakunlandi, muammolar. */
function DoneToday({ query }: { query: UseQueryResult<components["schemas"]["PickDoneItem"][]> }) {
  const t = useTranslations("orders");
  if (query.error) return <ErrorState error={query.error} onRetry={() => query.refetch()} />;
  if (query.isPending) return <Skeleton className="h-16 w-full" />;
  if (query.data.length === 0) {
    return (
      <Card>
        <EmptyState icon={CheckCircle2} title={t("picking.doneTodayEmpty")} description={t("picking.doneTodayHint")} />
      </Card>
    );
  }
  const hm = (iso: string | null | undefined) => (iso ? formatDateTime(new Date(iso)).slice(-5) : "—");
  return (
    <ul className="flex flex-col gap-2">
      {query.data.map((o) => {
        const spent = o.startedAt
          ? Math.max(0, Math.round((new Date(o.finishedAt).getTime() - new Date(o.startedAt).getTime()) / 60000))
          : null;
        const diff = o.minutes != null && spent != null ? o.minutes - spent : null;
        const cells: [string, React.ReactNode, string][] = [
          [t("picking.cNo"), o.number, "font-mono font-semibold"],
          [t("picking.cCust"), o.customer, "font-medium"],
          [t("picking.cGiven"), o.minutes != null ? t("picking.minutes", { n: o.minutes }) : "—", ""],
          [t("picking.cSpent"), spent != null ? t("picking.minutes", { n: spent }) : "—", ""],
          [
            t("picking.cRes"),
            !o.onTime && diff != null
              ? t("picking.resLate", { n: -diff })
              : diff != null && diff > 0
                ? t("picking.resEarly", { n: diff })
                : t("picking.onTime"),
            cn("font-semibold", o.onTime ? "text-success" : "text-danger"),
          ],
          [t("picking.cTime"), `${hm(o.startedAt)} – ${hm(o.finishedAt)}`, "text-text-secondary"],
          ...(o.issues > 0
            ? ([[t("picking.cIssues"), t("picking.issuesN", { n: o.issues }), "font-medium text-danger"]] as [
                string,
                React.ReactNode,
                string,
              ][])
            : []),
        ];
        return (
          <li
            key={o.id}
            className="grid grid-cols-2 gap-x-6 gap-y-2 rounded-card border border-border bg-surface px-4 py-3 md:grid-cols-4 xl:grid-cols-7"
          >
            {cells.map(([label, text, cls]) => (
              <div key={label} className="min-w-0">
                <div className="text-caption text-text-secondary">{label}</div>
                <div className={cn("truncate", cls)}>{text}</div>
              </div>
            ))}
          </li>
        );
      })}
    </ul>
  );
}
