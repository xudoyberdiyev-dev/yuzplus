"use client";

import {
  ArrowLeft,
  Building2,
  CalendarPlus,
  ChevronDown,
  CircleAlert,
  CircleCheck,
  CirclePause,
  CirclePlay,
  Package,
  Timer,
} from "lucide-react";
import { useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { Icon } from "@/components/ui/icon";
import { RowMenu, type RowMenuItem } from "@/components/ui/row-menu";
import { EmptyState, ErrorState, Skeleton } from "@/components/ui/system-states";
import { Tabs } from "@/components/ui/tabs";
import {
  hasPlatformPermission,
  MAIN_COMPANY_ID,
  trialDaysLeft,
  useCompanyAutoInvoice,
  useCompanyCard,
  usePlatformMe,
  useTariffs,
  type CompanyRow,
} from "@/features/platform/api";
import { AuditTable } from "@/features/platform/audit-table";
import { tariffLabel } from "@/features/platform/billing";
import { AutoInvoiceStalledBar, CompanyBilling } from "@/features/platform/company-billing";
import { companyNotices } from "@/features/platform/company-card";
import { StatusDialog, TariffDialog, TrialDialog } from "@/features/platform/company-dialogs";
import { CompanyOverview, NoticeBar } from "@/features/platform/company-overview";
import { industryLabel } from "@/features/platform/industry";
import { ModulesCard } from "@/features/platform/modules-card";
import { PlatformPage } from "@/features/platform/platform-shell";
import { SupportAccessButton } from "@/features/platform/support-access";
import { ApiError } from "@/lib/api/client";
import { formatDate, formatDateTime } from "@/lib/format";

type Tab = "overview" | "billing" | "modules" | "log";
type Dialog = "tariff" | "trial" | "status" | null;

/**
 * Super admin: kompaniya kartasi (SA0-5, SA2-4 — dizayn `design/superadmin/Kompaniya kartasi*.dc.html`).
 * Sarlavha (holat, tarif, sinov, «Toʻlov kutilmoqda · N kun»), ogohlantirish chizigʻi va tablar: Umumiy · Obuna va toʻlovlar (SA3-4, faqat
 * `billing.view`) · Modullar va limitlar · Faollik jurnali.
 * «Kompaniya nomidan kirish» (SA5-2) — faqat kompaniya bergan faol ruxsat davomida. Dizayndagi «Foydalanuvchilar», «Filiallar»,
 * «Integratsiyalar», «Eslatmalar» uchun API yoʻq (SA3) — koʻrsatilmaydi. Kompaniya ichidagi savdo, qarz, mijoz maʼlumoti bu yerda yoʻq (backend ham bermaydi).
 */
export function CompanyCardScreen({ id }: { id: number }) {
  const t = useTranslations("platform");
  const router = useRouter();
  const me = usePlatformMe();
  const unauthorized = me.error instanceof ApiError && (me.error.isUnauthorized || me.error.isForbidden);
  const card = useCompanyCard(id, me.isSuccess);
  // Tariflar — faqat «tariffs.view» (server ham 403); usiz limitlar «—», tarif nomi oʻrniga kodi
  const canTariffs = hasPlatformPermission(me.data, "tariffs.view");
  const tariffs = useTariffs(me.isSuccess && canTariffs);
  const [tab, setTab] = useState<Tab>("overview");
  const [dialog, setDialog] = useState<Dialog>(null);
  // «hozir» — render paytida emas, bir marta (sof render; sinov qolgan kunlari uchun)
  const [now] = useState(() => new Date());

  useEffect(() => {
    if (unauthorized) router.replace("/admin/login");
  }, [unauthorized, router]);

  const c = card.data?.company;
  const notFound = card.error instanceof ApiError && card.error.status === 404;
  const plan = c ? tariffs.data?.find((p) => p.code === c.tariff) : undefined;
  // SA3-4: «Obuna va toʻlovlar» — faqat billing.view (Qoʻllab-quvvatlashda varaq ham, soʻrov ham yoʻq; server ham 403)
  const canBilling = hasPlatformPermission(me.data, "billing.view");
  const autoInvoice = useCompanyAutoInvoice(id, me.isSuccess && canBilling && card.isSuccess);
  // oxirgi amallar (platforma auditi) — faqat audit.view egalariga; boshqalarga server boʻsh roʻyxat qaytaradi
  const canAudit = hasPlatformPermission(me.data, "audit.view");
  const current: Tab = (tab === "billing" && !canBilling) || (tab === "log" && !canAudit) ? "overview" : tab;

  return (
    <PlatformPage login={me.data?.login} active="companies" title={c?.name}>
      <div className="mx-auto flex w-full max-w-[1280px] flex-col gap-[20px] p-[24px]">
        <Link
          href="/admin/companies"
          className="inline-flex w-fit items-center gap-[6px] text-table font-semibold text-link hover:underline"
        >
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
          <div className="flex flex-col gap-[12px]" aria-busy data-testid="card-loading">
            <Skeleton className="h-[56px] w-1/2" />
            <Skeleton className="h-[44px] w-full" />
            <Skeleton className="h-[40px] w-full" />
            <Skeleton className="h-[260px] w-full" />
          </div>
        ) : (
          <>
            <Header
              company={c}
              permissions={me.data?.permissions ?? []}
              tariffName={plan?.name ?? c.tariff}
              tariffsReady={Boolean(tariffs.data)}
              onDialog={setDialog}
            />

            {companyNotices(c, plan, now).map((n) => (
              <NoticeBar key={n.kind} notice={n} />
            ))}
            {canBilling && autoInvoice.data?.state === "STALLED" ? <AutoInvoiceStalledBar status={autoInvoice.data} /> : null}

            <Tabs
              aria-label={t("cardTabs")}
              items={[
                { key: "overview", label: t("tabOverview") },
                ...(canBilling ? [{ key: "billing", label: t("tabBilling") }] : []),
                { key: "modules", label: t("tabModules") },
                ...(canAudit ? [{ key: "log", label: t("tabLog") }] : []),
              ]}
              value={current}
              onChange={(k) => setTab(k as Tab)}
            />

            {current === "overview" ? (
              <>
                {tariffs.isError ? (
                  <ErrorState title={t("tariffsError")} error={tariffs.error} onRetry={() => void tariffs.refetch()} />
                ) : null}
                <CompanyOverview card={card.data} plan={plan} tariffsLoading={canTariffs && tariffs.isPending} showPayment={canBilling} />
              </>
            ) : current === "billing" ? (
              <CompanyBilling
                company={{ id: c.id, name: c.name }}
                canManage={hasPlatformPermission(me.data, "billing.manage")}
                currentTariff={plan?.name ?? c.tariff}
                tariffName={(code) => tariffLabel(code, tariffs.data)}
              />
            ) : current === "modules" ? (
              <ModulesCard companyId={c.id} canEdit={hasPlatformPermission(me.data, "companies.modules")} />
            ) : (
              <Card
                title={t("recentAudit")}
                flush
                actions={
                  <Link className="text-table text-link hover:underline" href="/admin/audit">
                    {t("auditAll")}
                  </Link>
                }
              >
                {card.data.recentAudit.length === 0 ? (
                  <EmptyState icon={Timer} title={t("logEmpty")} description={t("logEmptyText")} />
                ) : (
                  <div className="overflow-x-auto">
                    <AuditTable rows={card.data.recentAudit} showCompany={false} />
                  </div>
                )}
              </Card>
            )}

            {dialog === "tariff" && tariffs.data ? (
              <TariffDialog company={c} tariffs={tariffs.data} onClose={() => setDialog(null)} />
            ) : null}
            {dialog === "trial" ? <TrialDialog company={c} onClose={() => setDialog(null)} /> : null}
            {dialog === "status" ? <StatusDialog company={c} onClose={() => setDialog(null)} /> : null}
          </>
        )}
      </div>
    </PlatformPage>
  );
}

function Header({
  company: c,
  permissions,
  tariffName,
  tariffsReady,
  onDialog,
}: {
  company: CompanyRow;
  permissions: readonly string[];
  tariffName: string;
  tariffsReady: boolean;
  onDialog: (d: Dialog) => void;
}) {
  const t = useTranslations("platform");
  const suspended = c.status === "SUSPENDED";
  const canTariff = permissions.includes("companies.tariff") && tariffsReady;
  const canTrial = permissions.includes("companies.trial") && c.status === "TRIAL" && trialDaysLeft(c.createdAt, c.trialEndsAt) > 0;
  const canStatus = permissions.includes("companies.suspend") && c.id !== MAIN_COMPANY_ID;
  // «Toʻlov kutilmoqda · N kun» — moliyaviy holat, faqat billing.view bilan
  const canBilling = permissions.includes("billing.view");

  // Asosiy tugma: toʻxtatilgan — qayta faollashtirish, aks holda — tarifni oʻzgartirish (dizayn I3)
  const primary = suspended && canStatus ? "status" : canTariff ? "tariff" : null;
  const menu: RowMenuItem[] = [];
  if (canTrial)
    menu.push({
      key: "trial",
      label: t("trialExtendLong"),
      icon: <Icon icon={CalendarPlus} size={16} />,
      onSelect: () => onDialog("trial"),
    });
  if (canTariff && primary !== "tariff")
    menu.push({ key: "tariff", label: t("tariffChange"), icon: <Icon icon={Package} size={16} />, onSelect: () => onDialog("tariff") });
  if (canStatus && !suspended)
    menu.push({ key: "stop", label: t("stopTitle"), icon: <Icon icon={CirclePause} size={16} />, onSelect: () => onDialog("status") });

  return (
    <div className="flex flex-wrap items-start justify-between gap-[24px]">
      <div className="flex min-w-0 flex-[1_1_480px] flex-col gap-[8px]">
        <div className="flex flex-wrap items-center gap-[12px]">
          <h1 className="text-page-title">{c.name}</h1>
          {c.paymentOverdueDays != null && !suspended && canBilling ? (
            <Badge tone="danger" icon={CircleAlert}>
              <span data-testid="badge-payment-awaited">{t("statusPaymentAwaitedShort")}</span>
            </Badge>
          ) : c.status === "TRIAL" ? (
            <Badge tone="info" icon={Timer}>
              {c.trialEndsAt ? t("statusTrialUntil", { date: formatDate(new Date(c.trialEndsAt)) }) : t("statusTrial")}
            </Badge>
          ) : suspended ? (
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
        <div>
          <Badge tone="neutral" icon={Package}>
            {tariffName}
          </Badge>
        </div>
        <p className="flex flex-wrap items-center gap-x-[8px] gap-y-[2px] text-caption text-text-secondary">
          <span>
            {t("tinShort")} <span className="font-mono text-text-primary">{c.tin ?? "—"}</span>
          </span>
          <span aria-hidden>·</span>
          <span>{industryLabel(t, c.industry)}</span>
          <span aria-hidden>·</span>
          <span>
            {t("registered")} <span className="font-mono text-text-primary">{formatDate(new Date(c.createdAt))}</span>
          </span>
          <span aria-hidden>·</span>
          <span>
            {t("colLastActivity")}{" "}
            <span className={c.lastActivity ? "font-mono text-text-primary" : "text-text-primary"}>
              {c.lastActivity ? formatDateTime(new Date(c.lastActivity)) : t("never")}
            </span>
          </span>
        </p>
      </div>
      <div className="flex flex-wrap items-center gap-[8px]">
        {/* SA5-2: faqat kompaniya bergan faol ruxsat davomida */}
        {permissions.includes("impersonate.view") ? <SupportAccessButton companyId={c.id} /> : null}
        {menu.length > 0 ? <RowMenu items={menu} label={t("moreActions")} trigger={{ icon: ChevronDown, text: t("moreActions") }} /> : null}
        {primary === "status" ? (
          <Button icon={CirclePlay} onClick={() => onDialog("status")}>
            {t("reactTitle")}
          </Button>
        ) : primary === "tariff" ? (
          <Button icon={Package} onClick={() => onDialog("tariff")}>
            {t("tariffChange")}
          </Button>
        ) : null}
      </div>
    </div>
  );
}
