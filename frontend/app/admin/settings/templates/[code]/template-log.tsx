"use client";

import { CircleCheck, CircleMinus, CircleX, FlaskConical, History, type LucideIcon } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Icon } from "@/components/ui/icon";
import { Select } from "@/components/ui/select";
import { EmptyState, ErrorState, ForbiddenState, Skeleton } from "@/components/ui/system-states";
import {
  sendStatusTone,
  useMessageLog,
  type MessageChannel,
  type MessageLogFilter,
  type MessageLogRow,
  type MessageSendStatus,
} from "@/features/platform/messages";
import { ApiError } from "@/lib/api/client";
import { formatDateTime } from "@/lib/format";

const STATUSES: MessageSendStatus[] = ["SENT", "FAILED", "SKIPPED"];
const STATUS_ICONS: Record<MessageSendStatus, LucideIcon> = { SENT: CircleCheck, FAILED: CircleX, SKIPPED: CircleMinus };

/** SA4-2: shablon yuborishlari (jurnal) — filtr: holat, kanal; boʻsh / yuklanish / xato / ruxsat yoʻq holatlari. */
export function TemplateLog({ code, channels, autoSend }: { code: string; channels: MessageChannel[]; autoSend: boolean }) {
  const t = useTranslations("platform");
  const [filter, setFilter] = useState<MessageLogFilter>({ status: null, channel: null });
  const log = useMessageLog(code, filter, true);
  const filtered = filter.status !== null || filter.channel !== null;

  const recipient = (r: MessageLogRow) => {
    if (r.recipientKind === "ACCOUNT") return t("logRcpt_ACCOUNT", { login: r.recipientLogin ?? "—" });
    return t(`logRcpt_${r.recipientKind}`, { company: r.companyName ?? "—" });
  };

  return (
    <section
      className="flex flex-col gap-[12px] rounded-card border border-border bg-surface p-[16px] md:p-[20px]"
      aria-labelledby="tpl-log-title"
    >
      <div className="flex flex-wrap items-end justify-between gap-[12px]">
        <div className="flex min-w-0 flex-col gap-[2px]">
          <h2 id="tpl-log-title" className="text-section-title">
            {t("logTitle")}
          </h2>
          <p className="text-caption text-text-secondary">{t("logHint")}</p>
        </div>
        <div className="flex flex-wrap items-end gap-[8px]">
          <Select
            className="w-[180px]"
            size="sm"
            label={t("logStatus")}
            placeholder={t("logAll")}
            options={STATUSES.map((s) => ({ value: s, label: t(`logSt_${s}`) }))}
            value={filter.status}
            onChange={(v) => setFilter((f) => ({ ...f, status: (v as MessageSendStatus | null) ?? null }))}
          />
          <Select
            className="w-[180px]"
            size="sm"
            label={t("logChannel")}
            placeholder={t("logAll")}
            options={channels.map((c) => ({ value: c, label: t(`ch${c}`) }))}
            value={filter.channel}
            onChange={(v) => setFilter((f) => ({ ...f, channel: (v as MessageChannel | null) ?? null }))}
          />
        </div>
      </div>
      {!autoSend ? <Alert tone="info" title={t("logAutoOff")} /> : null}
      {log.isError ? (
        log.error instanceof ApiError && log.error.isForbidden ? (
          <ForbiddenState />
        ) : (
          <ErrorState error={log.error} onRetry={() => void log.refetch()} />
        )
      ) : !log.data ? (
        <div className="flex flex-col gap-[8px]" aria-busy data-testid="log-loading">
          <Skeleton className="h-[36px] w-full" />
          <Skeleton className="h-[36px] w-full" />
          <Skeleton className="h-[36px] w-full" />
        </div>
      ) : log.data.length === 0 ? (
        filtered ? (
          <EmptyState
            icon={History}
            title={t("logEmptyFiltered")}
            description={t("logEmptyFilteredBody")}
            action={
              <Button variant="secondary" size="sm" onClick={() => setFilter({ status: null, channel: null })}>
                {t("logAll")}
              </Button>
            }
          />
        ) : (
          <EmptyState icon={History} title={t("logEmptyTitle")} description={t("logEmptyBody")} />
        )
      ) : (
        <div className="overflow-x-auto">
          <table className="w-full min-w-[720px] table-fixed text-table">
            <colgroup>
              <col className="w-[18%]" />
              <col className="w-[14%]" />
              <col className="w-[32%]" />
              <col className="w-[16%]" />
              <col className="w-[20%]" />
            </colgroup>
            <thead>
              <tr className="border-b border-border text-left text-caption text-text-secondary">
                <th className="px-[12px] py-[8px] font-medium">{t("logColTime")}</th>
                <th className="px-[12px] py-[8px] font-medium">{t("logChannel")}</th>
                <th className="px-[12px] py-[8px] font-medium">{t("logColRecipient")}</th>
                <th className="px-[12px] py-[8px] font-medium">{t("logStatus")}</th>
                <th className="px-[12px] py-[8px] font-medium">{t("logColReason")}</th>
              </tr>
            </thead>
            <tbody>
              {log.data.map((r) => (
                <tr key={r.id} className="border-b border-border last:border-b-0">
                  <td className="px-[12px] py-[8px] text-text-secondary">{formatDateTime(new Date(r.createdAt))}</td>
                  <td className="px-[12px] py-[8px]">{t(`ch${r.channel}`)}</td>
                  <td className="px-[12px] py-[8px]">
                    <span className="flex min-w-0 flex-wrap items-center gap-[6px]">
                      <span className="truncate">{recipient(r)}</span>
                      {r.test ? (
                        <span className="inline-flex items-center gap-[4px] text-caption text-text-secondary">
                          <Icon icon={FlaskConical} size={14} />
                          {t("logTest")}
                        </span>
                      ) : null}
                    </span>
                  </td>
                  <td className="px-[12px] py-[8px]">
                    <Badge tone={sendStatusTone(r.status)} icon={STATUS_ICONS[r.status]}>
                      {t(`logSt_${r.status}`)}
                    </Badge>
                  </td>
                  <td className="px-[12px] py-[8px] text-text-secondary">{r.reason ? t(`logReason_${r.reason}`) : "—"}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </section>
  );
}
