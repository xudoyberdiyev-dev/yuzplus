"use client";

import { useQuery } from "@tanstack/react-query";
import { Lock, PackageSearch, SearchX, ShoppingCart } from "lucide-react";
import { useTranslations } from "next-intl";
import { type FormEvent, useState } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { Select, type SelectOption } from "@/components/ui/select";
import { EmptyState, ErrorState, ForbiddenState } from "@/components/ui/system-states";
import { Table, type TableColumn } from "@/components/ui/table";
import { TextField } from "@/components/ui/text-field";
import { can } from "@/features/auth/can";
import { useMe } from "@/features/auth/session";
import { useFeature } from "@/features/auth/use-feature";
import { searchProducts } from "@/features/prices/api";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { formatDate, formatQuantity } from "@/lib/format";
import { recallKpis } from "./recall-model";

type Trace = components["schemas"]["RecallTrace"];
type StockRow = components["schemas"]["RecallStock"];
type ReservationRow = components["schemas"]["RecallReservation"];
type CustomerRow = components["schemas"]["RecallCustomer"];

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

  const trace = useQuery({
    queryKey: ["recall-trace", query],
    enabled: query !== null,
    queryFn: () => unwrap(api.GET("/api/recalls/trace", { params: { query: query! } })),
  });

  if (me.data && (!v2 || !can(me.data, "recall.manage"))) return <ForbiddenState />;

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

      {query === null ? (
        <EmptyState icon={PackageSearch} title={t("pick")} description={t("pickHint")} />
      ) : trace.isError ? (
        <ErrorState error={trace.error} onRetry={() => void trace.refetch()} />
      ) : trace.data && trace.data.batches.length === 0 ? (
        <EmptyState icon={SearchX} title={t("notFound")} description={t("notFoundHint")} />
      ) : (
        <TraceView data={trace.data} loading={trace.isLoading} />
      )}
    </>
  );
}

function TraceView({ data, loading }: { data: Trace | undefined; loading: boolean }) {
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
          <p className="mb-3 text-[13px] text-text-secondary">
            <span className="font-medium text-text-primary">{data.product}</span>
            {" · "}
            {t("batches", { list: data.batches.map((b) => `${b.series} (${day(b.expiryDate)})`).join(", ") })}
          </p>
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
      <p className="text-[13px] text-text-secondary">{t("next")}</p>
    </div>
  );
}
