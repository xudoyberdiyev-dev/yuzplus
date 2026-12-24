"use client";

import { keepPreviousData, useQuery } from "@tanstack/react-query";
import { CircleCheck, ScanBarcode, TriangleAlert } from "lucide-react";
import { useTranslations } from "next-intl";
import { useEffect, useState } from "react";
import { Badge } from "@/components/ui/badge";
import type { PageSize } from "@/components/ui/pagination";
import { EmptyState, ErrorState, ForbiddenState, NoResultsState } from "@/components/ui/system-states";
import { Table, type TableColumn } from "@/components/ui/table";
import { TextField } from "@/components/ui/text-field";
import { can } from "@/features/auth/can";
import { useMe, useScopeBranchId } from "@/features/auth/session";
import { hasFeature, moduleShown } from "@/features/auth/use-feature";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { formatQuantity } from "@/lib/format";
import { MARK_CODE_STOCK_PERM, codesExceedStock, markCodeStockShown, markCodeStockTotals } from "./mark-code-stock-model";

type Row = components["schemas"]["MarkCodeStockRow"];

/**
 * MK1 «Qoldiq ↔ kodlar» (egasi 23.12.2026): kodi kiritilgan dorilar boʻyicha qoldiq, omborda (zaxirada) kodlar, markirovkadan
 * oʻtgan, lekin hali sotilmagan kodlar va «kodsiz qoldiq». Reyestr qoldiqqa tegmaydi — faqat koʻrish. «Yangi imkoniyatlar» kaliti
 * va «Markirovka» moduli ortida, ruxsat — qoldiqni koʻrish.
 */
export function MarkCodeStockPage() {
  const t = useTranslations("stock.markCodes");
  const me = useMe();
  const branchId = useScopeBranchId();
  const [q, setQ] = useState("");
  const [debounced, setDebounced] = useState("");
  // Filial almashganda — 1-sahifa (sahifa raqami filialga bogʻlangan)
  const [pageAt, setPageAt] = useState<{ branchId: number | null | undefined; page: number }>({ branchId, page: 1 });
  const page = pageAt.branchId === branchId ? pageAt.page : 1;
  const setPage = (p: number) => setPageAt({ branchId, page: p });
  const [size, setSize] = useState<PageSize>(50);
  useEffect(() => {
    const h = setTimeout(() => setDebounced(q.trim()), 300);
    return () => clearTimeout(h);
  }, [q]);
  const allowed = markCodeStockShown({
    newFeatures: hasFeature(me.data, "new_features"),
    markingModule: moduleShown(me.data, "mod_marking"),
    canView: can(me.data, MARK_CODE_STOCK_PERM),
  });
  const list = useQuery({
    queryKey: ["stock", "mark-code-stock", branchId, debounced, page, size],
    queryFn: () =>
      unwrap(
        api.GET("/api/marking/code-stock", {
          params: { query: { branchId: branchId ?? undefined, q: debounced || undefined, page: page - 1, size } },
        }),
      ),
    enabled: !!me.data && allowed,
    placeholderData: keepPreviousData,
  });

  if (me.data && !allowed) return <ForbiddenState description={t("forbidden")} />;
  const rows = list.data?.items ?? [];
  const sum = markCodeStockTotals(rows);

  const columns: TableColumn<Row>[] = [
    { key: "productName", title: t("col.product"), wrap: true },
    { key: "stockQty", title: t("col.stock"), align: "right", render: (r) => formatQuantity(r.stockQty) },
    { key: "codesInStock", title: t("col.inStock"), align: "right", render: (r) => formatQuantity(r.codesInStock) },
    { key: "codesMarked", title: t("col.marked"), align: "right", render: (r) => formatQuantity(r.codesMarked) },
    { key: "withoutCodes", title: t("col.without"), align: "right", render: (r) => formatQuantity(r.withoutCodes) },
    {
      key: "state",
      title: t("col.state"),
      render: (r) =>
        codesExceedStock(r) ? (
          <Badge tone="warning" icon={TriangleAlert}>
            {t("state.exceed")}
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

  return (
    <>
      <div className="mb-2 flex items-baseline gap-2">
        <h1 className="text-page-title">{t("title")}</h1>
        {list.data ? <span className="text-body text-text-secondary tabular-nums">{formatQuantity(list.data.total)}</span> : null}
      </div>
      <p className="mb-4 max-w-3xl text-caption text-text-secondary">{t("about")}</p>
      {list.error ? (
        <ErrorState error={list.error} onRetry={() => list.refetch()} />
      ) : (
        <Table
          caption={t("title")}
          density="compact"
          columns={columns}
          rows={rows}
          rowKey={(r) => String(r.productId)}
          // Sessiya hali yuklanmoqda (soʻrov oʻchiq) ham — yuklanish, «boʻsh» emas
          loading={!me.data || list.isPending}
          toolbar={
            <div className="flex flex-wrap items-center justify-between gap-3">
              <div className="w-80 max-w-full">
                <TextField
                  label={t("search")}
                  variant="search"
                  size="sm"
                  value={q}
                  onChange={(v) => (setQ(v), setPage(1))}
                  placeholder={t("searchPlaceholder")}
                  className="[&>label]:sr-only"
                />
              </div>
              {rows.length > 0 ? (
                <span className="text-caption text-text-secondary tabular-nums" data-testid="mark-code-stock-sum">
                  {t("sum", {
                    stock: formatQuantity(sum.stockQty),
                    inStock: formatQuantity(sum.codesInStock),
                    marked: formatQuantity(sum.codesMarked),
                    without: formatQuantity(sum.withoutCodes),
                  })}
                </span>
              ) : null}
            </div>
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
            debounced ? (
              <NoResultsState onClearFilters={() => (setQ(""), setDebounced(""), setPage(1))} />
            ) : (
              <EmptyState icon={ScanBarcode} title={t("emptyTitle")} description={t("emptyHint")} />
            )
          }
        />
      )}
      <p className="mt-2 text-caption text-text-secondary">{t("note")}</p>
    </>
  );
}
