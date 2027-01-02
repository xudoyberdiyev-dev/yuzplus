"use client";

import { CircleAlert, CircleCheck, Lock, RefreshCw, TriangleAlert } from "lucide-react";
import { useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, type ReactNode } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { EmptyState, ErrorState, Skeleton } from "@/components/ui/system-states";
import { hasPlatformPermission, usePlatformHealth, usePlatformMe, type PlatformHealth } from "@/features/platform/api";
import { PlatformPage } from "@/features/platform/platform-shell";
import { ApiError } from "@/lib/api/client";
import { formatDateTime, formatDateTimeSeconds, formatQuantity } from "@/lib/format";

/**
 * SA-KARKAS: «Platforma holati» (design/superadmin «Platforma holati») — faqat dastur ichidan ishonchli biladigan, xavfsiz maʼlumot:
 * versiya, ishga tushgan vaqt, baza (javob vaqti, hajmi), migratsiyalar, 24 soatlik server xatolari. Navbatlar, integratsiyalar
 * monitoringi, zaxira nusxa va tiklash sinovi dastur ichida kuzatilmaydi — sahifada yoʻq (zaxira — Railway, `docs/zaxira-tiklash.md`).
 * Ruxsat: `system.health` (Egasi, Qoʻllab-quvvatlash). Hech qanday harakat tugmasi yoʻq — faqat koʻrish.
 */
export function HealthScreen() {
  const t = useTranslations("platform");
  const router = useRouter();
  const me = usePlatformMe();
  const unauthorized = me.error instanceof ApiError && (me.error.isUnauthorized || me.error.isForbidden);
  const allowed = hasPlatformPermission(me.data, "system.health");
  const health = usePlatformHealth(me.isSuccess && allowed);

  useEffect(() => {
    if (unauthorized) router.replace("/admin/login");
  }, [unauthorized, router]);

  const h = health.data;
  return (
    <PlatformPage login={me.data?.login} active="health">
      <div className="mx-auto flex w-full max-w-[1280px] flex-col gap-[20px] p-[24px]">
        <div className="flex flex-col gap-[4px]">
          <h1 className="text-page-title">{t("healthTitle")}</h1>
          {h ? (
            <div className="flex flex-wrap items-center gap-[8px] text-caption text-text-secondary">
              <span>
                {t("healthUpdated")} <span className="tabular-nums text-text-primary">{formatDateTimeSeconds(new Date(h.checkedAt))}</span>{" "}
                · {t("healthEvery30")}
              </span>
              <Button variant="tertiary" size="sm" icon={RefreshCw} loading={health.isFetching} onClick={() => void health.refetch()}>
                {t("healthRefresh")}
              </Button>
            </div>
          ) : null}
        </div>
        {me.isSuccess && !allowed ? (
          <div className="rounded-card border border-border bg-surface">
            <EmptyState icon={Lock} title={t("sectionClosedTitle")} description={t("sectionClosedText")} />
          </div>
        ) : me.isError && !unauthorized ? (
          <div className="rounded-card border border-border bg-surface">
            <ErrorState error={me.error} onRetry={() => void me.refetch()} />
          </div>
        ) : health.isError && !h ? (
          <div className="rounded-card border border-border bg-surface">
            <ErrorState title={t("healthError")} error={health.error} onRetry={() => void health.refetch()} />
          </div>
        ) : !h ? (
          <div className="flex flex-col gap-[12px]" aria-busy>
            {[0, 1, 2].map((i) => (
              <Skeleton key={i} className="h-[120px] w-full" />
            ))}
          </div>
        ) : (
          <HealthBody h={h} stale={health.isError} />
        )}
      </div>
    </PlatformPage>
  );
}

function HealthBody({ h, stale }: { h: PlatformHealth; stale: boolean }) {
  const t = useTranslations("platform");
  const migOk = h.failedMigrations === 0 && h.companiesBehind === 0;
  const problems = (h.databaseOk ? 0 : 1) + (migOk ? 0 : 1);
  const ok = (good: boolean, okText: string, badText: string) =>
    good ? (
      <Badge tone="success" icon={CircleCheck}>
        {okText}
      </Badge>
    ) : (
      <Badge tone="danger" icon={CircleAlert}>
        {badText}
      </Badge>
    );
  const line = (label: string, value: ReactNode) => (
    <div className="flex items-center justify-between gap-[12px] border-t border-border py-[10px] first:border-t-0">
      <span className="text-text-secondary">{label}</span>
      <span className="text-right text-text-primary">{value}</span>
    </div>
  );
  const dash = <span className="text-text-secondary">—</span>;

  return (
    <>
      {stale ? (
        <div className="flex items-center gap-[8px] rounded-card bg-warning-bg px-[16px] py-[10px] text-body">
          <TriangleAlert size={16} strokeWidth={1.5} aria-hidden className="text-warning" />
          {t("healthStale", { at: formatDateTimeSeconds(new Date(h.checkedAt)) })}
        </div>
      ) : problems > 0 ? (
        <div role="alert" className="flex items-center gap-[8px] rounded-card bg-danger-bg px-[16px] py-[10px] text-body">
          <CircleAlert size={16} strokeWidth={1.5} aria-hidden className="text-danger" />
          {t("healthProblems", { n: problems })}
        </div>
      ) : (
        <div className="flex items-center gap-[8px] rounded-card bg-success-bg px-[16px] py-[10px] text-body">
          <CircleCheck size={16} strokeWidth={1.5} aria-hidden className="text-success" />
          {t("healthAllOk")}
        </div>
      )}

      <div className="grid gap-[16px] md:grid-cols-2">
        <Card title={t("healthApp")}>
          {line(t("healthStatus"), ok(true, t("healthWorking"), ""))}
          {line(t("healthVersion"), h.version ? <span className="font-mono">{h.version}</span> : dash)}
          {line(t("healthStarted"), <span className="tabular-nums">{formatDateTime(new Date(h.startedAt))}</span>)}
        </Card>
        <Card title={t("healthDb")}>
          {line(t("healthStatus"), ok(h.databaseOk, t("healthWorking"), t("healthDown")))}
          {line(t("healthResponse"), <span className="tabular-nums">{t("healthMs", { n: formatQuantity(h.databaseMs) })}</span>)}
          {line(
            t("healthSize"),
            h.databaseSizeMb === null || h.databaseSizeMb === undefined ? (
              dash
            ) : (
              <span className="tabular-nums">{t("healthMb", { n: formatQuantity(h.databaseSizeMb) })}</span>
            ),
          )}
        </Card>
        <Card title={t("healthMigrations")}>
          {line(t("healthStatus"), ok(migOk, t("healthMigOk"), t("healthMigBad")))}
          {line(t("healthMigPlatform"), h.platformMigration ? <span className="font-mono">P{h.platformMigration}</span> : dash)}
          {line(t("healthMigCompany"), h.companyMigration ? <span className="font-mono">V{h.companyMigration}</span> : dash)}
          {line(
            t("healthMigCompanies"),
            <span className="tabular-nums">
              {t("healthMigBehind", { n: formatQuantity(h.companies), behind: formatQuantity(h.companiesBehind) })}
            </span>,
          )}
          {h.failedMigrations > 0
            ? line(t("healthMigFailed"), <span className="font-medium text-danger">{formatQuantity(h.failedMigrations)}</span>)
            : null}
        </Card>
        <Card title={t("healthBackup")}>
          <p className="text-body text-text-secondary">{t("healthBackupText")}</p>
        </Card>
      </div>

      <Card
        flush
        title={t("healthErrors")}
        actions={
          <span className="text-caption text-text-secondary">
            {h.errors24h === 0 ? t("healthNoErrors") : t("healthErrorsSummary", { groups: h.errors.length, n: h.errors24h })}
          </span>
        }
      >
        {h.errors.length === 0 ? (
          <EmptyState icon={CircleCheck} title={t("healthNoErrors")} description={t("healthNoErrorsText")} />
        ) : (
          <div className="overflow-x-auto">
            <table className="w-full min-w-[880px] text-table">
              <thead className="bg-table-header text-left text-text-secondary">
                <tr>
                  <th className="px-[16px] py-[10px] font-medium">{t("healthColError")}</th>
                  <th className="px-[16px] py-[10px] font-medium">{t("healthColPath")}</th>
                  <th className="px-[16px] py-[10px] text-right font-medium">{t("healthColCount")}</th>
                  <th className="px-[16px] py-[10px] font-medium">{t("healthColCompanies")}</th>
                  <th className="px-[16px] py-[10px] text-right font-medium">{t("healthColFirst")}</th>
                  <th className="px-[16px] py-[10px] text-right font-medium">{t("healthColLast")}</th>
                </tr>
              </thead>
              <tbody>
                {h.errors.map((e) => (
                  <tr key={`${e.exception} ${e.path}`} className="border-t border-border">
                    <td className="px-[16px] py-[10px] font-medium">{e.exception}</td>
                    <td className="max-w-[320px] truncate px-[16px] py-[10px] font-mono text-caption text-text-secondary" title={e.path}>
                      {e.path}
                    </td>
                    <td className="px-[16px] py-[10px] text-right font-semibold tabular-nums">{formatQuantity(e.count)}</td>
                    <td className="px-[16px] py-[10px]">
                      {e.companyId !== null && e.companyId !== undefined ? (
                        <Link href={`/admin/companies/${e.companyId}`} className="text-link hover:underline">
                          {e.companyName ?? `#${e.companyId}`}
                        </Link>
                      ) : e.companies === 0 ? (
                        // faqat platforma jurnalidagi guruh (kirishsiz, super admin, kontekstsiz rejali ish) — «0 ta kompaniya» emas
                        <span className="text-text-secondary">{t("healthNoCompany")}</span>
                      ) : (
                        t("healthNCompanies", { n: e.companies })
                      )}
                      {e.companies > 0 && e.platformCount > 0 && (
                        // aralash guruh: kompaniya(lar) + kompaniyasiz (platforma) jurnali — platforma qismi belgisiz qolmasin
                        <span className="block text-caption text-text-secondary">
                          {t("healthPlusNoCompany", { n: formatQuantity(e.platformCount) })}
                        </span>
                      )}
                    </td>
                    <td className="px-[16px] py-[10px] text-right tabular-nums">{formatDateTime(new Date(e.firstAt))}</td>
                    <td className="px-[16px] py-[10px] text-right tabular-nums">{formatDateTime(new Date(e.lastAt))}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </Card>
    </>
  );
}
