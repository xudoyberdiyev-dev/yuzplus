"use client";

import { useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Skeleton } from "@/components/ui/system-states";
import { useAcceptInvite, useInviteInfo } from "@/features/platform/api";
import { NewPasswordForm } from "@/features/platform/password-form";
import { PlatformPage } from "@/features/platform/platform-shell";
import { ApiError } from "@/lib/api/client";
import { PlatformLogin, type Step } from "../../login/platform-login";

/**
 * SA1-3/4: taklif havolasi boʻyicha birinchi kirish — parol → telefon ilovasini ulash → zaxira kodlar (saqlash majburiy).
 * Havola notoʻgʻri/ishlatilgan/muddati oʻtgan boʻlsa — sababi va «Egasidan yangi taklif soʻrang».
 */
export function InviteScreen({ token }: { token: string }) {
  const t = useTranslations("platform");
  const info = useInviteInfo(token);
  const accept = useAcceptInvite();
  const router = useRouter();
  const [setup, setSetup] = useState<{ step: Step; login: string } | null>(null);

  return (
    <PlatformPage>
      <div className="flex flex-1 flex-col items-center justify-center gap-[20px] p-[24px]">
        {setup ? (
          <div className="flex w-full max-w-[440px] flex-col gap-[12px]">
            <Alert tone="success" title={t("yourLogin", { login: setup.login })} />
            <PlatformLogin initial={setup.step} />
          </div>
        ) : (
          <div className="w-full max-w-[440px] rounded-card border border-border bg-surface p-[32px] shadow-sm">
            {info.isError ? (
              <div className="flex flex-col gap-[16px]">
                <h1 className="text-page-title">{t("linkBrokenTitle")}</h1>
                <Alert tone="danger" title={info.error instanceof ApiError ? info.error.message : t("linkBrokenTitle")} />
                <Link href="/admin/login" className="self-center text-link hover:underline">
                  {t("toLogin")}
                </Link>
              </div>
            ) : !info.data ? (
              <div className="flex flex-col gap-[12px]" aria-busy>
                <Skeleton className="h-[32px] w-2/3" />
                <Skeleton className="h-[44px] w-full" />
                <Skeleton className="h-[44px] w-full" />
              </div>
            ) : (
              <NewPasswordForm
                title={t("acceptTitle")}
                sub={t("acceptSub", { name: info.data.fullName, role: t(`role_${info.data.role}`) })}
                button={t("setPassword")}
                loading={accept.isPending}
                serverError={accept.error instanceof ApiError ? accept.error.message : accept.error ? t("linkBrokenTitle") : null}
                onSubmit={(password) =>
                  accept.mutate(
                    { token, password },
                    {
                      onSuccess: (r) => {
                        if (r.setup.otpauthUri && r.setup.secret)
                          setSetup({ login: r.login, step: { kind: "setup", uri: r.setup.otpauthUri, secret: r.setup.secret } });
                        else router.replace("/admin/login"); // hisob yaratildi — ilovani kirishda ulaydi
                      },
                    },
                  )
                }
              >
                <p className="text-table text-text-secondary">
                  {t("email")}: <span className="font-medium text-text-primary">{info.data.email}</span>
                </p>
              </NewPasswordForm>
            )}
          </div>
        )}
      </div>
    </PlatformPage>
  );
}
