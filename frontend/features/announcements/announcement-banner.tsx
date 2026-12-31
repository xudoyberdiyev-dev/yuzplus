"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { CircleAlert, Info, TriangleAlert, X, type LucideIcon } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { Icon } from "@/components/ui/icon";
import { ensureCsrf } from "@/features/auth/session";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { cn } from "@/lib/cn";

/** SA6-4: ERP banneri — 100+ platforma eʼlonlari (dizayn «Sozlamalar» J/B: «ERP · banner»). */
export type CompanyAnnouncement = components["schemas"]["CompanyAnnouncement"];
type Tone = CompanyAnnouncement["tone"];

export const announcementsKey = (locale: string) => ["announcements", locale] as const;

const TONES: Record<Tone, { icon: LucideIcon; bg: string; fg: string }> = {
  INFO: { icon: Info, bg: "bg-info-bg", fg: "text-info" },
  WARNING: { icon: TriangleAlert, bg: "bg-warning-bg", fg: "text-warning" },
  DANGER: { icon: CircleAlert, bg: "bg-danger-bg", fg: "text-danger" },
};

/**
 * Faqat eʼlon boʻlsa chiqadi («Yangi imkoniyatlar» kalitiga bogʻlanmagan — ish tartibini oʻzgartirmaydi). Matn oddiy matn sifatida
 * koʻrsatiladi (React matn tugunlari — HTML talqin qilinmaydi). Yuklab boʻlmasa — hech narsa koʻrsatilmaydi (ishga xalaqit bermaydi).
 */
export function AnnouncementBanner() {
  const t = useTranslations("shell");
  const locale = useLocale();
  const qc = useQueryClient();
  const key = announcementsKey(locale);
  const list = useQuery({
    queryKey: key,
    queryFn: () => unwrap(api.GET("/api/announcements")),
    staleTime: 5 * 60_000,
    refetchInterval: 15 * 60_000,
    retry: false,
  });
  const dismiss = useMutation({
    mutationFn: async (id: number) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/announcements/{id}/dismiss", { params: { path: { id } } }));
    },
    onMutate: (id) => {
      qc.setQueryData<CompanyAnnouncement[]>(key, (old) => old?.filter((a) => a.id !== id));
    },
    onSettled: () => void qc.invalidateQueries({ queryKey: ["announcements"] }),
  });
  const items = list.data ?? [];
  if (items.length === 0) return null;
  return (
    <div data-testid="announcement-banner" className="flex shrink-0 flex-col print:hidden">
      {items.map((a) => {
        const tone = TONES[a.tone];
        return (
          <div
            key={a.id}
            role={a.tone === "INFO" ? "status" : "alert"}
            className={cn("flex items-start gap-2 border-b border-border py-2 pr-2 pl-4 text-table md:pl-6", tone.bg)}
          >
            <Icon icon={tone.icon} className={cn("mt-px shrink-0", tone.fg)} />
            <p className="min-w-0 flex-1 text-pretty break-words whitespace-pre-line text-text-primary">
              <span className={cn("font-semibold", tone.fg)}>{a.title}.</span> {a.body}
            </p>
            {a.dismissible ? (
              <button
                type="button"
                aria-label={t("announcementClose")}
                title={t("announcementClose")}
                onClick={() => dismiss.mutate(a.id)}
                className="flex size-6 shrink-0 items-center justify-center rounded-control text-text-secondary hover:bg-surface hover:text-text-primary"
              >
                <Icon icon={X} />
              </button>
            ) : null}
          </div>
        );
      })}
    </div>
  );
}
