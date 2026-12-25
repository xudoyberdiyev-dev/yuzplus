"use client";

import { ShieldAlert, ShieldCheck } from "lucide-react";
import { useTranslations } from "next-intl";
import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { DayField } from "@/components/ui/day-field";
import { Select } from "@/components/ui/select";
import { ErrorState, ForbiddenState, NoResultsState, Skeleton } from "@/components/ui/system-states";
import { TextField } from "@/components/ui/text-field";
import {
  AUDIT_GROUP_KEYS,
  EMPTY_AUDIT_FILTER,
  hasPlatformPermission,
  isAuditFilterEmpty,
  useAuditIntegrity,
  usePlatformAudit,
  usePlatformMe,
  type AuditFilter,
  type AuditGroup,
} from "@/features/platform/api";
import { AuditTable } from "@/features/platform/audit-table";
import { PlatformPage } from "@/features/platform/platform-shell";
import { ApiError } from "@/lib/api/client";
import { formatDateTime, formatQuantity } from "@/lib/format";

/** Super admin: audit jurnali — kim, qachon, qaysi kompaniyada nima qildi; yaxlitlik zanjiri (SA6-1). Faqat Egasi (`audit.view`). */
export function AuditScreen() {
  const t = useTranslations("platform");
  const router = useRouter();
  const me = usePlatformMe();
  const unauthorized = me.error instanceof ApiError && me.error.isUnauthorized;
  const canView = me.data ? hasPlatformPermission(me.data, "audit.view") : false;
  const [filter, setFilter] = useState<AuditFilter>(EMPTY_AUDIT_FILTER);
  const [q, setQ] = useState(filter.q);
  // qidiruv — 300 ms kutib (har harfga soʻrov ketmasin)
  useEffect(() => {
    const id = window.setTimeout(() => setQ(filter.q), 300);
    return () => window.clearTimeout(id);
  }, [filter.q]);
  const applied = { ...filter, q };
  const audit = usePlatformAudit(me.isSuccess && canView, 50, applied);
  const integrity = useAuditIntegrity(me.isSuccess && canView);
  const forbidden =
    (me.isSuccess && !canView) ||
    (me.error instanceof ApiError && me.error.isForbidden) ||
    (audit.error instanceof ApiError && audit.error.isForbidden);

  useEffect(() => {
    if (unauthorized) router.replace("/admin/login");
  }, [unauthorized, router]);

  const rows = audit.data?.pages.flatMap((p) => p.items) ?? [];
  const filtered = !isAuditFilterEmpty(applied);

  return (
    <PlatformPage login={me.data?.login} active="audit">
      <div className="mx-auto flex w-full max-w-[1280px] flex-col gap-[20px] p-[24px]">
        <div className="flex min-w-0 flex-col gap-[4px]">
          <h1 className="text-page-title">{t("auditTitle")}</h1>
          <p className="text-body text-text-secondary">{t("auditSub")}</p>
        </div>
        {forbidden ? (
          <div className="rounded-card border border-border bg-surface">
            <ForbiddenState description={t("auditForbidden")} />
          </div>
        ) : (
          <>
            {integrity.data ? (
              integrity.data.intact ? (
                <Alert tone="success" icon={ShieldCheck} title={t("auditChainOk")}>
                  {t("auditChainOkText", {
                    count: formatQuantity(integrity.data.checked),
                    at: formatDateTime(new Date(integrity.data.checkedAt)),
                  })}
                </Alert>
              ) : (
                <Alert tone="danger" icon={ShieldAlert} title={t("auditChainBroken")}>
                  {integrity.data.brokenId != null ? t("auditChainBrokenText", { id: integrity.data.brokenId }) : t("auditChainTailText")}
                </Alert>
              )
            ) : integrity.isError ? (
              <Alert
                tone="warning"
                title={t("auditChainError")}
                action={
                  <Button variant="secondary" size="sm" onClick={() => void integrity.refetch()}>
                    {t("auditRetry")}
                  </Button>
                }
              >
                {t("auditChainErrorText")}
              </Alert>
            ) : (
              <Skeleton className="h-[56px] w-full" />
            )}
            <div className="flex flex-wrap items-end gap-[12px]">
              <div className="min-w-[260px] flex-1">
                <TextField
                  label={t("auditSearch")}
                  variant="search"
                  value={filter.q}
                  onChange={(v) => setFilter((f) => ({ ...f, q: v }))}
                  placeholder={t("auditSearchPh")}
                />
              </div>
              <div className="w-[220px]">
                <Select
                  label={t("auditGroup")}
                  size="sm"
                  placeholder={t("auditGroupAll")}
                  value={filter.group}
                  onChange={(v) => setFilter((f) => ({ ...f, group: (v as AuditGroup | null) ?? null }))}
                  options={AUDIT_GROUP_KEYS.map((g) => ({ value: g, label: t(`auditGroup_${g}`) }))}
                />
              </div>
              <DayField
                label={t("auditFrom")}
                value={filter.from}
                invalid={t("auditDateInvalid")}
                onApply={(iso) => setFilter((f) => ({ ...f, from: iso, to: iso && f.to && f.to < iso ? iso : f.to }))}
              />
              <DayField
                label={t("auditTo")}
                value={filter.to}
                invalid={t("auditDateInvalid")}
                onApply={(iso) => setFilter((f) => ({ ...f, to: iso, from: iso && f.from && f.from > iso ? iso : f.from }))}
              />
              {!isAuditFilterEmpty(filter) ? (
                <Button variant="tertiary" size="sm" onClick={() => setFilter(EMPTY_AUDIT_FILTER)}>
                  {t("auditClear")}
                </Button>
              ) : null}
            </div>
            <div className="overflow-x-auto rounded-card border border-border bg-surface">
              {me.isError && !unauthorized ? (
                <ErrorState error={me.error} onRetry={() => void me.refetch()} />
              ) : audit.isError ? (
                <ErrorState title={t("auditLoadError")} description={t("auditLoadErrorText")} onRetry={() => void audit.refetch()} />
              ) : !audit.data ? (
                <div className="flex flex-col gap-[8px] p-[16px]" aria-busy>
                  {[0, 1, 2, 3, 4].map((i) => (
                    <Skeleton key={i} className="h-[40px] w-full" />
                  ))}
                </div>
              ) : rows.length === 0 && filtered ? (
                <NoResultsState onClearFilters={() => setFilter(EMPTY_AUDIT_FILTER)} />
              ) : (
                <AuditTable rows={rows} showCompany showIntegrity />
              )}
            </div>
            {audit.hasNextPage ? (
              <div className="flex justify-center">
                <Button variant="secondary" loading={audit.isFetchingNextPage} onClick={() => void audit.fetchNextPage()}>
                  {t("auditMore")}
                </Button>
              </div>
            ) : null}
          </>
        )}
      </div>
    </PlatformPage>
  );
}
