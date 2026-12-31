"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import {
  Ban,
  CircleCheck,
  Clock,
  FilePlus2,
  Lock,
  PackageSearch,
  PhoneCall,
  SearchX,
  ShieldAlert,
  ShoppingCart,
  Undo2,
  XCircle,
} from "lucide-react";
import { useTranslations } from "next-intl";
import Link from "next/link";
import { useSearchParams } from "next/navigation";
import { type FormEvent, useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { Modal } from "@/components/ui/modal";
import { Select, type SelectOption } from "@/components/ui/select";
import { EmptyState, ErrorState, ForbiddenState } from "@/components/ui/system-states";
import { Table, type TableColumn } from "@/components/ui/table";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { can } from "@/features/auth/can";
import { ensureCsrf, useMe } from "@/features/auth/session";
import { useFeature } from "@/features/auth/use-feature";
import { searchProducts } from "@/features/prices/api";
import { describeError } from "@/features/setup/form-error";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { cn } from "@/lib/cn";
import { formatDate, formatDateTime, formatMoney, formatQuantity, hasExpiry } from "@/lib/format";
import { recallKpis } from "./recall-model";

type Trace = components["schemas"]["RecallTrace"];
type StockRow = components["schemas"]["RecallStock"];
type ReservationRow = components["schemas"]["RecallReservation"];
type CustomerRow = components["schemas"]["RecallCustomer"];
type RecallRow = components["schemas"]["RecallSummary"];
type ReturnRow = components["schemas"]["RecallCustomerReturn"];
type Detail = components["schemas"]["RecallDetail"];
type Report = components["schemas"]["RecallReport"];

const day = (iso: string) => formatDate(new Date(`${iso}T00:00:00+05:00`));

/** TK-4/1: seriya izi — «Yangi imkoniyatlar» kaliti va `recall.manage` ruxsati bilan. */
export function RecallPage() {
  const t = useTranslations("recall");
  const me = useMe();
  const v2 = useFeature("new_features");
  const [product, setProduct] = useState<string | null>(null);
  const [options, setOptions] = useState<SelectOption[]>([]);
  const [series, setSeries] = useState("");
  const [query, setQuery] = useState<{ productId: number; series: string } | null>(null);
  const [openedId, setOpenedId] = useState<number | null>(null);
  const allowed = !!me.data && v2 && can(me.data, "recall.manage");
  const linkId = Number(useSearchParams().get("id") ?? "") || null;

  const recalls = useQuery({
    queryKey: ["recalls"],
    enabled: allowed,
    queryFn: () => unwrap(api.GET("/api/recalls")),
  });
  // Bildirishnoma havolasi (?id=) — qidiruv boʻlmasa, shu rekolkatsiyaning izi ochiladi
  const linked = linkId && query === null ? recalls.data?.find((r) => r.id === linkId) : undefined;
  const current = query ?? (linked ? { productId: linked.productId, series: linked.series } : null);

  const trace = useQuery({
    queryKey: ["recall-trace", current],
    enabled: current !== null,
    queryFn: () => unwrap(api.GET("/api/recalls/trace", { params: { query: current! } })),
  });

  if (me.data && !allowed) return <ForbiddenState />;

  const opened = recalls.data?.find((r) => r.id === (openedId ?? (query === null ? linkId : null)));

  function openRecall(r: RecallRow) {
    setOpenedId(r.id);
    setOptions((prev) => [{ value: String(r.productId), label: r.product }, ...prev.filter((o) => o.value !== String(r.productId))]);
    setProduct(String(r.productId));
    setSeries(r.series);
    setQuery({ productId: r.productId, series: r.series });
  }

  const submit = (e: FormEvent) => {
    e.preventDefault();
    if (product && series.trim()) setQuery({ productId: Number(product), series: series.trim() });
  };

  return (
    <>
      <div className="mb-4">
        <h1 className="text-page-title">{t("title")}</h1>
        <p className="mt-1 text-[13px] text-text-secondary">{t("lead")}</p>
      </div>

      <form onSubmit={submit} className="mb-6 flex flex-wrap items-start gap-3">
        <div className="w-full max-w-md">
          <Select
            label={t("product")}
            value={product}
            onChange={setProduct}
            options={options}
            searchable
            loadOptions={async (q) => {
              const found = await searchProducts(q);
              setOptions((prev) => [...prev.filter((o) => o.value === product), ...found.filter((o) => o.value !== product)]);
              return found;
            }}
            required
          />
        </div>
        <div className="w-72">
          <TextField label={t("series")} value={series} onChange={setSeries} hint={t("seriesHint")} required />
        </div>
        {/* maydon yorligʻi balandligida — tugma maydonlar bilan bir qatorda */}
        <div className="pt-6">
          <Button type="submit" disabled={!product || !series.trim()} loading={trace.isFetching}>
            {t("find")}
          </Button>
        </div>
      </form>

      {opened && opened.status === "CLOSED" && current?.productId === opened.productId && current.series === opened.series ? (
        <ClosedRecall id={opened.id} />
      ) : null}
      {current === null ? (
        <EmptyState icon={PackageSearch} title={t("pick")} description={t("pickHint")} />
      ) : trace.isError ? (
        <ErrorState error={trace.error} onRetry={() => void trace.refetch()} />
      ) : trace.data && trace.data.batches.length === 0 ? (
        <EmptyState icon={SearchX} title={t("notFound")} description={t("notFoundHint")} />
      ) : (
        <TraceView data={trace.data} loading={trace.isLoading} onClosed={setOpenedId} />
      )}

      <RecallList
        rows={recalls.data}
        loading={recalls.isLoading}
        error={recalls.error}
        onRetry={() => void recalls.refetch()}
        onOpen={openRecall}
      />
    </>
  );
}

function RecallList({
  rows,
  loading,
  error,
  onRetry,
  onOpen,
}: {
  rows: RecallRow[] | undefined;
  loading: boolean;
  error: unknown;
  onRetry: () => void;
  onOpen: (r: RecallRow) => void;
}) {
  const t = useTranslations("recall");
  const cols: TableColumn<RecallRow>[] = [
    { key: "number", title: t("col.doc"), mono: true },
    { key: "product", title: t("product"), wrap: true },
    { key: "series", title: t("col.series"), mono: true },
    { key: "reason", title: t("col.reason"), wrap: true, hideBelow: "xl" },
    { key: "createdAt", title: t("col.date"), render: (r) => formatDateTime(new Date(r.createdAt)) },
    { key: "createdBy", title: t("col.by"), hideBelow: "xl" },
    {
      key: "status",
      title: t("col.status"),
      render: (r) =>
        r.status === "ACTIVE" ? (
          <Badge tone="danger" icon={Ban}>
            {t("statusActive")}
          </Badge>
        ) : (
          <Badge tone="success" icon={CircleCheck}>
            {t("statusClosed")}
          </Badge>
        ),
    },
  ];
  return (
    <div className="mt-6">
      <Card title={t("listTitle")} flush>
        {error ? (
          <ErrorState error={error} onRetry={onRetry} />
        ) : (
          <Table
            caption={t("listTitle")}
            columns={cols}
            rows={rows ?? []}
            rowKey={(r) => String(r.id)}
            loading={loading}
            density="compact"
            onRowClick={onOpen}
            emptyState={<EmptyState icon={ShieldAlert} title={t("listEmpty")} description={t("listEmptyHint")} />}
          />
        )}
      </Card>
    </div>
  );
}

/** TK-4/2: faol rekolkatsiya — sotuvdan bloklangan; aks holda «Seriyani qaytarib olish» (sabab bilan, tasdiq oynasi). */
function RecallAction({ data, onClosed }: { data: Trace; onClosed?: (id: number) => void }) {
  const t = useTranslations("recall");
  const qc = useQueryClient();
  const [open, setOpen] = useState(false);
  const [reason, setReason] = useState("");
  const [tried, setTried] = useState(false);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const active = data.activeRecall;
  const detail = useQuery({
    queryKey: ["recall", active?.id],
    enabled: !!active,
    queryFn: () => unwrap(api.GET("/api/recalls/{id}", { params: { path: { id: active!.id } } })),
  });

  if (active) {
    const d: Detail | undefined = detail.data;
    return (
      <Alert tone="danger" icon={Ban} title={t("activeTitle", { number: active.number })}>
        <p>{t("activeText", { at: formatDateTime(new Date(active.createdAt)), who: active.createdBy, reason: active.reason })}</p>
        {d ? (
          <p className="mt-1">
            {t("activeMoves", {
              qty: formatQuantity(d.quarantined),
              zk: d.transfers.map((x) => x.number).join(", ") || "—",
              docs: d.released.map((x) => x.docNumber).join(", ") || "—",
            })}
          </p>
        ) : null}
        {data.totals.sellable > 0 ? (
          <p className="mt-1 font-medium">{t("activeLeft", { qty: formatQuantity(data.totals.sellable) })}</p>
        ) : null}
        {d ? <RecallReportLine report={d.report} /> : null}
        {d ? (
          <div className="mt-3">
            <CloseRecall detail={d} onClosed={onClosed} />
          </div>
        ) : null}
      </Alert>
    );
  }

  const err = describeError(error);
  const missing = tried && !reason.trim();

  async function run() {
    setTried(true);
    if (!reason.trim()) return;
    setPending(true);
    setError(null);
    try {
      await ensureCsrf();
      const r = await unwrap(api.POST("/api/recalls", { body: { productId: data.productId, series: data.series, reason: reason.trim() } }));
      await qc.invalidateQueries({ queryKey: ["recall-trace"] });
      await qc.invalidateQueries({ queryKey: ["recalls"] });
      setOpen(false);
      setReason("");
      setTried(false);
      toast({
        tone: "success",
        title: t("doneTitle", { number: r.recall.number }),
        description: t("doneText", { qty: formatQuantity(r.quarantined), docs: r.released.length }),
      });
    } catch (e) {
      setError(e);
    } finally {
      setPending(false);
    }
  }

  return (
    <>
      <Button
        variant="danger"
        icon={Undo2}
        onClick={() => {
          setError(null);
          setTried(false);
          setOpen(true);
        }}
      >
        {t("recallAction")}
      </Button>
      <Modal
        open={open}
        onClose={() => setOpen(false)}
        title={t("confirmTitle", { series: data.series })}
        tone="danger"
        primaryAction={{ label: t("recallAction"), onClick: () => void run(), loading: pending }}
        secondaryAction={{ label: t("cancel"), onClick: () => setOpen(false) }}
      >
        <p className="text-body">{t("confirmLead", { product: data.product })}</p>
        <ul className="mt-2 list-disc pl-5 text-body text-text-secondary">
          <li>{t("confirm1")}</li>
          <li>{t("confirm2", { qty: formatQuantity(data.totals.sellable) })}</li>
          <li>{t("confirm3", { n: new Set(data.reservations.map((x) => `${x.docType}-${x.docId}`)).size })}</li>
        </ul>
        <label className="mt-4 flex flex-col gap-1.5">
          <span className="text-caption font-medium">
            {t("reason")} <span className="text-danger">*</span>
          </span>
          <textarea
            value={reason}
            onChange={(e) => setReason(e.target.value)}
            rows={3}
            maxLength={500}
            placeholder={t("reasonHint")}
            className={cn(
              "resize-y rounded-control border bg-surface px-3 py-[7px] text-body outline-none focus:border-primary",
              missing || err.fields.reason ? "border-danger" : "border-border",
            )}
          />
          {missing ? <span className="text-caption text-danger">{t("reasonRequired")}</span> : null}
        </label>
        {err.message ? (
          <Alert tone="danger" title={t("failed")} className="mt-3">
            {err.message}
          </Alert>
        ) : null}
      </Modal>
    </>
  );
}

function TraceView({ data, loading, onClosed }: { data: Trace | undefined; loading: boolean; onClosed?: (id: number) => void }) {
  const t = useTranslations("recall");

  const stockCols: TableColumn<StockRow>[] = [
    { key: "warehouse", title: t("col.warehouse"), wrap: true },
    {
      key: "zone",
      title: t("col.zone"),
      render: (r) => (
        <span className="inline-flex items-center gap-2">
          {r.zone}
          <Badge tone={r.sellable ? "warning" : "neutral"} icon={r.sellable ? ShoppingCart : Lock}>
            {r.sellable ? t("sellableYes") : t("sellableNo")}
          </Badge>
        </span>
      ),
    },
    { key: "series", title: t("col.series"), mono: true },
    { key: "qty", title: t("col.qty"), align: "right", render: (r) => formatQuantity(r.qty) },
    { key: "reserved", title: t("col.reserved"), align: "right", render: (r) => (r.reserved ? formatQuantity(r.reserved) : "—") },
  ];
  const resCols: TableColumn<ReservationRow>[] = [
    { key: "docNumber", title: t("col.doc"), mono: true },
    { key: "warehouse", title: t("col.warehouse"), wrap: true },
    { key: "series", title: t("col.series"), mono: true },
    { key: "qty", title: t("col.qty"), align: "right", render: (r) => formatQuantity(r.qty) },
  ];
  const custCols: TableColumn<CustomerRow>[] = [
    { key: "customer", title: t("col.customer"), wrap: true },
    { key: "phone", title: t("col.phone"), render: (r) => r.phone ?? "—" },
    { key: "saleNumber", title: t("col.sale"), mono: true },
    { key: "invoiceNumber", title: t("col.invoice"), mono: true, hideBelow: "xl" },
    { key: "saleDate", title: t("col.date"), render: (r) => day(r.saleDate) },
    { key: "series", title: t("col.series"), mono: true, hideBelow: "xl" },
    { key: "sold", title: t("col.sold"), align: "right", render: (r) => formatQuantity(r.sold) },
    { key: "returned", title: t("col.returned"), align: "right", render: (r) => (r.returned ? formatQuantity(r.returned) : "—") },
    { key: "pending", title: t("col.pending"), align: "right", render: (r) => (r.pending ? formatQuantity(r.pending) : "—") },
    {
      key: "remaining",
      title: t("col.remaining"),
      align: "right",
      render: (r) => <span className={r.remaining > 0 ? "font-semibold text-danger" : ""}>{formatQuantity(r.remaining)}</span>,
    },
  ];

  return (
    <div className="flex flex-col gap-6">
      {data ? (
        <div>
          <div className="mb-3 flex flex-wrap items-start justify-between gap-3">
            <p className="text-[13px] text-text-secondary">
              <span className="font-medium text-text-primary">{data.product}</span>
              {" · "}
              {t("batches", {
                list: data.batches.map((b) => (hasExpiry(b.expiryDate) ? `${b.series} (${day(b.expiryDate)})` : b.series)).join(", "),
              })}
            </p>
            {data.activeRecall ? null : <RecallAction data={data} />}
          </div>
          {data.activeRecall ? (
            <div className="mb-3">
              <RecallAction data={data} onClosed={onClosed} />
            </div>
          ) : null}
          <dl className="grid grid-cols-2 gap-3 sm:grid-cols-3 xl:grid-cols-6">
            {recallKpis(data.totals).map((k) => (
              <div key={k.key} className="rounded-card border border-border bg-surface px-4 py-3">
                <dt className="text-[12px] text-text-secondary">{t(`kpi.${k.key}`)}</dt>
                <dd className={k.danger ? "text-[20px] font-semibold text-danger tabular-nums" : "text-[20px] font-semibold tabular-nums"}>
                  {formatQuantity(k.value)}
                </dd>
              </div>
            ))}
          </dl>
        </div>
      ) : null}
      <Card title={t("stockTitle")} flush>
        <Table
          caption={t("stockTitle")}
          columns={stockCols}
          rows={data?.stock ?? []}
          rowKey={(r) => `${r.zoneId}-${r.batchId}`}
          loading={loading}
          density="compact"
          emptyState={<EmptyState icon={PackageSearch} title={t("stockEmpty")} description={t("stockEmptyHint")} />}
        />
      </Card>
      <Card title={t("reservedTitle")} flush>
        <Table
          caption={t("reservedTitle")}
          columns={resCols}
          rows={data?.reservations ?? []}
          rowKey={(r) => `${r.docType}-${r.docId}-${r.series}`}
          loading={loading}
          density="compact"
          emptyState={<EmptyState icon={PackageSearch} title={t("reservedEmpty")} description={t("reservedEmptyHint")} />}
        />
      </Card>
      <Card title={t("customersTitle")} flush>
        <Table
          caption={t("customersTitle")}
          columns={custCols}
          rows={data?.customers ?? []}
          rowKey={(r) => `${r.saleId}-${r.series}`}
          loading={loading}
          density="compact"
          emptyState={<EmptyState icon={PackageSearch} title={t("customersEmpty")} description={t("customersEmptyHint")} />}
        />
      </Card>
      {data?.activeRecall ? <RecallReturns recallId={data.activeRecall.id} /> : null}
      <p className="text-[13px] text-text-secondary">{t("next")}</p>
    </div>
  );
}

const RETURN_STATUS: Record<ReturnRow["status"], { tone: "warning" | "success" | "danger" | "neutral"; icon: typeof Clock }> = {
  PENDING: { tone: "warning", icon: Clock },
  POSTED: { tone: "success", icon: CircleCheck },
  REJECTED: { tone: "danger", icon: XCircle },
  CANCELLED: { tone: "neutral", icon: Ban },
};

/** TK-4/3: rekolkatsiya boʻyicha aptekalardan qaytarish — har yetkazilgan sotuv uchun QM loyihasi; holat «Qaytdi» = QM qabul qilingan. */
function RecallReturns({ recallId }: { recallId: number }) {
  const t = useTranslations("recall");
  const me = useMe();
  const canOpen = !!me.data && can(me.data, "qm.view");
  const qc = useQueryClient();
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const list = useQuery({
    queryKey: ["recall-returns", recallId],
    queryFn: () => unwrap(api.GET("/api/recalls/{id}/customer-returns", { params: { path: { id: recallId } } })),
  });

  async function create() {
    setPending(true);
    setError(null);
    try {
      await ensureCsrf();
      const r = await unwrap(api.POST("/api/recalls/{id}/customer-returns", { params: { path: { id: recallId } } }));
      qc.setQueryData(["recall-returns", recallId], r.all);
      await qc.invalidateQueries({ queryKey: ["recall-trace"] });
      await qc.invalidateQueries({ queryKey: ["recall", recallId] });
      const transit = r.inTransit > 0 ? t("returnsInTransit", { n: r.inTransit }) : "";
      toast(
        r.created.length > 0
          ? { tone: "success", title: t("returnsDone", { n: r.created.length }), description: `${t("returnsDoneText")} ${transit}`.trim() }
          : { tone: "info", title: t("returnsNone"), description: `${t("returnsNoneText")} ${transit}`.trim() },
      );
    } catch (e) {
      setError(e);
    } finally {
      setPending(false);
    }
  }

  const err = describeError(error);
  const cols: TableColumn<ReturnRow>[] = [
    {
      key: "number",
      title: t("col.doc"),
      mono: true,
      render: (r) =>
        canOpen ? (
          <Link href={`/customer-returns?open=${r.id}`} className="text-link hover:underline">
            {r.number}
          </Link>
        ) : (
          r.number
        ),
    },
    { key: "customer", title: t("col.customer"), wrap: true },
    { key: "phone", title: t("col.phone"), render: (r) => r.phone ?? "—" },
    { key: "saleNumber", title: t("col.sale"), mono: true, hideBelow: "xl" },
    { key: "qty", title: t("col.qty"), align: "right", render: (r) => formatQuantity(r.qty) },
    { key: "total", title: t("col.total"), align: "right", hideBelow: "xl", render: (r) => formatMoney(r.total) },
    {
      key: "status",
      title: t("col.status"),
      render: (r) => (
        <Badge tone={RETURN_STATUS[r.status].tone} icon={RETURN_STATUS[r.status].icon}>
          {t(`rstatus.${r.status}`)}
        </Badge>
      ),
    },
  ];
  return (
    <Card
      title={t("returnsTitle")}
      flush
      actions={
        <Button variant="secondary" icon={FilePlus2} onClick={() => void create()} loading={pending}>
          {t("returnsAction")}
        </Button>
      }
    >
      <div className="flex items-start gap-2 px-4 py-3 text-[13px] text-text-secondary">
        <PhoneCall className="mt-0.5 size-4 shrink-0" strokeWidth={1.5} aria-hidden />
        <p>{t("returnsLead")}</p>
      </div>
      {error ? (
        <Alert tone="danger" title={t("returnsFailed")} className="mx-4 mb-3">
          {err.message}
        </Alert>
      ) : null}
      {list.error ? (
        <ErrorState error={list.error} onRetry={() => void list.refetch()} />
      ) : (
        <Table
          caption={t("returnsTitle")}
          columns={cols}
          rows={list.data ?? []}
          rowKey={(r) => String(r.id)}
          loading={list.isLoading}
          density="compact"
          emptyState={<EmptyState icon={FilePlus2} title={t("returnsEmpty")} description={t("returnsEmptyHint")} />}
        />
      )}
    </Card>
  );
}

/** TK-4/4: qisqa hisobot — aptekalardan qaytgan / aptekalarda qolgan / qabul kutilmoqda / omborda qolgan. */
function RecallReportLine({ report }: { report: Report }) {
  const t = useTranslations("recall");
  return (
    <p className="mt-1">
      {t("reportLine", {
        returned: formatQuantity(report.customerReturned),
        at: formatQuantity(report.atCustomers),
        pending: formatQuantity(report.pendingReturns),
        stock: formatQuantity(report.stockLeft),
      })}
    </p>
  );
}

function Outflows({ report }: { report: Report }) {
  const t = useTranslations("recall");
  if (report.outflows.length === 0) return <p className="text-caption text-text-secondary">{t("outflowsEmpty")}</p>;
  return (
    <ul className="list-disc pl-5 text-[13px]">
      {report.outflows.map((o) => (
        <li key={`${o.docType}-${o.docId}-${o.warehouse}-${o.series}`}>
          <span className="font-mono">{o.docNumber}</span> · {o.warehouse} · {o.series} — {formatQuantity(o.qty)}
        </li>
      ))}
    </ul>
  );
}

/** TK-4/4: yopish — shartlar (kutilayotgan QM yoʻq, omborda qoldiq yoʻq), izoh; yopilgach seriya bloki olinadi. */
function CloseRecall({ detail, onClosed }: { detail: Detail; onClosed?: (id: number) => void }) {
  const t = useTranslations("recall");
  const qc = useQueryClient();
  const [open, setOpen] = useState(false);
  const [note, setNote] = useState("");
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const r = detail.report;
  const err = describeError(error);

  async function run() {
    setPending(true);
    setError(null);
    try {
      await ensureCsrf();
      const res = await unwrap(
        api.POST("/api/recalls/{id}/close", { params: { path: { id: detail.recall.id } }, body: { note: note.trim() } }),
      );
      await qc.invalidateQueries({ queryKey: ["recall-trace"] });
      await qc.invalidateQueries({ queryKey: ["recalls"] });
      await qc.invalidateQueries({ queryKey: ["recall", detail.recall.id] });
      setOpen(false);
      setNote("");
      onClosed?.(detail.recall.id);
      toast({ tone: "success", title: t("closedTitle", { number: res.recall.number }), description: t("closedText") });
    } catch (e) {
      setError(e);
    } finally {
      setPending(false);
    }
  }

  const check = (ok: boolean, text: string) => (
    <li className={cn("flex items-start gap-2", ok ? "text-success" : "text-danger")}>
      {ok ? (
        <CircleCheck className="mt-0.5 size-4 shrink-0" strokeWidth={1.5} aria-hidden />
      ) : (
        <XCircle className="mt-0.5 size-4 shrink-0" strokeWidth={1.5} aria-hidden />
      )}
      <span>{text}</span>
    </li>
  );

  return (
    <>
      <Button
        variant="secondary"
        icon={Lock}
        onClick={() => {
          setError(null);
          setOpen(true);
        }}
      >
        {t("closeAction")}
      </Button>
      <Modal
        open={open}
        onClose={() => setOpen(false)}
        title={t("closeTitle", { number: detail.recall.number })}
        primaryAction={{ label: t("closeAction"), onClick: () => void run(), loading: pending, disabled: !r.canClose }}
        secondaryAction={{ label: t("cancel"), onClick: () => setOpen(false) }}
      >
        <ul className="flex flex-col gap-1 text-body">
          {check(
            r.pendingReturns === 0,
            r.pendingReturns === 0 ? t("checkPendingOk") : t("checkPending", { qty: formatQuantity(r.pendingReturns) }),
          )}
          {check(r.stockLeft === 0, r.stockLeft === 0 ? t("checkStockOk") : t("checkStock", { qty: formatQuantity(r.stockLeft) }))}
        </ul>
        {r.atCustomers > 0 ? (
          <Alert tone="warning" title={t("checkCustomers", { qty: formatQuantity(r.atCustomers) })} className="mt-3">
            {t("checkCustomersHint")}
          </Alert>
        ) : null}
        <p className="mt-3 text-[13px] font-medium">{t("outflowsTitle")}</p>
        <Outflows report={r} />
        <label className="mt-3 flex flex-col gap-1.5">
          <span className="text-[13px] font-medium">{t("closeNote")}</span>
          <textarea
            value={note}
            onChange={(e) => setNote(e.target.value)}
            maxLength={500}
            rows={2}
            placeholder={t("closeNoteHint")}
            className="resize-y rounded-control border border-border bg-surface px-3 py-[7px] text-body outline-none focus:border-primary"
          />
        </label>
        <p className="mt-2 text-caption text-text-secondary">{t("closeEffect")}</p>
        {err.message ? (
          <Alert tone="danger" title={t("closeFailed")} className="mt-3">
            {err.message}
          </Alert>
        ) : null}
      </Modal>
    </>
  );
}

/** TK-4/4: yopilgan rekolkatsiya hisoboti (roʻyxatdan yoki bildirishnoma havolasidan ochilganda). */
function ClosedRecall({ id }: { id: number }) {
  const t = useTranslations("recall");
  const detail = useQuery({
    queryKey: ["recall", id],
    queryFn: () => unwrap(api.GET("/api/recalls/{id}", { params: { path: { id } } })),
  });
  const d = detail.data;
  if (detail.error) return <ErrorState error={detail.error} onRetry={() => void detail.refetch()} />;
  if (!d) return null;
  return (
    <Alert tone="success" icon={CircleCheck} title={t("closedBanner", { number: d.recall.number })} className="mb-4">
      <p>
        {t("closedBy", {
          at: d.recall.closedAt ? formatDateTime(new Date(d.recall.closedAt)) : "—",
          who: d.closedBy ?? "—",
          reason: d.recall.reason,
        })}
      </p>
      {d.closeNote ? <p className="mt-1">{t("closedNote", { note: d.closeNote })}</p> : null}
      <RecallReportLine report={d.report} />
      <p className="mt-2 font-medium">{t("outflowsTitle")}</p>
      <Outflows report={d.report} />
    </Alert>
  );
}
