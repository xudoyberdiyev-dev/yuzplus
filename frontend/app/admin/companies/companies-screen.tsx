"use client";

import {
  ArrowDown,
  ArrowUp,
  Building2,
  ChevronsUpDown,
  CircleAlert,
  CircleCheck,
  CirclePause,
  CirclePlay,
  FileDown,
  Plus,
  Timer,
  TriangleAlert,
} from "lucide-react";
import { useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useMemo, useState, type SetStateAction } from "react";
import { Alert } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { ColumnsMenu, useColumnPrefs } from "@/components/ui/columns-menu";
import { Icon } from "@/components/ui/icon";
import { Modal } from "@/components/ui/modal";
import { Pagination, type PageSize } from "@/components/ui/pagination";
import { RowMenu, type RowMenuItem } from "@/components/ui/row-menu";
import { Tabs } from "@/components/ui/tabs";
import { EmptyState, ErrorState, NoResultsState, Skeleton } from "@/components/ui/system-states";
import { toast } from "@/components/ui/toast";
import {
  MAIN_COMPANY_ID,
  hasPlatformPermission,
  useCompanies,
  useCompanyStatus,
  usePlatformMe,
  useTariffs,
  type CompanyRow,
  type CompanySort,
  type CompanySortKey,
} from "@/features/platform/api";
import {
  EMPTY_COMPANY_FILTER,
  companiesExportHref,
  PAYMENT_AWAITED,
  filterActive,
  filterCompanies,
  matchesStatus,
  paymentAwaited,
  type CompanyFilter,
} from "@/features/platform/company-filter";
import { INDUSTRY_TEMPLATES, industryLabel } from "@/features/platform/industry";
import { AddFilterMenu, AppliedFilters, FilterSearch, type AppliedFilter, type FilterGroup } from "@/features/platform/filter-menu";
import { PlatformPage } from "@/features/platform/platform-shell";
import { ApiError } from "@/lib/api/client";
import { cn } from "@/lib/cn";
import { formatDate, formatDateTime, formatQuantity } from "@/lib/format";
import { FileLink } from "@/components/ui/file-link";

const STATUS_TABS = ["TRIAL", "ACTIVE", PAYMENT_AWAITED, "SUSPENDED"] as const;
/** «Ustunlar» menyusidagi ustunlar (Nomi va harakatlar doim koʻrinadi); «Soha» standart yashirin (dizayn M). */
const COLUMN_KEYS = ["tin", "industry", "tariff", "status", "branches", "users", "lastActivity", "nextPayment"] as const;
type ColumnKey = (typeof COLUMN_KEYS)[number];
const RIGHT_COLS = new Set<ColumnKey>(["branches", "users"]);
const NUM_COLS = new Set<ColumnKey>(["tin", "branches", "users", "lastActivity", "nextPayment"]);
/** SA-KARKAS: serverda saralanadigan ustunlar (backend whitelist); «Soha» va «Keyingi toʻlov» — saralanmaydi. */
const SORT_OF: Partial<Record<ColumnKey | "name", CompanySortKey>> = {
  name: "name",
  tin: "tin",
  tariff: "tariff",
  status: "status",
  branches: "branches",
  users: "users",
  lastActivity: "lastActivity",
};

/** Ustun sarlavhasi: bosilsa — oʻsish → kamayish → saralashsiz (standart tartib). */
function SortHeader({
  label,
  col,
  sort,
  onSort,
  right,
}: {
  label: string;
  col: CompanySortKey | undefined;
  sort: CompanySort | null;
  onSort: (next: CompanySort | null) => void;
  right?: boolean;
}) {
  if (!col) return <>{label}</>;
  const dir = sort?.key === col ? sort.dir : undefined;
  const next = (): CompanySort | null => (dir === undefined ? { key: col, dir: "asc" } : dir === "asc" ? { key: col, dir: "desc" } : null);
  return (
    <button
      type="button"
      onClick={() => onSort(next())}
      className={cn(
        "inline-flex items-center gap-[4px] rounded-sm hover:text-text-primary",
        right && "flex-row-reverse",
        dir && "text-text-primary",
      )}
    >
      {label}
      <Icon
        icon={dir === "asc" ? ArrowUp : dir === "desc" ? ArrowDown : ChevronsUpDown}
        size={14}
        className={dir ? "text-primary" : "text-text-disabled"}
      />
    </button>
  );
}

/** SA2: «ishlatilgan / limit»; limitdan oshsa — ogohlantirish (oshish toʻlovi SA3 hisob-fakturasida). */
function UsageCell({ used, limit }: { used: number | null | undefined; limit: number | undefined }) {
  const t = useTranslations("platform");
  if (used === null || used === undefined) return <span className="text-text-secondary">—</span>;
  if (limit === undefined) return <>{formatQuantity(used)}</>;
  const text = t("usage", { used: formatQuantity(used), limit: formatQuantity(limit) });
  if (used <= limit) return <span className="whitespace-nowrap">{text}</span>;
  return (
    <Badge tone="warning" icon={TriangleAlert}>
      <span className="tabular-nums">{text}</span> {t("overShort")}
    </Badge>
  );
}

/**
 * «Keyingi toʻlov»: kechikkan boʻlsa — «N kun kechikdi» (qizil), sinovda — sinov tugash sanasi.
 * Keyingi hisob-faktura sanasi roʻyxat API'sida yoʻq — boshqa holatda «—».
 */
function StatusBadge({ row: c }: { row: CompanyRow }) {
  const t = useTranslations("platform");
  if (paymentAwaited(c))
    return (
      <Badge tone="danger" icon={CircleAlert}>
        {t("statusPaymentAwaitedShort")}
      </Badge>
    );
  if (c.status === "TRIAL")
    return (
      <Badge tone="info" icon={Timer}>
        {t("statusTrial")}
      </Badge>
    );
  if (c.status === "SUSPENDED")
    return (
      <Badge tone="neutral" icon={CirclePause}>
        {t("statusSuspended")}
      </Badge>
    );
  return (
    <Badge tone="success" icon={CircleCheck}>
      {t("statusActive")}
    </Badge>
  );
}

function NextPaymentCell({ row }: { row: CompanyRow }) {
  const t = useTranslations("platform");
  if (paymentAwaited(row))
    return (
      <span className="inline-flex items-center gap-[4px] font-medium text-danger">
        <CircleAlert size={14} strokeWidth={1.5} aria-hidden />
        {t("daysLate", { n: row.paymentOverdueDays ?? 0 })}
      </span>
    );
  // Sinov: sana va izoh ikki qatorda — ustun torroq, jadval 1440 px ga sigʻadi
  if (row.status === "TRIAL" && row.trialEndsAt)
    return (
      <span className="flex flex-col leading-tight">
        <span>{formatDate(new Date(row.trialEndsAt))}</span>
        <span className="text-caption text-text-secondary">{t("trialEndsShort")}</span>
      </span>
    );
  return <span className="text-text-secondary">—</span>;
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
  const [sort, setSortRaw] = useState<CompanySort | null>(null);
  const companies = useCompanies(me.isSuccess, sort);
  // Tariflar roʻyxati — faqat «tariffs.view» (server ham 403); usiz ustunda tarif kodi, limit «—»
  const canTariffs = hasPlatformPermission(me.data, "tariffs.view");
  const tariffs = useTariffs(me.isSuccess && canTariffs);
  const canExport = hasPlatformPermission(me.data, "companies.export");
  // «Toʻxtatish»/«Faollik berish» — faqat «companies.suspend» (server ham 403)
  const canSuspend = hasPlatformPermission(me.data, "companies.suspend");
  const canBilling = hasPlatformPermission(me.data, "billing.view");
  const tariffOf = (code: string) => tariffs.data?.find((p) => p.code === code);
  const status = useCompanyStatus();
  const [target, setTarget] = useState<CompanyRow | null>(null);
  const [filter, setFilterRaw] = useState<CompanyFilter>({ ...EMPTY_COMPANY_FILTER, query: initialQuery });
  // Filtr oʻzgarsa — 1-sahifaga
  const setFilter = (next: SetStateAction<CompanyFilter>) => {
    setFilterRaw(next);
    setPage(1);
  };
  const setSort = (next: CompanySort | null) => {
    setSortRaw(next);
    setPage(1);
  };
  const ariaSort = (col: ColumnKey | "name") => {
    const k = SORT_OF[col];
    if (!k) return undefined;
    return sort?.key === k ? (sort.dir === "asc" ? "ascending" : "descending") : "none";
  };
  const shown = useMemo(() => filterCompanies(companies.data?.companies ?? [], filter), [companies.data, filter]);
  // Roʻyxat API'si sahifalamaydi (hammasi bitta javobda) — sahifalash mijoz tomonida
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState<PageSize>(25);
  const safePage = Math.min(page, Math.max(1, Math.ceil(shown.length / pageSize)));
  const pageRows = shown.slice((safePage - 1) * pageSize, safePage * pageSize);
  const { cols, update: setCols, reset: resetCols } = useColumnPrefs("yuzplus-sa-companies-cols", COLUMN_KEYS, ["industry"]);
  const visibleCols = cols.filter((c) => c.visible).map((c) => c.key as ColumnKey);
  const colLabels: Record<ColumnKey, string> = {
    tin: t("colTin"),
    industry: t("colIndustry"),
    tariff: t("colTariff"),
    status: t("colStatus"),
    branches: t("colBranches"),
    users: t("colUsers"),
    lastActivity: t("colLastActivity"),
    nextPayment: t("colNextPayment"),
  };
  function rowMenu(c: CompanyRow): RowMenuItem[] {
    const items: RowMenuItem[] = [
      {
        key: "open",
        label: t("openCard"),
        icon: <Icon icon={Building2} size={16} />,
        onSelect: () => router.push(`/admin/companies/${c.id}`),
      },
    ];
    if (canSuspend && c.id !== MAIN_COMPANY_ID)
      items.push({
        key: "status",
        label: c.status === "SUSPENDED" ? t("activate") : t("suspend"),
        icon: <Icon icon={c.status === "SUSPENDED" ? CirclePlay : CirclePause} size={16} />,
        onSelect: () => setTarget(c),
      });
    return items;
  }

  function cell(k: ColumnKey, c: CompanyRow) {
    switch (k) {
      case "tin":
        return c.tin ?? <span className="text-text-secondary">—</span>;
      case "industry":
        return industryLabel(t, c.industry);
      case "tariff":
        return tariffOf(c.tariff)?.name ?? c.tariff;
      case "status":
        return <StatusBadge row={c} />;
      case "branches":
        return <UsageCell used={c.branches} limit={tariffOf(c.tariff)?.maxBranches} />;
      case "users":
        return <UsageCell used={c.employees} limit={tariffOf(c.tariff)?.maxUsers} />;
      case "lastActivity":
        return c.lastActivity ? formatDateTime(new Date(c.lastActivity)) : t("never");
      case "nextPayment":
        return <NextPaymentCell row={c} />;
    }
  }
  const all = companies.data?.companies ?? [];
  const tabLabel: Record<(typeof STATUS_TABS)[number], string> = {
    TRIAL: t("statusTrial"),
    ACTIVE: t("statusActive"),
    [PAYMENT_AWAITED]: t("statusPaymentAwaitedShort"),
    SUSPENDED: t("statusSuspended"),
  };
  const tabItems = [
    { key: "ALL", label: t("tabAll"), count: all.length },
    // «Toʻlov kutilmoqda» — faqat billing.view bilan (usiz server paymentOverdueDays ni yubormaydi)
    ...STATUS_TABS.filter((k) => k !== PAYMENT_AWAITED || canBilling).map((k) => ({
      key: k,
      label: tabLabel[k],
      count: all.filter((c) => matchesStatus(c, k)).length,
    })),
  ];
  const tariffOptions = (tariffs.data ?? []).map((p) => ({ value: p.code, label: p.name }));
  const industryOptions = Object.keys(INDUSTRY_TEMPLATES).map((k) => ({ value: k, label: industryLabel(t, k) }));

  const filterGroups: FilterGroup[] = [
    ...(canTariffs
      ? [
          {
            key: "tariff",
            label: t("colTariff"),
            options: tariffOptions,
            value: filter.tariff,
            onChange: (v: string | null) => setFilter((f) => ({ ...f, tariff: v })),
          },
        ]
      : []),
    {
      key: "industry",
      label: t("colIndustry"),
      options: industryOptions,
      value: filter.industry,
      onChange: (v) => setFilter((f) => ({ ...f, industry: v })),
    },
  ];
  const appliedFilters: AppliedFilter[] = filterGroups.flatMap((g) =>
    g.value === null
      ? []
      : [
          {
            key: g.key,
            label: g.label,
            value: g.options.find((o) => o.value === g.value)?.label ?? g.value,
            onClear: () => g.onChange(null),
          },
        ],
  );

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
        <div className="flex flex-wrap items-center gap-[12px]">
          <div className="flex min-w-0 flex-auto flex-col gap-[4px]">
            <h1 className="flex items-baseline gap-[8px] text-page-title">
              {t("companiesTitle")}
              {companies.data ? (
                <span className="text-body font-normal text-text-secondary tabular-nums">
                  {formatQuantity(companies.data.companies.length)}
                </span>
              ) : null}
            </h1>
          </div>
          {canExport && companies.data && companies.data.companies.length > 0 ? (
            <FileLink
              href={companiesExportHref(filter)}
              download
              className="inline-flex h-control-md items-center gap-2 rounded-control border border-border bg-surface px-4 text-body font-medium hover:bg-background"
            >
              <FileDown size={16} strokeWidth={1.5} aria-hidden />
              {t("exportExcel")}
            </FileLink>
          ) : null}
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
          <Tabs
            aria-label={t("companyTabs")}
            items={tabItems}
            value={filter.status ?? "ALL"}
            onChange={(k) => setFilter((f) => ({ ...f, status: k === "ALL" ? null : k }))}
          />
        ) : null}

        {companies.data && companies.data.companies.length > 0 ? (
          <div className="flex flex-col gap-[12px]" role="search">
            <div className="flex flex-wrap items-center gap-[12px]">
              <FilterSearch
                className="sm:w-[360px]"
                label={t("searchLabel")}
                placeholder={t("searchPlaceholder")}
                value={filter.query}
                onChange={(v) => setFilter((f) => ({ ...f, query: v }))}
              />
              <AddFilterMenu label={t("filterAdd")} groups={filterGroups} />
              <span className="ml-auto text-caption text-text-secondary tabular-nums">
                {filterActive(filter)
                  ? t("shownCount", { shown: formatQuantity(shown.length), total: formatQuantity(companies.data.companies.length) })
                  : null}
              </span>
              <ColumnsMenu
                label={t("colsMenu")}
                hint={t("colsHint")}
                resetLabel={t("colsReset")}
                columns={cols}
                labels={colLabels}
                onChange={setCols}
                onReset={resetCols}
              />
            </div>
            <AppliedFilters items={appliedFilters} onClearAll={() => setFilter(EMPTY_COMPANY_FILTER)} />
          </div>
        ) : null}

        <div className="relative overflow-x-auto rounded-card border border-border bg-surface">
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
            <>
              <table className="w-full min-w-[960px] text-table">
                <thead className="bg-table-header text-left text-text-secondary">
                  <tr>
                    <th className="px-[10px] py-[10px] font-medium" aria-sort={ariaSort("name")}>
                      <SortHeader label={t("colName")} col={SORT_OF.name} sort={sort} onSort={setSort} />
                    </th>
                    {visibleCols.map((k) => (
                      <th
                        key={k}
                        aria-sort={ariaSort(k)}
                        className={cn("whitespace-nowrap px-[10px] py-[10px] font-medium", RIGHT_COLS.has(k) && "text-right")}
                      >
                        <SortHeader label={colLabels[k]} col={SORT_OF[k]} sort={sort} onSort={setSort} right={RIGHT_COLS.has(k)} />
                      </th>
                    ))}
                    <th className="w-[48px] px-[8px] py-[10px]">
                      <span className="sr-only">{t("rowActions")}</span>
                    </th>
                  </tr>
                </thead>
                <tbody>
                  {pageRows.map((c) => (
                    <tr key={c.id} className="border-t border-border">
                      <td className="max-w-[280px] px-[10px] py-[10px]">
                        {/* Dizayn: nom bir qatorda; sigʻmasa — qisqartiriladi, toʻliq nomi title’da */}
                        <div className="flex min-w-0 items-center gap-[8px] whitespace-nowrap font-medium text-text-primary">
                          <Link className="truncate hover:text-link hover:underline" href={`/admin/companies/${c.id}`} title={c.name}>
                            {c.name}
                          </Link>
                          {c.id === MAIN_COMPANY_ID ? <span className="shrink-0 text-caption text-text-secondary">{t("main")}</span> : null}
                        </div>
                      </td>
                      {visibleCols.map((k) => (
                        <td
                          key={k}
                          className={cn(
                            "whitespace-nowrap px-[10px] py-[10px]",
                            RIGHT_COLS.has(k) && "text-right",
                            NUM_COLS.has(k) && "whitespace-nowrap tabular-nums",
                            k === "tin" && "font-mono",
                          )}
                        >
                          {cell(k, c)}
                        </td>
                      ))}
                      <td className="px-[8px] py-[10px] text-right">
                        {/* Dizayn: qator «⋯» menyusi — kartani ochish va (ruxsat bilan) toʻxtatish / yoqish */}
                        <RowMenu label={t("rowActions")} items={rowMenu(c)} />
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
              <Pagination
                page={safePage}
                pageSize={pageSize}
                total={shown.length}
                onPageChange={setPage}
                onPageSizeChange={(n) => {
                  setPageSize(n);
                  setPage(1);
                }}
              />
            </>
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
