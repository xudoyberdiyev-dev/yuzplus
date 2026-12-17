"use client";

import { useTranslations } from "next-intl";
import Link from "next/link";
import { PlatformPage } from "@/features/platform/platform-shell";
import { PlatformLogin } from "./platform-login";

export function PlatformLoginScreen() {
  const t = useTranslations("platform");
  return (
    <PlatformPage>
      <div className="flex flex-1 flex-col items-center justify-center gap-[20px] p-[24px]">
        <PlatformLogin />
        <p className="max-w-[440px] text-center text-table text-text-secondary">
          {t("foot")}{" "}
          <Link href="/login" className="text-link hover:underline">
            {t("companyLogin")}
          </Link>
        </p>
      </div>
    </PlatformPage>
  );
}
