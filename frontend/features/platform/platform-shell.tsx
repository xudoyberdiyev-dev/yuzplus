"use client";

import { LogOut, ShieldCheck } from "lucide-react";
import { useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import type { ReactNode } from "react";
import { Button } from "@/components/ui/button";
import { Icon } from "@/components/ui/icon";
import { cn } from "@/lib/cn";
import { LocaleMenu } from "@/features/auth/login-layout";
import { usePlatformLogout } from "./api";

/** Super admin paneli sarlavhasi: «100+ · Platforma», «Platforma boshqaruvi» belgisi, til, chiqish. */
export type PlatformSection = "companies" | "audit";

export function PlatformHeader({ login, active }: { login?: string; active?: PlatformSection }) {
  const t = useTranslations("platform");
  const router = useRouter();
  const logout = usePlatformLogout();
  return (
    <header className="flex h-[64px] items-center gap-[12px] border-b border-border bg-surface px-[24px]">
      <span className="text-section-title text-text-primary">100+</span>
      <span className="text-body text-text-secondary">· {t("brand")}</span>
      <span className="ml-[4px] inline-flex items-center gap-[6px] rounded-full bg-primary-soft px-[10px] py-[2px] text-caption font-medium text-link">
        <Icon icon={ShieldCheck} size={14} />
        {t("badge")}
      </span>
      {login ? (
        <nav className="ml-[16px] flex items-center gap-[4px]" aria-label={t("brand")}>
          {(
            [
              ["companies", "/admin", t("companiesTitle")],
              ["audit", "/admin/audit", t("auditTitle")],
            ] as const
          ).map(([key, href, label]) => (
            <Link
              key={key}
              href={href}
              aria-current={active === key ? "page" : undefined}
              className={cn(
                "rounded-control px-[10px] py-[6px] text-table",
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
            <span className="text-table text-text-secondary">{login}</span>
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
      <main className="flex flex-1 flex-col">{children}</main>
    </div>
  );
}
