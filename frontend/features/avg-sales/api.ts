"use client";

import { keepPreviousData, useQuery } from "@tanstack/react-query";
import { ensureCsrf } from "@/features/auth/session";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";

/** T8-4 «Oʻrtacha sotuv» va buyurtma tavsiyasi (Ombor guruhi): avgsales.view. */
export type AvgSalesView = components["schemas"]["AvgSalesView"];
export type AvgSalesRow = components["schemas"]["AvgSalesRow"];
export type AvgSalesDetail = components["schemas"]["AvgSalesDetail"];
export type AvgPeriod = AvgSalesView["period"];
export type AvgLevel = AvgSalesRow["level"];

export const AVGSALES_VIEW = "avgsales.view";
export const PERIODS: AvgPeriod[] = ["W4", "M3", "M6"];

export type AvgFilter = {
  branchId: number | null;
  period: AvgPeriod;
  reserveDays: number;
  productIds: number[];
  manufacturerIds: number[];
  supplierId: number | null;
};

function query(f: AvgFilter) {
  return {
    branchId: f.branchId ?? undefined,
    period: f.period,
    reserveDays: f.reserveDays,
    productIds: f.productIds.length > 0 ? f.productIds : undefined,
    manufacturerIds: f.manufacturerIds.length > 0 ? f.manufacturerIds : undefined,
    supplierId: f.supplierId ?? undefined,
  };
}

export function useAvgSales(f: AvgFilter, enabled = true) {
  return useQuery({
    queryKey: ["avg-sales", f],
    queryFn: () => unwrap(api.GET("/api/avg-sales", { params: { query: query(f) } })),
    placeholderData: keepPreviousData,
    staleTime: 60_000,
    enabled,
  });
}

export function useAvgSalesDetail(productId: number | null, f: AvgFilter) {
  return useQuery({
    queryKey: ["avg-sales", "detail", productId, f.branchId, f.period, f.reserveDays],
    queryFn: () =>
      unwrap(
        api.GET("/api/avg-sales/{productId}", {
          params: {
            path: { productId: productId ?? 0 },
            query: { branchId: f.branchId ?? undefined, period: f.period, reserveDays: f.reserveDays },
          },
        }),
      ),
    enabled: productId !== null,
    staleTime: 60_000,
  });
}

/** Buyurtma roʻyxati Excel (taʼminotchiga). */
export async function downloadOrderList(branchId: number | null, lines: { productId: number; qty: number }[]): Promise<void> {
  await ensureCsrf();
  const { data, error } = await api.POST("/api/avg-sales/order-list.xlsx", {
    body: { branchId: branchId ?? undefined, lines },
    parseAs: "blob",
  });
  if (error !== undefined || !data) throw new Error("export");
  const url = URL.createObjectURL(data);
  const a = document.createElement("a");
  a.href = url;
  a.download = "buyurtma-royxati.xlsx";
  a.click();
  URL.revokeObjectURL(url);
}

/* ── T9 «Oʻrtacha sotuv» v2 ── */
export type AvgSearchHit = components["schemas"]["AvgSearchHit"];
export type AvgSupplier = components["schemas"]["AvgSupplier"];
export type AvgSeries = components["schemas"]["AvgSeries"];
export type AvgCheapest = components["schemas"]["AvgCheapest"];

/** Dori qidiruvi (faqat dorilar, server — trigram indeks). */
export function useAvgSearch(text: string, branchId: number | null, enabled: boolean) {
  const q = text.trim();
  return useQuery({
    queryKey: ["avg-sales", "search", q, branchId],
    queryFn: () => unwrap(api.GET("/api/avg-sales/search", { params: { query: { q, branchId: branchId ?? undefined } } })),
    enabled: enabled && q.length > 0,
    placeholderData: keepPreviousData,
    staleTime: 30_000,
  });
}
