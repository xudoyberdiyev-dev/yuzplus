"use client";

import { useTranslations } from "next-intl";
import { useRouter } from "next/navigation";
import { useEffect } from "react";
import { Button } from "@/components/ui/button";
import { ErrorState, Skeleton } from "@/components/ui/system-states";
import { usePlatformAudit, usePlatformMe } from "@/features/platform/api";
import { AuditTable } from "@/features/platform/audit-table";
import { PlatformPage } from "@/features/platform/platform-shell";
import { ApiError } from "@/lib/api/client";

/** Super admin: platforma auditi — kim, qachon, qaysi kompaniyada nima qildi (faqat qoʻshiladigan jurnal). */
export function AuditScreen() {
  const t = useTranslations("platform");
  const router = useRouter();
  const me = usePlatformMe();
  const unauthorized = me.error instanceof ApiError && (me.error.isUnauthorized || me.error.isForbidden);
  const audit = usePlatformAudit(me.isSuccess);

  useEffect(() => {
    if (unauthorized) router.replace("/admin/login");
  }, [unauthorized, router]);

  const rows = audit.data?.pages.flatMap((p) => p.items) ?? [];

  return (
    <PlatformPage login={me.data?.login} active="audit">
      <div className="mx-auto flex w-full max-w-[1280px] flex-col gap-[20px] p-[24px]">
        <div className="flex min-w-0 flex-col gap-[4px]">
          <h1 className="text-page-title">{t("auditTitle")}</h1>
          <p className="text-body text-text-secondary">{t("auditSub")}</p>
        </div>
        <div className="overflow-x-auto rounded-card border border-border bg-surface">
          {me.isError && !unauthorized ? (
            <ErrorState error={me.error} onRetry={() => void me.refetch()} />
          ) : audit.isError ? (
            <ErrorState error={audit.error} onRetry={() => void audit.refetch()} />
          ) : !audit.data ? (
            <div className="flex flex-col gap-[8px] p-[16px]" aria-busy>
              {[0, 1, 2, 3, 4].map((i) => (
                <Skeleton key={i} className="h-[40px] w-full" />
              ))}
            </div>
          ) : (
            <AuditTable rows={rows} showCompany />
          )}
        </div>
        {audit.hasNextPage ? (
          <div className="flex justify-center">
            <Button variant="secondary" loading={audit.isFetchingNextPage} onClick={() => void audit.fetchNextPage()}>
              {t("auditMore")}
            </Button>
          </div>
        ) : null}
      </div>
    </PlatformPage>
  );
}
