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
