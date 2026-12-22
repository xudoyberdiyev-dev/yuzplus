"use client";

import { ArrowLeft, Building2, CircleCheck, CirclePause, Clock, GitBranch, Timer, Users } from "lucide-react";
import { useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card, KpiCard } from "@/components/ui/card";
import { Icon } from "@/components/ui/icon";
import { Modal } from "@/components/ui/modal";
import { EmptyState, ErrorState, Skeleton } from "@/components/ui/system-states";
import { toast } from "@/components/ui/toast";
import { MAIN_COMPANY_ID, useCompanyCard, useCompanyStatus, usePlatformMe } from "@/features/platform/api";
import { AuditTable } from "@/features/platform/audit-table";
import { industryLabel } from "@/features/platform/industry";
import { ModulesCard } from "@/features/platform/modules-card";
import { PlatformPage } from "@/features/platform/platform-shell";
import { TariffCard } from "@/features/platform/tariff-card";
import { ApiError } from "@/lib/api/client";
import { formatDate, formatDateTime, formatQuantity } from "@/lib/format";

/**
 * Super admin: kompaniya kartasi (SA0-5). Faqat umumiy holat — xodimlar, filiallar, oxirgi faollik va platforma amallari.
 * Kompaniya ichidagi savdo, qarz, mijoz maʼlumoti bu yerda yoʻq (backend ham bermaydi).
 */
export function CompanyCardScreen({ id }: { id: number }) {
  const t = useTranslations("platform");
  const router = useRouter();
  const me = usePlatformMe();
  const unauthorized = me.error instanceof ApiError && (me.error.isUnauthorized || me.error.isForbidden);
  const card = useCompanyCard(id, me.isSuccess);
  const status = useCompanyStatus();
  const [confirming, setConfirming] = useState(false);

  useEffect(() => {
    if (unauthorized) router.replace("/admin/login");
  }, [unauthorized, router]);

  const c = card.data?.company;
  const suspending = c?.status !== "SUSPENDED";
  const notFound = card.error instanceof ApiError && card.error.status === 404;

  function applyStatus() {
    status.mutate(
      { id, status: suspending ? "SUSPENDED" : "ACTIVE" },
      {
        onSuccess: () => toast({ tone: "success", title: suspending ? t("suspended") : t("activated") }),
        onError: (e) => toast({ tone: "danger", title: e instanceof ApiError ? e.message : t("rowActions") }),
        onSettled: () => setConfirming(false),
      },
    );
  }

  return (
    <PlatformPage login={me.data?.login} active="companies">
      <div className="mx-auto flex w-full max-w-[1280px] flex-col gap-[20px] p-[24px]">
        <Link href="/admin" className="inline-flex w-fit items-center gap-[6px] text-table text-link hover:underline">
          <Icon icon={ArrowLeft} size={16} />
          {t("toCompanies")}
        </Link>

        {me.isError && !unauthorized ? (
          <ErrorState error={me.error} onRetry={() => void me.refetch()} />
        ) : notFound ? (
          <EmptyState icon={Building2} title={t("cardNotFoundTitle")} description={t("cardNotFoundText")} />
        ) : card.isError ? (
          <ErrorState error={card.error} onRetry={() => void card.refetch()} />
        ) : !card.data || !c ? (
          <div className="flex flex-col gap-[12px]" aria-busy>
            <Skeleton className="h-[48px] w-1/2" />
            <Skeleton className="h-[110px] w-full" />
            <Skeleton className="h-[220px] w-full" />
          </div>
        ) : (
          <>
            <div className="flex flex-wrap items-end gap-[12px]">
              <div className="flex min-w-0 flex-1 flex-col gap-[6px]">
                <div className="flex flex-wrap items-center gap-[10px]">
                  <h1 className="text-page-title">{c.name}</h1>
                  {c.status === "TRIAL" ? (
                    <Badge tone="info" icon={Timer}>
                      {c.trialEndsAt ? t("statusTrialUntil", { date: formatDate(new Date(c.trialEndsAt)) }) : t("statusTrial")}
                    </Badge>
                  ) : c.status === "SUSPENDED" ? (
                    <Badge tone="neutral" icon={CirclePause}>
                      {t("statusSuspended")}
                    </Badge>
                  ) : (
                    <Badge tone="success" icon={CircleCheck}>
                      {t("statusActive")}
                    </Badge>
                  )}
                  {c.id === MAIN_COMPANY_ID ? <span className="text-caption text-text-secondary">{t("main")}</span> : null}
                </div>
                <p className="text-body text-text-secondary">
                  {industryLabel(t, c.industry)} · {c.tin ? t("tin", { tin: c.tin }) : t("noTin")}
                </p>
              </div>
              {c.id === MAIN_COMPANY_ID ? null : (
                <Button variant="secondary" onClick={() => setConfirming(true)}>
                  {suspending ? t("suspend") : t("activate")}
                </Button>
              )}
            </div>

            <div className="grid grid-cols-1 gap-[16px] sm:grid-cols-3">
              <KpiCard label={t("colEmployees")} icon={Users} value={formatQuantity(c.employees)} note={t("employeesNote")} />
              <KpiCard
                label={t("branches")}
                icon={GitBranch}
                value={card.data.branches == null ? "—" : formatQuantity(card.data.branches)}
                note={
                  card.data.branches == null
                    ? t("branchesUnknown")
                    : t("branchesActive", { n: formatQuantity(card.data.activeBranches ?? 0) })
                }
                tone={card.data.branches == null ? "warning" : "default"}
              />
              <KpiCard
                label={t("colLastActivity")}
                icon={Clock}
                value={c.lastActivity ? formatDateTime(new Date(c.lastActivity)) : t("never")}
              />
            </div>

            <Card title={t("cardDetails")}>
              <dl className="grid grid-cols-1 gap-x-[24px] gap-y-[12px] text-table sm:grid-cols-2">
                <Row label={t("colCreated")} value={formatDateTime(new Date(c.createdAt))} />
                <Row label={t("createdBy")} value={card.data.createdBy ?? t("createdBySystem")} />
                <Row label={t("companyId")} value={String(c.id)} />
                <Row label={t("schema")} value={card.data.schema} />
              </dl>
              <p className="mt-[16px] text-caption text-text-secondary">{t("privacyNote")}</p>
            </Card>

            <TariffCard company={c} permissions={me.data?.permissions ?? []} />

            <ModulesCard companyId={c.id} />

            <Card
              title={t("recentAudit")}
              flush
              actions={
                <Link className="text-table text-link hover:underline" href="/admin/audit">
                  {t("auditAll")}
                </Link>
              }
            >
              <div className="overflow-x-auto">
                <AuditTable rows={card.data.recentAudit} showCompany={false} />
              </div>
            </Card>
          </>
        )}
      </div>

      <Modal
        open={confirming && c !== undefined}
        onClose={() => setConfirming(false)}
        title={c ? t(suspending ? "suspendTitle" : "activateTitle", { name: c.name }) : ""}
        tone={suspending ? "danger" : "default"}
        size="sm"
        primaryAction={{ label: suspending ? t("suspend") : t("activate"), onClick: applyStatus, loading: status.isPending }}
        secondaryAction={{ label: t("back"), onClick: () => setConfirming(false) }}
      >
        <p className="text-body text-text-secondary">{suspending ? t("suspendText") : t("activateText")}</p>
      </Modal>
    </PlatformPage>
  );
}

function Row({ label, value }: { label: string; value: string }) {
  return (
    <div className="flex flex-col gap-[2px]">
      <dt className="text-caption text-text-secondary">{label}</dt>
      <dd className="text-text-primary">{value}</dd>
    </div>
  );
}
