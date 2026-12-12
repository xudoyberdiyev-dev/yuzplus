"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { AlarmClock, CirclePause, CirclePlay, Clock, Hourglass, UserCheck, Zap } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Badge, type Tone } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import type { LucideIcon } from "@/components/ui/icon";
import { Modal } from "@/components/ui/modal";
import { Select } from "@/components/ui/select";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { can } from "@/features/auth/can";
import { ensureCsrf, useMe } from "@/features/auth/session";
import { describeError } from "@/features/setup/form-error";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import type { OrdersT } from "./i18n";

/** NQ: buyurtmaning navbat holati (kutish, daraja, shoshilinch, toʻxtatish sababi, navbatsiz berilgan). */
export type QueueInfo = components["schemas"]["QueueInfo"];
export type QueueLevel = QueueInfo["level"];
export type StopReason = NonNullable<QueueInfo["stopReason"]>;
export type HoldReason = components["schemas"]["HoldRequest"]["reason"];

/** «Kutmoqda»: < 1 soat — daqiqa, < 1 kun — soat, aks holda kun va soat. */
export function waitText(minutes: number, t: OrdersT): string {
  if (minutes < 60) return t("queue.waitMin", { n: Math.max(0, minutes) });
  const hours = Math.floor(minutes / 60);
  if (hours < 24) return t("queue.waitHours", { n: hours });
  const days = Math.floor(hours / 24);
  const rest = hours % 24;
  return rest === 0 ? t("queue.waitDays", { n: days }) : t("queue.waitDaysHours", { d: days, h: rest });
}

/** Daraja → rang va ikonka (holat = ikonka + soʻz + rang). */
export const LEVEL_STYLE: Record<QueueLevel, { tone: Tone; icon: LucideIcon }> = {
  NORMAL: { tone: "neutral", icon: Clock },
  WARN: { tone: "warning", icon: Hourglass },
  ALERT: { tone: "danger", icon: AlarmClock },
};

/** Sabab qaysi rolga ochiq (server ham tekshiradi): ombor — «Tovar yoʻq», savdo — «Mijoz soʻradi», hammasi — «Boshqa». */
export function holdReasonsFor(perms: { warehouse: boolean; sales: boolean; manage: boolean }): HoldReason[] {
  const out: HoldReason[] = [];
  if (perms.warehouse || perms.manage) out.push("NO_STOCK");
  if (perms.sales || perms.manage) out.push("CUSTOMER_ASKED");
  if (perms.warehouse || perms.sales || perms.manage) out.push("OTHER");
  return out;
}

/** «Kutmoqda: N soat» (sariq/qizil chegaradan keyin rangli) + shoshilinch + toʻxtatish sababi — roʻyxat va panellar uchun. */
export function QueueBadges({ q, compact = false }: { q: QueueInfo | null | undefined; compact?: boolean }) {
  const t = useTranslations("orders");
  if (!q) return null;
  const style = LEVEL_STYLE[q.level];
  const wait = waitText(q.waitingMinutes, t);
  return (
    <span className="inline-flex flex-wrap items-center gap-1.5">
      {q.urgent ? (
        <Badge tone="danger" icon={Zap}>
          {t("queue.urgent")}
        </Badge>
      ) : null}
      <Badge tone={style.tone} icon={style.icon}>
        {compact ? wait : t("queue.waiting", { time: wait })}
      </Badge>
      {q.stopReason ? (
        <Badge tone="warning" icon={CirclePause}>
          {t(`queue.reason.${q.stopReason}`)}
        </Badge>
      ) : null}
    </span>
  );
}

/** Buyurtma kartasi: navbat holati va amallar (Shoshilinch, Navbatsiz berish, Toʻxtatish / Davom ettirish) — ruxsat boʻyicha. */
export function QueuePanel({ doc }: { doc: components["schemas"]["OrderDetail"] | null }) {
  const t = useTranslations("orders");
  const me = useMe();
  const qc = useQueryClient();
  const [dialog, setDialog] = useState<"urgent" | "assign" | "assignMarker" | "hold" | null>(null);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<unknown>(null);
  if (!doc || !doc.queue) return null;
  const q = doc.queue;
  const open = doc.status === "PENDING_APPROVAL" || doc.status === "QUEUED";
  // Q12-1: «Markirovkada» (boshlanmagan) buyurtmani markirovkachiga navbatsiz berish
  const marking = doc.status === "MARKING";
  const perms = {
    urgent: can(me.data, "orders.urgent"),
    assign: can(me.data, "orders.outOfQueue"),
    hold: can(me.data, "orders.hold") || can(me.data, "orders.manage"),
  };
  const reasons = holdReasonsFor({
    warehouse: can(me.data, "picking.do") || can(me.data, "orders.check") || can(me.data, "orders.queue"),
    sales: can(me.data, "orders.create"),
    manage: can(me.data, "orders.manage"),
  });
  const manualHold = q.stopReason === "NO_STOCK" || q.stopReason === "CUSTOMER_ASKED" || q.stopReason === "OTHER";

  async function refresh() {
    await qc.invalidateQueries({ queryKey: ["orders"] });
  }

  async function run(action: () => Promise<unknown>, done: string) {
    setPending(true);
    setError(null);
    try {
      await ensureCsrf();
      await action();
      await refresh();
      toast({ tone: "success", title: done });
      setDialog(null);
    } catch (e) {
      setError(e);
    } finally {
      setPending(false);
    }
  }

  const err = describeError(error);
  return (
    <section aria-label={t("queue.title")} className="flex flex-col gap-3 rounded-card border border-border bg-surface p-4">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="flex flex-wrap items-center gap-2">
          <QueueBadges q={q} />
          <span className="text-table text-text-secondary">{t("queue.limits", { warn: q.warnHours, alert: q.alertHours })}</span>
        </div>
        {marking && perms.assign ? (
          <Button variant="secondary" icon={UserCheck} onClick={() => setDialog("assignMarker")}>
            {t("queue.assignMarker")}
          </Button>
        ) : null}
        {open ? (
          <div className="flex flex-wrap gap-2">
            {perms.urgent ? (
              <Button variant="secondary" icon={Zap} onClick={() => setDialog("urgent")}>
                {q.urgent ? t("queue.urgentOff") : t("queue.urgentOn")}
              </Button>
            ) : null}
            {perms.assign && doc.status === "QUEUED" && doc.pickMinutes != null && !manualHold ? (
              <Button variant="secondary" icon={UserCheck} onClick={() => setDialog("assign")}>
                {t("queue.assign")}
              </Button>
            ) : null}
            {perms.hold && manualHold ? (
              <Button
                variant="secondary"
                icon={CirclePlay}
                loading={pending && dialog === null}
                onClick={() =>
                  void run(() => unwrap(api.POST("/api/orders/{id}/release", { params: { path: { id: doc.id } } })), t("queue.released"))
                }
              >
                {t("queue.release")}
              </Button>
            ) : perms.hold && reasons.length > 0 ? (
              <Button variant="secondary" icon={CirclePause} onClick={() => setDialog("hold")}>
                {t("queue.hold")}
              </Button>
            ) : null}
          </div>
        ) : null}
      </div>
      {q.urgent && q.urgentReason ? (
        <p className="text-table text-text-secondary">{t("queue.urgentWhy", { reason: q.urgentReason })}</p>
      ) : null}
      {manualHold && q.stopNote ? <p className="text-table text-text-secondary">{t("queue.holdWhy", { note: q.stopNote })}</p> : null}
      {q.assignedPicker ? (
        <p className="inline-flex items-center gap-1.5 text-table text-text-secondary">
          <UserCheck size={14} strokeWidth={1.5} aria-hidden />
          {t("queue.assignedTo", { name: q.assignedPicker, reason: q.assignedReason ?? "" })}
          {perms.assign && doc.status === "QUEUED" ? (
            <Button
              variant="tertiary"
              size="sm"
              onClick={() =>
                void run(
                  () => unwrap(api.DELETE("/api/orders/{id}/assign-picker", { params: { path: { id: doc.id } } })),
                  t("queue.unassigned"),
                )
              }
            >
              {t("queue.unassign")}
            </Button>
          ) : null}
        </p>
      ) : null}
      {q.level === "ALERT" ? <Alert tone="danger" title={t("queue.alertHint", { hours: q.alertHours })} /> : null}
      {err.message && dialog === null ? <Alert tone="danger" title={err.message} /> : null}
      {dialog === "urgent" ? (
        <UrgentDialog
          on={!q.urgent}
          pending={pending}
          error={err.message ?? undefined}
          onClose={() => setDialog(null)}
          onSubmit={(reason) =>
            void run(
              () => unwrap(api.POST("/api/orders/{id}/urgent", { params: { path: { id: doc.id } }, body: { urgent: !q.urgent, reason } })),
              q.urgent ? t("queue.urgentRemoved") : t("queue.urgentSet"),
            )
          }
        />
      ) : null}
      {dialog === "assign" ? (
        <AssignDialog
          branchId={doc.branchId}
          pending={pending}
          error={err.message ?? undefined}
          onClose={() => setDialog(null)}
          onSubmit={(pickerId, reason) =>
            void run(
              () => unwrap(api.POST("/api/orders/{id}/assign-picker", { params: { path: { id: doc.id } }, body: { pickerId, reason } })),
              t("queue.assigned"),
            )
          }
        />
      ) : null}
      {dialog === "assignMarker" ? (
        <AssignDialog
          branchId={doc.branchId}
          marker
          pending={pending}
          error={err.message ?? undefined}
          onClose={() => setDialog(null)}
          onSubmit={(markerId, reason) =>
            void run(
              () => unwrap(api.POST("/api/marking/orders/{id}/assign", { params: { path: { id: doc.id } }, body: { markerId, reason } })),
              t("queue.assigned"),
            )
          }
        />
      ) : null}
      {dialog === "hold" ? (
        <HoldDialog
          reasons={reasons}
          pending={pending}
          error={err.message ?? undefined}
          onClose={() => setDialog(null)}
          onSubmit={(reason, note) =>
            void run(
              () =>
                unwrap(api.POST("/api/orders/{id}/hold", { params: { path: { id: doc.id } }, body: { reason, note: note || undefined } })),
              t("queue.held"),
            )
          }
        />
      ) : null}
    </section>
  );
}

function UrgentDialog(props: { on: boolean; pending: boolean; error?: string; onClose: () => void; onSubmit: (reason: string) => void }) {
  const t = useTranslations("orders");
  const [reason, setReason] = useState("");
  return (
    <Modal
      open
      onClose={props.onClose}
      title={props.on ? t("queue.urgentOnTitle") : t("queue.urgentOffTitle")}
      size="sm"
      primaryAction={{
        label: props.on ? t("queue.urgentOn") : t("queue.urgentOff"),
        onClick: () => props.onSubmit(reason.trim()),
        loading: props.pending,
        disabled: reason.trim() === "",
      }}
    >
      <p className="mb-3 text-text-secondary">{props.on ? t("queue.urgentOnHint") : t("queue.urgentOffHint")}</p>
      <TextField label={t("queue.reasonLabel")} value={reason} onChange={setReason} maxLength={300} required />
      {props.error ? <Alert tone="danger" title={props.error} className="mt-3" /> : null}
    </Modal>
  );
}

function AssignDialog(props: {
  branchId: number;
  /** Q12-1: markirovkachiga (aks holda — yigʻuvchiga). */
  marker?: boolean;
  pending: boolean;
  error?: string;
  onClose: () => void;
  onSubmit: (pickerId: number, reason: string) => void;
}) {
  const t = useTranslations("orders");
  const [picker, setPicker] = useState<string | null>(null);
  const [reason, setReason] = useState("");
  const pickers = useQuery({
    queryKey: ["orders", props.marker ? "markers" : "pickers", props.branchId],
    queryFn: () =>
      props.marker
        ? unwrap(api.GET("/api/marking/markers", { params: { query: { branchId: props.branchId } } }))
        : unwrap(api.GET("/api/orders/pickers", { params: { query: { branchId: props.branchId } } })),
  });
  const options = (pickers.data ?? []).map((p) => ({
    value: String(p.id),
    label: p.name,
    sub: p.busyWith ? t("queue.pickerBusy", { number: p.busyWith }) : t("queue.pickerFree"),
    meta: p.assigned > 0 ? t("queue.pickerAssigned", { n: p.assigned }) : undefined,
  }));
  return (
    <Modal
      open
      onClose={props.onClose}
      title={props.marker ? t("queue.assignMarkerTitle") : t("queue.assignTitle")}
      size="sm"
      primaryAction={{
        label: t("queue.assign"),
        onClick: () => picker && props.onSubmit(Number(picker), reason.trim()),
        loading: props.pending,
        disabled: !picker || reason.trim() === "",
      }}
    >
      <p className="mb-3 text-text-secondary">{props.marker ? t("queue.assignMarkerHint") : t("queue.assignHint")}</p>
      <div className="flex flex-col gap-3">
        <Select
          label={props.marker ? t("queue.marker") : t("queue.picker")}
          options={options}
          value={picker}
          onChange={setPicker}
          loading={pickers.isPending}
          required
        />
        <TextField label={t("queue.reasonLabel")} value={reason} onChange={setReason} maxLength={300} required />
      </div>
      {props.error ? <Alert tone="danger" title={props.error} className="mt-3" /> : null}
    </Modal>
  );
}

function HoldDialog(props: {
  reasons: HoldReason[];
  pending: boolean;
  error?: string;
  onClose: () => void;
  onSubmit: (reason: HoldReason, note: string) => void;
}) {
  const t = useTranslations("orders");
  const [reason, setReason] = useState<HoldReason | null>(props.reasons.length === 1 ? props.reasons[0] : null);
  const [note, setNote] = useState("");
  const needNote = reason === "OTHER";
  return (
    <Modal
      open
      onClose={props.onClose}
      title={t("queue.holdTitle")}
      size="sm"
      primaryAction={{
        label: t("queue.hold"),
        onClick: () => reason && props.onSubmit(reason, note.trim()),
        loading: props.pending,
        disabled: !reason || (needNote && note.trim() === ""),
      }}
    >
      <p className="mb-3 text-text-secondary">{t("queue.holdHint")}</p>
      <div className="flex flex-col gap-3">
        <Select
          label={t("queue.reasonLabel")}
          options={props.reasons.map((r) => ({ value: r, label: t(`queue.reason.${r}`) }))}
          value={reason}
          onChange={(v) => setReason(v as HoldReason | null)}
          required
        />
        <TextField
          label={needNote ? t("queue.noteRequired") : t("queue.note")}
          value={note}
          onChange={setNote}
          maxLength={300}
          required={needNote}
        />
      </div>
      {props.error ? <Alert tone="danger" title={props.error} className="mt-3" /> : null}
    </Modal>
  );
}
