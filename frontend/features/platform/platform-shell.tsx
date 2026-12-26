"use client";

import { LogOut, ShieldCheck } from "lucide-react";
import { useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useRef, type ReactNode } from "react";
import { Button } from "@/components/ui/button";
import { Icon } from "@/components/ui/icon";
import { cn } from "@/lib/cn";
import { LocaleMenu } from "@/features/auth/login-layout";
import { hasPlatformPermission, usePlatformLogout, usePlatformMe } from "./api";
import { PlatformSessionGuard } from "./session-guard";

/** Super admin paneli sarlavhasi: «100+ · Platforma», «Platforma boshqaruvi» belgisi, til, chiqish. */
export type PlatformSection = "companies" | "support" | "billing" | "audit" | "staff" | "settings";

export function PlatformHeader({ login, active }: { login?: string; active?: PlatformSection }) {
  const t = useTranslations("platform");
  const router = useRouter();
  const logout = usePlatformLogout();
  const me = usePlatformMe(Boolean(login));
  // SA1-4: menyu bandlari rol ruxsatlari boʻyicha (tekshiruv baribir serverda)
  const items = (
    [
      ["companies", "/admin", t("companiesTitle"), "companies.view"],
      ["support", "/admin/support", t("supNav"), "support.work"],
      ["billing", "/admin/billing", t("billingNav"), "billing.view"],
      ["audit", "/admin/audit", t("auditTitle"), "audit.view"],
      ["staff", "/admin/staff", t("staffNav"), "staff.manage"],
      ["settings", "/admin/settings/announcements", t("settingsNav"), "settings.manage"],
    ] as const
  ).filter(([, , , perm]) => !me.data || hasPlatformPermission(me.data, perm));
  // 360 px: menyu gorizontal aylanadi — faol band ekrandan tashqarida qolmasin
  const activeRef = useRef<HTMLAnchorElement>(null);
  const count = items.length;
  useEffect(() => {
    activeRef.current?.scrollIntoView?.({ inline: "nearest", block: "nearest" });
  }, [active, count]);
  return (
    <header className="flex min-h-[64px] min-w-0 flex-wrap items-center gap-x-[12px] gap-y-[8px] border-b border-border bg-surface px-[16px] py-[8px] md:flex-nowrap md:px-[24px] md:py-0">
      <span className="text-section-title text-text-primary">100+</span>
      <span className="hidden text-body text-text-secondary sm:inline">· {t("brand")}</span>
      <span className="ml-[4px] hidden items-center gap-[6px] rounded-full bg-primary-soft px-[10px] py-[2px] text-caption font-medium text-link lg:inline-flex">
        <Icon icon={ShieldCheck} size={14} />
        {t("badge")}
      </span>
      {login ? (
        <nav
          className="order-last flex w-full min-w-0 items-center gap-[4px] overflow-x-auto md:order-none md:ml-[16px] md:w-auto"
          aria-label={t("brand")}
        >
          {items.map(([key, href, label]) => (
            <Link
              key={key}
              href={href}
              ref={active === key ? activeRef : undefined}
              aria-current={active === key ? "page" : undefined}
              className={cn(
                "shrink-0 whitespace-nowrap rounded-control px-[10px] py-[6px] text-table",
                active === key ? "bg-primary-soft font-medium text-link" : "text-text-secondary hover:text-text-primary",
              )}
            >
              {label}
            </Link>
          ))}
        </nav>
      ) : null}
      <div className="ml-auto flex items-center gap-[12px]">
        <LocaleMenu />
        {login ? (
          <>
            <span className="hidden text-table text-text-secondary sm:inline">{login}</span>
            <Button
              variant="secondary"
              size="sm"
              icon={LogOut}
              loading={logout.isPending}
              onClick={() => logout.mutate(undefined, { onSettled: () => router.replace("/admin/login") })}
            >
              {t("logout")}
            </Button>
          </>
        ) : null}
      </div>
    </header>
  );
}

export function PlatformPage({ login, active, children }: { login?: string; active?: PlatformSection; children: ReactNode }) {
  return (
    <div className="flex min-h-dvh flex-col bg-background text-text-primary">
      <PlatformHeader login={login} active={active} />
      {login ? <PlatformSessionGuard /> : null}
      <main className="flex flex-1 flex-col">{children}</main>
    </div>
  );
}
