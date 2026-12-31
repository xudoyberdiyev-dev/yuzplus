"use client";

import { keepPreviousData, useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { ensureCsrf } from "@/features/auth/session";
import { ApiError, api, unwrap } from "@/lib/api/client";
import { toApiError } from "@/lib/api/errors";
import type { components } from "@/lib/api/schema";
import type { ModuleKey } from "@/features/auth/use-feature";
import type { MutationHandlers } from "@/lib/api/mutation-handlers";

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
export type AuditIntegrity = components["schemas"]["AuditIntegrity"];
export type AuditDetail = components["schemas"]["PlatformAuditDetail"];
export type AuditField = components["schemas"]["AuditField"];
export type CompanyModuleRow = components["schemas"]["CompanyModuleRow"];
export type TariffRow = components["schemas"]["TariffRow"];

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
  "platform.companyTariff": "auditCompanyTariff",
  "platform.companyTrial": "auditCompanyTrial",
  "platform.companiesExport": "auditCompaniesExport",
  "platform.loginBackup": "auditLoginBackup",
  "platform.loginBackupWrong": "auditLoginBackupWrong",
  "platform.backupRegenerate": "auditBackupRegenerate",
  "platform.staffInvite": "auditStaffInvite",
  "platform.staffInviteResend": "auditStaffInviteResend",
  "platform.staffInviteRevoke": "auditStaffInviteRevoke",
  "platform.staffInviteAccept": "auditStaffInviteAccept",
  "platform.staffRole": "auditStaffRole",
  "platform.staffBlock": "auditStaffBlock",
  "platform.staffUnblock": "auditStaffUnblock",
  "platform.staffTotpReset": "auditStaffTotpReset",
  "platform.staffPasswordReset": "auditStaffPasswordReset",
  "platform.staffSessionEnd": "auditStaffSessionEnd",
  "platform.staffSessionEndAll": "auditStaffSessionEndAll",
  "platform.passwordForgot": "auditPasswordForgot",
  "platform.passwordReset": "auditPasswordReset",
  "platform.passwordChange": "auditPasswordChange",
  "platform.passwordChangeDenied": "auditPasswordChangeDenied",
  "platform.invoiceCreate": "auditInvoiceCreate",
  "platform.invoiceAuto": "auditInvoiceAuto",
  "platform.invoiceCancel": "auditInvoiceCancel",
  "platform.paymentManual": "auditPaymentManual",
  "platform.paymentRefund": "auditPaymentRefund",
  "platform.autoSuspend": "auditAutoSuspend",
  "platform.billingExport": "auditBillingExport",
  "platform.templateUpdate": "auditTemplateUpdate",
  "platform.templateReset": "auditTemplateReset",
  "platform.announcementCreate": "auditAnnouncementCreate",
  "platform.announcementPublish": "auditAnnouncementPublish",
  "platform.announcementEnd": "auditAnnouncementEnd",
  "platform.announcementDelete": "auditAnnouncementDelete",
  "platform.maintenancePlan": "auditMaintenancePlan",
  "platform.maintenanceNow": "auditMaintenanceNow",
  "platform.maintenanceEnd": "auditMaintenanceEnd",
  "platform.legalPublish": "auditLegalPublish",
  "platform.legalAccept": "auditLegalAccept",
  "platform.legalDraftSave": "auditLegalDraftSave",
  "platform.legalDraftDelete": "auditLegalDraftDelete",
  "platform.auditExport": "auditAuditExport",
  "platform.supportCreate": "auditSupportCreate",
  "platform.supportCompanyCreate": "auditSupportCompanyCreate",
  "platform.supportAssign": "auditSupportAssign",
  "platform.supportStatus": "auditSupportStatus",
  "platform.supportPriority": "auditSupportPriority",
  "platform.supportReply": "auditSupportReply",
  "platform.supportNote": "auditSupportNote",
  "platform.supportAutoResolve": "auditSupportAutoResolve",
  "supportAccess.grant": "auditSupportAccessGrant",
  "supportAccess.revoke": "auditSupportAccessRevoke",
  "supportAccess.issue": "auditSupportAccessIssue",
  "supportAccess.start": "auditSupportAccessStart",
  "supportAccess.end": "auditSupportAccessEnd",
  "supportAccess.view": "auditSupportAccessView",
  "supportAccess.denied": "auditSupportAccessDenied",
  "supportAccess.export": "auditSupportAccessExport",
} as const;

export type AuditActionKey = (typeof AUDIT_ACTION_KEYS)[keyof typeof AUDIT_ACTION_KEYS];

/** Platforma auditi amali → tarjima kaliti; nomaʼlum amal — `null` (xom nomi koʻrsatiladi). */
export function auditActionKey(action: string): AuditActionKey | null {
  return Object.hasOwn(AUDIT_ACTION_KEYS, action) ? AUDIT_ACTION_KEYS[action as keyof typeof AUDIT_ACTION_KEYS] : null;
}

/** Xavfli (diqqat talab qiladigan) amallar — notoʻgʻri kod / zaxira kod bilan kirishga urinish. */
export const AUDIT_WARNING_ACTIONS = ["platform.loginCodeWrong", "platform.loginBackupWrong"] as const;

export function isAuditWarning(action: string): boolean {
  return (AUDIT_WARNING_ACTIONS as readonly string[]).includes(action);
}

/**
 * «Xavfli harakatlar» tezkor filtri (dizayn `flag: 'danger'`): kompaniyani toʻxtatish (holat oʻzgarishi) va avto-toʻxtatish,
 * xodimni bloklash hamda kirishdagi xavfsizlik hodisalari (notoʻgʻri parol/kod/zaxira kod, koʻp urinish, bloklanish).
 * Nomlar backend `PlatformAdmins.audit(…)` chaqiruvlaridagi amallar bilan bir xil.
 */
export const AUDIT_DANGER_ACTIONS = [
  "platform.companyStatus",
  "platform.autoSuspend",
  "platform.staffBlock",
  "platform.loginPasswordWrong",
  "platform.loginManyFailures",
  "platform.loginLocked",
  "platform.loginCodeWrong",
  "platform.loginCodeLocked",
  "platform.loginBackupWrong",
  "platform.totpSetupDenied",
] as const;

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
 * `platform.codeWrong` — kod bosqichiga oʻtamiz (natija kod bilan birga tekshiriladi); `SETUP` — ilova hali ulanmagan.
 */
export function credentialsOutcome(result: PlatformLoginResult | undefined, error?: unknown): "setup" | "otp" | "done" | "error" {
  if (error !== undefined) return error instanceof ApiError && error.code === "platform.codeWrong" ? "otp" : "error";
  if (result?.status === "SETUP") return result.otpauthUri && result.secret ? "setup" : "error";
  return result?.status === "OK" ? "done" : "error";
}

export function usePlatformMe(enabled = true) {
  return useQuery({
    queryKey: PLATFORM_ME_KEY,
    queryFn: () => unwrap(api.GET("/api/platform/me")),
    retry: false,
    enabled,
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

/** SA-KARKAS: serverda saralanadigan ustunlar (backend whitelist bilan bir xil). */
export const COMPANY_SORT_KEYS = ["name", "tin", "tariff", "status", "branches", "users", "lastActivity", "createdAt"] as const;
export type CompanySortKey = (typeof COMPANY_SORT_KEYS)[number];
export interface CompanySort {
  key: CompanySortKey;
  dir: "asc" | "desc";
}

export function useCompanies(enabled: boolean, sort?: CompanySort | null) {
  return useQuery({
    queryKey: sort ? ([...PLATFORM_COMPANIES_KEY, sort.key, sort.dir] as const) : PLATFORM_COMPANIES_KEY,
    queryFn: () => unwrap(api.GET("/api/platform/companies", { params: { query: sort ? { sort: sort.key, dir: sort.dir } : {} } })),
    enabled,
    placeholderData: keepPreviousData,
  });
}

export type PlatformHealth = components["schemas"]["PlatformHealth"];
export type HealthError = components["schemas"]["HealthError"];

/** SA-KARKAS: «Platforma holati» — faqat `system.health`; har 30 soniyada yangilanadi (dizayn). */
export function usePlatformHealth(enabled: boolean) {
  return useQuery({
    queryKey: ["platform", "health"] as const,
    queryFn: () => unwrap(api.GET("/api/platform/health")),
    enabled,
    refetchInterval: 30_000,
  });
}

/** SA2: tariflar (limitlar, modullar; narx — faqat «tariffs.view» ruxsati bilan). */
export function useTariffs(enabled: boolean) {
  return useQuery({
    queryKey: ["platform", "tariffs"] as const,
    queryFn: () => unwrap(api.GET("/api/platform/tariffs")),
    enabled,
  });
}

/** SA2: kompaniya tarifini oʻzgartirish (sabab majburiy); tarifga kirmagan modullar oʻchadi. */
export function useCompanyTariff() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, tariff, reason }: { id: number; tariff: string; reason: string }) => {
      await ensureCsrf();
      return unwrap(api.PUT("/api/platform/companies/{id}/tariff", { params: { path: { id } }, body: { tariff, reason } }));
    },
    onSuccess: (_r, { id }) => {
      void qc.invalidateQueries({ queryKey: PLATFORM_COMPANIES_KEY });
      void qc.invalidateQueries({ queryKey: platformCompanyKey(id) });
      void qc.invalidateQueries({ queryKey: platformModulesKey(id) });
      void qc.invalidateQueries({ queryKey: ["platform", "tariffs"] });
      void qc.invalidateQueries({ queryKey: PLATFORM_AUDIT_KEY });
    },
  });
}

/** SA2: sinovni uzaytirish (jami ≤ 30 kun, sabab majburiy). */
export function useCompanyTrial() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, days, reason }: { id: number; days: number; reason: string }) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/platform/companies/{id}/trial", { params: { path: { id } }, body: { days, reason } }));
    },
    onSuccess: (_r, { id }) => {
      void qc.invalidateQueries({ queryKey: PLATFORM_COMPANIES_KEY });
      void qc.invalidateQueries({ queryKey: platformCompanyKey(id) });
      void qc.invalidateQueries({ queryKey: PLATFORM_AUDIT_KEY });
    },
  });
}

/** SA2: sinovga yana necha kun qoʻshish mumkin (yaratilgandan jami 30 kun). */
export function trialDaysLeft(createdAt: string, trialEndsAt: string | null | undefined): number {
  if (!trialEndsAt) return 0;
  const used = Math.round((new Date(trialEndsAt).getTime() - new Date(createdAt).getTime()) / 86_400_000);
  return Math.max(0, 30 - used);
}

export function useCompanyStatus() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, status, reason }: { id: number; status: "ACTIVE" | "SUSPENDED"; reason?: string }) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/platform/companies/{id}/status", { params: { path: { id } }, body: { status, reason } }));
    },
    onSuccess: (list, { id }) => {
      qc.setQueryData(PLATFORM_COMPANIES_KEY, list);
      // saralangan variantlar (kalitda ustun va yoʻnalish) — qayta soʻraladi
      void qc.invalidateQueries({ queryKey: PLATFORM_COMPANIES_KEY, exact: false, predicate: (q) => q.queryKey.length > 2 });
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
    // Javobda vaqtinchalik parol — mutatsiya keshida saqlanmaydi
    gcTime: 0,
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

/** SA6-1: audit jurnali harakat turlari (dizayn «Audit jurnali» → «Harakat turi»; nomidan kirish — SA5-2 dan keyin). */
export const AUDIT_GROUPS = {
  companies: [
    "platform.companyCreate",
    "platform.companyStatus",
    "platform.companyTerm",
    "platform.companiesExport",
    "platform.mainCompany",
    "platform.supportCreate",
    "platform.supportCompanyCreate",
    "platform.supportAssign",
    "platform.supportStatus",
    "platform.supportPriority",
    "platform.supportReply",
    "platform.supportNote",
    "platform.supportAutoResolve",
    "supportAccess.grant",
    "supportAccess.revoke",
    "supportAccess.issue",
    "supportAccess.start",
    "supportAccess.end",
    "supportAccess.view",
    "supportAccess.denied",
    "supportAccess.export",
  ],
  billing: [
    "platform.invoiceCreate",
    "platform.invoiceAuto",
    "platform.invoiceCancel",
    "platform.paymentManual",
    "platform.paymentRefund",
    "platform.autoSuspend",
    "platform.billingExport",
  ],
  tariffs: ["platform.companyTariff", "platform.companyTrial", "platform.companyModule"],
  staff: [
    "platform.staffInvite",
    "platform.staffInviteResend",
    "platform.staffInviteRevoke",
    "platform.staffInviteAccept",
    "platform.staffRole",
    "platform.staffBlock",
    "platform.staffUnblock",
    "platform.staffTotpReset",
    "platform.staffPasswordReset",
    "platform.staffSessionEnd",
    "platform.staffSessionEndAll",
  ],
  settings: [
    "platform.templateUpdate",
    "platform.templateReset",
    "platform.messageTest",
    "platform.announcementCreate",
    "platform.announcementPublish",
    "platform.announcementEnd",
    "platform.announcementDelete",
    "platform.maintenancePlan",
    "platform.maintenanceNow",
    "platform.maintenanceEnd",
    "platform.legalPublish",
    "platform.legalAccept",
    "platform.legalDraftSave",
    "platform.legalDraftDelete",
    "platform.auditExport",
  ],
  login: [
    "platform.login",
    "platform.loginWrong",
    "platform.loginPasswordWrong",
    "platform.loginCodeWrong",
    "platform.loginCodeLocked",
    "platform.loginLocked",
    "platform.loginManyFailures",
    "platform.loginBackup",
    "platform.loginBackupWrong",
    "platform.codeWrong",
    "platform.totpEnrolled",
    "platform.totpSetupDenied",
    "platform.backupRegenerate",
    "platform.passwordForgot",
    "platform.passwordReset",
    "platform.passwordChange",
    "platform.passwordChangeDenied",
  ],
  system: ["platform.keyMissing"],
} as const;

export type AuditGroup = keyof typeof AUDIT_GROUPS;
export const AUDIT_GROUP_KEYS = Object.keys(AUDIT_GROUPS) as AuditGroup[];

/** SA6-2: natija (Qoidalar «Audit jurnali»: Bajarildi · Rad etildi · Muvaffaqiyatsiz — tizim nosozligi). */
export const AUDIT_RESULTS = ["done", "denied", "failed"] as const;
export type AuditResult = (typeof AUDIT_RESULTS)[number];

export function isAuditResult(v: string): v is AuditResult {
  return (AUDIT_RESULTS as readonly string[]).includes(v);
}

/** Xodim filtri: `0` — tizim (avtomatik harakatlar). */
export const AUDIT_SYSTEM_ACTOR = 0;

/**
 * «Kompaniya nomidan kirish» amallari (SA5-2 shu nomlar bilan yozadi; hozircha jurnalda yoʻq — tezkor filtr boʻsh natija beradi).
 */
export const AUDIT_IMPERSONATION_ACTIONS = ["platform.impersonateStart", "platform.impersonateEnd"] as const;

/** Tezkor filtrlar (dizayn «Audit jurnali» → QUICK): Barchasi · Nomidan kirishlar · Xavfli harakatlar · Rad etilganlar. */
export const AUDIT_QUICK_FILTERS = ["all", "imp", "danger", "rej"] as const;
export type AuditQuickFilter = (typeof AUDIT_QUICK_FILTERS)[number];

export interface AuditFilter {
  q: string;
  /** tezkor filtr amallar toʻplami («Nomidan kirishlar» / «Xavfli harakatlar»); berilsa «Harakat turi» oʻrniga ishlaydi */
  quick: "imp" | "danger" | null;
  group: AuditGroup | null;
  from: string | null;
  to: string | null;
  results: AuditResult[];
  accountId: number | null;
  companyId: number | null;
}

export const EMPTY_AUDIT_FILTER: AuditFilter = {
  q: "",
  quick: null,
  group: null,
  from: null,
  to: null,
  results: [],
  accountId: null,
  companyId: null,
};

export function isAuditFilterEmpty(f: AuditFilter): boolean {
  return (
    f.q.trim() === "" &&
    f.quick === null &&
    f.group === null &&
    f.from === null &&
    f.to === null &&
    f.results.length === 0 &&
    f.accountId === null &&
    f.companyId === null
  );
}

export interface AuditQuery {
  q?: string;
  actions?: string;
  results?: string;
  accountId?: number;
  companyId?: number;
  from?: string;
  to?: string;
}

/** Filtr → API soʻrov parametrlari (boʻsh qiymatlar yuborilmaydi; roʻyxat va eksport uchun bir xil). */
export function auditQuery(f: AuditFilter): AuditQuery {
  const q = f.q.trim();
  return {
    ...(q ? { q } : {}),
    ...(f.quick === "imp"
      ? { actions: AUDIT_IMPERSONATION_ACTIONS.join(",") }
      : f.quick === "danger"
        ? { actions: AUDIT_DANGER_ACTIONS.join(",") }
        : f.group
          ? { actions: AUDIT_GROUPS[f.group].join(",") }
          : {}),
    ...(f.results.length > 0 ? { results: [...f.results].sort().join(",") } : {}),
    ...(f.accountId !== null ? { accountId: f.accountId } : {}),
    ...(f.companyId !== null ? { companyId: f.companyId } : {}),
    ...(f.from ? { from: f.from } : {}),
    ...(f.to ? { to: f.to } : {}),
  };
}

/** Qaysi tezkor filtr yoqilgan («Harakat turi» yoki boshqa natija qoʻlda tanlangan boʻlsa — hech biri). */
export function auditQuickFilterOf(f: AuditFilter): AuditQuickFilter | null {
  if (f.quick !== null) return f.quick;
  if (f.group !== null) return null;
  if (f.results.length === 0) return "all";
  return f.results.length === 1 && f.results[0] === "denied" ? "rej" : null;
}

/** Tezkor filtrni qoʻllash: harakat turi va natija almashtiriladi; qidiruv, xodim, kompaniya, sana saqlanadi. */
export function applyAuditQuickFilter(f: AuditFilter, k: AuditQuickFilter): AuditFilter {
  const base: AuditFilter = { ...f, quick: null, group: null, results: [] };
  if (k === "imp" || k === "danger") return { ...base, quick: k };
  if (k === "rej") return { ...base, results: ["denied"] };
  return base;
}

export type AuditQuick = "today" | "d7" | "d30";

/** Tezkor davr (Toshkent sanasi, ikkala chegara ham kiradi): bugun, oxirgi 7 kun, oxirgi 30 kun. */
export function auditQuickRange(kind: AuditQuick, now: number): [string, string] {
  const day = (back: number) => new Date(now + 5 * 3600000 - back * 86400000).toISOString().slice(0, 10);
  const back = kind === "today" ? 0 : kind === "d7" ? 6 : 29;
  return [day(back), day(0)];
}

/** SA6-2: bir eksportda koʻpi bilan (backend `PlatformAuditExport.MAX_ROWS` bilan bir xil). */
export const AUDIT_EXPORT_MAX = 10_000;

export interface AuditDiff {
  field: string;
  before: string;
  after: string;
}

/** Roʻyxatdagi tafsilot matni («rows: 13, …»): `rows` — tanlangan tilda. */
export function auditDetailsText(details: string, rowsLabel: string): string {
  return details.replace(/(^|, )rows: (?=\d)/g, (_m, before: string) => `${before}${rowsLabel}: `);
}

/**
 * Tafsilot kalitlari → yon panel boʻlimlari: «Oldin → Keyin» (`from`/`to` yoki `<x>From`/`<x>To` juftlari), «Sabab» (`reason`),
 * qolganlari — oddiy roʻyxat.
 */
export function splitAuditFields(fields: AuditField[]): { diffs: AuditDiff[]; reason: string | null; rest: AuditField[] } {
  const map = new Map(fields.map((f) => [f.key, f.value]));
  const used = new Set<string>();
  const diffs: AuditDiff[] = [];
  for (const f of fields) {
    const m = /^(.*)From$/.exec(f.key) ?? (f.key === "from" ? ["from", ""] : null);
    if (!m) continue;
    const base = m[1] ?? "";
    const toKey = base === "" ? "to" : `${base}To`;
    const after = map.get(toKey);
    if (after === undefined) continue;
    diffs.push({ field: base, before: f.value, after });
    used.add(f.key);
    used.add(toKey);
  }
  const reason = map.get("reason") ?? null;
  if (reason !== null) used.add("reason");
  return { diffs, reason, rest: fields.filter((f) => !used.has(f.key)) };
}

/** SA6-2: bitta sahifa (cursor — `beforeId`; sahifalar orasida oldingi maʼlumot koʻrinib turadi). */
export function usePlatformAuditPage(enabled: boolean, pageSize: number, filter: AuditFilter, beforeId: number | undefined) {
  const query = auditQuery(filter);
  return useQuery({
    queryKey: [...PLATFORM_AUDIT_KEY, "page", pageSize, query, beforeId ?? null],
    queryFn: () => unwrap(api.GET("/api/platform/audit", { params: { query: { limit: pageSize, beforeId, ...query } } })),
    placeholderData: keepPreviousData,
    enabled,
  });
}

/** SA6-2: yon panel — bitta yozuv tafsiloti. */
export function useAuditDetail(id: number | null) {
  return useQuery({
    queryKey: [...PLATFORM_AUDIT_KEY, "detail", id],
    queryFn: () => unwrap(api.GET("/api/platform/audit/{id}", { params: { path: { id: id ?? 0 } } })),
    enabled: id !== null,
    retry: (count, e) => !(e instanceof ApiError && e.isClientError) && count < 2,
  });
}

/** Fayl nomi: «audit-jurnali-2026-12-26.xlsx» (Toshkent sanasi). */
export function auditExportFileName(now: Date = new Date()): string {
  const day = new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Tashkent" }).format(now);
  return `audit-jurnali-${day}.xlsx`;
}

/** SA6-2: audit jurnali Excel (joriy filtr bilan). Xato — `ApiError` (masalan, `platform.auditExportTooMany`). */
export async function downloadAuditExcel(f: AuditFilter): Promise<void> {
  const res = await api.GET("/api/platform/audit/export", {
    params: { query: auditQuery(f) },
    parseAs: "blob",
  });
  // xato javobi (openapi-fetch) — JSON obyekt sifatida keladi (masalan, 400 «platform.auditExportTooMany»)
  // OpenAPI’da xato javobi tavsiflanmagan — `error` turi `never`, shuning uchun javob holati boʻyicha
  const { response } = res;
  if (!response.ok || !res.data) throw toApiError(response.status, (res as { error?: unknown }).error);
  const url = URL.createObjectURL(res.data);
  const a = document.createElement("a");
  a.href = url;
  a.download = auditExportFileName();
  a.click();
  URL.revokeObjectURL(url);
}

/** SA6-1: audit zanjiri butunligi (barcha yozuvlar xeshi qayta hisoblanadi). */
export function useAuditIntegrity(enabled: boolean) {
  return useQuery({
    queryKey: [...PLATFORM_AUDIT_KEY, "integrity"],
    queryFn: () => unwrap(api.GET("/api/platform/audit/integrity")),
    enabled,
    // butun jurnal qayta hisoblanadi — har fokusda emas
    staleTime: 5 * 60_000,
    refetchOnWindowFocus: false,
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

// ===== SA1-2 / SA1-3: platforma xodimlari =====

export type StaffRow = components["schemas"]["StaffRow"];
export type InviteRow = components["schemas"]["InviteRow"];
export type StaffList = components["schemas"]["StaffList"];
export type PlatformRole = StaffRow["role"];
export type SessionRow = components["schemas"]["SessionRow"];
export type PlatformMe = components["schemas"]["PlatformMe"];

export const PLATFORM_ROLES: readonly PlatformRole[] = ["OWNER", "SUPPORT", "SALES", "ACCOUNTANT"];
export const PLATFORM_STAFF_KEY = ["platform", "staff"] as const;
export const platformSessionsKey = (id: number) => ["platform", "staff", id, "sessions"] as const;
export const platformStaffAuditKey = (id: number) => ["platform", "staff", id, "audit"] as const;

/** Menyu/tugmani koʻrsatish uchun (tekshiruv baribir serverda). */
export function hasPlatformPermission(me: Pick<PlatformMe, "permissions"> | undefined, key: string): boolean {
  return me?.permissions.includes(key) ?? false;
}

/** Taklif / tiklash yoʻli → toʻliq havola (joriy sayt manzili bilan). */
export function absoluteLink(path: string, origin: string): string {
  return origin.replace(/\/$/, "") + path;
}

/** Ekrandagi nom: toʻliq ism; kiritilmagan boʻlsa — login. */
export function staffName(me: Pick<PlatformMe, "login" | "fullName">): string {
  return me.fullName?.trim() || me.login;
}

/** Ism-familiyadan bosh harflar (avatar uchun): «Madina Ergasheva» → «ME». */
export function initials(name: string): string {
  const parts = name.trim().split(/\s+/).filter(Boolean);
  return parts
    .slice(0, 2)
    .map((p) => p[0]?.toUpperCase() ?? "")
    .join("");
}

/** Zaxira kod: «7k2m9qxd» → «7K2M-9QXD»; boshqa belgilar olib tashlanadi. */
export function normalizeBackupCode(input: string): string {
  const raw = input
    .toUpperCase()
    .replace(/[^0-9A-Z]/g, "")
    .slice(0, 8);
  return raw.length > 4 ? `${raw.slice(0, 4)}-${raw.slice(4)}` : raw;
}

export function isBackupCode(input: string): boolean {
  return /^[2-9A-HJ-NP-Z]{4}-[2-9A-HJ-NP-Z]{4}$/.test(input);
}

/** Rollar va ruxsatlar matritsasi (backend `PlatformRole` bilan bir xil; faqat koʻrsatish uchun). */
export const ROLE_MATRIX: readonly { group: string; rows: readonly { key: string; roles: readonly PlatformRole[] }[] }[] = [
  {
    group: "home",
    rows: [
      { key: "home.view", roles: ["OWNER", "SUPPORT", "SALES", "ACCOUNTANT"] },
      { key: "home.finance", roles: ["OWNER", "SALES", "ACCOUNTANT"] },
    ],
  },
  {
    group: "companies",
    rows: [
      { key: "companies.view", roles: ["OWNER", "SUPPORT", "SALES", "ACCOUNTANT"] },
      { key: "companies.export", roles: ["OWNER", "SALES", "ACCOUNTANT"] },
      { key: "companies.create", roles: ["OWNER", "SALES"] },
      { key: "companies.tariff", roles: ["OWNER", "SALES"] },
      { key: "companies.trial", roles: ["OWNER", "SALES"] },
      { key: "companies.modules", roles: ["OWNER", "SALES"] },
      { key: "companies.suspend", roles: ["OWNER", "ACCOUNTANT"] },
      { key: "impersonate.view", roles: ["OWNER", "SUPPORT", "SALES", "ACCOUNTANT"] },
    ],
  },
  {
    group: "finance",
    rows: [
      { key: "tariffs.view", roles: ["OWNER", "SALES", "ACCOUNTANT"] },
      { key: "tariffs.edit", roles: ["OWNER"] },
      { key: "billing.view", roles: ["OWNER", "SALES", "ACCOUNTANT"] },
      { key: "billing.manage", roles: ["OWNER", "ACCOUNTANT"] },
    ],
  },
  {
    group: "support",
    rows: [
      { key: "support.work", roles: ["OWNER", "SUPPORT", "SALES", "ACCOUNTANT"] },
      { key: "support.assign", roles: ["OWNER", "SUPPORT"] },
    ],
  },
  {
    group: "system",
    rows: [
      { key: "system.health", roles: ["OWNER", "SUPPORT"] },
      { key: "audit.view", roles: ["OWNER"] },
      { key: "staff.manage", roles: ["OWNER"] },
      { key: "settings.manage", roles: ["OWNER"] },
    ],
  },
];

export function useStaff(enabled: boolean) {
  return useQuery({ queryKey: PLATFORM_STAFF_KEY, queryFn: () => unwrap(api.GET("/api/platform/staff")), enabled });
}

function useStaffListMutation<V>(fn: (v: V) => Promise<StaffList>) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (v: V) => {
      await ensureCsrf();
      return fn(v);
    },
    onSuccess: (list) => {
      qc.setQueryData(PLATFORM_STAFF_KEY, list);
      void qc.invalidateQueries({ queryKey: PLATFORM_AUDIT_KEY });
    },
  });
}

export function useStaffRole() {
  return useStaffListMutation(({ id, role, reason }: { id: number; role: PlatformRole; reason: string }) =>
    unwrap(api.PUT("/api/platform/staff/{accountId}/role", { params: { path: { accountId: id } }, body: { role, reason } })),
  );
}

export function useStaffBlock() {
  return useStaffListMutation(({ id, reason, block }: { id: number; reason: string; block: boolean }) =>
    block
      ? unwrap(api.POST("/api/platform/staff/{accountId}/block", { params: { path: { accountId: id } }, body: { reason } }))
      : unwrap(api.POST("/api/platform/staff/{accountId}/unblock", { params: { path: { accountId: id } }, body: { reason } })),
  );
}

export function useStaffTotpReset() {
  return useStaffListMutation(({ id, reason }: { id: number; reason: string }) =>
    unwrap(api.POST("/api/platform/staff/{accountId}/totp-reset", { params: { path: { accountId: id } }, body: { reason } })),
  );
}

export function useInviteStaff() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (body: { email: string; fullName: string; phone?: string; role: PlatformRole }) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/platform/staff/invites", { body }));
    },
    onSuccess: () => qc.invalidateQueries({ queryKey: PLATFORM_STAFF_KEY }),
  });
}

export function useResendInvite() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (id: number) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/platform/staff/invites/{id}/resend", { params: { path: { id } } }));
    },
    onSuccess: () => qc.invalidateQueries({ queryKey: PLATFORM_STAFF_KEY }),
  });
}

export function useRevokeInvite() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (id: number) => {
      await ensureCsrf();
      await unwrap(api.POST("/api/platform/staff/invites/{id}/revoke", { params: { path: { id } } }));
    },
    onSuccess: () => qc.invalidateQueries({ queryKey: PLATFORM_STAFF_KEY }),
  });
}

export function useStaffPasswordReset() {
  return useMutation({
    mutationFn: async ({ id, reason }: { id: number; reason: string }) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/platform/staff/{accountId}/password-reset", { params: { path: { accountId: id } }, body: { reason } }));
    },
  });
}

export function useStaffSessions(id: number, enabled: boolean) {
  return useQuery({
    queryKey: platformSessionsKey(id),
    queryFn: () => unwrap(api.GET("/api/platform/staff/{accountId}/sessions", { params: { path: { accountId: id } } })),
    enabled,
  });
}

export function useStaffAudit(id: number, enabled: boolean) {
  return useQuery({
    queryKey: platformStaffAuditKey(id),
    queryFn: () => unwrap(api.GET("/api/platform/staff/{accountId}/audit", { params: { path: { accountId: id } } })),
    enabled,
  });
}

export function useEndSessions() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, sessionId }: { id: number; sessionId?: number }) => {
      await ensureCsrf();
      if (sessionId === undefined) {
        await unwrap(api.POST("/api/platform/staff/{accountId}/sessions/end-all", { params: { path: { accountId: id } } }));
      } else {
        await unwrap(
          api.POST("/api/platform/staff/{accountId}/sessions/{sessionId}/end", { params: { path: { accountId: id, sessionId } } }),
        );
      }
    },
    onSuccess: (_, { id }) => {
      void qc.invalidateQueries({ queryKey: platformSessionsKey(id) });
      void qc.invalidateQueries({ queryKey: PLATFORM_STAFF_KEY, exact: true });
    },
  });
}

/** Zaxira kod bilan kirilganda qolgan kodlar soni (bir marta koʻrsatiladigan ogohlantirish uchun). */
export const BACKUP_LEFT_STORAGE = "yuzplus.platform.backupLeft";
/** Shundan kam qolsa — «Zaxira kodlar kam qoldi». */
export const BACKUP_LOW = 3;

export function useForgotPassword() {
  return useMutation({
    mutationFn: async (email: string) => {
      await ensureCsrf();
      await unwrap(api.POST("/api/platform/password/forgot", { body: { email } }));
    },
  });
}

export function useRegenerateBackupCodes() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (code: string) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/platform/backup-codes", { body: { code } }));
    },
    onSuccess: () => qc.invalidateQueries({ queryKey: PLATFORM_ME_KEY }),
  });
}

/** Super admin oʻz parolini almashtiradi (joriy parol + ilova kodi); boshqa seanslar serverda tugatiladi. */
export type ChangeOwnPasswordBody = { currentPassword: string; newPassword: string; code: string };

/**
 * Natija mutatsiya darajasida (`handlers`): `mutate(…, { onSuccess })` dagi chaqiruv callback’lari keyingi `mutate` yoki `reset()` da
 * yoʻqoladi — ikki marta bosishda parol almashib, xabar chiqmasdi (sinovchi, 29.12).
 */
export function useChangeOwnPassword(handlers: MutationHandlers<ChangeOwnPasswordBody> = {}) {
  return useMutation({
    mutationFn: async (body: ChangeOwnPasswordBody) => {
      await ensureCsrf();
      await unwrap(api.POST("/api/platform/password/change", { body }));
    },
    // Parol (oʻzgaruvchilar) mutatsiya keshida qolmasin: tugashi bilan oʻchiriladi.
    gcTime: 0,
    ...handlers,
  });
}

export function useInviteInfo(token: string) {
  return useQuery({
    queryKey: ["platform", "invite", token],
    queryFn: () => unwrap(api.GET("/api/platform/invite/{token}", { params: { path: { token } } })),
    retry: false,
  });
}

export function useAcceptInvite() {
  return useMutation({
    mutationFn: async ({ token, password }: { token: string; password: string }) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/platform/invite/{token}/accept", { params: { path: { token } }, body: { password } }));
    },
  });
}

export function useResetPassword() {
  return useMutation({
    mutationFn: async ({ token, password }: { token: string; password: string }) => {
      await ensureCsrf();
      await unwrap(api.POST("/api/platform/password/reset/{token}", { params: { path: { token } }, body: { password } }));
    },
  });
}

/** SA3-3: barcha kompaniyalar boʻyicha billing (KPI, davr ichidagi hisob-fakturalar va toʻlovlar) — billing.view. */
export const platformBillingOverviewKey = (from: string, to: string) => ["platform", "billing", "overview", from, to] as const;
export const PLATFORM_BILLING_DEBTORS_KEY = ["platform", "billing", "debtors"] as const;

export function useBillingOverview(range: { from: string; to: string } | null, enabled: boolean) {
  return useQuery({
    queryKey: platformBillingOverviewKey(range?.from ?? "", range?.to ?? ""),
    queryFn: () =>
      unwrap(
        api.GET("/api/platform/billing/overview", {
          params: { query: range ? { from: range.from, to: range.to } : {} },
        }),
      ),
    enabled,
    retry: (count, e) => !(e instanceof ApiError && e.isClientError) && count < 2,
  });
}

export function useBillingDebtors(enabled: boolean) {
  return useQuery({
    queryKey: PLATFORM_BILLING_DEBTORS_KEY,
    queryFn: () => unwrap(api.GET("/api/platform/billing/debtors")),
    enabled,
    retry: (count, e) => !(e instanceof ApiError && e.isClientError) && count < 2,
  });
}

/** SA3-3: bitta kompaniya balansi, hisob-fakturalar va toʻlovlar (panel va toʻlov oynasi uchun) — billing.view. */
export const platformCompanyBillingKey = (id: number) => ["platform", "billing", "company", id] as const;

export function useCompanyBilling(id: number | null, enabled: boolean) {
  return useQuery({
    queryKey: platformCompanyBillingKey(id ?? 0),
    queryFn: () => unwrap(api.GET("/api/platform/companies/{id}/billing", { params: { path: { id: id as number } } })),
    enabled: enabled && id != null,
    retry: (count, e) => !(e instanceof ApiError && e.isClientError) && count < 2,
  });
}

function useBillingInvalidate() {
  const qc = useQueryClient();
  return () => {
    void qc.invalidateQueries({ queryKey: ["platform", "billing"] });
    void qc.invalidateQueries({ queryKey: PLATFORM_COMPANIES_KEY });
    void qc.invalidateQueries({ queryKey: PLATFORM_AUDIT_KEY });
  };
}

/** SA3-3: toʻlovni qoʻlda kiritish (billing.manage) — server ochiq hisob-fakturalarga taqsimlaydi, ortgani avans. */
export function useRecordPayment() {
  const invalidate = useBillingInvalidate();
  return useMutation({
    mutationFn: async ({ companyId, body }: { companyId: number; body: components["schemas"]["NewBillingPayment"] }) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/platform/companies/{id}/payments", { params: { path: { id: companyId } }, body }));
    },
    onSuccess: invalidate,
  });
}

/** SA3-3: hisob-fakturani bekor qilish (sabab majburiy, billing.manage). */
export function useCancelInvoice() {
  const invalidate = useBillingInvalidate();
  return useMutation({
    mutationFn: async ({ id, reason }: { id: number; reason: string }) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/platform/invoices/{id}/cancel", { params: { path: { id } }, body: { reason } }));
    },
    onSuccess: invalidate,
  });
}

/** SA3-3: toʻlovni qaytarish (sabab majburiy, billing.manage); javobda qayta ochilgan hisob-fakturalar. */
export function useRefundPayment() {
  const invalidate = useBillingInvalidate();
  return useMutation({
    mutationFn: async ({ id, amount, reason }: { id: number; amount: string; reason: string }) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/platform/payments/{id}/refund", { params: { path: { id } }, body: { amount, reason } }));
    },
    onSuccess: invalidate,
  });
}

/** SA3-4: avto-faktura holati (WAITING / DUE / STALLED — davrni qoʻlda chiqaring / NOT_ELIGIBLE) — billing.view. */
export function useCompanyAutoInvoice(id: number, enabled: boolean) {
  return useQuery({
    queryKey: ["platform", "billing", "auto-invoice", id] as const,
    queryFn: () => unwrap(api.GET("/api/platform/companies/{id}/billing/auto-invoice", { params: { path: { id } } })),
    enabled,
    retry: (count, e) => !(e instanceof ApiError && e.isClientError) && count < 2,
  });
}

/** SA3-4: hisob-faktura yaratish (billing.manage) — summa serverda (tarif + limitdan oshish), davr kesishsa — 409. */
export function useCreateInvoice() {
  const invalidate = useBillingInvalidate();
  return useMutation({
    mutationFn: async ({ companyId, body }: { companyId: number; body: components["schemas"]["NewBillingInvoice"] }) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/platform/companies/{id}/invoices", { params: { path: { id: companyId } }, body }));
    },
    onSuccess: invalidate,
  });
}
