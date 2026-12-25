"use client";

import { keepPreviousData, useQuery } from "@tanstack/react-query";
import { CircleCheck, ScanBarcode, TriangleAlert } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Badge } from "@/components/ui/badge";
import type { PageSize } from "@/components/ui/pagination";
import { EmptyState, ErrorState, NoResultsState } from "@/components/ui/system-states";
import { Table, type TableColumn } from "@/components/ui/table";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { formatQuantity } from "@/lib/format";
import { markCodeBalanceFileName, markCodeBalanceQuery } from "./mark-code-stock-model";

type Row = components["schemas"]["CodeBalanceRow"];

/**
 * MK2 «Kodlar qoldigʻi»: dori × filial boʻyicha reyestrdagi kodlar holatlar kesimida, tizimdagi qoldiq va farq (kodsiz qoldiq,
 * ortiqcha kod). Qidiruv va filial — sahifa sarlavhasidan; Excel — sahifa sarlavhasidagi tugma (shu filtr bilan).
 */
export function MarkCodeBalanceTable({
  branchId,
  q,
  enabled,
  onClearSearch,
}: {
  branchId: number | null | undefined;
  q: string;
  enabled: boolean;
  onClearSearch: () => void;
}) {
  const t = useTranslations("stock.markCodes");
  const [pageAt, setPageAt] = useState<{ key: string; page: number }>({ key: "", page: 1 });
  const key = `${branchId ?? ""}|${q}`;
  const page = pageAt.key === key ? pageAt.page : 1;
  const setPage = (p: number) => setPageAt({ key, page: p });
  const [size, setSize] = useState<PageSize>(50);
  const list = useQuery({
    queryKey: ["stock", "mark-code-balance", branchId, q, page, size],
    queryFn: () =>
      unwrap(
        api.GET("/api/marking/code-balance", {
          params: { query: { branchId: branchId ?? undefined, q: q || undefined, page: page - 1, size } },
        }),
      ),
    enabled,
    placeholderData: keepPreviousData,
  });
  const rows = list.data?.items ?? [];
  const sum = list.data?.totals;
  const qty = (n: number) => formatQuantity(n);

  const columns: TableColumn<Row>[] = [
    { key: "productName", title: t("col.product"), wrap: true },
    { key: "branchName", title: t("col.branch"), wrap: true },
    { key: "stockQty", title: t("col.stock"), align: "right", render: (r) => qty(r.stockQty) },
    { key: "inStock", title: t("col.inStockShort"), align: "right", render: (r) => qty(r.inStock) },
    { key: "reserved", title: t("col.reserved"), align: "right", render: (r) => qty(r.reserved) },
    { key: "marked", title: t("col.marked"), align: "right", render: (r) => qty(r.marked) },
    { key: "shippedCustomer", title: t("col.shippedCustomer"), align: "right", render: (r) => qty(r.shippedCustomer) },
    { key: "shippedReserve", title: t("col.shippedReserve"), align: "right", render: (r) => qty(r.shippedReserve) },
    { key: "returned", title: t("col.returned"), align: "right", render: (r) => qty(r.returned) },
    { key: "withoutCodes", title: t("col.without"), align: "right", render: (r) => qty(r.withoutCodes) },
    {
      key: "state",
      title: t("col.state"),
      render: (r) =>
        r.excess > 0 ? (
          <Badge tone="warning" icon={TriangleAlert}>
            {t("state.excessBy", { n: qty(r.excess) })}
          </Badge>
        ) : r.withoutCodes > 0 ? (
          <Badge tone="neutral" icon={ScanBarcode}>
            {t("state.partial")}
          </Badge>
        ) : (
          <Badge tone="success" icon={CircleCheck}>
            {t("state.full")}
          </Badge>
        ),
    },
  ];

  if (list.error) return <ErrorState error={list.error} onRetry={() => list.refetch()} />;
  return (
    <Table
      caption={t("balanceTitle")}
      density="compact"
      columns={columns}
      rows={rows}
      rowKey={(r) => `${r.productId}-${r.branchId}`}
      loading={!enabled || list.isPending}
      toolbar={
        sum && rows.length > 0 ? (
          <span className="text-caption text-text-secondary tabular-nums" data-testid="mark-code-balance-sum">
            {t("balanceSum", {
              stock: qty(sum.stockQty),
              inStock: qty(sum.inStock + sum.reserved),
              marked: qty(sum.marked),
              without: qty(sum.withoutCodes),
              excess: qty(sum.excess),
            })}
          </span>
        ) : undefined
      }
      pagination={
        list.data
          ? {
              page,
              pageSize: size,
              total: list.data.total,
              onPageChange: setPage,
              onPageSizeChange: (s) => (setSize(s), setPage(1)),
            }
          : undefined
      }
      emptyState={
        q ? (
          <NoResultsState onClearFilters={onClearSearch} />
        ) : (
          <EmptyState icon={ScanBarcode} title={t("emptyTitle")} description={t("emptyHint")} />
        )
      }
    />
  );
}

/** Kodlar qoldigʻi Excel (dori × filial × holat). Xato boʻlsa — istisno (sahifa xabar koʻrsatadi). */
export async function downloadMarkCodeBalanceExcel(f: { branchId: number | null; q: string }): Promise<void> {
  const { data, error } = await api.GET("/api/marking/code-balance/export", {
    params: { query: markCodeBalanceQuery(f) },
    parseAs: "blob",
  });
  if (error !== undefined || !data) throw new Error("export");
  const url = URL.createObjectURL(data);
  const a = document.createElement("a");
  a.href = url;
  a.download = markCodeBalanceFileName();
  a.click();
  URL.revokeObjectURL(url);
}
