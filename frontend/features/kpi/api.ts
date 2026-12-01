"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { ensureCsrf } from "@/features/auth/session";
import { api, unwrap } from "@/lib/api/client";

/** OK3–OK6: savdo rejalari va operator KPI. */
export const KPI_VIEW = "kpi.view";
export const KPI_PLAN = "kpi.plan";

const KEY = ["kpi"] as const;

export function useMyKpi(enabled: boolean) {
  return useQuery({ queryKey: [...KEY, "me"], queryFn: () => unwrap(api.GET("/api/kpi/me")), enabled, refetchInterval: 300_000 });
}

export function useOperatorsKpi(from: string, to: string, enabled: boolean) {
  return useQuery({
    queryKey: [...KEY, "operators", from, to],
    queryFn: () => unwrap(api.GET("/api/kpi/operators", { params: { query: { from, to } } })),
    enabled,
  });
}

export function useSalesPlans(enabled: boolean) {
  return useQuery({ queryKey: [...KEY, "plans"], queryFn: () => unwrap(api.GET("/api/sales-plans")), enabled });
}

export type PlanKind = "MONTH" | "WEEK" | "CUSTOM";

export type PlanBody = {
  operatorId: number;
  periodKind: PlanKind;
  dateFrom: string;
  dateTo: string;
  planAmount: string;
  kpiPct: string;
  overPct: string;
  note?: string;
};

function useKpiMutation<T, R>(fn: (v: T) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (v: T) => {
      await ensureCsrf();
      return fn(v);
    },
    onSuccess: () => qc.invalidateQueries({ queryKey: KEY }),
  });
}

export const useSavePlan = () =>
  useKpiMutation(({ id, body }: { id?: number; body: PlanBody }) =>
    id ? unwrap(api.PUT("/api/sales-plans/{id}", { params: { path: { id } }, body })) : unwrap(api.POST("/api/sales-plans", { body })),
  );

export const useRemovePlan = () =>
  useKpiMutation(({ id, reason }: { id: number; reason: string }) =>
    unwrap(api.POST("/api/sales-plans/{id}/deactivate", { params: { path: { id } }, body: { reason } })),
  );

export function kpiExportHref(from: string, to: string) {
  return `/api/kpi/operators/export?${new URLSearchParams({ from, to }).toString()}`;
}

/** Oy chegaralari (ISO): «2026-12-01» → [«2026-12-01», «2026-12-31»]. */
export function monthRange(iso: string): [string, string] {
  const [y, m] = iso.split("-").map(Number);
  const last = new Date(Date.UTC(y ?? 1970, m ?? 1, 0)).getUTCDate();
  const mm = String(m).padStart(2, "0");
  return [`${y}-${mm}-01`, `${y}-${mm}-${String(last).padStart(2, "0")}`];
}

/** Hafta (dushanba–yakshanba) chegaralari. */
export function weekRange(iso: string): [string, string] {
  const d = new Date(`${iso}T00:00:00Z`);
  const dow = (d.getUTCDay() + 6) % 7;
  const start = new Date(d.getTime() - dow * 86_400_000);
  const end = new Date(start.getTime() + 6 * 86_400_000);
  return [start.toISOString().slice(0, 10), end.toISOString().slice(0, 10)];
}
