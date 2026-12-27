"use client";

import { Building2, CircleCheck, CirclePause, FileDown, Plus, Timer, TriangleAlert } from "lucide-react";
import { useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useMemo, useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Modal } from "@/components/ui/modal";
import { Select } from "@/components/ui/select";
import { EmptyState, ErrorState, NoResultsState, Skeleton } from "@/components/ui/system-states";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import {
  MAIN_COMPANY_ID,
  hasPlatformPermission,
  useCompanies,
  useCompanyStatus,
  usePlatformMe,
  useTariffs,
  type CompanyRow,
} from "@/features/platform/api";
import {
  EMPTY_COMPANY_FILTER,
  companiesExportHref,
  filterActive,
  filterCompanies,
  type CompanyFilter,
} from "@/features/platform/company-filter";
import { INDUSTRY_TEMPLATES, industryLabel } from "@/features/platform/industry";
import { PlatformPage } from "@/features/platform/platform-shell";
import { ApiError } from "@/lib/api/client";
import { formatDate, formatDateTime, formatQuantity } from "@/lib/format";

/** SA2: «ishlatilgan / limit»; limitdan oshsa — ogohlantirish (oshish toʻlovi SA3 hisob-fakturasida). */
function UsageCell({ used, limit }: { used: number | null | undefined; limit: number | undefined }) {
  const t = useTranslations("platform");
  if (used === null || used === undefined) return <span className="text-text-secondary">—</span>;
  if (limit === undefined) return <>{formatQuantity(used)}</>;
  const over = used > limit;
  return (
    <span className={over ? "inline-flex items-center gap-[4px] whitespace-nowrap text-warning" : "whitespace-nowrap"}>
      {over ? <TriangleAlert size={14} strokeWidth={1.5} aria-hidden /> : null}
      {t("usage", { used: formatQuantity(used), limit: formatQuantity(limit) })}
      {over ? <span className="sr-only">{t("overLimit")}</span> : null}
    </span>
  );
}

/**
 * Super admin: kompaniyalar roʻyxati (design/superadmin «Kompaniyalar», SA0 minimal).
 * Faqat umumiy holat — xodimlar soni va oxirgi faollik; kompaniya ichidagi maʼlumot koʻrinmaydi.
 */
export function CompaniesScreen({ initialQuery = "" }: { initialQuery?: string } = {}) {
  const t = useTranslations("platform");
  const router = useRouter();
  const me = usePlatformMe();
  const unauthorized = me.error instanceof ApiError && (me.error.isUnauthorized || me.error.isForbidden);
  const companies = useCompanies(me.isSuccess);
  // Tariflar roʻyxati — faqat «tariffs.view» (server ham 403); usiz ustunda tarif kodi, limit «—»
  const canTariffs = hasPlatformPermission(me.data, "tariffs.view");
  const tariffs = useTariffs(me.isSuccess && canTariffs);
  const canExport = hasPlatformPermission(me.data, "companies.export");
  // «Toʻxtatish»/«Faollik berish» — faqat «companies.suspend» (server ham 403)
  const canSuspend = hasPlatformPermission(me.data, "companies.suspend");
  const tariffOf = (code: string) => tariffs.data?.find((p) => p.code === code);
  const status = useCompanyStatus();
  const [target, setTarget] = useState<CompanyRow | null>(null);
  const [filter, setFilter] = useState<CompanyFilter>({ ...EMPTY_COMPANY_FILTER, query: initialQuery });
  const shown = useMemo(() => filterCompanies(companies.data?.companies ?? [], filter), [companies.data, filter]);
  const statusOptions = [
    { value: "ACTIVE", label: t("statusActive") },
    { value: "TRIAL", label: t("statusTrial") },
    { value: "SUSPENDED", label: t("statusSuspended") },
  ];
  const tariffOptions = (tariffs.data ?? []).map((p) => ({ value: p.code, label: p.name }));
  const industryOptions = Object.keys(INDUSTRY_TEMPLATES).map((k) => ({ value: k, label: industryLabel(t, k) }));

  useEffect(() => {
    if (unauthorized) router.replace("/admin/login");
  }, [unauthorized, router]);

  const suspending = target?.status !== "SUSPENDED";

  function applyStatus() {
    if (!target) return;
    status.mutate(
      { id: target.id, status: suspending ? "SUSPENDED" : "ACTIVE" },
      {
        onSuccess: () => {
          toast({ tone: "success", title: suspending ? t("suspended") : t("activated") });
          setTarget(null);
        },
        onError: (e) => {
          toast({ tone: "danger", title: e instanceof ApiError ? e.message : t("rowActions") });
          setTarget(null);
        },
      },
    );
  }

  return (
    <PlatformPage login={me.data?.login} active="companies">
      <div className="mx-auto flex w-full max-w-[1280px] flex-col gap-[20px] p-[24px]">
        <div className="flex flex-wrap items-end gap-[12px]">
          <div className="flex min-w-0 flex-1 flex-col gap-[4px]">
            <h1 className="flex items-baseline gap-[8px] text-page-title">
              {t("companiesTitle")}
              {companies.data ? (
                <span className="text-body font-normal text-text-secondary tabular-nums">
                  {formatQuantity(companies.data.companies.length)}
                </span>
              ) : null}
            </h1>
            <p className="text-body text-text-secondary">{t("companiesSub")}</p>
          </div>
          {hasPlatformPermission(me.data, "companies.create") ? (
            <Button icon={Plus} onClick={() => router.push("/admin/companies/new")}>
              {t("newCompany")}
            </Button>
          ) : null}
        </div>

        {companies.data && !companies.data.secondLayer ? (
          <Alert tone="warning" title={t("secondLayerTitle")}>
            {t("secondLayerText")}
          </Alert>
        ) : null}

        {companies.data && companies.data.companies.length > 0 ? (
          <div className="flex flex-wrap items-end gap-[12px]" role="search">
            <div className="w-[320px]">
              <TextField
                label={t("searchLabel")}
                variant="search"
                size="sm"
                placeholder={t("searchPlaceholder")}
                value={filter.query}
                onChange={(v) => setFilter((f) => ({ ...f, query: v }))}
              />
            </div>
            <Select
              className="w-[200px]"
              size="sm"
              label={t("colStatus")}
              placeholder={t("filterAll")}
              options={statusOptions}
              value={filter.status}
              onChange={(v) => setFilter((f) => ({ ...f, status: v }))}
            />
            {canTariffs ? (
              <Select
                className="w-[200px]"
                size="sm"
                label={t("colTariff")}
                placeholder={t("filterAll")}
                options={tariffOptions}
                value={filter.tariff}
                onChange={(v) => setFilter((f) => ({ ...f, tariff: v }))}
              />
            ) : null}
            <Select
              className="w-[220px]"
              size="sm"
              label={t("colIndustry")}
              placeholder={t("filterAll")}
              options={industryOptions}
              value={filter.industry}
              onChange={(v) => setFilter((f) => ({ ...f, industry: v }))}
            />
            {filterActive(filter) ? (
              <Button variant="tertiary" size="sm" onClick={() => setFilter(EMPTY_COMPANY_FILTER)}>
                {t("filterReset")}
              </Button>
            ) : null}
            {canExport ? (
              <a
                href={companiesExportHref(filter)}
                download
                className="ml-auto inline-flex h-control-sm items-center gap-2 rounded-control border border-border bg-surface px-3 font-medium hover:bg-background"
              >
                <FileDown size={16} strokeWidth={1.5} aria-hidden />
                {t("exportExcel")}
              </a>
            ) : null}
            <span className={`text-caption text-text-secondary tabular-nums${canExport ? "" : " ml-auto"}`}>
              {t("shownCount", { shown: formatQuantity(shown.length), total: formatQuantity(companies.data.companies.length) })}
            </span>
          </div>
        ) : null}

        <div className="overflow-x-auto rounded-card border border-border bg-surface">
          {me.isError && !unauthorized ? (
            <ErrorState error={me.error} onRetry={() => void me.refetch()} />
          ) : companies.isError ? (
            <ErrorState error={companies.error} onRetry={() => void companies.refetch()} />
          ) : !companies.data ? (
            <div className="flex flex-col gap-[8px] p-[16px]" aria-busy>
              {[0, 1, 2, 3].map((i) => (
                <Skeleton key={i} className="h-[44px] w-full" />
              ))}
            </div>
          ) : companies.data.companies.length === 0 ? (
            <EmptyState icon={Building2} title={t("emptyTitle")} description={t("emptyText")} />
          ) : shown.length === 0 ? (
            <NoResultsState onClearFilters={() => setFilter(EMPTY_COMPANY_FILTER)} />
          ) : (
            <table className="w-full min-w-[1040px] text-table">
              <thead className="bg-table-header text-left text-text-secondary">
                <tr>
                  <th className="px-[16px] py-[10px] font-medium">{t("colCompany")}</th>
                  <th className="px-[16px] py-[10px] font-medium">{t("colIndustry")}</th>
                  <th className="px-[16px] py-[10px] font-medium">{t("colTariff")}</th>
                  <th className="px-[16px] py-[10px] font-medium">{t("colStatus")}</th>
                  <th className="px-[16px] py-[10px] text-right font-medium">{t("colBranches")}</th>
                  <th className="px-[16px] py-[10px] text-right font-medium">{t("colEmployees")}</th>
                  <th className="px-[16px] py-[10px] font-medium">{t("colLastActivity")}</th>
                  <th className="px-[16px] py-[10px] font-medium">{t("colCreated")}</th>
                  <th className="px-[16px] py-[10px] text-right font-medium">{t("rowActions")}</th>
                </tr>
              </thead>
              <tbody>
                {shown.map((c) => (
                  <tr key={c.id} className="border-t border-border">
                    <td className="px-[16px] py-[10px]">
                      <div className="font-medium text-text-primary">
                        <Link className="hover:text-link hover:underline" href={`/admin/companies/${c.id}`}>
                          {c.name}
                        </Link>
                        {c.id === MAIN_COMPANY_ID ? <span className="ml-[8px] text-caption text-text-secondary">{t("main")}</span> : null}
                      </div>
                      <div className="text-caption text-text-secondary">{c.tin ? t("tin", { tin: c.tin }) : t("noTin")}</div>
                    </td>
                    <td className="px-[16px] py-[10px]">{industryLabel(t, c.industry)}</td>
                    <td className="px-[16px] py-[10px]">{tariffOf(c.tariff)?.name ?? c.tariff}</td>
                    <td className="px-[16px] py-[10px]">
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
                    </td>
                    <td className="px-[16px] py-[10px] text-right tabular-nums">
                      <UsageCell used={c.branches} limit={tariffOf(c.tariff)?.maxBranches} />
                    </td>
                    <td className="px-[16px] py-[10px] text-right tabular-nums">
                      <UsageCell used={c.employees} limit={tariffOf(c.tariff)?.maxUsers} />
                    </td>
                    <td className="px-[16px] py-[10px]">{c.lastActivity ? formatDateTime(new Date(c.lastActivity)) : t("never")}</td>
                    <td className="px-[16px] py-[10px]">{formatDateTime(new Date(c.createdAt))}</td>
                    <td className="px-[16px] py-[10px] text-right">
                      {canSuspend && c.id !== MAIN_COMPANY_ID ? (
                        <Button variant="secondary" size="sm" onClick={() => setTarget(c)}>
                          {c.status === "SUSPENDED" ? t("activate") : t("suspend")}
                        </Button>
                      ) : null}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </div>
      </div>

      <Modal
        open={target !== null}
        onClose={() => setTarget(null)}
        title={target ? t(suspending ? "suspendTitle" : "activateTitle", { name: target.name }) : ""}
        tone={suspending ? "danger" : "default"}
        size="sm"
        primaryAction={{ label: suspending ? t("suspend") : t("activate"), onClick: applyStatus, loading: status.isPending }}
        secondaryAction={{ label: t("back"), onClick: () => setTarget(null) }}
      >
        <p className="text-body text-text-secondary">{suspending ? t("suspendText") : t("activateText")}</p>
      </Modal>
    </PlatformPage>
  );
}
