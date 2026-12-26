"use client";

import { FileText, Megaphone, type LucideIcon } from "lucide-react";
import { useTranslations } from "next-intl";
import Link from "next/link";
import type { ReactNode } from "react";
import { Icon } from "@/components/ui/icon";
import { cn } from "@/lib/cn";

export type SettingsSection = "announcements" | "templates";

const ITEMS: [SettingsSection, string, LucideIcon][] = [
  ["announcements", "/admin/settings/announcements", Megaphone],
  ["templates", "/admin/settings/templates", FileText],
];

/**
 * «Sozlamalar» ichki menyusi (dizayn «Sozlamalar»: chapda boʻlimlar, 1440 px da 240 px ustun; telefonda — gorizontal).
 * Texnik ishlar rejimi va Hujjat versiyalari — keyingi qismlarda (SA6-5, SA6-6) qoʻshiladi.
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
              "flex min-h-[36px] shrink-0 items-center gap-[8px] rounded-control px-[12px] py-[8px] text-body hover:bg-surface hover:no-underline",
              key === active
                ? "bg-surface font-semibold text-text-primary shadow-[inset_0_0_0_1px_var(--color-border)]"
                : "text-text-primary",
            )}
          >
            <Icon icon={icon} size={16} className={key === active ? "text-primary" : "text-text-secondary"} />
            {t(key === "announcements" ? "annNav" : "tplTitle")}
          </Link>
        ))}
      </nav>
      <div className="flex min-w-0 flex-col gap-[16px]">{children}</div>
    </div>
  );
}
