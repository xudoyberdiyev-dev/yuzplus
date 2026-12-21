"use client";

import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { ensureCsrf } from "@/features/auth/session";
import { ApiError, api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import type { ModuleKey } from "@/features/auth/use-feature";

/** Super admin paneli (SA0-5): faqat `/api/platform/*` — kompaniya ichki API’siga tegmaydi. */
export type PlatformLoginResult = components["schemas"]["PlatformLoginResult"];
export type CompanyRow = components["schemas"]["CompanyRow"];
export type CompanyList = components["schemas"]["CompanyList"];
export type NewCompany = components["schemas"]["NewCompany"];
export type CreatedCompany = components["schemas"]["CreatedCompany"];
export type Industry = NewCompany["industry"];
export type CompanyCard = components["schemas"]["CompanyCard"];
export type AuditRow = components["schemas"]["PlatformAuditRow"];
export type AuditPage = components["schemas"]["PlatformAuditPage"];
export type CompanyModuleRow = components["schemas"]["CompanyModuleRow"];

export const INDUSTRIES: Industry[] = ["PHARMA", "FMCG", "HOUSEHOLD", "BUILDING", "OTHER"];

/** Asosiy (1-) kompaniya — uni toʻxtatib boʻlmaydi (backend ham `platform.mainCompany` bilan rad etadi). */
export const MAIN_COMPANY_ID = 1;

export const PLATFORM_ME_KEY = ["platform", "me"] as const;
export const PLATFORM_COMPANIES_KEY = ["platform", "companies"] as const;

export const platformCompanyKey = (id: number) => ["platform", "company", id] as const;
export const PLATFORM_AUDIT_KEY = ["platform", "audit"] as const;
export const platformModulesKey = (id: number) => ["platform", "company", id, "modules"] as const;
export const platformTermKey = (id: number) => ["platform", "company", id, "term"] as const;

const AUDIT_ACTION_KEYS = {
  "platform.login": "auditLogin",
  "platform.loginCodeWrong": "auditLoginCodeWrong",
  "platform.totpEnrolled": "auditTotpEnrolled",
  "platform.companyCreate": "auditCompanyCreate",
  "platform.companyStatus": "auditCompanyStatus",
  "platform.companyModule": "auditCompanyModule",
  "platform.companyTerm": "auditCompanyTerm",
} as const;

export type AuditActionKey = (typeof AUDIT_ACTION_KEYS)[keyof typeof AUDIT_ACTION_KEYS];

/** Platforma auditi amali → tarjima kaliti; nomaʼlum amal — `null` (xom nomi koʻrsatiladi). */
export function auditActionKey(action: string): AuditActionKey | null {
  return Object.hasOwn(AUDIT_ACTION_KEYS, action) ? AUDIT_ACTION_KEYS[action as keyof typeof AUDIT_ACTION_KEYS] : null;
}

/** Xavfli (diqqat talab qiladigan) amal — notoʻgʻri kod bilan kirishga urinish. */
export function isAuditWarning(action: string): boolean {
  return action === "platform.loginCodeWrong";
}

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
    onSuccess: (list, { id }) => {
      qc.setQueryData(PLATFORM_COMPANIES_KEY, list);
      void qc.invalidateQueries({ queryKey: platformCompanyKey(id) });
      void qc.invalidateQueries({ queryKey: PLATFORM_AUDIT_KEY });
    },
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

export function useCompanyCard(id: number, enabled: boolean) {
  return useQuery({
    queryKey: platformCompanyKey(id),
    queryFn: () => unwrap(api.GET("/api/platform/companies/{id}", { params: { path: { id } } })),
    enabled,
    retry: (count, e) => !(e instanceof ApiError && e.isClientError) && count < 2,
  });
}

export function usePlatformAudit(enabled: boolean, pageSize = 50) {
  return useInfiniteQuery({
    queryKey: [...PLATFORM_AUDIT_KEY, pageSize],
    queryFn: ({ pageParam }: { pageParam: number | undefined }) =>
      unwrap(api.GET("/api/platform/audit", { params: { query: { limit: pageSize, beforeId: pageParam } } })),
    initialPageParam: undefined as number | undefined,
    getNextPageParam: (last: AuditPage) => last.nextBeforeId ?? undefined,
    enabled,
  });
}

/** KS1: kompaniya modullari (super admin, kompaniya kartasi → «Modullar»). */
export function useCompanyModules(id: number, enabled: boolean) {
  return useQuery({
    queryKey: platformModulesKey(id),
    queryFn: () => unwrap(api.GET("/api/platform/companies/{id}/modules", { params: { path: { id } } })),
    enabled,
  });
}

export function useSetCompanyModule() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, key, enabled }: { id: number; key: string; enabled: boolean }) => {
      await ensureCsrf();
      return unwrap(api.PUT("/api/platform/companies/{id}/modules/{key}", { params: { path: { id, key } }, body: { enabled } }));
    },
    onSuccess: (rows, { id }) => {
      qc.setQueryData(platformModulesKey(id), rows);
      void qc.invalidateQueries({ queryKey: platformTermKey(id) }); // avtomatik atama farmatsevtika moduliga bogʻliq
      void qc.invalidateQueries({ queryKey: platformCompanyKey(id), exact: true });
      void qc.invalidateQueries({ queryKey: PLATFORM_AUDIT_KEY });
    },
  });
}

/** KS3: kompaniya atamasi (super admin, «Modullar» kartasi). `term: null` — avtomatik. */
export type CompanyTerm = components["schemas"]["CompanyTerm"];
export type TermValue = CompanyTerm["effective"];
export const TERMS: readonly TermValue[] = ["dori", "tovar", "mahsulot"];

export function useCompanyTerm(id: number, enabled: boolean) {
  return useQuery({
    queryKey: platformTermKey(id),
    queryFn: () => unwrap(api.GET("/api/platform/companies/{id}/term", { params: { path: { id } } })),
    enabled,
  });
}

export function useSetCompanyTerm() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, term }: { id: number; term: TermValue | null }) => {
      await ensureCsrf();
      return unwrap(api.PUT("/api/platform/companies/{id}/term", { params: { path: { id } }, body: { term: term ?? undefined } })); // undefined → {} → avtomatik
    },
    onSuccess: (row, { id }) => {
      qc.setQueryData(platformTermKey(id), row);
      void qc.invalidateQueries({ queryKey: PLATFORM_AUDIT_KEY });
    },
  });
}

/** KS1: modul kaliti → tarjima kalitlari (nom va izoh); nomaʼlum — `null`. */
export const MODULE_KEYS: readonly ModuleKey[] = [
  "mod_batch_expiry",
  "mod_marking",
  "mod_driver_app",
  "mod_pharma",
  "mod_fractional_qty",
  "mod_tara",
];
export function isKnownModule(key: string): key is ModuleKey {
  return (MODULE_KEYS as readonly string[]).includes(key);
}
