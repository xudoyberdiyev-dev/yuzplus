"use client";

import { useTranslations } from "next-intl";
import Link from "next/link";
import { Alert } from "@/components/ui/alert";
import { useResetPassword } from "@/features/platform/api";
import { NewPasswordForm } from "@/features/platform/password-form";
import { PlatformPage } from "@/features/platform/platform-shell";
import { ApiError } from "@/lib/api/client";

/** SA1-3/4: parolni tiklash havolasi (1 soat, bir martalik) — yangi parol; barcha seanslar tugaydi. */
export function ResetScreen({ token }: { token: string }) {
  const t = useTranslations("platform");
  const reset = useResetPassword();
  return (
    <PlatformPage>
      <div className="flex flex-1 flex-col items-center justify-center gap-[20px] p-[24px]">
        <div className="w-full max-w-[440px] rounded-card border border-border bg-surface p-[32px] shadow-sm">
          {reset.isSuccess ? (
            <div className="flex flex-col gap-[16px]">
              <h1 className="text-page-title">{t("resetPageTitle")}</h1>
              <Alert tone="success" title={t("resetDone")} />
              <Link href="/admin/login" className="self-center text-link hover:underline">
                {t("toLogin")}
              </Link>
            </div>
          ) : (
            <NewPasswordForm
              title={t("resetPageTitle")}
              sub={t("resetPageSub")}
              button={t("setPassword")}
              loading={reset.isPending}
              serverError={reset.error instanceof ApiError ? reset.error.message : reset.error ? t("linkBrokenTitle") : null}
              onSubmit={(password) => reset.mutate({ token, password })}
            />
          )}
        </div>
      </div>
    </PlatformPage>
  );
}
