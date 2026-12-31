"use client";

import { FileText, Files, Info, Megaphone, Wrench, type LucideIcon } from "lucide-react";
import { useTranslations } from "next-intl";
import Link from "next/link";
import type { ReactNode } from "react";
import { Icon } from "@/components/ui/icon";
import { cn } from "@/lib/cn";

export type SettingsSection = "announcements" | "maintenance" | "templates" | "documents";

const ITEMS: [SettingsSection, string, LucideIcon][] = [
  ["announcements", "/admin/settings/announcements", Megaphone],
  ["maintenance", "/admin/settings/maintenance", Wrench],
  ["templates", "/admin/settings/templates", FileText],
  ["documents", "/admin/settings/documents", Files],
];

/** Boʻlim nomlari (menyu va breadcrumb oxiri). */
export const SETTINGS_LABEL = {
  announcements: "annNav",
  maintenance: "mtNav",
  templates: "tplTitle",
  documents: "lgTitle",
} as const satisfies Record<SettingsSection, string>;

/**
 * «Sozlamalar» ichki menyusi (dizayn «Sozlamalar»: chapda boʻlimlar, 1440 px da 220 px ustun; telefonda — gorizontal).
 */
export function SettingsLayout({ active, children }: { active: SettingsSection; children: ReactNode }) {
  const t = useTranslations("platform");
  return (
    <div className="mx-auto grid w-full max-w-[1440px] gap-[16px] p-[16px] md:grid-cols-[220px_minmax(0,1fr)] md:gap-[24px] md:p-[24px]">
      <nav aria-label={t("settingsNav")} className="flex gap-[4px] overflow-x-auto md:flex-col">
        {ITEMS.map(([key, href, icon]) => (
          <Link
            key={key}
            href={href}
            aria-current={key === active ? "page" : undefined}
            className={cn(
              "flex min-h-[36px] shrink-0 items-center gap-[8px] rounded-control px-[12px] py-[8px] text-body hover:no-underline",
              key === active ? "bg-primary-soft font-semibold text-primary-button" : "text-text-primary hover:bg-surface",
            )}
          >
            <Icon icon={icon} size={16} className={key === active ? "text-primary-button" : "text-text-secondary"} />
            {t(SETTINGS_LABEL[key])}
          </Link>
        ))}
      </nav>
      <div className="flex min-w-0 flex-col gap-[16px]">{children}</div>
    </div>
  );
}

/** Dizayn: boʻlim ostidagi izoh — ikonka bilan oddiy ikkilamchi matn (ogohlantirish qutisi emas). */
export function SettingsNote({ children }: { children: ReactNode }) {
  return (
    <p className="flex items-start gap-[8px] text-table text-text-secondary" data-testid="settings-note">
      <Icon icon={Info} size={16} className="mt-[2px] shrink-0" />
      <span>{children}</span>
    </p>
  );
}
