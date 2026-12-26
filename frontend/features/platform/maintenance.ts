"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { ensureCsrf } from "@/features/auth/session";
import { ApiError, api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { formatDate, formatTime } from "@/lib/format";
import { PLATFORM_AUDIT_KEY } from "./api";
import { tashkentLocalToIso } from "./announcements";

/** SA6-5: «Sozlamalar → Texnik ishlar rejimi» (dizayn «Sozlamalar» F–I). */
export type MaintenanceList = components["schemas"]["MaintenanceList"];
export type MaintenanceRow = components["schemas"]["MaintenanceRow"];
export type NewMaintenance = components["schemas"]["NewMaintenance"];
export type MaintenanceNow = components["schemas"]["MaintenanceNow"];
export type MaintenanceStatus = MaintenanceRow["status"];

export const MESSAGE_MAX = 500;
export const REASON_MAX = 300;
export const PERIOD_MAX_HOURS = 72;
export const MINUTES_MIN = 5;
export const MINUTES_MAX = 720;

export const PLATFORM_MAINTENANCE_KEY = ["platform", "maintenance"] as const;

const retry = (count: number, e: unknown) => !(e instanceof ApiError && e.isClientError) && count < 2;

export function useMaintenance(enabled: boolean) {
  return useQuery({
    queryKey: PLATFORM_MAINTENANCE_KEY,
    queryFn: () => unwrap(api.GET("/api/platform/maintenance")),
    enabled,
    retry,
    // Yoqilgan holat va «… dan beri» yangilanib tursin
    refetchInterval: 30_000,
  });
}

function useRefresh() {
  const qc = useQueryClient();
  return () => {
    void qc.invalidateQueries({ queryKey: PLATFORM_MAINTENANCE_KEY });
    void qc.invalidateQueries({ queryKey: PLATFORM_AUDIT_KEY });
  };
}

export function usePlanMaintenance() {
  const refresh = useRefresh();
  return useMutation({
    mutationFn: async (body: NewMaintenance) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/platform/maintenance", { body }));
    },
    onSettled: refresh,
  });
}

export function useMaintenanceNow() {
  const refresh = useRefresh();
  return useMutation({
    mutationFn: async (body: MaintenanceNow) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/platform/maintenance/now", { body }));
    },
    onSettled: refresh,
  });
}

export function useEndMaintenance() {
  const refresh = useRefresh();
  return useMutation({
    mutationFn: async (id: number) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/platform/maintenance/{id}/end", { params: { path: { id } } }));
    },
    onSettled: refresh,
  });
}

/** Tasdiq soʻzi (server ham tekshiradi: uch tildagi shakli qabul qilinadi). Boʻsh joy va harf katta-kichikligi farqlanmaydi. */
export function confirmWordOk(input: string, word: string): boolean {
  const norm = (s: string) => s.trim().replace(/\s+/g, " ").toLocaleLowerCase();
  return norm(input) !== "" && norm(input) === norm(word);
}

/**
 * «Hozir yoqish» standart matni — kompaniyalarga matn oʻzbekcha (lotin) maydoni boʻlgani uchun interfeys tilidan qatʼi nazar
 * doim uz-Latn (ruscha / kirill — server tomonida).
 */
export function defaultNowText(minutes: number): string {
  return `Tizimda shoshilinch texnik ishlar olib borilmoqda. Taxminan ${minutes} daqiqada qayta ishga tushadi.`;
}

/** Davomiylik: «2 soat», «1 soat 30 daq», «45 daq» — tarjima funksiyasi bilan. */
export function durationParts(startsAt: string, endsAt: string): { hours: number; minutes: number } {
  const total = Math.max(0, Math.round((new Date(endsAt).getTime() - new Date(startsAt).getTime()) / 60_000));
  return { hours: Math.floor(total / 60), minutes: total % 60 };
}

/** «29.11.2026, 02:00–04:00» (bir kun) yoki «29.11.2026, 23:00 – 30.11.2026, 01:00» (Asia/Tashkent). */
export function maintenancePeriod(startsAt: string, endsAt: string): string {
  const s = new Date(startsAt);
  const e = new Date(endsAt);
  const sd = formatDate(s);
  const ed = formatDate(e);
  return sd === ed ? `${sd}, ${formatTime(s)}–${formatTime(e)}` : `${sd}, ${formatTime(s)} – ${ed}, ${formatTime(e)}`;
}

/** Banner chiqadigan vaqt (boshlanishdan 24 soat oldin). */
export function bannerAt(startsAt: string): Date {
  return new Date(new Date(startsAt).getTime() - 24 * 3_600_000);
}

export interface MaintenanceForm {
  /** `datetime-local` (Toshkent) */
  startsAt: string;
  endsAt: string;
  messageLatn: string;
  messageRu: string;
  reason: string;
}

export type MaintenanceFormError = "startsAt" | "endsAt" | "period" | "textRequired" | "tooLong";

/** Formani tekshirish (server ham tekshiradi). `now` — sinov uchun. */
export function validateMaintenance(f: MaintenanceForm, now: Date = new Date()): MaintenanceFormError[] {
  const errors: MaintenanceFormError[] = [];
  const s = tashkentLocalToIso(f.startsAt);
  const e = tashkentLocalToIso(f.endsAt);
  if (!s) errors.push("startsAt");
  if (!e) errors.push("endsAt");
  if (s && e) {
    const sd = new Date(s);
    const ed = new Date(e);
    if (sd <= now || ed <= sd || ed.getTime() - sd.getTime() > PERIOD_MAX_HOURS * 3_600_000) errors.push("period");
  }
  if (!f.messageLatn.trim()) errors.push("textRequired");
  if (f.messageLatn.trim().length > MESSAGE_MAX || f.messageRu.trim().length > MESSAGE_MAX || f.reason.trim().length > REASON_MAX) {
    errors.push("tooLong");
  }
  return errors;
}

export function toNewMaintenance(f: MaintenanceForm): NewMaintenance {
  return {
    startsAt: tashkentLocalToIso(f.startsAt) ?? "",
    endsAt: tashkentLocalToIso(f.endsAt) ?? "",
    messageLatn: f.messageLatn.trim(),
    messageRu: f.messageRu.trim() || undefined,
    reason: f.reason.trim() || undefined,
  };
}
