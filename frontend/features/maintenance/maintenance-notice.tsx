"use client";

import { Wrench } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { Button } from "@/components/ui/button";
import { Icon } from "@/components/ui/icon";
import type { MaintenanceInfo } from "@/lib/api/errors";
import { formatDate, formatTime } from "@/lib/format";

/** «29.11.2026 · 02:00–04:00» (Asia/Tashkent); boshqa kunga oʻtsa — ikkala sana. */
export function maintenanceWindow(info: Pick<MaintenanceInfo, "startsAt" | "endsAt">): string {
  const s = new Date(info.startsAt);
  const e = new Date(info.endsAt);
  const sd = formatDate(s);
  const ed = formatDate(e);
  return sd === ed ? `${sd} · ${formatTime(s)}–${formatTime(e)}` : `${sd} ${formatTime(s)} – ${ed} ${formatTime(e)}`;
}

/**
 * SA6-5: kompaniya tomoni — texnik ishlar sahifasi (dizayn «Sozlamalar» J: ERP kirish sahifasi oʻrnida). Administrator yozgan matn
 * (server foydalanuvchi tilida beradi) + ruscha matn (interfeys ruscha boʻlmasa, ikkinchi til sifatida) + davr. Matn — oddiy matn.
 */
export function MaintenanceNotice({ info, onRetry }: { info: MaintenanceInfo; onRetry?: () => void }) {
  const t = useTranslations("shell");
  const locale = useLocale();
  const showRu = locale !== "ru" && Boolean(info.messageRu);
  return (
    <section
      role="alert"
      data-testid="maintenance-notice"
      className="flex w-full max-w-[520px] flex-col items-center gap-5 rounded-card border border-border bg-surface px-8 py-10 text-center"
    >
      <span className="text-page-title text-brand-900">100+</span>
      <span className="flex size-12 items-center justify-center rounded-card bg-warning-bg text-warning">
        <Icon icon={Wrench} size={24} />
      </span>
      <div className="flex flex-col gap-2">
        <h1 className="text-section-title">{t("maintenanceTitle")}</h1>
        <p className="text-body whitespace-pre-line text-pretty">{info.message}</p>
      </div>
      {showRu ? (
        <>
          <div className="h-px w-full bg-border" />
          <div lang="ru" className="flex flex-col gap-2">
            <p className="text-body font-semibold">{t("maintenanceTitleRu")}</p>
            <p className="text-table whitespace-pre-line text-pretty text-text-secondary">{info.messageRu}</p>
          </div>
        </>
      ) : null}
      <span className="font-mono text-caption text-text-secondary tabular-nums">{maintenanceWindow(info)}</span>
      {onRetry ? (
        <Button variant="secondary" size="sm" onClick={onRetry}>
          {t("maintenanceRetry")}
        </Button>
      ) : null}
    </section>
  );
}
