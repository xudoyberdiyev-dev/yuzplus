"use client";

import { useMutation, useQuery } from "@tanstack/react-query";
import { api, unwrap } from "@/lib/api/client";
import { syncBrowserCompanyScope } from "@/lib/company-scope";
import { ensureCsrf } from "./session";

/** SA0-3: «100+ ID» kompaniyalari — oxirgi foydalanilgani birinchi. */
export function useCompanies(enabled = true) {
  return useQuery({
    queryKey: ["auth", "companies"],
    queryFn: () => unwrap(api.GET("/api/auth/companies")),
    enabled,
    staleTime: 60_000,
  });
}

/** Kompaniyani almashtirish: server yangi sessiya ochadi; brauzerdagi barcha kesh tashlanadi (toʻliq qayta yuklash). */
export function useSwitchCompany() {
  return useMutation({
    mutationFn: async (companyId: number) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/auth/company", { body: { companyId } }));
    },
    onSuccess: (me) => {
      syncBrowserCompanyScope(me.company?.id);
      window.location.assign("/");
    },
  });
}

/** Kirishdan keyin: 2 va undan koʻp kompaniya boʻlsa — tanlash sahifasi. */
export function afterLoginPath(me: { mustChangePassword: boolean; companies?: number }, next: string): string {
  if (me.mustChangePassword) return "/password";
  if ((me.companies ?? 1) >= 2) return `/select-company?next=${encodeURIComponent(next)}`;
  return next;
}
