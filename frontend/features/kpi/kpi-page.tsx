"use client";

import { Download, Pencil, Plus, Target, Trash2, Users } from "lucide-react";
import Link from "next/link";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Modal } from "@/components/ui/modal";
import { RowMenu } from "@/components/ui/row-menu";
import { Select } from "@/components/ui/select";
import { EmptyState, ErrorState, ForbiddenState } from "@/components/ui/system-states";
import { Table, type TableColumn } from "@/components/ui/table";
import { Tabs } from "@/components/ui/tabs";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { can } from "@/features/auth/can";
import { useMe } from "@/features/auth/session";
import { formatIsoDate, parseUzDate, todayTashkent } from "@/features/counterparties/api";
import { useUnassignedCustomers, useZoneOperatorOptions } from "@/features/sales-zones/api";
import { useThresholds } from "@/features/settings/thresholds";
import { describeError } from "@/features/setup/form-error";
import { formatMoney } from "@/lib/format";
import {
  KPI_PLAN,
  KPI_VIEW,
  kpiExportHref,
  monthRange,
  useOperatorsKpi,
  useRemovePlan,
  useSalesPlans,
  useSavePlan,
  weekRange,
  type PlanBody,
  type PlanKind,
} from "./api";
import { KpiProgress, KpiToneBadge, type KpiTone } from "./kpi-tone";

type OperatorRow = {
  operatorId: number;
  operator: string;
  zones: string[];
  plan?: string;
  sales: string;
  percent: number;
  tone: string;
  cash: string;
  debt: string;
  kpi: string;
};
type Plan = {
  id: number;
  operatorId: number;
  operator: string;
  periodKind: PlanKind;
  dateFrom: string;
  dateTo: string;
  planAmount: string;
  kpiPct: string;
  overPct: string;
  note?: string;
  started: boolean;
};

/** OK6: «Operatorlar KPI» (Direktor) — davr filtri, jadval, Excel; «Savdo rejalari» — roʻyxat, yaratish/tahrirlash. */
export function KpiPage() {
  const t = useTranslations("kpi");
  const me = useMe();
  const canView = can(me.data, KPI_VIEW);
  const canPlan = can(me.data, KPI_PLAN);
  const [tab, setTab] = useState(canView ? "operators" : "plans");
  if (me.data && !canView && !canPlan) return <ForbiddenState description={t("forbidden")} />;
  return (
    <div className="flex min-w-0 flex-col gap-4">
      <div>
        <h1 className="text-page-title">{t("title")}</h1>
        <p className="mt-1 text-body text-text-secondary">{t("sub")}</p>
      </div>
      <Tabs
        aria-label={t("title")}
        items={[...(canView ? [{ key: "operators", label: t("tabs.operators") }] : []), { key: "plans", label: t("tabs.plans") }]}
        value={tab}
        onChange={setTab}
      />
      {tab === "operators" && canView ? <OperatorsTab /> : <PlansTab canEdit={canPlan} />}
    </div>
  );
}

function OperatorsTab() {
  const t = useTranslations("kpi");
  const [m0, m1] = monthRange(todayTashkent());
  const [from, setFrom] = useState(formatIsoDate(m0));
  const [to, setTo] = useState(formatIsoDate(m1));
  const f = parseUzDate(from);
  const tt = parseUzDate(to);
  const valid = !!f && !!tt && f <= tt;
  const q = useOperatorsKpi(f ?? m0, tt ?? m1, valid);
  const unassigned = useUnassignedCustomers(true);
  const u = unassigned.data;

  const columns: TableColumn<OperatorRow>[] = [
    { key: "operator", title: t("col.operator"), render: (r) => <span className="font-medium">{r.operator}</span> },
    { key: "zones", title: t("col.zones"), render: (r) => (r.zones.length ? r.zones.join(", ") : "—") },
    { key: "plan", title: t("col.plan"), align: "right", render: (r) => (r.plan ? formatMoney(r.plan) : "—") },
    { key: "sales", title: t("col.sales"), align: "right", render: (r) => formatMoney(r.sales) },
    {
      key: "percent",
      title: t("col.percent"),
      width: 220,
      render: (r) => (
        <div className="flex flex-col gap-1">
          <div className="flex items-center gap-2">
            <KpiProgress percent={r.percent} tone={r.tone as KpiTone} label={t("col.percent")} />
            <span className="w-12 shrink-0 text-right tabular-nums">{r.plan ? `${r.percent}%` : "—"}</span>
          </div>
          <KpiToneBadge tone={r.tone as KpiTone} />
        </div>
      ),
    },
    { key: "cash", title: t("col.cash"), align: "right", render: (r) => formatMoney(r.cash) },
    { key: "debt", title: t("col.debt"), align: "right", render: (r) => formatMoney(r.debt) },
    { key: "kpi", title: t("col.kpi"), align: "right", render: (r) => <span className="font-semibold">{formatMoney(r.kpi)}</span> },
  ];

  return (
    <div className="flex flex-col gap-3">
      {u && (u.withoutZone > 0 || u.zoneWithoutOperator > 0) ? (
        <Alert tone="warning" title={t("unassigned", { n: u.withoutZone, m: u.zoneWithoutOperator })}>
          <Link href="/sales-zones" className="font-medium text-link hover:underline">
            {t("unassignedAction")}
          </Link>
        </Alert>
      ) : null}
      <div className="flex flex-wrap items-end gap-3">
        <div className="w-40">
          <TextField variant="date" label={t("from")} value={from} onChange={setFrom} placeholder="KK.OO.YYYY" />
        </div>
        <div className="w-40">
          <TextField
            variant="date"
            label={t("to")}
            value={to}
            onChange={setTo}
            placeholder="KK.OO.YYYY"
            error={f && tt && f > tt ? t("periodErr") : undefined}
          />
        </div>
        <Button
          variant="secondary"
          icon={Download}
          disabled={!valid}
          onClick={() => valid && window.location.assign(kpiExportHref(f ?? m0, tt ?? m1))}
        >
          {t("export")}
        </Button>
      </div>
      {q.error ? (
        <ErrorState onRetry={() => q.refetch()} />
      ) : (
        <Table
          caption={t("tabs.operators")}
          columns={columns}
          rows={(q.data?.rows ?? []) as OperatorRow[]}
          rowKey={(r) => String(r.operatorId)}
          loading={q.isPending && valid}
          emptyState={<EmptyState icon={Users} title={t("emptyT")} description={t("emptyD")} />}
        />
      )}
      {q.data && q.data.rows.length ? (
        <div className="flex flex-wrap justify-end gap-6 text-body">
          <span>
            {t("total")} · {t("col.sales")}: <b className="tabular-nums">{formatMoney(q.data.totalSales)}</b>
          </span>
          <span>
            {t("col.cash")}: <b className="tabular-nums">{formatMoney(q.data.totalCash)}</b>
          </span>
          <span>
            {t("col.kpi")}: <b className="tabular-nums">{formatMoney(q.data.totalKpi)}</b>
          </span>
        </div>
      ) : null}
    </div>
  );
}

function PlansTab({ canEdit }: { canEdit: boolean }) {
  const t = useTranslations("kpi.plans");
  const q = useSalesPlans(true);
  const [editing, setEditing] = useState<Plan | "new" | null>(null);
  const [removing, setRemoving] = useState<Plan | null>(null);

  const columns: TableColumn<Plan>[] = [
    { key: "operator", title: t("col.operator"), render: (p) => <span className="font-medium">{p.operator}</span> },
    {
      key: "period",
      title: t("col.period"),
      render: (p) => (
        <span className="tabular-nums">
          {formatIsoDate(p.dateFrom)} – {formatIsoDate(p.dateTo)}
        </span>
      ),
    },
    { key: "kind", title: t("col.kind"), render: (p) => t(`kind.${p.periodKind}`) },
    { key: "amount", title: t("col.amount"), align: "right", render: (p) => formatMoney(p.planAmount) },
    { key: "kpi", title: t("col.kpiPct"), align: "right", render: (p) => `${p.kpiPct.replace(".", ",")}%` },
    { key: "over", title: t("col.overPct"), align: "right", render: (p) => `${p.overPct.replace(".", ",")}%` },
    {
      key: "status",
      title: t("col.status"),
      render: (p) => (p.started ? <Badge tone="info">{t("started")}</Badge> : <Badge tone="neutral">{t("upcoming")}</Badge>),
    },
  ];

  return (
    <div className="flex flex-col gap-3">
      {canEdit ? (
        <div className="flex justify-end">
          <Button icon={Plus} onClick={() => setEditing("new")}>
            {t("add")}
          </Button>
        </div>
      ) : null}
      {q.error ? (
        <ErrorState onRetry={() => q.refetch()} />
      ) : (
        <Table
          caption={t("add")}
          columns={columns}
          rows={(q.data ?? []) as Plan[]}
          rowKey={(p) => String(p.id)}
          loading={q.isPending}
          onRowClick={canEdit ? (p) => setEditing(p) : undefined}
          rowActions={
            canEdit
              ? (p) => (
                  <RowMenu
                    items={[
                      {
                        key: "edit",
                        label: t("edit"),
                        icon: <Pencil size={16} strokeWidth={1.5} aria-hidden />,
                        onSelect: () => setEditing(p),
                      },
                      {
                        key: "remove",
                        label: t("remove"),
                        icon: <Trash2 size={16} strokeWidth={1.5} aria-hidden />,
                        onSelect: () => setRemoving(p),
                      },
                    ]}
                  />
                )
              : undefined
          }
          emptyState={
            <EmptyState
              icon={Target}
              title={t("emptyT")}
              description={t("emptyD")}
              action={
                canEdit ? (
                  <Button icon={Plus} onClick={() => setEditing("new")}>
                    {t("add")}
                  </Button>
                ) : undefined
              }
            />
          }
        />
      )}
      {editing ? <PlanDialog plan={editing === "new" ? null : editing} onClose={() => setEditing(null)} /> : null}
      {removing ? <RemovePlanDialog plan={removing} onClose={() => setRemoving(null)} /> : null}
    </div>
  );
}

const MONEY_RE = /^\d{1,3}(\.\d{3})*(,\d{1,2})?$|^\d+([.,]\d{1,2})?$/;
const PCT_RE = /^\d{1,3}([.,]\d{1,2})?$/;

/** «100.000.000» / «100000000,50» → «100000000.50». */
function moneyInput(v: string): string | null {
  const s = v.replace(/\s/g, "");
  if (!MONEY_RE.test(s)) return null;
  const c = s.includes(",") ? s.replace(/\./g, "").replace(",", ".") : /^\d{1,3}(\.\d{3})+$/.test(s) ? s.replace(/\./g, "") : s;
  return Number(c) > 0 ? c : null;
}

function pctInput(v: string): string | null {
  const s = v.replace(/\s/g, "");
  if (!PCT_RE.test(s)) return null;
  const c = s.replace(",", ".");
  return Number(c) <= 100 ? c : null;
}

function PlanDialog({ plan, onClose }: { plan: Plan | null; onClose: () => void }) {
  const t = useTranslations("kpi.plans");
  const def = useThresholds().kpiDefaultPct;
  const ops = useZoneOperatorOptions(true);
  const save = useSavePlan();
  const today = todayTashkent();
  const [m0, m1] = monthRange(today);
  const [operator, setOperator] = useState<string | null>(plan ? String(plan.operatorId) : null);
  const [kind, setKind] = useState<PlanKind>(plan?.periodKind ?? "MONTH");
  const [from, setFrom] = useState(formatIsoDate(plan?.dateFrom ?? m0));
  const [to, setTo] = useState(formatIsoDate(plan?.dateTo ?? m1));
  const [amount, setAmount] = useState(plan ? formatMoney(plan.planAmount).replace(/,00$/, "") : "");
  const [kpi, setKpi] = useState((plan?.kpiPct ?? def).replace(".", ","));
  const [over, setOver] = useState(plan ? plan.overPct.replace(".", ",") : "");
  const [note, setNote] = useState(plan?.note ?? "");
  const [tried, setTried] = useState(false);
  const err = describeError(save.error);

  const f = parseUzDate(from);
  const tt = parseUzDate(to);
  const e = {
    operator: operator ? undefined : t("req"),
    from: f ? undefined : t("req"),
    to: !tt ? t("req") : f && tt < f ? t("badPeriod") : undefined,
    amount: !amount.trim() ? t("req") : moneyInput(amount) ? undefined : t("badAmount"),
    kpi: !kpi.trim() ? t("req") : pctInput(kpi) ? undefined : t("badPct"),
    over: !over.trim() ? t("req") : pctInput(over) ? undefined : t("badPct"),
  };
  const show = (k: keyof typeof e) => (tried ? e[k] : undefined);

  function setPeriod(k: PlanKind) {
    setKind(k);
    const base = f ?? today;
    if (k === "MONTH") {
      const [a, b] = monthRange(base);
      setFrom(formatIsoDate(a));
      setTo(formatIsoDate(b));
    } else if (k === "WEEK") {
      const [a, b] = weekRange(base);
      setFrom(formatIsoDate(a));
      setTo(formatIsoDate(b));
    }
  }

  function submit() {
    setTried(true);
    if (Object.values(e).some(Boolean) || !operator || !f || !tt) return;
    const body: PlanBody = {
      operatorId: Number(operator),
      periodKind: kind,
      dateFrom: f,
      dateTo: tt,
      planAmount: moneyInput(amount) ?? "",
      kpiPct: pctInput(kpi) ?? "",
      overPct: pctInput(over) ?? "",
      note: note.trim() || undefined,
    };
    save.mutate(
      { id: plan?.id, body },
      { onSuccess: () => (toast({ tone: "success", title: plan ? t("saved") : t("created") }), onClose()) },
    );
  }

  return (
    <Modal
      open
      onClose={onClose}
      title={plan ? t("titleEdit") : t("titleNew")}
      primaryAction={{ label: t("save"), loading: save.isPending, onClick: submit }}
    >
      <div className="grid grid-cols-2 gap-4">
        {plan?.started ? <Alert tone="info" title={t("startedWarn")} className="col-span-2" /> : null}
        <div className="col-span-2">
          <Select
            label={t("operator")}
            required
            value={operator}
            onChange={setOperator}
            error={show("operator")}
            options={(ops.data ?? []).map((o) => ({ value: String(o.id), label: o.name, sub: o.branch ?? undefined }))}
          />
        </div>
        <div className="col-span-2">
          <Select
            label={t("periodKind")}
            required
            value={kind}
            onChange={(v) => setPeriod((v ?? "MONTH") as PlanKind)}
            options={(["MONTH", "WEEK", "CUSTOM"] as const).map((k) => ({ value: k, label: t(`kind.${k}`) }))}
          />
        </div>
        <TextField
          variant="date"
          label={t("from")}
          required
          value={from}
          onChange={setFrom}
          placeholder="KK.OO.YYYY"
          error={show("from")}
        />
        <TextField variant="date" label={t("to")} required value={to} onChange={setTo} placeholder="KK.OO.YYYY" error={show("to")} />
        <div className="col-span-2">
          <TextField label={t("amount")} required value={amount} onChange={setAmount} inputMode="decimal" error={show("amount")} />
        </div>
        <TextField
          label={t("kpiPct")}
          required
          value={kpi}
          onChange={setKpi}
          inputMode="decimal"
          hint={t("kpiHint", { p: def.replace(".", ",") })}
          error={show("kpi")}
        />
        <TextField
          label={t("overPct")}
          required
          value={over}
          onChange={setOver}
          inputMode="decimal"
          hint={t("overHint")}
          error={show("over")}
        />
        <div className="col-span-2">
          <TextField label={t("note")} value={note} onChange={setNote} />
        </div>
        {err.message ? <Alert tone="danger" title={err.message} className="col-span-2" /> : null}
      </div>
    </Modal>
  );
}

function RemovePlanDialog({ plan, onClose }: { plan: Plan; onClose: () => void }) {
  const t = useTranslations("kpi.plans");
  const remove = useRemovePlan();
  const [reason, setReason] = useState("");
  const [tried, setTried] = useState(false);
  const err = describeError(remove.error);
  return (
    <Modal
      open
      tone="danger"
      onClose={onClose}
      title={t("removeTitle")}
      primaryAction={{
        label: t("removeAction"),
        loading: remove.isPending,
        onClick: () => {
          setTried(true);
          if (!reason.trim()) return;
          remove.mutate(
            { id: plan.id, reason: reason.trim() },
            { onSuccess: () => (toast({ tone: "success", title: t("removed") }), onClose()) },
          );
        },
      }}
    >
      <div className="flex flex-col gap-3">
        <p className="text-body">
          {plan.operator} · {formatIsoDate(plan.dateFrom)} – {formatIsoDate(plan.dateTo)}. {t("removeText")}
        </p>
        <TextField
          label={t("removeReason")}
          required
          value={reason}
          onChange={setReason}
          error={tried && !reason.trim() ? t("reasonReq") : undefined}
        />
        {err.message ? <Alert tone="danger" title={err.message} /> : null}
      </div>
    </Modal>
  );
}
