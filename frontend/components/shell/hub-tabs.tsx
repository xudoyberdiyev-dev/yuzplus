"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";
import { useTranslations } from "next-intl";
import { useMe } from "@/features/auth/session";
import { cn } from "@/lib/cn";
import { useFeature } from "@/features/auth/use-feature";
import { type HubKey, type HubTab, hubTabsFor, isNavActive, isTabActive, navigationFor } from "./nav";

export { HUBS, type HubKey, hubTabsFor } from "./nav";

/** Sahifalararo yorliqlar (havola) — sarlavha ustida, prototipdagi chiziqli yorliqlar uslubida. */
export function HubTabs({ hub, className }: { hub: HubKey; className?: string }) {
  const t = useTranslations("shell.hubTabs");
  const pathname = usePathname();
  const me = useMe();
  const tabs = hubTabsFor(hub, me.data?.permissions, me.data?.features);
  if (tabs.length < 2) return null;
  return (
    <nav
      aria-label={t(hub)}
      className={cn("flex gap-1 scrollbar-none overflow-x-auto border-b border-border print:hidden", className ?? "mb-4")}
    >
      {tabs.map((tab) => {
        const active = isTabActive(pathname, tab);
        return (
          <Link
            key={tab.key}
            href={tab.href}
            aria-current={active ? "page" : undefined}
            className={cn(
              "-mb-px inline-flex h-10 shrink-0 items-center border-b-2 px-3 font-medium whitespace-nowrap transition-colors duration-150 ease-out",
              active
                ? "border-primary text-text-primary"
                : "border-transparent text-text-secondary hover:border-border hover:text-text-primary",
            )}
          >
            {t(tab.key)}
          </Link>
        );
      })}
    </nav>
  );
}

/** Sahifa ichida oʻz yorliqlari bor boʻlimlar (eski HUBS) — boʻlim yorliqlari qatori takrorlanmaydi. */
const IN_PAGE_HUBS: readonly HubKey[] = ["transfers", "returns", "supplierDebts"];

/** UI-1: faol band birlashgan boʻlsa (masalan, «Kassa va bank») — ruxsatli yorliqlari (≥ 2 ta boʻlsa). */
export function sectionTabsFor(
  pathname: string,
  permissions: string[] | undefined,
  home: string,
  features?: string[],
): { hub: HubKey; tabs: HubTab[] } | null {
  const item = navigationFor(permissions, home, true)
    .flatMap((g) => g.items)
    .find((i) => i.hub && !IN_PAGE_HUBS.includes(i.hub) && isNavActive(pathname, i));
  if (!item?.hub) return null;
  const tabs = hubTabsFor(item.hub, permissions, features);
  return tabs.length < 2 ? null : { hub: item.hub, tabs };
}

/** UI-1 («Yangi imkoniyatlar» kaliti): yuqori panel ostida boʻlim yorliqlari — birlashgan band sahifalari orasida oʻtish. */
export function SectionTabs() {
  const t = useTranslations("shell.hubTabs");
  const pathname = usePathname();
  const me = useMe();
  const on = useFeature("new_features");
  const section = on ? sectionTabsFor(pathname, me.data?.permissions, me.data?.role.home ?? "", me.data?.features) : null;
  if (!section) return null;
  return (
    <nav
      aria-label={t(section.hub)}
      data-section-tabs
      className="flex shrink-0 gap-1 scrollbar-none overflow-x-auto border-b border-border bg-surface px-4 md:px-6 print:hidden"
    >
      {section.tabs.map((tab) => {
        const active = isTabActive(pathname, tab);
        return (
          <Link
            key={tab.key}
            href={tab.href}
            aria-current={active ? "page" : undefined}
            className={cn(
              "-mb-px inline-flex h-10 shrink-0 items-center border-b-2 px-3 font-medium whitespace-nowrap transition-colors duration-150 ease-out",
              active
                ? "border-primary text-text-primary"
                : "border-transparent text-text-secondary hover:border-border hover:text-text-primary",
            )}
          >
            {t(tab.key)}
          </Link>
        );
      })}
    </nav>
  );
}
