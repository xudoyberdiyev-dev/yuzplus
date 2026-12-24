"use client";

import { CircleCheck, CircleMinus, Mail, MessageSquareText, Send, Smartphone, type LucideIcon } from "lucide-react";
import { useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect } from "react";
import { Alert } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Icon } from "@/components/ui/icon";
import { EmptyState, ErrorState, ForbiddenState, Skeleton } from "@/components/ui/system-states";
import { hasPlatformPermission, usePlatformMe } from "@/features/platform/api";
import {
  TEMPLATE_GROUPS,
  isTemplateCode,
  useMessageTemplates,
  type MessageChannel,
  type MessageTemplateList,
} from "@/features/platform/messages";
import { PlatformPage } from "@/features/platform/platform-shell";
import { ApiError } from "@/lib/api/client";
import { formatDate } from "@/lib/format";

export const CHANNEL_ICONS: Record<MessageChannel, LucideIcon> = { EMAIL: Mail, SMS: Smartphone, TELEGRAM: Send };

/** SA4-1: «Sozlamalar → Shablonlar» roʻyxati (dizayn 12b, A/K/L): guruhlar, vaqt, kanallar, oxirgi oʻzgarish. Faqat Egasi. */
export function TemplatesScreen() {
  const t = useTranslations("platform");
  const router = useRouter();
  const me = usePlatformMe();
  const unauthorized = me.error instanceof ApiError && me.error.isUnauthorized;
  const allowed = me.data ? hasPlatformPermission(me.data, "settings.manage") : false;
  const list = useMessageTemplates(allowed);

  useEffect(() => {
    if (unauthorized) router.replace("/admin/login");
  }, [unauthorized, router]);

  return (
    <PlatformPage login={me.data?.login} active="settings">
      <div className="mx-auto flex w-full max-w-[1280px] flex-col gap-[20px] p-[16px] md:p-[24px]">
        <div className="flex min-w-0 flex-col gap-[4px]">
          <h1 className="text-page-title">{t("tplTitle")}</h1>
          <p className="text-body text-text-secondary">{t("tplSub")}</p>
        </div>
        {me.isError && !unauthorized ? (
          <ErrorState error={me.error} onRetry={() => void me.refetch()} />
        ) : me.data && !allowed ? (
          <ForbiddenState />
        ) : list.isError ? (
          <div className="rounded-card border border-border bg-surface">
            <ErrorState title={t("tplLoadErrorTitle")} description={t("tplLoadErrorBody")} onRetry={() => void list.refetch()} />
          </div>
        ) : !list.data ? (
          <div className="flex flex-col gap-[8px] rounded-card border border-border bg-surface p-[16px]" aria-busy>
            {[0, 1, 2, 3, 4, 5].map((i) => (
              <Skeleton key={i} className="h-[44px] w-full" />
            ))}
          </div>
        ) : (
          <TemplatesBody data={list.data} />
        )}
      </div>
    </PlatformPage>
  );
}

function TemplatesBody({ data }: { data: MessageTemplateList }) {
  const t = useTranslations("platform");
  return (
    <>
      <Alert tone={data.autoSend ? "success" : "info"} title={t(data.autoSend ? "tplAutoOnTitle" : "tplAutoOffTitle")}>
        {t(data.autoSend ? "tplAutoOnBody" : "tplAutoOffBody")}
      </Alert>
      <div className="flex flex-wrap gap-[8px]" aria-label={t("colChannels")}>
        {data.channelStates.map((s) => (
          <Badge key={s.channel} tone={s.state === "READY" ? "success" : "neutral"} icon={CHANNEL_ICONS[s.channel]}>
            {t(`ch${s.channel}`)} · {t(`chState${s.state}`)}
          </Badge>
        ))}
      </div>
      {!data.templates.some((r) => isTemplateCode(r.code)) ? (
        <div className="rounded-card border border-border bg-surface">
          <EmptyState icon={MessageSquareText} title={t("tplEmptyTitle")} description={t("tplEmptyBody")} />
        </div>
      ) : null}
      {TEMPLATE_GROUPS.map((group) => {
        const rows = data.templates.filter((r) => r.group === group);
        const known = rows.flatMap((r) => (isTemplateCode(r.code) ? [{ ...r, code: r.code }] : []));
        if (known.length === 0) return null;
        return (
          <section key={group} className="flex flex-col gap-[8px]">
            <h2 className="text-section-title">{t(`grp${group}`)}</h2>
            <div className="overflow-x-auto rounded-card border border-border bg-surface">
              <table className="w-full min-w-[760px] text-table">
                <thead>
                  <tr className="border-b border-border text-left text-caption text-text-secondary">
                    <th className="px-[16px] py-[10px] font-medium">{t("colEvent")}</th>
                    <th className="px-[16px] py-[10px] font-medium">{t("colWhen")}</th>
                    <th className="px-[16px] py-[10px] font-medium">{t("colChannels")}</th>
                    <th className="px-[16px] py-[10px] font-medium">{t("colChanged")}</th>
                  </tr>
                </thead>
                <tbody>
                  {known.map((r) => (
                    <tr key={r.code} className="border-b border-border last:border-0 hover:bg-background">
                      <td className="px-[16px] py-[10px]">
                        <Link href={`/admin/settings/templates/${r.code}`} className="font-medium text-link hover:underline">
                          {t(`tpl_${r.code}_t`)}
                        </Link>
                        <div className="text-caption text-text-secondary">{t(`tpl_${r.code}_d`)}</div>
                      </td>
                      <td className="px-[16px] py-[10px] text-text-secondary">{t(`tpl_${r.code}_w`)}</td>
                      <td className="px-[16px] py-[10px]">
                        <div className="flex flex-wrap gap-[6px]">
                          {r.channels.map((c) => (
                            <Badge key={c.channel} tone={c.enabled ? "success" : "neutral"} icon={c.enabled ? CircleCheck : CircleMinus}>
                              {t(c.enabled ? "chOn" : "chOff", { channel: t(`ch${c.channel}`) })}
                            </Badge>
                          ))}
                        </div>
                      </td>
                      <td className="px-[16px] py-[10px] text-text-secondary">
                        {r.custom && r.updatedAt ? (
                          t("tplChangedBy", { date: formatDate(new Date(r.updatedAt)), by: r.updatedBy ?? "—" })
                        ) : (
                          <span className="inline-flex items-center gap-[4px]">
                            <Icon icon={CircleCheck} size={14} />
                            {t("tplStandard")}
                          </span>
                        )}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </section>
        );
      })}
    </>
  );
}
