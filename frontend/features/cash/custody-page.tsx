"use client";

import { useQuery } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { ArrowRight, CircleCheck, HandCoins, Hourglass, PackageOpen, Scale, X } from "lucide-react";
import { useState } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { Select } from "@/components/ui/select";
import { EmptyState, ErrorState, ForbiddenState } from "@/components/ui/system-states";
import { Table, type TableColumn } from "@/components/ui/table";
import { Tabs } from "@/components/ui/tabs";
import { can } from "@/features/auth/can";
import { useMe } from "@/features/auth/session";
import { useFeature } from "@/features/auth/use-feature";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { formatDate, formatDateTime, formatMoney, formatQuantity } from "@/lib/format";
import { useBranchStore } from "@/lib/stores/branch";
import { toCents } from "./api";

type Balance = components["schemas"]["CustodyBalance"];
type Entry = components["schemas"]["CustodyEntry"];
type Goods = components["schemas"]["CustodyGoods"];
type Unallocated = components["schemas"]["UnallocatedMoney"];
type Holder = Balance["type"];
type Tab = "balances" | "goods" | "unallocated" | "journal";

/** Qoldigʻi koʻrsatiladigan egalar (OPENING — faqat boshlangʻich yozuvlar manbai, alohida koʻrsatilmaydi). */
export const CUSTODY_HOLDERS: Holder[] = ["DRIVER", "ONLINE", "CASHBOX", "LOSS", "CUSTOMER"];
/** «Taqsimlanmagan pullar» kun filtri (boʻsh — hammasi). */
export const UNALLOCATED_DAYS = ["", "3", "7", "30"] as const;

/** Necha kun turgani: 7+ — xavf, 3+ — ogohlantirish. */
export function daysTone(days: number): "danger" | "warning" | "neutral" {
  if (days >= 7) return "danger";
  if (days >= 3) return "warning";
  return "neutral";
}

/**
 * V2-M4-4/5: Pul → Kassa → «Javobgarlik» — kim qoʻlida qancha pul (faqat javobgarlik jurnalidan), haydovchilardagi qaytgan tovar,
 * taqsimlanmagan pullar va jurnal. Faqat oʻqish; «Yangi imkoniyatlar» kaliti ortida, koʻrish — shortage.view yoki approvals.director.
 */
export function CustodyPage() {
  const t = useTranslations("cash.custody");
  const me = useMe();
  const v2 = useFeature("new_features");
  const selectedBranch = useBranchStore((s) => s.branchId);
  const allowed = v2 && (can(me.data, "shortage.view") || can(me.data, "approvals.director"));
  const branchId = me.data?.allBranches ? (selectedBranch ?? undefined) : (me.data?.branchId ?? undefined);
  const [tab, setTab] = useState<Tab>("balances");
  const [holder, setHolder] = useState<Holder>("DRIVER");
  const [minDays, setMinDays] = useState<string>("");
  const [focus, setFocus] = useState<{ type: Holder; id: number; name: string } | null>(null);

  const balances = useQuery({
    enabled: allowed && tab === "balances",
    queryKey: ["custody", "balances", branchId, holder],
    queryFn: () => unwrap(api.GET("/api/custody/balances", { params: { query: { type: holder, branchId } } })),
  });
  const goods = useQuery({
    enabled: allowed && tab === "goods",
    queryKey: ["custody", "goods", branchId],
    queryFn: () => unwrap(api.GET("/api/custody/goods", { params: { query: { branchId } } })),
  });
  const unallocated = useQuery({
    enabled: allowed && tab === "unallocated",
    queryKey: ["custody", "unallocated", branchId, minDays],
    queryFn: () =>
      unwrap(api.GET("/api/custody/unallocated", { params: { query: { branchId, minDays: minDays ? Number(minDays) : undefined } } })),
  });
  const entries = useQuery({
    enabled: allowed && tab === "journal",
    queryKey: ["custody", "entries", branchId, focus?.type, focus?.id],
    queryFn: () => unwrap(api.GET("/api/custody/entries", { params: { query: { branchId, type: focus?.type, holderId: focus?.id } } })),
  });

  if (me.data && !allowed) return <ForbiddenState />;

  const holderLabel = (h: Holder) => t(`holder.${h}`);
  const balanceCols: TableColumn<Balance>[] = [
    { key: "name", title: t("cHolder"), wrap: true },
    { key: "lastAt", title: t("cLastAt"), render: (r) => formatDateTime(new Date(r.lastAt)) },
    {
      key: "balance",
      title: t("cBalance"),
      align: "right",
      render: (r) => (
        <span className={toCents(r.balance) < 0n ? "font-semibold text-danger" : "font-semibold"}>{formatMoney(r.balance)}</span>
      ),
    },
  ];
  const goodsCols: TableColumn<Goods>[] = [
    { key: "driver", title: t("cDriver"), wrap: true },
    { key: "orderNumber", title: t("cOrder"), mono: true },
    { key: "product", title: t("cProduct"), wrap: true },
    { key: "batch", title: t("cBatch"), mono: true, hideBelow: "xl" },
    { key: "qty", title: t("cQty"), align: "right", render: (r) => formatQuantity(r.qty) },
    {
      key: "received",
      title: t("cReceived"),
      align: "right",
      render: (r) => (r.received == null ? t("notReceived") : formatQuantity(r.received)),
    },
    {
      key: "openQty",
      title: t("cOpenQty"),
      align: "right",
      render: (r) => <span className="font-semibold">{formatQuantity(r.openQty)}</span>,
    },
    { key: "openValue", title: t("cOpenValue"), align: "right", render: (r) => formatMoney(r.openValue) },
    { key: "since", title: t("cSince"), hideBelow: "xl", render: (r) => formatDateTime(new Date(r.since)) },
  ];
  const unallocatedCols: TableColumn<Unallocated>[] = [
    { key: "customer", title: t("cCustomer"), wrap: true },
    { key: "docNumber", title: t("cDoc"), mono: true },
    { key: "date", title: t("cDate"), render: (r) => formatDate(new Date(`${r.date}T00:00:00`)) },
    {
      key: "days",
      title: t("cDays"),
      align: "right",
      render: (r) => (
        <Badge tone={daysTone(r.days)} icon={Hourglass}>
          {t("days", { n: r.days })}
        </Badge>
      ),
    },
    { key: "amount", title: t("cAmount"), align: "right", render: (r) => <span className="font-semibold">{formatMoney(r.amount)}</span> },
    { key: "acceptedBy", title: t("cAcceptedBy"), wrap: true, render: (r) => r.acceptedBy ?? "—" },
    { key: "account", title: t("cAccount"), hideBelow: "xl", render: (r) => r.account ?? "—" },
    {
      key: "customerDebt",
      title: t("cCustomerDebt"),
      align: "right",
      hideBelow: "xl",
      render: (r) => (toCents(r.customerDebt) > 0n ? <span className="text-warning">{formatMoney(r.customerDebt)}</span> : "—"),
    },
  ];
  const entryCols: TableColumn<Entry>[] = [
    { key: "createdAt", title: t("cDate"), render: (r) => formatDateTime(new Date(r.createdAt)) },
    { key: "event", title: t("cEvent"), wrap: true, render: (r) => t(`event.${r.event}`) },
    {
      key: "move",
      title: t("cMove"),
      wrap: true,
      render: (r) => (
        <span className="inline-flex flex-wrap items-center gap-1">
          {r.fromName}
          <ArrowRight size={14} strokeWidth={1.5} aria-label={t("to")} />
          {r.toName}
        </span>
      ),
    },
    { key: "amount", title: t("cAmount"), align: "right", render: (r) => formatMoney(r.amount) },
    { key: "trip", title: t("cTrip"), mono: true, hideBelow: "xl", render: (r) => r.tripNumber ?? "—" },
    { key: "order", title: t("cOrder"), mono: true, hideBelow: "xl", render: (r) => r.orderNumber ?? "—" },
    { key: "note", title: t("cNote"), wrap: true, hideBelow: "2xl", render: (r) => r.note ?? "" },
    { key: "createdBy", title: t("cBy"), hideBelow: "2xl", render: (r) => r.createdBy ?? "—" },
  ];

  const err = (q: { refetch: () => unknown }) => (
    <Card>
      <ErrorState onRetry={() => void q.refetch()} />
    </Card>
  );

  return (
    <div className="flex flex-col gap-4">
      <div className="flex flex-col gap-1">
        <h1 className="text-page-title">{t("title")}</h1>
        <p className="text-table text-text-secondary">{t("subtitle")}</p>
      </div>
      <Tabs
        aria-label={t("title")}
        value={tab}
        onChange={(v) => setTab(v as Tab)}
        items={[
          { key: "balances", label: t("tabBalances") },
          { key: "goods", label: t("tabGoods") },
          { key: "unallocated", label: t("tabUnallocated") },
          { key: "journal", label: t("tabJournal") },
        ]}
      />

      {tab === "balances" ? (
        balances.isError ? (
          err(balances)
        ) : (
          <Table
            caption={t("tabBalances")}
            columns={balanceCols}
            rows={balances.data ?? []}
            rowKey={(r) => `${r.type}-${r.id}-${r.branchId}`}
            loading={balances.isLoading}
            toolbar={
              <div className="w-56">
                <Select
                  label={t("holderType")}
                  options={CUSTODY_HOLDERS.map((h) => ({ value: h, label: holderLabel(h) }))}
                  value={holder}
                  onChange={(v) => setHolder((v as Holder | null) ?? "DRIVER")}
                  size="sm"
                />
              </div>
            }
            onRowClick={(r) => {
              setFocus({ type: r.type, id: r.id, name: r.name });
              setTab("journal");
            }}
            emptyState={<EmptyState icon={CircleCheck} title={t("balancesEmpty")} description={t("balancesEmptyHint")} />}
          />
        )
      ) : null}

      {tab === "goods" ? (
        goods.isError ? (
          err(goods)
        ) : (
          <Table
            caption={t("tabGoods")}
            columns={goodsCols}
            rows={goods.data ?? []}
            rowKey={(r) => String(r.pendingId)}
            loading={goods.isLoading}
            emptyState={<EmptyState icon={PackageOpen} title={t("goodsEmpty")} description={t("goodsEmptyHint")} />}
          />
        )
      ) : null}

      {tab === "unallocated" ? (
        unallocated.isError ? (
          err(unallocated)
        ) : (
          <Table
            caption={t("tabUnallocated")}
            columns={unallocatedCols}
            rows={unallocated.data ?? []}
            rowKey={(r) => `${r.docType}-${r.docId}`}
            loading={unallocated.isLoading}
            toolbar={
              <div className="w-56">
                <Select
                  label={t("minDays")}
                  options={UNALLOCATED_DAYS.map((d) => ({ value: d, label: d ? t("minDaysN", { n: Number(d) }) : t("minDaysAll") }))}
                  value={minDays}
                  onChange={(v) => setMinDays(v ?? "")}
                  size="sm"
                />
              </div>
            }
            emptyState={<EmptyState icon={HandCoins} title={t("unallocatedEmpty")} description={t("unallocatedEmptyHint")} />}
          />
        )
      ) : null}

      {tab === "journal" ? (
        entries.isError ? (
          err(entries)
        ) : (
          <Table
            caption={t("tabJournal")}
            columns={entryCols}
            rows={entries.data ?? []}
            rowKey={(r) => String(r.id)}
            loading={entries.isLoading}
            density="compact"
            toolbar={
              focus ? (
                <span className="flex items-center gap-2 text-table">
                  {t("focus", { type: holderLabel(focus.type), name: focus.name })}
                  <Button size="sm" variant="tertiary" icon={X} onClick={() => setFocus(null)}>
                    {t("clearFocus")}
                  </Button>
                </span>
              ) : undefined
            }
            emptyState={<EmptyState icon={Scale} title={t("journalEmpty")} description={t("subtitle")} />}
          />
        )
      ) : null}
    </div>
  );
}
