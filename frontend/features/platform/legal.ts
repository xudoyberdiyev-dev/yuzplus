"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { ensureCsrf } from "@/features/auth/session";
import { ApiError, api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { PLATFORM_AUDIT_KEY } from "./api";

/** SA6-6: «Sozlamalar → Hujjatlar versiyalari» (dizayn «Sozlamalar 12b» F–I). */
export type LegalOverview = components["schemas"]["LegalOverview"];
export type LegalKind = components["schemas"]["LegalKind"];
export type LegalVersion = components["schemas"]["LegalVersion"];
export type NewLegalVersion = components["schemas"]["NewLegalVersion"];
export type LegalDocKind = LegalKind["kind"];
export type LegalDraft = components["schemas"]["LegalDraft"];
export type LegalDraftText = components["schemas"]["LegalDraftText"];
export type LegalDraftInput = components["schemas"]["LegalDraftInput"];
export type CurrentLegal = components["schemas"]["CurrentLegal"];
export type NotAccepted = components["schemas"]["NotAccepted"];
export type LegalStatus = LegalVersion["status"];

export const LEGAL_KINDS: LegalDocKind[] = ["OFFER", "PRIVACY", "PERSONAL_DATA"];
export const NOTICE_DAYS = 30;
export const SUMMARY_MAX = 2000;
export const BODY_MAX = 200_000;
export const VERSION_RE = /^[0-9]{1,4}(\.[0-9]{1,4}){0,2}$/;

export const PLATFORM_LEGAL_KEY = ["platform", "legal"] as const;

const retry = (count: number, e: unknown) => !(e instanceof ApiError && e.isClientError) && count < 2;

export function useLegal(enabled: boolean) {
  return useQuery({
    queryKey: PLATFORM_LEGAL_KEY,
    queryFn: () => unwrap(api.GET("/api/platform/legal")),
    enabled,
    retry,
  });
}

export function useLegalNotAccepted(id: number | null) {
  return useQuery({
    queryKey: [...PLATFORM_LEGAL_KEY, "not-accepted", id],
    queryFn: () => unwrap(api.GET("/api/platform/legal/{id}/not-accepted", { params: { path: { id: id ?? 0 } } })),
    enabled: id != null,
    retry,
  });
}

/** SA6-6b: qoralama matni (tahrirlash uchun). */
export function useLegalDraft(id: number | null) {
  return useQuery({
    queryKey: [...PLATFORM_LEGAL_KEY, "draft", id],
    queryFn: () => unwrap(api.GET("/api/platform/legal/drafts/{id}", { params: { path: { id: id ?? 0 } } })),
    enabled: id != null,
    retry,
    gcTime: 0,
  });
}

/** SA6-6b: qoralamani yaratish (`id` yoʻq) yoki saqlash. */
export function useSaveLegalDraft() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, body }: { id: number | null; body: LegalDraftInput }) => {
      await ensureCsrf();
      if (id == null) return (await unwrap(api.POST("/api/platform/legal/drafts", { body }))).id;
      await unwrap(api.PUT("/api/platform/legal/drafts/{id}", { params: { path: { id } }, body }));
      return id;
    },
    onSettled: () => void qc.invalidateQueries({ queryKey: PLATFORM_LEGAL_KEY }),
  });
}

export function useDeleteLegalDraft() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (id: number) => {
      await ensureCsrf();
      await unwrap(api.DELETE("/api/platform/legal/drafts/{id}", { params: { path: { id } } }));
    },
    onSettled: () => {
      void qc.invalidateQueries({ queryKey: PLATFORM_LEGAL_KEY });
      void qc.invalidateQueries({ queryKey: PLATFORM_AUDIT_KEY });
    },
  });
}

/** SA6-6b: qoralamadan eʼlon (avval saqlanadi — `rowVersion` saqlangandan keyingisi). */
export function usePublishLegalDraft() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, rowVersion }: { id: number; rowVersion?: number }) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/platform/legal/drafts/{id}/publish", { params: { path: { id } }, body: { rowVersion } }));
    },
    onSettled: () => {
      void qc.invalidateQueries({ queryKey: PLATFORM_LEGAL_KEY });
      void qc.invalidateQueries({ queryKey: PLATFORM_AUDIT_KEY });
    },
  });
}

/** SA6-6b: yangi kompaniya ustasi — amaldagi versiyalar (`companies.create`). */
export function useLegalCurrent(enabled: boolean) {
  return useQuery({
    queryKey: [...PLATFORM_LEGAL_KEY, "current"],
    queryFn: () => unwrap(api.GET("/api/platform/legal/current")),
    enabled,
    retry,
  });
}

/** SA6-6b: PDF manzillari (brauzer yangi oynada ochadi; sessiya cookie bilan). */
export const platformLegalPdfUrl = (id: number, lang: "uz" | "ru" = "uz") =>
  `/api/platform/legal/${id}/pdf${lang === "ru" ? "?lang=ru" : ""}`;
export const legalPdfUrl = (id: number) => `/api/legal/${id}/pdf`;

export function usePublishLegal() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (body: NewLegalVersion) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/platform/legal", { body }));
    },
    onSettled: () => {
      void qc.invalidateQueries({ queryKey: PLATFORM_LEGAL_KEY });
      void qc.invalidateQueries({ queryKey: PLATFORM_AUDIT_KEY });
    },
  });
}

/** ISO sana (YYYY-MM-DD) → `DD.MM.YYYY`. */
export function isoDate(d: string): string {
  const [y, m, day] = d.split("-");
  return `${day}.${m}.${y}`;
}

export type LegalForm = { version: string; effectiveOn: string; summary: string; summaryRu: string; body: string; bodyRu: string };
export type LegalField = "version" | "effectiveOn" | "summary" | "body";

/** Mijoz tomoni tekshiruvi (server baribir tekshiradi): versiya formati, sana ≥ eng erta sana, oʻzbekcha matnlar. */
export function validateLegal(f: LegalForm, earliest: string): LegalField[] {
  const out: LegalField[] = [];
  if (!VERSION_RE.test(f.version.trim())) out.push("version");
  if (!f.effectiveOn || f.effectiveOn < earliest) out.push("effectiveOn");
  if (!f.summary.trim() || f.summary.length > SUMMARY_MAX) out.push("summary");
  if (!f.body.trim() || f.body.length > BODY_MAX) out.push("body");
  return out;
}

export function toNewLegal(kind: LegalDocKind, f: LegalForm): NewLegalVersion {
  return {
    kind,
    version: f.version.trim(),
    effectiveOn: f.effectiveOn,
    summaryLatn: f.summary.trim(),
    summaryRu: f.summaryRu.trim() || undefined,
    bodyLatn: f.body.trim(),
    bodyRu: f.bodyRu.trim() || undefined,
  };
}

/** SA6-6b: qoralama formasi → API (boʻsh maydon — yuborilmaydi; tur — faqat yaratishda). */
export function toDraftInput(kind: LegalDocKind | null, f: LegalForm, rowVersion?: number): LegalDraftInput {
  const opt = (v: string) => v.trim() || undefined;
  return {
    kind: kind ?? undefined,
    version: opt(f.version),
    effectiveOn: f.effectiveOn || undefined,
    summaryLatn: opt(f.summary),
    summaryRu: opt(f.summaryRu),
    bodyLatn: opt(f.body),
    bodyRu: opt(f.bodyRu),
    rowVersion,
  };
}

/** SA6-6b: saqlangan qoralama → forma (boʻsh sana — eng erta sana). */
export function draftToForm(d: LegalDraftText, earliest: string): LegalForm {
  return {
    version: d.version ?? "",
    effectiveOn: d.effectiveOn ?? earliest,
    summary: d.summaryLatn ?? "",
    summaryRu: d.summaryRu ?? "",
    body: d.bodyLatn ?? "",
    bodyRu: d.bodyRu ?? "",
  };
}

/** SA6-6b: ustadagi belgilash matni uchun — «Ommaviy oferta 2.1» roʻyxati tartibi (oferta → maxfiylik → shaxsiy maʼlumotlar). */
export function sortCurrent(list: CurrentLegal[]): CurrentLegal[] {
  return [...list].sort((a, b) => LEGAL_KINDS.indexOf(a.kind) - LEGAL_KINDS.indexOf(b.kind));
}

/** «Qabul qilganlar» foizi (butun). */
export function acceptedPct(accepted: number, companies: number): number {
  return companies > 0 ? Math.round((accepted / companies) * 100) : 0;
}

/** ERP: qabul kutilayotgan versiyalar (faqat administratorga keladi). */
export type PendingLegal = components["schemas"]["PendingLegal"];
export const LEGAL_PENDING_KEY = ["legal", "pending"] as const;

/** «Keyinroq» — shu brauzer seansida (har kirishda oyna qayta chiqadi). */
const LATER_KEY = "yuzplus.legalLater";

export function laterIds(): number[] {
  if (typeof window === "undefined") return [];
  try {
    const v: unknown = JSON.parse(window.sessionStorage.getItem(LATER_KEY) ?? "[]");
    return Array.isArray(v) ? v.filter((x): x is number => typeof x === "number") : [];
  } catch {
    return [];
  }
}

export function rememberLater(id: number): void {
  try {
    window.sessionStorage.setItem(LATER_KEY, JSON.stringify([...new Set([...laterIds(), id])]));
  } catch {
    /* saqlab boʻlmasa — oyna keyingi safar yana chiqadi */
  }
}

/** Koʻrsatiladigan birinchi versiya: kuchga kirgani (blocking) har doim; rejalashtirilgani — «Keyinroq» bosilmagan boʻlsa. */
export function nextPending(list: PendingLegal[] | undefined, later: number[]): PendingLegal | null {
  if (!list) return null;
  return list.find((p) => p.blocking) ?? list.find((p) => !later.includes(p.id)) ?? null;
}
