"use client";

import {
  ChevronLeft,
  ChevronRight,
  CircleX,
  FileSpreadsheet,
  List,
  Lock,
  LogIn,
  ShieldAlert,
  ShieldCheck,
  TriangleAlert,
  type LucideIcon,
} from "lucide-react";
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
  AUDIT_QUICK_FILTERS,
  AUDIT_RESULTS,
  AUDIT_SYSTEM_ACTOR,
  EMPTY_AUDIT_FILTER,
  applyAuditQuickFilter,
  auditQuickFilterOf,
  auditQuickRange,
  hasPlatformPermission,
  isAuditFilterEmpty,
  isAuditResult,
  useAuditIntegrity,
  useCompanies,
  usePlatformAuditPage,
  usePlatformMe,
  useStaff,
  type AuditFilter,
  type AuditGroup,
  type AuditQuick,
  type AuditQuickFilter,
} from "@/features/platform/api";
import { AuditDetailDrawer } from "@/features/platform/audit-detail";
import { AuditExportModal } from "@/features/platform/audit-export";
import { AuditTable } from "@/features/platform/audit-table";
import { rangeLabel } from "@/components/ui/pagination";
import { cn } from "@/lib/cn";
import { PlatformPage } from "@/features/platform/platform-shell";
import { ApiError } from "@/lib/api/client";
import { formatDateTime, formatQuantity } from "@/lib/format";

const PAGE_SIZES = [50, 100] as const;
const QUICK_ICONS: Record<AuditQuickFilter, LucideIcon> = { all: List, imp: LogIn, danger: TriangleAlert, rej: CircleX };
type AuditPageSize = (typeof PAGE_SIZES)[number];

/**
 * Super admin: audit jurnali — kim, qachon, qaysi kompaniyada nima qildi; yaxlitlik zanjiri (SA6-1); natija, xodim/kompaniya
 * filtri, tezkor filtrlar (dizayn QUICK) va sana davrlari, yon panel va Excel eksport (SA6-2). Faqat Egasi (`audit.view`).
 */
const PAGE_ARROW =
  "flex size-[30px] items-center justify-center rounded-control border border-border bg-surface hover:bg-background disabled:cursor-not-allowed disabled:text-text-disabled disabled:hover:bg-surface";

export function AuditScreen() {
  const t = useTranslations("platform");
  const tu = useTranslations("ui.pagination");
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
  const [pageSize, setPageSize] = useState<AuditPageSize>(50);
  // sahifalar — beforeId zanjiri (yozuvlar yangidan eskiga; yangi yozuv qoʻshilsa ham sahifa siljimaydi)
  const [cursors, setCursors] = useState<(number | undefined)[]>([undefined]);
  const [selected, setSelected] = useState<number | null>(null);
  const [exporting, setExporting] = useState(false);
  const appliedKey = JSON.stringify(applied);
  // filtr yoki sahifa hajmi oʻzgarsa — birinchi sahifa
  const [resetKey, setResetKey] = useState(`${appliedKey}|${pageSize}`);
  if (resetKey !== `${appliedKey}|${pageSize}`) {
    setResetKey(`${appliedKey}|${pageSize}`);
    setCursors([undefined]);
  }
  const page = cursors.length;
  const audit = usePlatformAuditPage(me.isSuccess && canView, pageSize, applied, cursors[cursors.length - 1]);
  const integrity = useAuditIntegrity(me.isSuccess && canView);
  const staff = useStaff(me.isSuccess && canView);
  const companies = useCompanies(me.isSuccess && canView);
  const forbidden =
    (me.isSuccess && !canView) ||
    (me.error instanceof ApiError && me.error.isForbidden) ||
    (audit.error instanceof ApiError && audit.error.isForbidden);

  useEffect(() => {
    if (unauthorized) router.replace("/admin/login");
  }, [unauthorized, router]);

  const rows = audit.data?.items ?? [];
  const total = audit.data?.total ?? null;
  const filtered = !isAuditFilterEmpty(applied);
  // tezkor davr — bosilgan tugma; sana qoʻlda oʻzgarsa yoki filtr tozalansa — tanlov yoʻqoladi
  const [quick, setQuickSel] = useState<AuditQuick | null>(null);
  const setQuick = (k: AuditQuick | null) => {
    setQuickSel(k);
    setFilter((f) => {
      if (k === null) return { ...f, from: null, to: null };
      const [from, to] = auditQuickRange(k, Date.now());
      return { ...f, from, to };
    });
  };
  const quickFilter = auditQuickFilterOf(filter);
  const clearFilters = () => {
    setQuickSel(null);
    setFilter(EMPTY_AUDIT_FILTER);
  };

  const actorOptions = [
    { value: String(AUDIT_SYSTEM_ACTOR), label: t("auditActorSystem") },
    ...(staff.data?.staff ?? []).map((s) => ({ value: String(s.accountId), label: s.fullName ? `${s.fullName} · ${s.login}` : s.login })),
  ];
  const companyOptions = (companies.data?.companies ?? []).map((c) => ({ value: String(c.id), label: c.name }));

  return (
    <PlatformPage login={me.data?.login} active="audit">
      <div className="mx-auto flex w-full max-w-[1280px] flex-col gap-[20px] p-[24px]">
        <div className="flex flex-wrap items-start justify-between gap-[16px]">
          <div className="flex min-w-0 flex-col gap-[4px]">
            <h1 className="text-page-title">{t("auditTitle")}</h1>
            <p className="flex w-fit items-center gap-[6px] rounded-control bg-info-bg px-[10px] py-[4px] text-table text-text-primary">
              <Lock size={16} strokeWidth={1.5} aria-hidden className="text-info" />
              {t("auditSub")}
            </p>
          </div>
          {canView && !forbidden ? (
            <Button icon={FileSpreadsheet} onClick={() => setExporting(true)}>
              {t("auditExport")}
            </Button>
          ) : null}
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
            <div role="group" aria-label={t("auditQuickFilterLabel")} className="flex flex-wrap gap-[8px]">
              {AUDIT_QUICK_FILTERS.map((k) => {
                const on = quickFilter === k;
                const Icon = QUICK_ICONS[k];
                return (
                  <button
                    key={k}
                    type="button"
                    aria-pressed={on}
                    onClick={() => setFilter((f) => applyAuditQuickFilter(f, k))}
                    className={cn(
                      "flex h-[32px] items-center gap-[8px] rounded-control border px-[12px] text-table transition-colors duration-150 ease-out",
                      on ? "border-primary bg-primary-soft font-semibold text-link" : "border-border bg-surface hover:bg-background",
                    )}
                  >
                    <Icon size={16} strokeWidth={1.5} aria-hidden className={on ? undefined : "text-text-secondary"} />
                    {t(`auditQuickFilter_${k}`)}
                  </button>
                );
              })}
            </div>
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
                  onChange={(v) => setFilter((f) => ({ ...f, quick: null, group: (v as AuditGroup | null) ?? null }))}
                  options={AUDIT_GROUP_KEYS.map((g) => ({ value: g, label: t(`auditGroup_${g}`) }))}
                />
              </div>
              <div className="w-[220px]">
                <Select
                  label={t("auditActor")}
                  size="sm"
                  searchable
                  loading={staff.isLoading}
                  placeholder={t("auditActorAll")}
                  value={filter.accountId === null ? null : String(filter.accountId)}
                  onChange={(v) => setFilter((f) => ({ ...f, accountId: v === null ? null : Number(v) }))}
                  options={actorOptions}
                />
              </div>
              <div className="w-[220px]">
                <Select
                  label={t("auditCompany")}
                  size="sm"
                  searchable
                  loading={companies.isLoading}
                  placeholder={t("auditCompanyAll")}
                  value={filter.companyId === null ? null : String(filter.companyId)}
                  onChange={(v) => setFilter((f) => ({ ...f, companyId: v === null ? null : Number(v) }))}
                  options={companyOptions}
                />
              </div>
              <div className="w-[200px]">
                <Select
                  multiple
                  label={t("auditResultFilter")}
                  size="sm"
                  placeholder={t("auditGroupAll")}
                  value={filter.results}
                  onChange={(v) => setFilter((f) => ({ ...f, results: v.filter(isAuditResult) }))}
                  options={AUDIT_RESULTS.map((r) => ({ value: r, label: t(`auditResult_${r}`) }))}
                />
              </div>
              <DayField
                label={t("auditFrom")}
                value={filter.from}
                invalid={t("auditDateInvalid")}
                onApply={(iso) => {
                  setQuickSel(null);
                  setFilter((f) => ({ ...f, from: iso, to: iso && f.to && f.to < iso ? iso : f.to }));
                }}
              />
              <DayField
                label={t("auditTo")}
                value={filter.to}
                invalid={t("auditDateInvalid")}
                onApply={(iso) => {
                  setQuickSel(null);
                  setFilter((f) => ({ ...f, to: iso, from: iso && f.from && f.from > iso ? iso : f.from }));
                }}
              />
              <div
                role="group"
                aria-label={t("auditQuickLabel")}
                className="flex h-[32px] overflow-hidden rounded-control border border-border"
              >
                {([null, "today", "d7", "d30"] as const).map((k) => {
                  const on = k === null ? filter.from === null && filter.to === null : quick === k && filter.from !== null;
                  return (
                    <button
                      key={k ?? "all"}
                      type="button"
                      aria-pressed={on}
                      onClick={() => setQuick(k)}
                      className={cn(
                        "px-[10px] text-table transition-colors duration-150 ease-out",
                        on ? "bg-primary-soft font-semibold text-link" : "bg-surface text-text-primary hover:bg-background",
                      )}
                    >
                      {t(`auditQuick_${k ?? "all"}`)}
                    </button>
                  );
                })}
              </div>
              {!isAuditFilterEmpty(filter) ? (
                <Button variant="tertiary" size="sm" onClick={() => clearFilters()}>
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
                <NoResultsState onClearFilters={() => clearFilters()} />
              ) : (
                <AuditTable rows={rows} showCompany showIntegrity showResult onSelect={setSelected} selectedId={selected} />
              )}
            </div>
            {audit.data && rows.length > 0 ? (
              <nav
                aria-label={tu("label")}
                className="flex flex-wrap items-center justify-between gap-[12px] text-table text-text-secondary"
              >
                <span className="flex items-center gap-[8px]">
                  {t("auditPerPage")}
                  <span className="flex overflow-hidden rounded-control border border-border">
                    {PAGE_SIZES.map((n) => (
                      <button
                        key={n}
                        type="button"
                        aria-pressed={pageSize === n}
                        onClick={() => setPageSize(n)}
                        className={cn(
                          "h-[30px] px-[10px] tabular-nums",
                          pageSize === n ? "bg-primary-soft font-semibold text-link" : "bg-surface text-text-primary hover:bg-background",
                        )}
                      >
                        {n}
                      </button>
                    ))}
                  </span>
                </span>
                <span className="flex items-center gap-[8px]">
                  <span className="tabular-nums">{rangeLabel(page, pageSize, total ?? rows.length)}</span>
                  <button
                    type="button"
                    className={PAGE_ARROW}
                    aria-label={tu("prev")}
                    title={tu("prev")}
                    disabled={page <= 1}
                    onClick={() => setCursors((c) => (c.length > 1 ? c.slice(0, -1) : c))}
                  >
                    <ChevronLeft size={16} strokeWidth={1.5} aria-hidden />
                  </button>
                  <button
                    type="button"
                    className={PAGE_ARROW}
                    aria-label={tu("next")}
                    title={tu("next")}
                    disabled={audit.data.nextBeforeId == null || audit.isPlaceholderData}
                    onClick={() => {
                      const next = audit.data?.nextBeforeId;
                      if (next != null) setCursors((c) => [...c, next]);
                    }}
                  >
                    <ChevronRight size={16} strokeWidth={1.5} aria-hidden />
                  </button>
                </span>
              </nav>
            ) : null}
            <AuditDetailDrawer id={selected} onClose={() => setSelected(null)} />
            <AuditExportModal open={exporting} onClose={() => setExporting(false)} filter={applied} total={total} />
          </>
        )}
      </div>
    </PlatformPage>
  );
}
