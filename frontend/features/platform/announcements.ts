"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { ensureCsrf } from "@/features/auth/session";
import { ApiError, api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { formatDate, formatTime } from "@/lib/format";
import { PLATFORM_AUDIT_KEY } from "./api";

/** SA6-4: «Sozlamalar → Eʼlonlar» (dizayn «Sozlamalar» A–D, J–M). Kanal — faqat ERP banneri. */
export type AnnouncementList = components["schemas"]["AnnouncementList"];
export type AnnouncementRow = components["schemas"]["AnnouncementRow"];
export type NewAnnouncement = components["schemas"]["NewAnnouncement"];
export type AnnouncementTone = AnnouncementRow["tone"];
export type AnnouncementStatus = AnnouncementRow["status"];
export type AnnouncementAudience = AnnouncementRow["audience"];

export const ANNOUNCEMENT_TONES = ["INFO", "WARNING", "DANGER"] as const satisfies readonly AnnouncementTone[];
export const TITLE_MAX = 120;
export const BODY_MAX = 1000;

export const PLATFORM_ANNOUNCEMENTS_KEY = ["platform", "announcements"] as const;

const retry = (count: number, e: unknown) => !(e instanceof ApiError && e.isClientError) && count < 2;

export function useAnnouncements(enabled: boolean) {
  return useQuery({
    queryKey: PLATFORM_ANNOUNCEMENTS_KEY,
    queryFn: () => unwrap(api.GET("/api/platform/announcements")),
    enabled,
    retry,
  });
}

function useRefresh() {
  const qc = useQueryClient();
  return () => {
    void qc.invalidateQueries({ queryKey: PLATFORM_ANNOUNCEMENTS_KEY });
    void qc.invalidateQueries({ queryKey: PLATFORM_AUDIT_KEY });
  };
}

export function useCreateAnnouncement() {
  const refresh = useRefresh();
  return useMutation({
    mutationFn: async (body: NewAnnouncement) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/platform/announcements", { body }));
    },
    onSuccess: refresh,
  });
}

export type AnnouncementAction = "publish" | "end" | "delete";

export function useAnnouncementAction() {
  const refresh = useRefresh();
  return useMutation({
    mutationFn: async ({ id, action }: { id: number; action: AnnouncementAction }) => {
      await ensureCsrf();
      const path = { params: { path: { id } } };
      if (action === "publish") return unwrap(api.POST("/api/platform/announcements/{id}/publish", path));
      if (action === "end") return unwrap(api.POST("/api/platform/announcements/{id}/end", path));
      return unwrap(api.DELETE("/api/platform/announcements/{id}", path));
    },
    onSettled: refresh,
  });
}

/** Qatordagi amallar holat boʻyicha (server baribir tekshiradi). */
export function announcementActions(status: AnnouncementStatus): AnnouncementAction[] {
  if (status === "DRAFT") return ["publish", "delete"];
  if (status === "ACTIVE" || status === "PLANNED") return ["end", "delete"];
  return ["delete"];
}

/** Toshkent vaqti (UTC+5, yozgi vaqt yoʻq): `datetime-local` qiymati → ISO (UTC); `+05:00` faqat shu parse uchun. Notoʻgʻri — `null`. */
export function tashkentLocalToIso(value: string): string | null {
  if (!/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}$/.test(value)) return null;
  const d = new Date(`${value}:00+05:00`);
  return Number.isNaN(d.getTime()) ? null : d.toISOString();
}

/** ISO → Toshkent `datetime-local` qiymati («2026-12-01T09:00»); vaqt mintaqasi — `lib/format.ts` (Asia/Tashkent). */
export function isoToTashkentLocal(iso: string): string {
  const d = new Date(iso);
  const [day, month, year] = formatDate(d).split(".");
  return `${year}-${month}-${day}T${formatTime(d)}`;
}

/** Roʻyxatdagi qisqa vaqt: «28.11 02:00» (Asia/Tashkent, `lib/format.ts`). */
export function shortDateTime(iso: string): string {
  const d = new Date(iso);
  return `${formatDate(d).slice(0, 5)} ${formatTime(d)}`;
}

/** Koʻrinish davri: «28.11 02:00 – 29.11 04:00»; qoralama — «—». */
export function announcementPeriod(row: Pick<AnnouncementRow, "status" | "startsAt" | "endsAt">): string {
  if (row.status === "DRAFT" || !row.startsAt) return "—";
  return `${shortDateTime(row.startsAt)} – ${shortDateTime(row.endsAt)}`;
}

export interface AnnouncementForm {
  tone: AnnouncementTone;
  dismissible: boolean;
  audience: AnnouncementAudience;
  companyIds: number[];
  titleLatn: string;
  bodyLatn: string;
  titleRu: string;
  bodyRu: string;
  startNow: boolean;
  /** `datetime-local` (Toshkent) */
  startsAt: string;
  endsAt: string;
}

export type AnnouncementFormError = "textRequired" | "ruPair" | "companies" | "startsAt" | "endsAt" | "period";

/** Formani tekshirish (server ham tekshiradi). `now` — sinov uchun. */
export function validateAnnouncement(f: AnnouncementForm, now: Date = new Date()): AnnouncementFormError[] {
  const errors: AnnouncementFormError[] = [];
  if (!f.titleLatn.trim() || !f.bodyLatn.trim()) errors.push("textRequired");
  if (Boolean(f.titleRu.trim()) !== Boolean(f.bodyRu.trim())) errors.push("ruPair");
  if (f.audience === "SELECTED" && f.companyIds.length === 0) errors.push("companies");
  const starts = f.startNow ? now.toISOString() : tashkentLocalToIso(f.startsAt);
  if (!starts) errors.push("startsAt");
  const ends = tashkentLocalToIso(f.endsAt);
  if (!ends) errors.push("endsAt");
  else if ((starts && new Date(ends) <= new Date(starts)) || new Date(ends) <= now) errors.push("period");
  return errors;
}

/** Forma → API soʻrovi (ruscha boʻsh — yuborilmaydi). */
export function toNewAnnouncement(f: AnnouncementForm, draft: boolean): NewAnnouncement {
  const ru = f.titleRu.trim() && f.bodyRu.trim();
  return {
    titleLatn: f.titleLatn.trim(),
    bodyLatn: f.bodyLatn.trim(),
    titleRu: ru ? f.titleRu.trim() : undefined,
    bodyRu: ru ? f.bodyRu.trim() : undefined,
    tone: f.tone,
    dismissible: f.dismissible,
    audience: f.audience,
    companyIds: f.audience === "SELECTED" ? f.companyIds : [],
    startsAt: f.startNow ? undefined : (tashkentLocalToIso(f.startsAt) ?? undefined),
    endsAt: tashkentLocalToIso(f.endsAt) ?? "",
    draft,
  };
}
