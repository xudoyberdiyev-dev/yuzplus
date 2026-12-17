"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { ensureCsrf } from "@/features/auth/session";
import { ApiError, api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";

/** Super admin paneli (SA0-5): faqat `/api/platform/*` — kompaniya ichki API’siga tegmaydi. */
export type PlatformLoginResult = components["schemas"]["PlatformLoginResult"];
export type CompanyRow = components["schemas"]["CompanyRow"];
export type CompanyList = components["schemas"]["CompanyList"];
export type NewCompany = components["schemas"]["NewCompany"];
export type CreatedCompany = components["schemas"]["CreatedCompany"];
export type Industry = NewCompany["industry"];

export const INDUSTRIES: Industry[] = ["PHARMA", "FMCG", "HOUSEHOLD", "BUILDING", "OTHER"];

/** Asosiy (1-) kompaniya — uni toʻxtatib boʻlmaydi (backend ham `platform.mainCompany` bilan rad etadi). */
export const MAIN_COMPANY_ID = 1;

export const PLATFORM_ME_KEY = ["platform", "me"] as const;
export const PLATFORM_COMPANIES_KEY = ["platform", "companies"] as const;

/** 6 xonali kod: joylashtirilgan matndan faqat raqamlar olinadi. */
export function normalizeCode(input: string): string {
  return input.replace(/\D/g, "").slice(0, 6);
}

/** STIR — ixtiyoriy, berilsa 9 ta raqam. */
export function isValidTin(tin: string): boolean {
  return tin.trim() === "" || /^\d{9}$/.test(tin.trim());
}

/**
 * Login+parol (kodsiz) soʻrovidan keyingi qadam. Backend bitta soʻrovda uchalasini tekshiradi:
 * `platform.codeWrong` — parol toʻgʻri, ilova ulangan → kod soʻraymiz; `SETUP` — ilova hali ulanmagan.
 */
export function credentialsOutcome(result: PlatformLoginResult | undefined, error?: unknown): "setup" | "otp" | "done" | "error" {
  if (error !== undefined) return error instanceof ApiError && error.code === "platform.codeWrong" ? "otp" : "error";
  if (result?.status === "SETUP") return result.otpauthUri && result.secret ? "setup" : "error";
  return result?.status === "OK" ? "done" : "error";
}

export function usePlatformMe() {
  return useQuery({
    queryKey: PLATFORM_ME_KEY,
    queryFn: () => unwrap(api.GET("/api/platform/me")),
    retry: false,
  });
}

export function usePlatformLogin() {
  return useMutation({
    mutationFn: async (body: { login: string; password: string; code?: string }): Promise<PlatformLoginResult> => {
      await ensureCsrf();
      return unwrap(api.POST("/api/platform/login", { body }));
    },
  });
}

export function useConfirmTotp() {
  return useMutation({
    mutationFn: async (code: string): Promise<PlatformLoginResult> => {
      await ensureCsrf();
      return unwrap(api.POST("/api/platform/totp/confirm", { body: { code } }));
    },
  });
}

export function usePlatformLogout() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async () => {
      await ensureCsrf();
      await unwrap(api.POST("/api/platform/logout"));
    },
    onSettled: () => qc.removeQueries({ queryKey: ["platform"] }),
  });
}

export function useCompanies(enabled: boolean) {
  return useQuery({
    queryKey: PLATFORM_COMPANIES_KEY,
    queryFn: () => unwrap(api.GET("/api/platform/companies")),
    enabled,
  });
}

export function useCompanyStatus() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, status }: { id: number; status: "ACTIVE" | "SUSPENDED" }) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/platform/companies/{id}/status", { params: { path: { id } }, body: { status } }));
    },
    onSuccess: (list) => qc.setQueryData(PLATFORM_COMPANIES_KEY, list),
  });
}

export function useCreateCompany() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (body: NewCompany) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/platform/companies", { body }));
    },
    onSuccess: () => qc.invalidateQueries({ queryKey: PLATFORM_COMPANIES_KEY }),
  });
}
