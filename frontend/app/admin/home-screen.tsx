"use client";

import { Building2, CircleAlert, CircleCheck, Clock, Hourglass, LifeBuoy, Plus, TriangleAlert } from "lucide-react";
import { useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useMemo, useState, type ReactNode } from "react";
import { Badge, type Tone } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Icon, type LucideIcon } from "@/components/ui/icon";
import { EmptyState, ErrorState, ForbiddenState, Skeleton } from "@/components/ui/system-states";
import {
  MAIN_COMPANY_ID,
  hasPlatformPermission,
  useBillingDebtors,
  useBillingOverview,
  useCompanies,
  usePlatformMe,
  useTariffs,
} from "@/features/platform/api";
import { companyNames, shiftMonth } from "@/features/platform/billing";
import {
  clientStats,
  limitIssues,
  overdueIssues,
  paymentStats,
  sumMoney,
  tashkentIso,
  trialsEnding,
  upcomingPayments,
  upcomingRange,
} from "@/features/platform/home";
import { PlatformPage, useSupportCounts } from "@/features/platform/platform-shell";
import { PRIORITY_LOOK, isOpen, type SupportPriority, type SupportSla, type SupportStatus } from "@/features/platform/support";
import { ApiError } from "@/lib/api/client";
import { cn } from "@/lib/cn";
import { formatDate, formatDateTime, formatMoney, formatQuantity } from "@/lib/format";

/** Koʻrsatkich kartasi (dizayn «Bosh sahifa» A): nom, katta qiymat (+ birlik), izoh, pastda — taqqoslash. */
function StatCard({
  label,
  value,
  unit,
  details,
  compare,
}: {
  label: string;
  value: string;
  unit?: string;
  details?: ReactNode[];
  compare?: string;
}) {
  return (
    <div className="flex min-w-0 flex-col rounded-card border border-border bg-surface p-[16px]">
      <p className="text-body text-text-secondary">{label}</p>
      <p className="mt-[8px] text-kpi tabular-nums">
        <span className="break-all">{value}</span>
        {unit ? <span className="ml-[8px] text-body font-medium text-text-secondary">{unit}</span> : null}
      </p>
      <div className="mt-[8px] flex flex-1 flex-col gap-[4px] text-table text-text-primary">
        {(details ?? []).filter(Boolean).map((d, i) => (
          <p key={i}>{d}</p>
        ))}
      </div>
      {compare ? <p className="mt-[16px] border-t border-border pt-[12px] text-table text-text-secondary tabular-nums">{compare}</p> : null}
    </div>
  );
}

function CardsSkeleton({ n }: { n: number }) {
  return (
    <>
      {Array.from({ length: n }, (_, i) => (
        <div key={i} className="flex flex-col gap-[12px] rounded-card border border-border bg-surface p-[16px]" aria-busy>
          <Skeleton className="h-[14px] w-1/2" />
          <Skeleton className="h-[28px] w-3/4" />
          <Skeleton className="h-[12px] w-2/3" />
        </div>
      ))}
    </>
  );
}

function SideCard({ title, meta, action, children }: { title: string; meta?: ReactNode; action?: ReactNode; children: ReactNode }) {
  return (
    <section className="rounded-card border border-border bg-surface">
      <header className="flex items-center gap-[8px] border-b border-border px-[16px] py-[14px]">
        <h2 className="min-w-0 flex-1 text-subtitle">{title}</h2>
        {meta ? <span className="text-table text-text-secondary tabular-nums">{meta}</span> : null}
        {action}
      </header>
      {children}
    </section>
  );
}

function ListSkeleton() {
  return (
    <div className="flex flex-col gap-[10px] p-[16px]" aria-busy>
      {[0, 1, 2].map((i) => (
        <Skeleton key={i} className="h-[32px] w-full" />
      ))}
    </div>
  );
}

interface AttentionRow {
  key: string;
  companyId: number;
  company: string;
  badge: { tone: Tone; icon: LucideIcon; text: string };
  detail: string;
  action: { label: string; href: string };
}

interface AttentionGroup {
  key: string;
  title: string;
  meta: string;
  rows: AttentionRow[];
}

/**
 * SA-KARKAS: super admin «Bosh sahifa» (design/superadmin «Bosh sahifa» A–F1). Faqat haqiqiy maʼlumot mavjud API’lardan:
 * Moliya — billing/overview (joriy va oʻtgan oy) + qarzdorlar; Mijozlar — kompaniyalar roʻyxati; «Diqqat talab qiladi» —
 * muddati oʻtgan toʻlovlar, tarif limitidan oshganlar, SLA oʻtgan murojaatlar; yon ustun — 7 kunlik toʻlovlar, sinov tugayotganlar,
 * ochiq murojaatlar. Har blok oʻz ruxsati bilan (server ham 403); MRR, «chiqib ketgan» va «Platforma holati» uchun API yoʻq — koʻrsatilmaydi.
 */
export function HomeScreen() {
  const t = useTranslations("platform");
  const router = useRouter();
  const me = usePlatformMe();
  const unauthorized = me.error instanceof ApiError && (me.error.isUnauthorized || me.error.isForbidden);
  useEffect(() => {
    if (unauthorized) router.replace("/admin/login");
  }, [unauthorized, router]);

  const ready = me.isSuccess;
  const canHome = hasPlatformPermission(me.data, "home.view");
  const canCompanies = ready && canHome && hasPlatformPermission(me.data, "companies.view");
  const canFinance = ready && canHome && hasPlatformPermission(me.data, "home.finance") && hasPlatformPermission(me.data, "billing.view");
  const canTariffs = ready && canHome && hasPlatformPermission(me.data, "tariffs.view");

  // Bugungi sana (Toshkent) — billing javobidagi `today` kelgach oʻsha ishlatiladi
  const [localToday] = useState(() => tashkentIso(new Date()));
  const month = useMemo(() => ({ from: `${localToday.slice(0, 7)}-01`, to: localToday }), [localToday]);
  const prevMonth = useMemo(() => shiftMonth(month.from, -1), [month.from]);
  const upRange = useMemo(() => upcomingRange(localToday), [localToday]);

  const companies = useCompanies(canCompanies);
  const tariffs = useTariffs(canTariffs);
  const overview = useBillingOverview(month, canFinance);
  const prevOverview = useBillingOverview(prevMonth, canFinance);
  const upcoming = useBillingOverview(upRange, canFinance);
  const debtors = useBillingDebtors(canFinance);
  const support = useSupportCounts(canHome ? me.data : undefined);
  const today = overview.data?.today ?? localToday;

  const rows = companies.data?.companies;
  const stats = rows ? clientStats(rows, today) : null;
  const trials = rows ? trialsEnding(rows, today) : [];
  const clientsTotal = rows ? rows.filter((c) => c.id !== MAIN_COMPANY_ID).length : 0;
  const platformEmpty = rows !== undefined && clientsTotal === 0;

  const upcomingList = upcoming.data ? upcomingPayments(upcoming.data.invoices, today) : [];
  const upcomingTotal = sumMoney(upcomingList.map((p) => p.remaining));
  const nameOf = companyNames(upcoming.data);

  const attentionSources = [
    companies,
    ...(canFinance ? [debtors] : []),
    ...(canTariffs ? [tariffs] : []),
    ...(support.enabled ? [support.query] : []),
  ];
  const attentionError = attentionSources.find((q) => q.isError);
  const attentionLoading = attentionSources.some((q) => q.isPending);

  const groups: AttentionGroup[] = [];
  if (rows && !attentionLoading) {
    const overdue = overdueIssues(canFinance ? (debtors.data?.debtors ?? []) : null, rows);
    if (overdue.length) {
      const total = canFinance ? sumMoney(overdue.map((o) => o.amount ?? "0")) : null;
      groups.push({
        key: "overdue",
        title: t("hmAttOverdue"),
        meta: total ? t("hmAttMetaSum", { count: overdue.length, sum: formatMoney(total) }) : t("hmAttMeta", { count: overdue.length }),
        rows: overdue.map((o) => ({
          key: `o${o.id}`,
          companyId: o.id,
          company: o.name,
          badge: { tone: "danger", icon: CircleAlert, text: t("hmBadgeOverdue") },
          detail: o.amount ? t("hmOverdueSum", { days: o.days, sum: formatMoney(o.amount) }) : t("hmOverdueDays", { days: o.days }),
          action: { label: t("hmOpenCompany"), href: `/admin/companies/${o.id}` },
        })),
      });
    }
    const limits = tariffs.data ? limitIssues(rows, tariffs.data) : [];
    if (limits.length) {
      groups.push({
        key: "limit",
        title: t("hmAttLimit"),
        meta: t("hmAttMeta", { count: limits.length }),
        rows: limits.map((l) => ({
          key: `l${l.id}${l.kind}`,
          companyId: l.id,
          company: l.name,
          badge: { tone: "warning", icon: TriangleAlert, text: t("limitOver") },
          detail: t(l.kind === "users" ? "hmLimitUsers" : "hmLimitBranches", {
            used: formatQuantity(l.used),
            limit: formatQuantity(l.limit),
          }),
          action: { label: t("hmViewTariff"), href: `/admin/companies/${l.id}` },
        })),
      });
    }
    const late = (support.query.data?.tickets ?? []).filter(
      (k) => isOpen(k.status as SupportStatus) && (k.sla as SupportSla) === "OVERDUE",
    );
    if (support.enabled && late.length) {
      groups.push({
        key: "sla",
        title: t("hmAttSla"),
        meta: t("hmAttMeta", { count: late.length }),
        rows: late.map((k) => ({
          key: `s${k.id}`,
          companyId: k.companyId,
          company: k.companyName,
          badge: { tone: "danger", icon: Clock, text: t("hmBadgeSla") },
          detail: `#${k.id} · ${k.subject}`,
          action: { label: t("hmOpenSupport"), href: "/admin/support" },
        })),
      });
    }
  }
  const attentionCount = groups.reduce((n, g) => n + g.rows.length, 0);

  const openTickets = (support.query.data?.tickets ?? []).filter((k) => isOpen(k.status as SupportStatus));
  const byPriority = (p: SupportPriority) => openTickets.filter((k) => k.priority === p).length;

  const updatedAt = Math.max(companies.dataUpdatedAt, overview.dataUpdatedAt, support.query.dataUpdatedAt);
  const anyBlock = canCompanies || canFinance || support.enabled;

  return (
    <PlatformPage login={me.data?.login} active="home">
      <div className="mx-auto flex w-full max-w-[1280px] flex-col gap-[16px] p-[16px] md:p-[24px]">
        <div className="flex flex-wrap items-center gap-[12px]">
          <div className="flex min-w-0 flex-1 basis-full flex-wrap items-baseline gap-x-[12px] gap-y-[4px] sm:basis-auto">
            <h1 className="text-page-title">{t("navHome")}</h1>
            {ready && anyBlock ? (
              <span className="text-caption text-text-secondary">
                {updatedAt > 0 ? t("hmAsOf", { at: formatDateTime(new Date(updatedAt)) }) : t("hmLoading")}
              </span>
            ) : null}
          </div>
          {hasPlatformPermission(me.data, "companies.create") && !platformEmpty ? (
            <Button icon={Plus} onClick={() => router.push("/admin/companies/new")}>
              {t("hmAddCompany")}
            </Button>
          ) : null}
        </div>

        {me.isError && !unauthorized ? (
          <div className="rounded-card border border-border bg-surface">
            <ErrorState error={me.error} onRetry={() => void me.refetch()} />
          </div>
        ) : !ready ? (
          <div className="grid gap-[16px] sm:grid-cols-2 xl:grid-cols-3">
            <CardsSkeleton n={3} />
          </div>
        ) : !anyBlock ? (
          <div className="rounded-card border border-border bg-surface">
            <ForbiddenState />
          </div>
        ) : platformEmpty ? (
          <div className="rounded-card border border-border bg-surface">
            <EmptyState
              icon={Building2}
              title={t("hmEmptyTitle")}
              description={t("hmEmptyText")}
              action={
                hasPlatformPermission(me.data, "companies.create") ? (
                  <Button icon={Plus} onClick={() => router.push("/admin/companies/new")}>
                    {t("hmAddCompany")}
                  </Button>
                ) : undefined
              }
            />
          </div>
        ) : (
          <>
            {canFinance ? (
              <section aria-labelledby="hm-finance" className="flex flex-col gap-[8px]">
                <h2 id="hm-finance" className="text-caption text-text-secondary">
                  {t("navGroupFinance")}
                </h2>
                {overview.isError || debtors.isError ? (
                  <div className="rounded-card border border-border bg-surface">
                    <ErrorState
                      error={overview.error ?? debtors.error}
                      onRetry={() => {
                        void overview.refetch();
                        void debtors.refetch();
                      }}
                    />
                  </div>
                ) : (
                  <div className="grid gap-[16px] sm:grid-cols-2 xl:grid-cols-3">
                    {!overview.data || !debtors.data ? (
                      <CardsSkeleton n={3} />
                    ) : (
                      <>
                        <StatCard
                          label={t("hmReceived")}
                          value={formatMoney(overview.data.received)}
                          unit={t("hmSum")}
                          details={[
                            t("hmReceivedDetail", {
                              count: paymentStats(overview.data.payments).count,
                              companies: paymentStats(overview.data.payments).companies,
                            }),
                          ]}
                          compare={prevOverview.data ? t("hmPrevMonthSum", { sum: formatMoney(prevOverview.data.received) }) : undefined}
                        />
                        <StatCard
                          label={t("hmExpected")}
                          value={formatMoney(overview.data.expected)}
                          unit={t("hmSum")}
                          details={[
                            upcoming.data ? t("hmExpectedSoon", { sum: formatMoney(upcomingTotal) }) : null,
                            overview.data.advance && /[1-9]/.test(overview.data.advance)
                              ? t("hmAdvance", { sum: formatMoney(overview.data.advance) })
                              : null,
                          ]}
                        />
                        <StatCard
                          label={t("hmUnpaid")}
                          value={formatMoney(overview.data.debt)}
                          unit={t("hmSum")}
                          details={[
                            debtors.data.debtors.filter((d) => d.daysOverdue > 0).length > 0
                              ? t("hmUnpaidDetail", { count: debtors.data.debtors.filter((d) => d.daysOverdue > 0).length })
                              : t("hmUnpaidNone"),
                          ]}
                        />
                      </>
                    )}
                  </div>
                )}
              </section>
            ) : null}

            {canCompanies ? (
              <section aria-labelledby="hm-clients" className="flex flex-col gap-[8px]">
                <h2 id="hm-clients" className="text-caption text-text-secondary">
                  {t("navGroupClients")}
                </h2>
                {companies.isError ? (
                  <div className="rounded-card border border-border bg-surface">
                    <ErrorState error={companies.error} onRetry={() => void companies.refetch()} />
                  </div>
                ) : (
                  <div className="grid gap-[16px] sm:grid-cols-2 xl:grid-cols-4">
                    {!stats ? (
                      <CardsSkeleton n={4} />
                    ) : (
                      <>
                        <StatCard label={t("hmActive")} value={formatQuantity(stats.active)} />
                        <StatCard
                          label={t("hmTrial")}
                          value={formatQuantity(stats.trial)}
                          details={stats.trialEndingSoon ? [t("hmTrialSoon", { count: stats.trialEndingSoon })] : undefined}
                        />
                        <StatCard
                          label={t("hmNew")}
                          value={formatQuantity(stats.newThisMonth)}
                          details={[t("hmNewDetail")]}
                          compare={t("hmPrevMonthCount", { count: formatQuantity(stats.newPrevMonth) })}
                        />
                        <StatCard label={t("statusSuspended")} value={formatQuantity(stats.suspended)} />
                      </>
                    )}
                  </div>
                )}
              </section>
            ) : null}

            <div className="flex flex-col gap-[16px] lg:flex-row lg:items-start">
              {canCompanies ? (
                <section aria-labelledby="hm-att" className="min-w-0 flex-1 rounded-card border border-border bg-surface">
                  <header className="flex items-center gap-[8px] px-[20px] py-[16px]">
                    <h2 id="hm-att" className="text-section-title">
                      {t("hmAttention")}
                    </h2>
                    {!attentionLoading && !attentionError ? (
                      <span className="rounded-control bg-background px-[6px] text-caption text-text-secondary tabular-nums">
                        {attentionCount}
                      </span>
                    ) : null}
                  </header>
                  {attentionError ? (
                    <ErrorState
                      error={attentionError.error}
                      onRetry={() => attentionSources.filter((q) => q.isError).forEach((q) => void q.refetch())}
                    />
                  ) : attentionLoading ? (
                    <ListSkeleton />
                  ) : groups.length === 0 ? (
                    <EmptyState icon={CircleCheck} title={t("hmAttOkTitle")} description={t("hmAttOkText")} />
                  ) : (
                    <div className="overflow-x-auto">
                      <table className="w-full min-w-[640px] text-table">
                        <thead className="border-y border-border bg-table-header text-left text-text-secondary">
                          <tr>
                            <th className="px-[20px] py-[10px] font-medium">{t("colCompany")}</th>
                            <th className="px-[12px] py-[10px] font-medium">{t("hmColIssue")}</th>
                            <th className="px-[12px] py-[10px] font-medium">{t("hmColDetail")}</th>
                            <th className="px-[20px] py-[10px] text-right font-medium">{t("hmColAction")}</th>
                          </tr>
                        </thead>
                        {groups.map((g) => (
                          <tbody key={g.key}>
                            <tr className="border-b border-border">
                              <th colSpan={4} scope="colgroup" className="px-[20px] py-[10px] text-left font-normal">
                                <span className="font-semibold text-text-primary">{g.title}</span>
                                <span className="ml-[8px] text-text-secondary tabular-nums">· {g.meta}</span>
                              </th>
                            </tr>
                            {g.rows.map((r) => (
                              <tr key={r.key} className="border-b border-border">
                                <td className="max-w-[240px] px-[20px] py-[10px]">
                                  {/* Dizayn: nom bir qatorda, sigʻmasa qisqartiriladi */}
                                  <span className="block truncate whitespace-nowrap" title={r.company}>
                                    {r.company}
                                  </span>
                                </td>
                                <td className="px-[12px] py-[10px]">
                                  <Badge tone={r.badge.tone} icon={r.badge.icon}>
                                    {r.badge.text}
                                  </Badge>
                                </td>
                                <td className="px-[12px] py-[10px] tabular-nums">{r.detail}</td>
                                <td className="px-[20px] py-[10px] text-right">
                                  <Link href={r.action.href} className="font-semibold whitespace-nowrap text-link hover:underline">
                                    {r.action.label}
                                  </Link>
                                </td>
                              </tr>
                            ))}
                          </tbody>
                        ))}
                      </table>
                    </div>
                  )}
                </section>
              ) : null}

              <div className={cn("flex flex-col gap-[16px]", canCompanies ? "lg:w-[360px] lg:shrink-0" : "w-full")}>
                {canFinance ? (
                  <SideCard title={t("hmUpcoming")} meta={upcoming.data ? t("hmCount", { count: upcomingList.length }) : undefined}>
                    {upcoming.isError ? (
                      <ErrorState error={upcoming.error} onRetry={() => void upcoming.refetch()} />
                    ) : !upcoming.data ? (
                      <ListSkeleton />
                    ) : upcomingList.length === 0 ? (
                      <p className="px-[16px] py-[20px] text-body text-text-secondary">{t("hmUpcomingEmpty")}</p>
                    ) : (
                      <ul>
                        {upcomingList.map((p) => (
                          <li key={p.invoiceId} className="flex items-start gap-[12px] border-b border-border px-[16px] py-[10px]">
                            <div className="flex min-w-0 flex-1 flex-col">
                              <Link
                                href={`/admin/companies/${p.companyId}`}
                                className="truncate text-body text-text-primary hover:text-link"
                              >
                                {nameOf(p.companyId)}
                              </Link>
                              <span className="text-caption text-text-secondary tabular-nums">
                                {formatDate(new Date(p.dueDate))} ·{" "}
                                {p.daysLeft === 0
                                  ? t("hmToday")
                                  : p.daysLeft === 1
                                    ? t("hmTomorrow")
                                    : t("hmInDays", { count: p.daysLeft })}
                              </span>
                            </div>
                            <span className="text-body whitespace-nowrap tabular-nums">{formatMoney(p.remaining)}</span>
                          </li>
                        ))}
                        <li className="flex items-center gap-[12px] px-[16px] py-[12px]">
                          <span className="flex-1 text-table text-text-secondary">{t("hmTotalSum")}</span>
                          <span className="text-body font-semibold whitespace-nowrap tabular-nums">{formatMoney(upcomingTotal)}</span>
                        </li>
                      </ul>
                    )}
                  </SideCard>
                ) : null}

                {canCompanies ? (
                  <SideCard
                    title={t("hmTrials")}
                    meta={stats ? t("hmTrialsMeta", { total: stats.trial, count: trials.length }) : undefined}
                  >
                    {companies.isError ? (
                      <ErrorState error={companies.error} onRetry={() => void companies.refetch()} />
                    ) : !rows ? (
                      <ListSkeleton />
                    ) : trials.length === 0 ? (
                      <p className="px-[16px] py-[20px] text-body text-text-secondary">{t("hmTrialsEmpty")}</p>
                    ) : (
                      <ul>
                        {trials.slice(0, 8).map((tr) => (
                          <li
                            key={tr.id}
                            className="flex items-center gap-[12px] border-b border-border px-[16px] py-[10px] last:border-b-0"
                          >
                            <div className="flex min-w-0 flex-1 flex-col">
                              <Link href={`/admin/companies/${tr.id}`} className="truncate text-body text-text-primary hover:text-link">
                                {tr.name}
                              </Link>
                              <span className="text-caption text-text-secondary tabular-nums">
                                {t("hmTrialEnds", { date: formatDate(new Date(tr.endsOn)) })}
                              </span>
                            </div>
                            {tr.daysLeft < 0 ? (
                              <Badge tone="danger" icon={CircleAlert}>
                                {t("hmTrialEnded")}
                              </Badge>
                            ) : (
                              <Badge tone={tr.daysLeft <= 2 ? "warning" : "info"} icon={tr.daysLeft <= 2 ? Hourglass : Clock}>
                                {t("hmDaysLeft", { count: tr.daysLeft })}
                              </Badge>
                            )}
                          </li>
                        ))}
                      </ul>
                    )}
                  </SideCard>
                ) : null}

                {support.enabled ? (
                  <SideCard
                    title={t("hmTickets")}
                    action={
                      <Link href="/admin/support" className="text-table font-semibold whitespace-nowrap text-link hover:underline">
                        {t("hmOpenSupportAll")}
                      </Link>
                    }
                  >
                    {support.query.isError ? (
                      <ErrorState error={support.query.error} onRetry={() => void support.query.refetch()} />
                    ) : !support.query.data ? (
                      <ListSkeleton />
                    ) : openTickets.length === 0 ? (
                      <div className="flex items-center gap-[8px] px-[16px] py-[20px] text-body text-text-secondary">
                        <Icon icon={LifeBuoy} />
                        {t("hmTicketsEmpty")}
                      </div>
                    ) : (
                      <ul>
                        {(["HIGH", "MEDIUM", "LOW"] as const).map((p) => (
                          <li key={p} className="flex items-center gap-[12px] border-b border-border px-[16px] py-[10px]">
                            <span className="flex-1">
                              <Badge tone={PRIORITY_LOOK[p].tone} icon={PRIORITY_LOOK[p].icon}>
                                {t("hmPriority", { p: t(PRIORITY_LOOK[p].key) })}
                              </Badge>
                            </span>
                            <span className="text-body text-text-secondary tabular-nums">{t("hmCount", { count: byPriority(p) })}</span>
                          </li>
                        ))}
                        <li className="flex items-center gap-[12px] px-[16px] py-[12px]">
                          <span className="flex-1 text-table text-text-secondary">{t("hmTotal")}</span>
                          <span className="text-body font-semibold tabular-nums">{formatQuantity(support.query.data.counts.all)}</span>
                        </li>
                      </ul>
                    )}
                  </SideCard>
                ) : null}
              </div>
            </div>
          </>
        )}
      </div>
    </PlatformPage>
  );
}
