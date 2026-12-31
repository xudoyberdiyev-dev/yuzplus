"use client";

import {
  CalendarClock,
  CircleCheck,
  CirclePlay,
  Megaphone,
  PanelTop,
  Pencil,
  Plus,
  Send,
  Square,
  Trash2,
  type LucideIcon,
} from "lucide-react";
import { useTranslations } from "next-intl";
import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { Badge, type Tone } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Icon } from "@/components/ui/icon";
import { Modal } from "@/components/ui/modal";
import { RowMenu } from "@/components/ui/row-menu";
import { ErrorState, ForbiddenState } from "@/components/ui/system-states";
import { toast } from "@/components/ui/toast";
import {
  announcementActions,
  announcementPeriod,
  useAnnouncementAction,
  useAnnouncements,
  type AnnouncementAction,
  type AnnouncementList,
  type AnnouncementRow,
  type AnnouncementStatus,
  type AnnouncementTone,
} from "@/features/platform/announcements";
import { hasPlatformPermission, usePlatformMe } from "@/features/platform/api";
import { PlatformPage } from "@/features/platform/platform-shell";
import { SettingsLayout, SETTINGS_LABEL } from "@/features/platform/settings-nav";
import { ApiError } from "@/lib/api/client";
import { cn } from "@/lib/cn";

export const STATUS_META: Record<AnnouncementStatus, { tone: Tone; icon: LucideIcon }> = {
  ACTIVE: { tone: "success", icon: CirclePlay },
  PLANNED: { tone: "info", icon: CalendarClock },
  ENDED: { tone: "neutral", icon: CircleCheck },
  DRAFT: { tone: "neutral", icon: Pencil },
};

export const TONE_TEXT: Record<AnnouncementTone, string> = { INFO: "text-info", WARNING: "text-warning", DANGER: "text-danger" };

const ACTION_ICONS: Record<AnnouncementAction, LucideIcon> = { publish: Send, end: Square, delete: Trash2 };

/** SA6-4: «Sozlamalar → Eʼlonlar» roʻyxati (dizayn «Sozlamalar» A, K, L, M). Faqat Egasi (`settings.manage`). */
export function AnnouncementsScreen() {
  const t = useTranslations("platform");
  const router = useRouter();
  const me = usePlatformMe();
  const unauthorized = me.error instanceof ApiError && me.error.isUnauthorized;
  const allowed = me.data ? hasPlatformPermission(me.data, "settings.manage") : false;
  const list = useAnnouncements(allowed);

  useEffect(() => {
    if (unauthorized) router.replace("/admin/login");
  }, [unauthorized, router]);

  return (
    <PlatformPage login={me.data?.login} active="settings" title={t(SETTINGS_LABEL.announcements)}>
      <SettingsLayout active="announcements">
        <div className="flex flex-wrap items-center justify-between gap-[16px]">
          <div className="flex min-w-0 flex-col gap-[4px]">
            <h1 className="text-page-title">{t("annTitle")}</h1>
            <p className="text-table text-text-secondary">
              {t("annSub")}
              {list.data ? (
                <>
                  {" — "}
                  <span className="font-mono tabular-nums">{list.data.recipients}</span> {t("annPcs")}
                </>
              ) : null}
            </p>
          </div>
          {allowed ? (
            <Button icon={Plus} onClick={() => router.push("/admin/settings/announcements/new")}>
              {t("annCreate")}
            </Button>
          ) : null}
        </div>
        {me.isError && !unauthorized ? (
          <ErrorState error={me.error} onRetry={() => void me.refetch()} />
        ) : me.data && !allowed ? (
          <ForbiddenState />
        ) : list.isError ? (
          <section className="rounded-card border border-border bg-surface">
            <ErrorState title={t("annLoadErrorTitle")} description={t("annLoadErrorBody")} onRetry={() => void list.refetch()} />
          </section>
        ) : !list.data ? (
          <LoadingTable />
        ) : list.data.announcements.length === 0 ? (
          <section className="flex flex-col items-center gap-[12px] rounded-card border border-border bg-surface px-[24px] py-[64px] text-center">
            <span className="flex size-[40px] items-center justify-center rounded-card bg-background text-text-secondary">
              <Icon icon={Megaphone} size={20} />
            </span>
            <h2 className="text-section-title">{t("annEmptyTitle")}</h2>
            <p className="max-w-[480px] text-body text-pretty text-text-secondary">{t("annEmptyBody")}</p>
          </section>
        ) : (
          <AnnouncementsTable data={list.data} />
        )}
      </SettingsLayout>
    </PlatformPage>
  );
}

function LoadingTable() {
  return (
    <section className="overflow-hidden rounded-card border border-border bg-surface" aria-busy>
      <div className="h-[36px] border-b border-border bg-table-header" />
      {[0, 1, 2, 3, 4].map((i) => (
        <div
          key={i}
          className="grid h-[40px] grid-cols-[minmax(0,1fr)_144px_72px_152px_124px_80px] items-center gap-[24px] border-b border-border px-[12px]"
        >
          <span className="h-[12px] w-[70%] rounded-control bg-border" />
          <span className="h-[12px] rounded-control bg-background" />
          <span className="h-[12px] rounded-control bg-background" />
          <span className="h-[12px] rounded-control bg-background" />
          <span className="h-[20px] rounded-control bg-background" />
          <span className="h-[12px] rounded-control bg-background" />
        </div>
      ))}
    </section>
  );
}

function AnnouncementsTable({ data }: { data: AnnouncementList }) {
  const t = useTranslations("platform");
  const action = useAnnouncementAction();
  const [confirm, setConfirm] = useState<{ row: AnnouncementRow; action: AnnouncementAction } | null>(null);

  const run = (row: AnnouncementRow, a: AnnouncementAction) =>
    action.mutate(
      { id: row.id, action: a },
      {
        onSuccess: () => {
          setConfirm(null);
          toast({ tone: "success", title: t(`annDone_${a}`) });
        },
        onError: (e) => {
          setConfirm(null);
          toast({ tone: "danger", title: e instanceof ApiError ? e.message : t("annActionError") });
        },
      },
    );

  const heads = ["annColTitle", "annColChannels", "annColTo", "annColPeriod", "annColStatus", "annColAuthor"] as const;
  return (
    <section className="relative overflow-x-auto rounded-card border border-border bg-surface">
      <table className="w-full min-w-[900px] table-fixed border-separate border-spacing-0 text-table">
        <colgroup>
          <col />
          <col className="w-[128px]" />
          <col className="w-[112px]" />
          <col className="w-[212px]" />
          <col className="w-[148px]" />
          <col className="w-[128px]" />
          <col className="w-[40px]" />
        </colgroup>
        <thead>
          <tr>
            {heads.map((h) => (
              <th
                key={h}
                className="h-[36px] border-b border-border bg-table-header px-[12px] text-left text-caption font-semibold whitespace-nowrap text-text-secondary"
              >
                {t(h)}
              </th>
            ))}
            <th className="border-b border-border bg-table-header">
              <span className="sr-only">{t("annColActions")}</span>
            </th>
          </tr>
        </thead>
        <tbody>
          {data.announcements.map((row) => {
            const st = STATUS_META[row.status];
            return (
              <tr key={row.id}>
                <td className="h-[40px] border-b border-border px-[12px]">
                  <span title={row.titleLatn} className="block truncate font-semibold">
                    {row.titleLatn}
                  </span>
                </td>
                <td className="border-b border-border px-[12px]">
                  <span className="flex items-center gap-[4px] whitespace-nowrap">
                    <Icon icon={PanelTop} className={TONE_TEXT[row.tone]} />
                    {t("annChBanner")}
                  </span>
                </td>
                <td className="border-b border-border px-[12px] whitespace-nowrap">
                  {t(row.audience === "ALL" ? "annToAll" : "annToSelected")} ·{" "}
                  <span className="font-mono tabular-nums">{row.recipients}</span>
                </td>
                <td className="border-b border-border px-[12px] font-mono text-caption whitespace-nowrap tabular-nums">
                  {announcementPeriod(row)}
                </td>
                <td className="border-b border-border px-[12px]">
                  <Badge tone={st.tone} icon={st.icon}>
                    {t(`annSt_${row.status}`)}
                  </Badge>
                </td>
                <td className="truncate border-b border-border px-[12px] whitespace-nowrap" title={row.author}>
                  {row.author}
                </td>
                <td className={cn("border-b border-border px-[4px]")}>
                  <RowMenu
                    label={t("annColActions")}
                    portal
                    items={announcementActions(row.status).map((a) => ({
                      key: a,
                      label: t(`annAct_${a}`),
                      icon: <Icon icon={ACTION_ICONS[a]} />,
                      onSelect: () => (a === "publish" ? run(row, a) : setConfirm({ row, action: a })),
                    }))}
                  />
                </td>
              </tr>
            );
          })}
        </tbody>
      </table>
      {confirm ? (
        <Modal
          open
          tone="danger"
          size="sm"
          title={t(confirm.action === "delete" ? "annConfirmDeleteTitle" : "annConfirmEndTitle")}
          onClose={() => setConfirm(null)}
          primaryAction={{
            label: t(`annAct_${confirm.action}`),
            loading: action.isPending,
            onClick: () => run(confirm.row, confirm.action),
          }}
        >
          <p className="text-body">
            «{confirm.row.titleLatn}» — {t(confirm.action === "delete" ? "annConfirmDeleteBody" : "annConfirmEndBody")}
          </p>
        </Modal>
      ) : null}
    </section>
  );
}
