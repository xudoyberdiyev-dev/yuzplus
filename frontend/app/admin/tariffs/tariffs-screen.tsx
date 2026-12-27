"use client";

import { Archive, Check, CircleCheck, Eye, Layers, Lock, Minus } from "lucide-react";
import { useTranslations } from "next-intl";
import { useRouter } from "next/navigation";
import { Fragment, useEffect, type ReactNode } from "react";
import { Badge } from "@/components/ui/badge";
import { Icon } from "@/components/ui/icon";
import { EmptyState, ErrorState, Skeleton } from "@/components/ui/system-states";
import { hasPlatformPermission, MODULE_KEYS, usePlatformMe, useTariffs, type TariffRow } from "@/features/platform/api";
import { PlatformPage } from "@/features/platform/platform-shell";
import { ApiError } from "@/lib/api/client";
import { formatMoney, formatQuantity } from "@/lib/format";

/**
 * SA-KARKAS: «Tariflar va modullar» (design/superadmin «Tariflar va modullar», A/J/K/L/M freymlar) — FAQAT KOʻRISH.
 * Tariflar `platform.tariff` dan: narx, limitlar, limitdan oshish narxi, modullar va shu tarifdagi faol/sinovdagi kompaniyalar.
 * Tarifni tahrirlash/qoʻshish/arxivlash va «Qoʻshimcha modullar» (1C, API) kodda hali yoʻq — koʻrsatilmaydi (biznes qoidasi SA3).
 * Narxlar faqat `tariffs.view` bilan keladi (server); bu sahifa ham shu ruxsat bilan ochiladi.
 */
export function TariffsScreen() {
  const t = useTranslations("platform");
  const router = useRouter();
  const me = usePlatformMe();
  const unauthorized = me.error instanceof ApiError && (me.error.isUnauthorized || me.error.isForbidden);
  const allowed = hasPlatformPermission(me.data, "tariffs.view");
  const tariffs = useTariffs(me.isSuccess && allowed);

  useEffect(() => {
    if (unauthorized) router.replace("/admin/login");
  }, [unauthorized, router]);

  const list = tariffs.data;
  return (
    <PlatformPage login={me.data?.login} active="tariffs">
      <div className="mx-auto flex w-full max-w-[1280px] flex-col gap-[20px] p-[24px]">
        <h1 className="text-page-title">{t("tariffsPageTitle")}</h1>
        {me.isSuccess && !allowed ? (
          <div className="rounded-card border border-border bg-surface">
            <EmptyState icon={Lock} title={t("sectionClosedTitle")} description={t("sectionClosedText")} />
          </div>
        ) : (
          <>
            {me.isSuccess ? (
              <div className="flex items-center gap-[8px] rounded-card bg-info-bg px-[16px] py-[10px] text-body text-text-primary">
                <Icon icon={Eye} size={16} className="text-info" />
                {t("tariffsViewOnly")}
              </div>
            ) : null}
            <div className="overflow-x-auto rounded-card border border-border bg-surface">
              {me.isError && !unauthorized ? (
                <ErrorState error={me.error} onRetry={() => void me.refetch()} />
              ) : tariffs.isError ? (
                <ErrorState title={t("tariffsError")} error={tariffs.error} onRetry={() => void tariffs.refetch()} />
              ) : !list ? (
                <div className="flex flex-col gap-[8px] p-[16px]" aria-busy>
                  {[0, 1, 2, 3, 4, 5].map((i) => (
                    <Skeleton key={i} className="h-[40px] w-full" />
                  ))}
                </div>
              ) : list.length === 0 ? (
                <EmptyState icon={Layers} title={t("tariffsEmptyTitle")} description={t("tariffsEmptyText")} />
              ) : (
                <TariffsTable list={list} />
              )}
            </div>
          </>
        )}
      </div>
    </PlatformPage>
  );
}

function TariffsTable({ list }: { list: TariffRow[] }) {
  const t = useTranslations("platform");
  const active = list.reduce((s, p) => s + p.activeCompanies, 0);
  const trial = list.reduce((s, p) => s + p.trialCompanies, 0);
  const prices = list.some((p) => p.price !== null && p.price !== undefined);
  const subs = (a: number, b: number) =>
    t("tariffSubs", { active: a, activeText: formatQuantity(a), trial: b, trialText: formatQuantity(b) });
  const money = (v: string | null | undefined) => (v === null || v === undefined ? "—" : formatMoney(v));
  const group = (title: string) => (
    <tr className="border-t border-border bg-table-header">
      <th
        colSpan={list.length + 1}
        scope="colgroup"
        className="px-[20px] py-[10px] text-left text-caption font-semibold text-text-secondary"
      >
        {title}
      </th>
    </tr>
  );
  const row = (label: ReactNode, cell: (p: TariffRow) => ReactNode, numeric = false) => (
    <tr className="border-t border-border">
      <th scope="row" className="w-[280px] px-[20px] py-[10px] text-left font-normal text-text-primary">
        {label}
      </th>
      {list.map((p) => (
        <td
          key={p.id}
          className={`border-l border-border px-[20px] py-[10px] ${numeric ? "text-right tabular-nums" : ""} ${p.status === "ARCHIVED" ? "bg-table-header text-text-secondary" : ""}`}
        >
          {cell(p)}
        </td>
      ))}
    </tr>
  );
  const included = (yes: boolean) =>
    yes ? (
      <span className="inline-flex items-center gap-[6px] font-medium text-success">
        <Icon icon={Check} size={14} />
        {t("tariffIncluded")}
      </span>
    ) : (
      <span className="inline-flex items-center gap-[6px] text-text-secondary">
        <Icon icon={Minus} size={14} />
        {t("tariffExcluded")}
      </span>
    );

  return (
    <table className="w-full min-w-[960px] text-table">
      <thead>
        <tr>
          <td className="w-[280px] px-[20px] py-[16px] align-bottom">
            <div className="flex flex-col gap-[4px]">
              <span className="text-caption text-text-secondary">{t("tariffTotal")}</span>
              <span>{subs(active, trial)}</span>
            </div>
          </td>
          {list.map((p) => (
            <th key={p.id} scope="col" className="border-l border-border px-[20px] py-[16px] text-left align-top font-normal">
              <div className="flex flex-col gap-[6px]">
                <div className="flex flex-wrap items-center gap-[8px]">
                  <span className="text-section-title text-text-primary">{p.name}</span>
                  {p.status === "ARCHIVED" ? (
                    <Badge tone="neutral" icon={Archive}>
                      {t("tariffArchived")}
                    </Badge>
                  ) : (
                    <Badge tone="success" icon={CircleCheck}>
                      {t("tariffActive")}
                    </Badge>
                  )}
                </div>
                {p.price !== null && p.price !== undefined ? (
                  <span className="text-text-primary">
                    <span className="font-semibold tabular-nums">{formatMoney(p.price)}</span> {t("tariffPerMonth")}
                  </span>
                ) : null}
                <span className="text-caption text-text-secondary">{subs(p.activeCompanies, p.trialCompanies)}</span>
              </div>
            </th>
          ))}
        </tr>
      </thead>
      <tbody>
        {group(t("tariffGroupLimits"))}
        {row(t("tariffBranches"), (p) => formatQuantity(p.maxBranches), true)}
        {row(t("tariffUsers"), (p) => formatQuantity(p.maxUsers), true)}
        {row(t("tariffWarehouses"), (p) => formatQuantity(p.maxWarehouses), true)}
        {prices ? (
          <>
            {group(t("tariffGroupOverage"))}
            {row(t("tariffExtraBranch"), (p) => money(p.extraBranchPrice), true)}
            {row(t("tariffExtraUser"), (p) => money(p.extraUserPrice), true)}
            {row(t("tariffWarehouses"), () => (
              <span className="text-text-secondary">{t("tariffNoOverage")}</span>
            ))}
          </>
        ) : null}
        {group(t("tariffGroupModules"))}
        {row(
          <span className="flex flex-col">
            <span>{t("moduleCore")}</span>
            <span className="text-caption text-text-secondary">{t("moduleCoreText")}</span>
          </span>,
          () => included(true),
        )}
        {MODULE_KEYS.map((key) => (
          <Fragment key={key}>{row(t(`m_${key}`), (p) => included(p.modules.includes(key)))}</Fragment>
        ))}
      </tbody>
    </table>
  );
}
