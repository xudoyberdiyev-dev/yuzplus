"use client";

import { FileText, Megaphone, Wrench, type LucideIcon } from "lucide-react";
import { useTranslations } from "next-intl";
import Link from "next/link";
import type { ReactNode } from "react";
import { Icon } from "@/components/ui/icon";
import { cn } from "@/lib/cn";

export type SettingsSection = "announcements" | "maintenance" | "templates";

const ITEMS: [SettingsSection, string, LucideIcon][] = [
  ["announcements", "/admin/settings/announcements", Megaphone],
  ["maintenance", "/admin/settings/maintenance", Wrench],
  ["templates", "/admin/settings/templates", FileText],
];

/**
 * «Sozlamalar» ichki menyusi (dizayn «Sozlamalar»: chapda boʻlimlar, 1440 px da 220 px ustun; telefonda — gorizontal).
 * Hujjat versiyalari — keyingi qismda (SA6-6) qoʻshiladi.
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
            {t(key === "announcements" ? "annNav" : key === "maintenance" ? "mtNav" : "tplTitle")}
          </Link>
        ))}
      </nav>
      <div className="flex min-w-0 flex-col gap-[16px]">{children}</div>
    </div>
  );
}
