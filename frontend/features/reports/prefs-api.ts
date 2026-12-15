"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { ensureCsrf } from "@/features/auth/session";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";

/** V1Y-5 K6: foydalanuvchining hisobot sevimlilari va saqlangan filtrlari (serverda). */
export type ReportPrefsView = components["schemas"]["PrefsView"];
export type SavedFilter = components["schemas"]["SavedFilter"];

const KEY = ["report-prefs"] as const;

export function useReportPrefs(enabled = true) {
  return useQuery({ queryKey: KEY, queryFn: () => unwrap(api.GET("/api/reports/prefs")), enabled, staleTime: 60_000 });
}

export function useToggleFavorite() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (v: { reportKey: string; favorite: boolean }) => {
      await ensureCsrf();
      return unwrap(api.PUT("/api/reports/prefs/favorites", { body: v }));
    },
    onSuccess: (favorites) => qc.setQueryData<ReportPrefsView>(KEY, (old) => (old ? { ...old, favorites } : old)),
  });
}

export function useSaveFilter() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (v: { reportKey: string; name: string; params: Record<string, string> }) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/reports/prefs/filters", { body: v }));
    },
    onSuccess: () => qc.invalidateQueries({ queryKey: KEY }),
  });
}

export function useDeleteFilter() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (id: number) => {
      await ensureCsrf();
      return unwrap(api.DELETE("/api/reports/prefs/filters/{id}", { params: { path: { id } } }));
    },
    onSuccess: () => qc.invalidateQueries({ queryKey: KEY }),
  });
}
