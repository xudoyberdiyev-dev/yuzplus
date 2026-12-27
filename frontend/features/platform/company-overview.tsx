"use client";

import { CircleAlert, CirclePause, Timer, TriangleAlert, type LucideIcon } from "lucide-react";
import { useTranslations } from "next-intl";
import type { ReactNode } from "react";
import { Badge } from "@/components/ui/badge";
import { Icon } from "@/components/ui/icon";
import { Skeleton } from "@/components/ui/system-states";
import { cn } from "@/lib/cn";
import { formatDate, formatDateTime, formatMoney, formatQuantity } from "@/lib/format";
import type { CompanyCard, TariffRow } from "./api";
import { usage, type CompanyNotice } from "./company-card";
import { industryLabel } from "./industry";

/**
 * SA2-4: kompaniya kartasining «Umumiy» tabi (dizayn `design/superadmin/Kompaniya kartasi.dc.html`, A-ramka):
 * rekvizitlar, foydalanish (ishlatilgan / limit chiziqlari), platforma tomonidan (tarif, narx, sinov).
 * Bank, manzil, masʼul shaxs, toʻlov davri API’da yoʻq — koʻrsatilmaydi (SA3/SA5).
 */

export function Section({ title, caption, children }: { title: string; caption?: string; children: ReactNode }) {
  return (
    <section className="flex flex-col gap-[4px] rounded-card border border-border bg-surface px-[20px] pb-[8px] pt-[12px]">
      <div className="flex min-h-[32px] items-center justify-between gap-[12px]">
        <h2 className="text-section-title">{title}</h2>
        {caption ? <span className="text-caption text-text-secondary">{caption}</span> : null}
      </div>
      {children}
    </section>
  );
}

export function Row({ label, children, mono }: { label: string; children: ReactNode; mono?: boolean }) {
  return (
    <div className="grid grid-cols-[minmax(120px,2fr)_minmax(0,3fr)] gap-[16px] border-t border-border py-[8px] text-table">
      <dt className="text-text-secondary">{label}</dt>
      <dd className={cn("min-w-0 break-words text-text-primary", mono && "font-mono tabular-nums")}>{children}</dd>
    </div>
  );
}

export function CompanyOverview({
  card,
  plan,
  tariffsLoading,
  showPayment = false,
}: {
  card: CompanyCard;
  plan: TariffRow | undefined;
  tariffsLoading: boolean;
  /** «Keyingi toʻlov» (kechikkan kunlar) — moliyaviy holat, faqat billing.view bilan. */
  showPayment?: boolean;
}) {
  const t = useTranslations("platform");
  const c = card.company;
  return (
    <div className="grid grid-cols-1 items-start gap-[16px] lg:grid-cols-2">
      <Section title={t("requisites")}>
        <dl className="flex flex-col">
          <Row label={t("companyName")}>{c.name}</Row>
          <Row label={t("tinShort")} mono={Boolean(c.tin)}>
            {c.tin ?? t("noTin")}
          </Row>
          <Row label={t("industryLabel")}>{industryLabel(t, c.industry)}</Row>
          <Row label={t("companyId")} mono>
            {String(c.id)}
          </Row>
          <Row label={t("schema")} mono>
            {card.schema}
          </Row>
        </dl>
        <p className="py-[8px] text-caption text-text-secondary">{t("privacyNote")}</p>
      </Section>

      <Section title={t("usageTitle")} caption={plan ? t("usageCaption", { name: plan.name }) : undefined}>
        {tariffsLoading ? (
          <Skeleton className="h-[120px] w-full" />
        ) : (
          <div className="flex flex-col">
            <UsageRow label={t("colBranches")} used={c.branches} limit={plan?.maxBranches} />
            <UsageRow label={t("users")} used={c.employees} limit={plan?.maxUsers} />
            <UsageRow label={t("warehouses")} used={c.warehouses} limit={plan?.maxWarehouses} />
          </div>
        )}
      </Section>

      <Section title={t("platformSide")}>
        <dl className="flex flex-col">
          <Row label={t("colTariff")}>
            {plan ? (c.status === "TRIAL" ? t("tariffTrialName", { name: plan.name }) : plan.name) : c.tariff}
          </Row>
          {plan?.price ? (
            <Row label={c.status === "TRIAL" ? t("priceAfterTrial") : t("tariffPrice")} mono>
              {t("perMonth", { sum: formatMoney(plan.price) })}
            </Row>
          ) : null}
          {c.status === "TRIAL" && c.trialEndsAt ? (
            <Row label={t("trialPeriod")} mono>
              {`${formatDate(new Date(c.createdAt))} – ${formatDate(new Date(c.trialEndsAt))}`}
            </Row>
          ) : null}
          {showPayment && (c.paymentOverdueDays ?? 0) > 0 && c.status !== "SUSPENDED" ? (
            <Row label={t("colNextPayment")}>
              <span className="inline-flex items-center gap-[4px] font-medium text-danger">
                <Icon icon={CircleAlert} size={14} />
                {t("daysLate", { n: c.paymentOverdueDays ?? 0 })}
              </span>
            </Row>
          ) : null}
          <Row label={t("registered")} mono>
            {formatDateTime(new Date(c.createdAt))}
          </Row>
          <Row label={t("createdBy")}>{card.createdBy ?? t("createdBySystem")}</Row>
          <Row label={t("colLastActivity")} mono={Boolean(c.lastActivity)}>
            {c.lastActivity ? formatDateTime(new Date(c.lastActivity)) : t("never")}
          </Row>
        </dl>
      </Section>
    </div>
  );
}

function UsageRow({ label, used, limit }: { label: string; used: number | null | undefined; limit: number | undefined }) {
  const t = useTranslations("platform");
  const u = usage(used, limit);
  const warn = u !== null && u.state !== "ok";
  return (
    <div className="flex flex-col gap-[8px] border-t border-border py-[12px]" data-testid="usage-row">
      <div className="flex items-center justify-between gap-[12px] text-table">
        <span>{label}</span>
        <span className="flex items-center gap-[8px]">
          {warn ? (
            <Badge tone="warning" icon={TriangleAlert}>
              {u.state === "over" ? t("limitOver") : t("limitFull")}
            </Badge>
          ) : null}
          <span className={cn("font-mono font-semibold tabular-nums", warn ? "text-warning" : "text-text-primary")}>
            {u === null ? "—" : u.limit === null ? formatQuantity(u.used) : `${formatQuantity(u.used)} / ${formatQuantity(u.limit)}`}
          </span>
        </span>
      </div>
      {u !== null && u.limit !== null ? (
        <div className="h-[4px] overflow-hidden rounded-control bg-border" aria-hidden>
          <div className={cn("h-[4px] rounded-control", warn ? "bg-warning" : "bg-primary")} style={{ width: `${u.pct}%` }} />
        </div>
      ) : null}
    </div>
  );
}

/** Sarlavha ostidagi chiziq: toʻxtatilgan (danger), limitdan oshgan (warning), sinov (info). */
export function NoticeBar({ notice }: { notice: CompanyNotice }) {
  const t = useTranslations("platform");
  const view: { tone: string; icon: LucideIcon; text: string } =
    notice.kind === "suspended"
      ? { tone: "bg-danger-bg text-danger", icon: CirclePause, text: t("noticeSuspended", { n: formatQuantity(notice.users) }) }
      : notice.kind === "over"
        ? {
            tone: "bg-warning-bg text-warning",
            icon: TriangleAlert,
            text: notice.excess
              .map((e) => t(`notice_${e.kind}`, { used: formatQuantity(e.used), limit: formatQuantity(e.limit) }))
              .join(" · "),
          }
        : notice.left < 0
          ? { tone: "bg-warning-bg text-warning", icon: Timer, text: t("noticeTrialEnded", { date: formatDate(new Date(notice.until)) }) }
          : notice.left === 0
            ? { tone: "bg-warning-bg text-warning", icon: Timer, text: t("noticeTrialToday", { date: formatDate(new Date(notice.until)) }) }
            : {
                tone: "bg-info-bg text-info",
                icon: Timer,
                text: t("noticeTrial", { date: formatDate(new Date(notice.until)), n: notice.left }),
              };
  return (
    <div
      className={cn("flex items-center gap-[12px] rounded-card px-[16px] py-[12px]", view.tone)}
      role="status"
      data-testid={`notice-${notice.kind}`}
    >
      <Icon icon={view.icon} size={16} />
      <span className="text-body font-semibold">{view.text}</span>
    </div>
  );
}
