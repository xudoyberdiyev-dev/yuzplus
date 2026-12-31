"use client";

import { ArrowLeft, SearchX } from "lucide-react";
import { useTranslations } from "next-intl";
import Link from "next/link";
import { Icon } from "@/components/ui/icon";
import { EmptyState } from "@/components/ui/system-states";
import { usePlatformMe } from "@/features/platform/api";
import { PlatformPage } from "@/features/platform/platform-shell";

/** Platforma (/admin/...) ichidagi noma’lum manzil — Next’ning inglizcha 404 oʻrniga, uch tilda. */
export default function AdminNotFound() {
  const t = useTranslations("platform");
  const me = usePlatformMe();
  return (
    <PlatformPage login={me.data?.login}>
      <div className="mx-auto w-full max-w-[1280px] p-[16px] md:p-[24px]">
        <div className="rounded-card border border-border bg-surface">
          <EmptyState
            icon={SearchX}
            title={t("nfTitle")}
            description={t("nfBody")}
            action={
              <Link href="/admin/companies" className="inline-flex items-center gap-[6px] text-table font-medium text-link hover:underline">
                <Icon icon={ArrowLeft} size={16} />
                {t("nfBack")}
              </Link>
            }
          />
        </div>
      </div>
    </PlatformPage>
  );
}
