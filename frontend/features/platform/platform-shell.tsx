"use client";

import { LogOut, ShieldCheck } from "lucide-react";
import { useTranslations } from "next-intl";
import { useRouter } from "next/navigation";
import type { ReactNode } from "react";
import { Button } from "@/components/ui/button";
import { Icon } from "@/components/ui/icon";
import { LocaleMenu } from "@/features/auth/login-layout";
import { usePlatformLogout } from "./api";

/** Super admin paneli sarlavhasi: «100+ · Platforma», «Platforma boshqaruvi» belgisi, til, chiqish. */
export function PlatformHeader({ login }: { login?: string }) {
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

export function PlatformPage({ login, children }: { login?: string; children: ReactNode }) {
  return (
    <div className="flex min-h-dvh flex-col bg-background text-text-primary">
      <PlatformHeader login={login} />
      <main className="flex flex-1 flex-col">{children}</main>
    </div>
  );
}
