"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { AlertTriangle, CircleCheck, Clock, History, PackageOpen, Wallet } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { Modal } from "@/components/ui/modal";
import { Select } from "@/components/ui/select";
import { EmptyState, ErrorState, ForbiddenState } from "@/components/ui/system-states";
import { Table, type TableColumn } from "@/components/ui/table";
import { Tabs } from "@/components/ui/tabs";
import { toast } from "@/components/ui/toast";
import { can } from "@/features/auth/can";
import { useMe } from "@/features/auth/session";
import { useFeature } from "@/features/auth/use-feature";
import { api, ApiError, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { formatDateTime, formatMoney, formatQuantity } from "@/lib/format";
import { useQtyScale } from "@/features/qty/use-qty-scale";
import { useBranchStore } from "@/lib/stores/branch";
import {
  CUSTODY_TABS,
  CUSTOMER_KINDS,
  type CustodyTab,
  DEBT_ROLES,
  type DebtRole,
  daysTone,
  entrySign,
  formatIsoDay,
  groupDebts,
  hasDebt,
  inHand,
  MIN_DAYS,
  oneOf,
  overdueTone,
  PAYMENT_TYPES,
} from "./custody-model";

type Balance = components["schemas"]["CustodyBalance"];
type Entry = components["schemas"]["CustodyEntry"];
type Goods = components["schemas"]["CustodyGoods"];
type Unallocated = components["schemas"]["UnallocatedMoney"];
type WaybillDebt = components["schemas"]["WaybillDebt"];
type ReconCase = components["schemas"]["ReconCase"];

/** Javobgarlik koʻrish huquqi: kamomad/kassa nazoratchilari yoki Direktor (backend bilan bir xil). */
export const CUSTODY_ANY = ["shortage.view", "approvals.director"] as const;

/**
 * V2-M4-5: «Javobgarlik» paneli — har soʻm va har quti kimning qoʻlida: haydovchilardagi pul (M4-2 jurnalidan), haydovchilardagi
 * qaytgan tovar (M4-3), taqsimlanmagan pullar (M4-4), yuk xati boʻyicha qarz va odam kartalari (M4-5 2-qism). Faqat «Yangi imkoniyatlar» kaliti yoqilganda.
 */
export function CustodyPage() {
  const t = useTranslations("custody");
  const me = useMe();
  const v2 = useFeature("new_features");
  const selected = useBranchStore((s) => s.branchId);
  const allowed = !!me.data && v2 && CUSTODY_ANY.some((p) => can(me.data, p));
  const branchId = me.data?.allBranches ? (selected ?? null) : (me.data?.branchId ?? null);
  const [tab, setTab] = useState<CustodyTab>("waybills");

  if (me.data && !allowed) return <ForbiddenState />;

  return (
    <div className="flex flex-col gap-4">
      <div className="flex flex-col gap-1">
        <h1 className="text-page-title">{t("title")}</h1>
        <p className="text-table text-text-secondary">{t("subtitle")}</p>
      </div>
      <Tabs
        aria-label={t("title")}
        value={tab}
        onChange={(v) => setTab(v as CustodyTab)}
        items={CUSTODY_TABS.filter((k) => k !== "disputes" || can(me.data, "recon.view")).map((k) => ({ key: k, label: t(`tab.${k}`) }))}
      />
      {allowed ? (
        tab === "waybills" ? (
          <WaybillsTab branchId={branchId} />
        ) : tab === "drivers" ? (
          <DriversTab branchId={branchId} />
        ) : tab === "disputes" ? (
          <DisputesTab branchId={branchId} canResolve={can(me.data, "recon.create")} />
        ) : tab === "goods" ? (
          <GoodsTab branchId={branchId} />
        ) : (
          <UnallocatedTab branchId={branchId} />
        )
      ) : null}
    </div>
  );
}

function DriversTab({ branchId }: { branchId: number | null }) {
  const t = useTranslations("custody");
  const [journal, setJournal] = useState<Balance | null>(null);
  const q = useQuery({
    queryKey: ["custody", "balances", branchId],
    queryFn: () => unwrap(api.GET("/api/custody/balances", { params: { query: { type: "DRIVER", branchId: branchId ?? undefined } } })),
  });
  if (q.isError) {
    return (
      <Card>
        <ErrorState onRetry={() => void q.refetch()} />
      </Card>
    );
  }
  const cols: TableColumn<Balance>[] = [
    { key: "name", title: t("cDriver"), wrap: true },
    {
      key: "balance",
      title: t("cInHand"),
      align: "right",
      render: (r) => <span className={inHand(r.balance) ? "font-semibold text-danger" : undefined}>{formatMoney(r.balance)}</span>,
    },
    { key: "lastAt", title: t("cLastMove"), render: (r) => formatDateTime(new Date(r.lastAt)) },
  ];
  return (
    <section className="flex flex-col gap-2">
      <p className="text-table text-text-secondary">{t("driversHint")}</p>
      <Table
        caption={t("tab.drivers")}
        columns={cols}
        rows={q.data ?? []}
        rowKey={(r) => `${r.branchId}-${r.id}`}
        loading={q.isLoading}
        rowActions={(r) => (
          <Button size="sm" variant="secondary" icon={History} onClick={() => setJournal(r)}>
            {t("journal")}
          </Button>
        )}
        emptyState={<EmptyState icon={CircleCheck} title={t("driversEmpty")} description={t("driversEmptyHint")} />}
      />
      {journal ? <JournalDialog holder={journal} onClose={() => setJournal(null)} /> : null}
    </section>
  );
}

function JournalDialog({ holder, onClose }: { holder: Balance; onClose: () => void }) {
  const t = useTranslations("custody");
  const q = useQuery({
    queryKey: ["custody", "entries", holder.type, holder.id, holder.branchId],
    queryFn: () =>
      unwrap(api.GET("/api/custody/entries", { params: { query: { type: holder.type, holderId: holder.id, branchId: holder.branchId } } })),
  });
  const cols: TableColumn<Entry>[] = [
    { key: "createdAt", title: t("cDate"), render: (r) => formatDateTime(new Date(r.createdAt)) },
    { key: "event", title: t("cEvent"), wrap: true, render: (r) => t(`event.${r.event}`) },
    {
      key: "amount",
      title: t("cAmount"),
      align: "right",
      render: (r) => {
        const sign = entrySign(r, holder.type, holder.id);
        return (
          <span className={sign > 0 ? "text-danger" : "text-success"}>
            {sign > 0 ? "+" : "−"}
            {formatMoney(r.amount)}
          </span>
        );
      },
    },
    {
      key: "party",
      title: t("cParty"),
      wrap: true,
      render: (r) => (entrySign(r, holder.type, holder.id) > 0 ? r.fromName : r.toName),
    },
    { key: "tripNumber", title: t("cTrip"), mono: true, render: (r) => r.tripNumber ?? "—" },
    { key: "orderNumber", title: t("cOrder"), mono: true, hideBelow: "xl", render: (r) => r.orderNumber ?? "—" },
    { key: "createdBy", title: t("cBy"), hideBelow: "xl", render: (r) => r.createdBy ?? "—" },
  ];
  return (
    <Modal
      open
      onClose={onClose}
      size="lg"
      title={t("journalTitle", { name: holder.name, sum: formatMoney(holder.balance) })}
      primaryAction={{ label: t("close"), onClick: onClose }}
      hideSecondary
    >
      {q.isError ? (
        <ErrorState onRetry={() => void q.refetch()} />
      ) : (
        <Table
          caption={t("journal")}
          columns={cols}
          rows={q.data ?? []}
          rowKey={(r) => String(r.id)}
          loading={q.isLoading}
          density="compact"
          emptyState={<EmptyState icon={History} title={t("journalEmpty")} description={t("journalEmptyHint")} />}
        />
      )}
    </Modal>
  );
}

function GoodsTab({ branchId }: { branchId: number | null }) {
  const t = useTranslations("custody");
  const { of: scaleOf } = useQtyScale();
  const q = useQuery({
    queryKey: ["custody", "goods", branchId],
    queryFn: () => unwrap(api.GET("/api/custody/goods", { params: { query: { branchId: branchId ?? undefined } } })),
  });
  if (q.isError) {
    return (
      <Card>
        <ErrorState onRetry={() => void q.refetch()} />
      </Card>
    );
  }
  const cols: TableColumn<Goods>[] = [
    { key: "driver", title: t("cDriver"), wrap: true },
    { key: "product", title: t("cProduct"), wrap: true, render: (r) => `${r.product} · ${r.batch}` },
    { key: "orderNumber", title: t("cOrder"), mono: true },
    { key: "qty", title: t("cReturned"), align: "right", render: (r) => formatQuantity(r.qty, scaleOf(r.productId)) },
    {
      key: "received",
      title: t("cReceived"),
      align: "right",
      render: (r) =>
        r.received == null ? (
          <Badge tone="warning" icon={PackageOpen}>
            {t("notReceived")}
          </Badge>
        ) : (
          formatQuantity(r.received, scaleOf(r.productId))
        ),
    },
    {
      key: "openQty",
      title: t("cOpenQty"),
      align: "right",
      render: (r) => <span className="font-semibold">{formatQuantity(r.openQty, scaleOf(r.productId))}</span>,
    },
    { key: "openValue", title: t("cOpenValue"), align: "right", render: (r) => formatMoney(r.openValue) },
    { key: "since", title: t("cSince"), hideBelow: "xl", render: (r) => formatDateTime(new Date(r.since)) },
  ];
  return (
    <section className="flex flex-col gap-2">
      <p className="text-table text-text-secondary">{t("goodsHint")}</p>
      <Table
        caption={t("tab.goods")}
        columns={cols}
        rows={q.data ?? []}
        rowKey={(r) => String(r.pendingId)}
        loading={q.isLoading}
        emptyState={<EmptyState icon={CircleCheck} title={t("goodsEmpty")} description={t("goodsEmptyHint")} />}
      />
    </section>
  );
}

function UnallocatedTab({ branchId }: { branchId: number | null }) {
  const t = useTranslations("custody");
  const [minDays, setMinDays] = useState<string | null>("0");
  const q = useQuery({
    queryKey: ["custody", "unallocated", branchId, minDays],
    queryFn: () =>
      unwrap(
        api.GET("/api/custody/unallocated", {
          params: { query: { branchId: branchId ?? undefined, minDays: minDays && minDays !== "0" ? Number(minDays) : undefined } },
        }),
      ),
  });
  if (q.isError) {
    return (
      <Card>
        <ErrorState onRetry={() => void q.refetch()} />
      </Card>
    );
  }
  const cols: TableColumn<Unallocated>[] = [
    { key: "customer", title: t("cCustomer"), wrap: true },
    { key: "docNumber", title: t("cDoc"), mono: true },
    { key: "amount", title: t("cAmount"), align: "right", render: (r) => <span className="font-semibold">{formatMoney(r.amount)}</span> },
    { key: "date", title: t("cDate"), render: (r) => formatIsoDay(r.date) },
    {
      key: "days",
      title: t("cDays"),
      align: "right",
      render: (r) => (
        <Badge tone={daysTone(r.days)} icon={Wallet}>
          {t("days", { n: r.days })}
        </Badge>
      ),
    },
    { key: "acceptedBy", title: t("cAcceptedBy"), wrap: true, render: (r) => r.acceptedBy ?? "—" },
    { key: "account", title: t("cAccount"), hideBelow: "xl", render: (r) => r.account ?? "—" },
    {
      key: "customerDebt",
      title: t("cCustomerDebt"),
      align: "right",
      render: (r) => (hasDebt(r.customerDebt) ? <span className="text-warning">{formatMoney(r.customerDebt)}</span> : "—"),
    },
  ];
  return (
    <section className="flex flex-col gap-2">
      <p className="text-table text-text-secondary">{t("unallocatedHint")}</p>
      <Table
        caption={t("tab.unallocated")}
        columns={cols}
        rows={q.data ?? []}
        rowKey={(r) => `${r.docType}-${r.docId}`}
        loading={q.isLoading}
        toolbar={
          <Select
            label={t("minDays")}
            size="sm"
            value={minDays}
            onChange={setMinDays}
            options={MIN_DAYS.map((d) => ({ value: String(d), label: d === 0 ? t("minDaysAll") : t("minDaysOver", { n: d }) }))}
          />
        }
        emptyState={<EmptyState icon={CircleCheck} title={t("unallocatedEmpty")} description={t("unallocatedEmptyHint")} />}
      />
    </section>
  );
}

function WaybillsTab({ branchId }: { branchId: number | null }) {
  const t = useTranslations("custody");
  const tk = useTranslations("counterparties.overview.kind");
  const [role, setRole] = useState<DebtRole>("manager");
  const [scope, setScope] = useState<string | null>("all");
  const overdueOnly = scope === "overdue";
  const q = useQuery({
    queryKey: ["custody", "waybills", branchId, overdueOnly],
    queryFn: () => unwrap(api.GET("/api/custody/waybills", { params: { query: { branchId: branchId ?? undefined, overdueOnly } } })),
  });
  if (q.isError) {
    return (
      <Card>
        <ErrorState onRetry={() => void q.refetch()} />
      </Card>
    );
  }
  const kindLabel = (v?: string | null) => {
    const k = oneOf(CUSTOMER_KINDS, v);
    return k ? tk(k) : "—";
  };
  const payLabel = (v?: string | null) => {
    const k = oneOf(PAYMENT_TYPES, v);
    return k ? t(`pay.${k}`) : "—";
  };
  const rows = q.data ?? [];
  const people = groupDebts(rows, role).slice(0, 8);
  const cols: TableColumn<WaybillDebt>[] = [
    { key: "waybillNumber", title: t("cWaybill"), mono: true, render: (r) => r.waybillNumber ?? r.docNumber },
    { key: "customerKind", title: t("cKind"), hideBelow: "xl", render: (r) => kindLabel(r.customerKind) },
    { key: "customer", title: t("cCustomer"), wrap: true },
    { key: "manager", title: t("role.manager"), wrap: true, render: (r) => r.manager ?? "—" },
    { key: "cashier", title: t("role.cashier"), wrap: true, hideBelow: "xl", render: (r) => r.cashier ?? "—" },
    { key: "driver", title: t("role.driver"), wrap: true, render: (r) => r.driver ?? "—" },
    { key: "paymentType", title: t("cPayment"), hideBelow: "xl", render: (r) => payLabel(r.paymentType) },
    { key: "debt", title: t("cDebt"), align: "right", render: (r) => <span className="font-semibold">{formatMoney(r.debt)}</span> },
    {
      key: "overdueDays",
      title: t("cOverdue"),
      align: "right",
      render: (r) =>
        r.overdueDays > 0 ? (
          <Badge tone={overdueTone(r.overdueDays)} icon={Clock}>
            {t("days", { n: r.overdueDays })}
          </Badge>
        ) : r.dueDate ? (
          formatIsoDay(r.dueDate)
        ) : (
          "—"
        ),
    },
  ];
  return (
    <section className="flex flex-col gap-3">
      <p className="text-table text-text-secondary">{t("waybillsHint")}</p>
      {people.length > 0 ? (
        <div className="grid grid-cols-1 gap-3 sm:grid-cols-2 xl:grid-cols-4" aria-label={t("peopleTitle")}>
          {people.map((p) => (
            <Card key={p.id ?? "none"}>
              <div className="flex flex-col gap-1">
                <span className="text-table font-semibold">{p.name ?? t("noPerson")}</span>
                <span className="text-table">{t("personDebt", { sum: formatMoney(p.debt), n: p.count })}</span>
                <span className={hasDebt(p.overdue) ? "text-table text-danger" : "text-table text-text-secondary"}>
                  {t("personOverdue", { sum: formatMoney(p.overdue) })}
                </span>
              </div>
            </Card>
          ))}
        </div>
      ) : null}
      <Table
        caption={t("tab.waybills")}
        columns={cols}
        rows={rows}
        rowKey={(r) => `${r.branchId}-${r.saleId}`}
        loading={q.isLoading}
        toolbar={
          <div className="flex flex-wrap gap-2">
            <Select
              label={t("groupBy")}
              size="sm"
              value={role}
              onChange={(v) => setRole((v as DebtRole | null) ?? "manager")}
              options={DEBT_ROLES.map((r) => ({ value: r, label: t(`role.${r}`) }))}
            />
            <Select
              label={t("scope")}
              size="sm"
              value={scope}
              onChange={setScope}
              options={[
                { value: "all", label: t("scopeAll") },
                { value: "overdue", label: t("scopeOverdue") },
              ]}
            />
          </div>
        }
        emptyState={<EmptyState icon={CircleCheck} title={t("waybillsEmpty")} description={t("waybillsEmptyHint")} />}
      />
    </section>
  );
}

function DisputesTab({ branchId, canResolve }: { branchId: number | null; canResolve: boolean }) {
  const t = useTranslations("custody");
  const [scope, setScope] = useState<string | null>("OPEN");
  const [closing, setClosing] = useState<ReconCase | null>(null);
  const status = scope === "OPEN" || scope === "RESOLVED" ? scope : undefined;
  const q = useQuery({
    queryKey: ["custody", "disputes", branchId, status],
    queryFn: () => unwrap(api.GET("/api/recon-cases", { params: { query: { branchId: branchId ?? undefined, status } } })),
  });
  if (q.isError) {
    return (
      <Card>
        <ErrorState onRetry={() => void q.refetch()} />
      </Card>
    );
  }
  const cols: TableColumn<ReconCase>[] = [
    { key: "actNumber", title: t("cAct"), mono: true },
    { key: "customer", title: t("cCustomer"), wrap: true },
    { key: "ourBalance", title: t("cOurs"), align: "right", hideBelow: "xl", render: (r) => formatMoney(r.ourBalance) },
    { key: "theirBalance", title: t("cTheirs"), align: "right", hideBelow: "xl", render: (r) => formatMoney(r.theirBalance) },
    {
      key: "difference",
      title: t("cDiff"),
      align: "right",
      render: (r) => <span className="font-semibold text-danger">{formatMoney(r.difference)}</span>,
    },
    {
      key: "claim",
      title: t("cClaim"),
      wrap: true,
      render: (r) => (
        <div className="flex flex-col">
          <span>{r.claim}</span>
          {r.evidence ? <span className="text-caption text-text-secondary">{t("evidence", { e: r.evidence })}</span> : null}
        </div>
      ),
    },
    {
      key: "openedBy",
      title: t("cOpened"),
      wrap: true,
      hideBelow: "xl",
      render: (r) => `${r.openedBy} · ${formatDateTime(new Date(r.openedAt))}`,
    },
    {
      key: "status",
      title: t("cState"),
      render: (r) =>
        r.status === "OPEN" ? (
          <Badge tone={daysTone(r.days)} icon={AlertTriangle}>
            {t("caseOpen", { n: r.days })}
          </Badge>
        ) : (
          <div className="flex flex-col">
            <Badge tone="success" icon={CircleCheck}>
              {t(r.resolvedHow === "SIGNED" ? "caseSigned" : "caseResolved")}
            </Badge>
            {r.resolution ? <span className="text-caption text-text-secondary">{r.resolution}</span> : null}
          </div>
        ),
    },
  ];
  return (
    <section className="flex flex-col gap-2">
      <p className="text-table text-text-secondary">{t("disputesHint")}</p>
      <Table
        caption={t("tab.disputes")}
        columns={cols}
        rows={q.data ?? []}
        rowKey={(r) => String(r.id)}
        loading={q.isLoading}
        rowActions={
          canResolve
            ? (r) =>
                r.status === "OPEN" ? (
                  <Button size="sm" variant="secondary" icon={CircleCheck} onClick={() => setClosing(r)}>
                    {t("resolve")}
                  </Button>
                ) : null
            : undefined
        }
        toolbar={
          <Select
            label={t("cState")}
            size="sm"
            value={scope}
            onChange={setScope}
            options={[
              { value: "OPEN", label: t("scopeOpen") },
              { value: "RESOLVED", label: t("scopeResolved") },
              { value: "ALL", label: t("scopeAll") },
            ]}
          />
        }
        emptyState={<EmptyState icon={CircleCheck} title={t("disputesEmpty")} description={t("disputesEmptyHint")} />}
      />
      {closing ? <ResolveDialog item={closing} onClose={() => setClosing(null)} /> : null}
    </section>
  );
}

function ResolveDialog({ item, onClose }: { item: ReconCase; onClose: () => void }) {
  const t = useTranslations("custody");
  const qc = useQueryClient();
  const [text, setText] = useState("");
  const [err, setErr] = useState<string | null>(null);
  const m = useMutation({
    mutationFn: (resolution: string) =>
      unwrap(api.POST("/api/recon-cases/{id}/resolve", { params: { path: { id: item.id } }, body: { resolution } })),
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: ["custody", "disputes"] });
      toast({ tone: "success", title: t("resolved", { n: item.actNumber }) });
      onClose();
    },
    onError: (e) => toast({ tone: "danger", title: e instanceof ApiError ? e.message : String(e) }),
  });
  const submit = () => {
    if (!text.trim()) {
      setErr(t("resolutionRequired"));
      return;
    }
    m.mutate(text.trim());
  };
  return (
    <Modal
      open
      onClose={onClose}
      title={t("resolveTitle", { n: item.actNumber, c: item.customer })}
      primaryAction={{ label: t("resolve"), onClick: submit, loading: m.isPending }}
    >
      <label className="flex flex-col gap-1.5">
        <span className="text-table font-medium">
          {t("resolution")} <span className="text-danger">*</span>
        </span>
        <textarea
          value={text}
          onChange={(e) => {
            setText(e.target.value);
            setErr(null);
          }}
          rows={3}
          maxLength={500}
          placeholder={t("resolutionPlaceholder")}
          className={
            "resize-y rounded-control border px-2.5 py-2 text-table outline-none focus:border-primary focus:ring-[3px] focus:ring-primary/20 " +
            (err ? "border-danger" : "border-border")
          }
        />
        {err ? <span className="text-caption text-danger">{err}</span> : null}
      </label>
    </Modal>
  );
}
