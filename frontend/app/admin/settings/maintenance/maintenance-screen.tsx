"use client";

import {
  CalendarCheck,
  CalendarClock,
  CalendarPlus,
  CalendarX,
  CircleAlert,
  CircleCheck,
  CircleOff,
  CircleSlash,
  LogOut,
  Power,
  PowerOff,
  TriangleAlert,
  Truck,
  Building2,
  Wrench,
  Zap,
  type LucideIcon,
} from "lucide-react";
import { useTranslations } from "next-intl";
import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Badge, type Tone } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Drawer } from "@/components/ui/drawer";
import { controlClass } from "@/components/ui/field";
import { Icon } from "@/components/ui/icon";
import { Modal } from "@/components/ui/modal";
import { ErrorState, ForbiddenState } from "@/components/ui/system-states";
import { toast } from "@/components/ui/toast";
import { hasPlatformPermission, usePlatformMe } from "@/features/platform/api";
import {
  MESSAGE_MAX,
  MINUTES_MAX,
  MINUTES_MIN,
  REASON_MAX,
  bannerAt,
  confirmWordOk,
  defaultNowText,
  durationParts,
  maintenancePeriod,
  toNewMaintenance,
  useEndMaintenance,
  useMaintenance,
  useMaintenanceNow,
  usePlanMaintenance,
  validateMaintenance,
  type MaintenanceForm,
  type MaintenanceList,
  type MaintenanceRow,
  type MaintenanceStatus,
} from "@/features/platform/maintenance";
import { PlatformPage } from "@/features/platform/platform-shell";
import { SettingsLayout, SettingsNote, SETTINGS_LABEL } from "@/features/platform/settings-nav";
import { ApiError } from "@/lib/api/client";
import { cn } from "@/lib/cn";
import { formatDate, formatTime } from "@/lib/format";

const STATUS_META: Record<MaintenanceStatus, { tone: Tone; icon: LucideIcon }> = {
  ACTIVE: { tone: "danger", icon: CircleAlert },
  PLANNED: { tone: "info", icon: CalendarClock },
  ENDED: { tone: "neutral", icon: CircleCheck },
  CANCELLED: { tone: "neutral", icon: CircleSlash },
};

function errorText(e: unknown, fallback: string): string {
  return e instanceof ApiError ? e.message : fallback;
}

/** SA6-5: «Sozlamalar → Texnik ishlar rejimi» (dizayn «Sozlamalar» F–I). Faqat Egasi (`settings.manage`). */
export function MaintenanceScreen() {
  const t = useTranslations("platform");
  const router = useRouter();
  const me = usePlatformMe();
  const unauthorized = me.error instanceof ApiError && me.error.isUnauthorized;
  const allowed = me.data ? hasPlatformPermission(me.data, "settings.manage") : false;
  const list = useMaintenance(allowed);
  const [panel, setPanel] = useState(false);
  const [now, setNow] = useState(false);

  useEffect(() => {
    if (unauthorized) router.replace("/admin/login");
  }, [unauthorized, router]);

  return (
    <PlatformPage login={me.data?.login} active="settings" title={t(SETTINGS_LABEL.maintenance)}>
      <SettingsLayout active="maintenance">
        <div className="flex flex-wrap items-center justify-between gap-[16px]">
          <div className="flex min-w-0 flex-col gap-[4px]">
            <h1 className="text-page-title">{t("mtTitle")}</h1>
            <p className="text-table text-text-secondary">{t("mtSub")}</p>
          </div>
          {allowed ? (
            <Button icon={CalendarPlus} onClick={() => setPanel(true)}>
              {t("mtPlan")}
            </Button>
          ) : null}
        </div>
        {me.isError && !unauthorized ? (
          <ErrorState error={me.error} onRetry={() => void me.refetch()} />
        ) : me.data && !allowed ? (
          <ForbiddenState />
        ) : list.isError ? (
          <section className="rounded-card border border-border bg-surface">
            <ErrorState title={t("mtLoadErrorTitle")} description={t("mtLoadErrorBody")} onRetry={() => void list.refetch()} />
          </section>
        ) : !list.data ? (
          <section className="h-[88px] animate-pulse rounded-card border border-border bg-surface" aria-busy />
        ) : (
          <>
            <StatusCard data={list.data} onNow={() => setNow(true)} />
            <MaintenanceTable data={list.data} rows={list.data.planned} title={t("mtPlanned")} empty={t("mtPlannedEmpty")} />
            {list.data.planned.length > 0 ? (
              <SettingsNote>
                {t("mtBannerNote", { n: list.data.companies, at: dateTime(bannerAt(list.data.planned[0].startsAt)) })}
              </SettingsNote>
            ) : null}
            {list.data.recent.length > 0 ? <MaintenanceTable data={list.data} rows={list.data.recent} title={t("mtRecent")} /> : null}
          </>
        )}
      </SettingsLayout>
      {panel && list.data ? <PlanPanel companies={list.data.companies} onClose={() => setPanel(false)} /> : null}
      {now && list.data ? <NowModal companies={list.data.companies} onClose={() => setNow(false)} /> : null}
    </PlatformPage>
  );
}

function dateTime(d: Date | string): string {
  const x = typeof d === "string" ? new Date(d) : d;
  return `${formatDate(x)}, ${formatTime(x)}`;
}

function Duration({ startsAt, endsAt }: { startsAt: string; endsAt: string }) {
  const t = useTranslations("platform");
  const { hours, minutes } = durationParts(startsAt, endsAt);
  return <>{t("mtDuration", { h: hours, m: minutes })}</>;
}

function StatusCard({ data, onNow }: { data: MaintenanceList; onNow: () => void }) {
  const t = useTranslations("platform");
  const end = useEndMaintenance();
  const [confirmOff, setConfirmOff] = useState(false);
  const active = data.active;
  if (active) {
    return (
      <section className="flex flex-wrap items-center gap-[16px] rounded-card border border-danger bg-danger-bg p-[16px]">
        <span className="flex size-[40px] shrink-0 items-center justify-center rounded-card bg-surface text-danger">
          <Icon icon={Wrench} size={20} />
        </span>
        <div className="flex min-w-0 flex-1 flex-col gap-[4px]">
          <span className="flex items-center gap-[8px] text-subtitle font-semibold text-danger">
            {t("mtCurrent")}
            <Badge tone="danger" icon={CircleAlert}>
              {t("mtOn")}
            </Badge>
          </span>
          <span className="text-body">
            {t(active.emergency ? "mtOnEmergency" : "mtOnPlanned")} ·{" "}
            <span className="font-mono tabular-nums">{formatTime(new Date(active.startsAt))}</span> {t("mtSince")} · {active.author} ·{" "}
            {t("mtUntil")} <span className="font-mono tabular-nums">{dateTime(active.endsAt)}</span> ·{" "}
            <span className="font-mono tabular-nums">{data.companies}</span> {t("mtCantEnter")}
          </span>
        </div>
        <Button variant="secondary" icon={Power} onClick={() => setConfirmOff(true)}>
          {t("mtTurnOff")}
        </Button>
        {confirmOff ? (
          <Modal
            open
            size="sm"
            title={t("mtTurnOffTitle")}
            onClose={() => setConfirmOff(false)}
            primaryAction={{
              label: t("mtTurnOff"),
              loading: end.isPending,
              onClick: () =>
                end.mutate(active.id, {
                  onSuccess: () => {
                    setConfirmOff(false);
                    toast({ tone: "success", title: t("mtTurnedOff") });
                  },
                  onError: (e) => {
                    setConfirmOff(false);
                    toast({ tone: "danger", title: errorText(e, t("mtActionError")) });
                  },
                }),
            }}
          >
            <p className="text-body">{t("mtTurnOffBody")}</p>
          </Modal>
        ) : null}
      </section>
    );
  }
  const next = data.planned[0];
  return (
    <section className="flex flex-wrap items-center gap-[16px] rounded-card border border-border bg-surface p-[16px]">
      <span className="flex size-[40px] shrink-0 items-center justify-center rounded-card bg-background text-text-secondary">
        <Icon icon={PowerOff} size={20} />
      </span>
      <div className="flex min-w-0 flex-1 flex-col gap-[4px]">
        <span className="flex items-center gap-[8px] text-subtitle font-semibold">
          {t("mtCurrent")}
          <Badge tone="neutral" icon={CircleOff}>
            {t("mtOff")}
          </Badge>
        </span>
        <span className="text-body text-text-secondary">
          {next ? (
            <>
              {t("mtNext")}: <span className="font-mono tabular-nums">{maintenancePeriod(next.startsAt, next.endsAt)}</span> ·{" "}
              <Duration startsAt={next.startsAt} endsAt={next.endsAt} />
            </>
          ) : (
            t("mtNoNext")
          )}
        </span>
      </div>
      {/* Dizayn: xavfli harakat — qizil matnli ikkilamchi tugma (asosiy tugma — «Rejalashtirish») */}
      <Button variant="secondary" icon={Zap} onClick={onNow} className="text-danger hover:text-danger">
        {t("mtNow")}
      </Button>
    </section>
  );
}

function MaintenanceTable({ data, rows, title, empty }: { data: MaintenanceList; rows: MaintenanceRow[]; title: string; empty?: string }) {
  const t = useTranslations("platform");
  const end = useEndMaintenance();
  const [cancel, setCancel] = useState<MaintenanceRow | null>(null);
  const heads = ["mtColWhen", "mtColDuration", "mtColReason", "mtColMessage", "mtColStatus"] as const;
  return (
    <section className="flex flex-col gap-[8px]">
      <h2 className="text-section-title">
        {title} · <span className="font-mono tabular-nums">{rows.length}</span>
      </h2>
      <div className="overflow-x-auto rounded-card border border-border bg-surface">
        {rows.length === 0 ? (
          <p className="px-[16px] py-[24px] text-center text-body text-text-secondary">{empty}</p>
        ) : (
          <table className="w-full min-w-[960px] table-fixed border-separate border-spacing-0 text-table">
            <colgroup>
              <col className="w-[232px]" />
              <col className="w-[112px]" />
              <col className="w-[200px]" />
              <col />
              <col className="w-[148px]" />
              <col className="w-[48px]" />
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
              {rows.map((row) => {
                const st = STATUS_META[row.status];
                return (
                  <tr key={row.id}>
                    <td className="h-[40px] border-b border-border px-[12px] font-mono whitespace-nowrap tabular-nums">
                      {maintenancePeriod(row.startsAt, row.endsAt)}
                    </td>
                    <td className="border-b border-border px-[12px] whitespace-nowrap">
                      <Duration startsAt={row.startsAt} endsAt={row.endsAt} />
                    </td>
                    <td className="truncate border-b border-border px-[12px]" title={row.reason ?? undefined}>
                      {row.reason ?? "—"}
                    </td>
                    <td className="truncate border-b border-border px-[12px] text-text-secondary" title={row.messageLatn}>
                      {row.messageLatn}
                    </td>
                    <td className="border-b border-border px-[12px]">
                      <Badge tone={st.tone} icon={st.icon}>
                        {t(`mtSt_${row.status}`)}
                      </Badge>
                    </td>
                    <td className="border-b border-border px-[4px]">
                      {row.status === "PLANNED" ? (
                        <Button
                          variant="icon"
                          icon={CalendarX}
                          aria-label={t("mtCancel")}
                          title={t("mtCancel")}
                          onClick={() => setCancel(row)}
                        />
                      ) : null}
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        )}
      </div>
      {cancel ? (
        <Modal
          open
          tone="danger"
          size="sm"
          title={t("mtCancelTitle")}
          onClose={() => setCancel(null)}
          primaryAction={{
            label: t("mtCancel"),
            loading: end.isPending,
            onClick: () =>
              end.mutate(cancel.id, {
                onSuccess: () => {
                  setCancel(null);
                  toast({ tone: "success", title: t("mtCancelled") });
                },
                onError: (e) => {
                  setCancel(null);
                  toast({ tone: "danger", title: errorText(e, t("mtActionError")) });
                },
              }),
          }}
        >
          <p className="text-body">
            <span className="font-mono tabular-nums">{maintenancePeriod(cancel.startsAt, cancel.endsAt)}</span> —{" "}
            {t("mtCancelBody", { n: data.companies })}
          </p>
        </Modal>
      ) : null}
    </section>
  );
}

function PlanPanel({ companies, onClose }: { companies: number; onClose: () => void }) {
  const t = useTranslations("platform");
  const plan = usePlanMaintenance();
  const [form, setForm] = useState<MaintenanceForm>({ startsAt: "", endsAt: "", messageLatn: "", messageRu: "", reason: "" });
  const [lang, setLang] = useState<"uz" | "ru">("uz");
  const [tried, setTried] = useState(false);
  const errors = validateMaintenance(form);
  const shown = tried ? errors : [];
  const set = <K extends keyof MaintenanceForm>(k: K, v: MaintenanceForm[K]) => setForm((f) => ({ ...f, [k]: v }));
  const body = toNewMaintenance(form);
  const valid = Boolean(body.startsAt && body.endsAt) && !errors.includes("period");

  const submit = () => {
    setTried(true);
    if (errors.length > 0) return;
    plan.mutate(body, {
      onSuccess: () => {
        toast({ tone: "success", title: t("mtPlanned_done") });
        onClose();
      },
      onError: (e) => toast({ tone: "danger", title: errorText(e, t("mtActionError")) }),
    });
  };

  return (
    <Drawer
      open
      onClose={onClose}
      size="lg"
      title={t("mtPlan")}
      actions={
        <>
          <Button variant="secondary" onClick={onClose}>
            {t("mtBack")}
          </Button>
          <Button icon={CalendarCheck} loading={plan.isPending} onClick={submit}>
            {t("mtPlanSubmit")}
          </Button>
        </>
      }
    >
      <div className="flex flex-col gap-[16px]">
        <div className="grid gap-[16px] sm:grid-cols-2">
          {(["startsAt", "endsAt"] as const).map((k) => (
            <label key={k} className="flex flex-col gap-[4px]">
              <span className="text-table font-medium text-text-secondary">{t(k === "startsAt" ? "mtStart" : "mtEnd")}</span>
              <input
                type="datetime-local"
                value={form[k]}
                onChange={(e) => set(k, e.target.value)}
                className={controlClass({ error: shown.includes(k) || shown.includes("period") })}
              />
            </label>
          ))}
        </div>
        <span className="text-caption text-text-secondary">
          {valid ? (
            <>
              {t("mtDurationLabel")}: <Duration startsAt={body.startsAt} endsAt={body.endsAt} />
            </>
          ) : (
            t("annTzHint")
          )}
        </span>
        {shown.includes("period") || shown.includes("startsAt") || shown.includes("endsAt") ? (
          <span className="text-table text-danger">{t("mtErrPeriod")}</span>
        ) : null}

        <div role="tablist" aria-label={t("mtMessage")} className="flex w-fit gap-[4px] rounded-control bg-background p-[2px]">
          {(["uz", "ru"] as const).map((l) => (
            <button
              key={l}
              type="button"
              role="tab"
              aria-selected={lang === l}
              onClick={() => setLang(l)}
              className={cn(
                "flex min-h-[32px] items-center gap-[4px] rounded-control px-[12px] text-table",
                lang === l ? "bg-surface font-semibold shadow-sm" : "text-text-secondary",
              )}
            >
              {t(l === "uz" ? "annLangUz" : "annLangRu")}
              <span className="text-text-secondary">{t(l === "uz" ? "annRequired" : "annOptional")}</span>
            </button>
          ))}
        </div>
        <label className="flex flex-col gap-[4px]">
          <span className="text-table font-medium text-text-secondary">{t("mtMessage")}</span>
          <textarea
            rows={3}
            maxLength={MESSAGE_MAX}
            value={lang === "uz" ? form.messageLatn : form.messageRu}
            placeholder={t("mtMessagePlaceholder")}
            onChange={(e) => set(lang === "uz" ? "messageLatn" : "messageRu", e.target.value)}
            className={cn(controlClass({ error: lang === "uz" && shown.includes("textRequired") }), "h-auto py-[8px]")}
          />
        </label>
        {shown.includes("textRequired") ? <span className="text-table text-danger">{t("mtErrText")}</span> : null}
        <label className="flex flex-col gap-[4px]">
          <span className="text-table font-medium text-text-secondary">{t("mtReason")}</span>
          <input
            maxLength={REASON_MAX}
            value={form.reason}
            onChange={(e) => set("reason", e.target.value)}
            className={controlClass({ error: false })}
          />
        </label>
        <div className="flex items-start gap-[8px] rounded-card border border-border bg-background p-[12px] text-table">
          <Icon icon={CircleCheck} className="mt-px shrink-0 text-primary" />
          <span>
            <span className="font-semibold">
              {t("mtAutoBanner")}
              {valid ? ` (${dateTime(bannerAt(body.startsAt))})` : ""}
            </span>
            <br />
            <span className="text-text-secondary">{t("mtAutoBannerHint")}</span>
          </span>
        </div>
        {valid ? (
          <Alert
            tone="warning"
            icon={TriangleAlert}
            title={t("mtPlanWarn", { n: companies, period: maintenancePeriod(body.startsAt, body.endsAt) })}
          />
        ) : null}
      </div>
    </Drawer>
  );
}

function NowModal({ companies, onClose }: { companies: number; onClose: () => void }) {
  const t = useTranslations("platform");
  const start = useMaintenanceNow();
  const [message, setMessage] = useState(() => defaultNowText(30));
  const [minutes, setMinutes] = useState("30");
  const [word, setWord] = useState("");
  const confirmWord = t("mtConfirmWord");
  const mins = Number(minutes);
  const minutesOk = Number.isInteger(mins) && mins >= MINUTES_MIN && mins <= MINUTES_MAX;
  const ok = confirmWordOk(word, confirmWord) && message.trim() !== "" && minutesOk;
  const cons: [LucideIcon, string][] = [
    [Building2, t("mtNowCons1", { n: companies })],
    [Truck, t("mtNowCons2")],
    [LogOut, t("mtNowCons3")],
  ];
  return (
    <Modal
      open
      tone="danger"
      size="md"
      title={t("mtNowTitle")}
      onClose={onClose}
      primaryAction={{
        label: t("mtNowSubmit"),
        disabled: !ok,
        loading: start.isPending,
        onClick: () =>
          start.mutate(
            { minutes: mins, messageLatn: message.trim(), confirm: word.trim() },
            {
              onSuccess: () => {
                toast({ tone: "success", title: t("mtNowDone") });
                onClose();
              },
              onError: (e) => toast({ tone: "danger", title: errorText(e, t("mtActionError")) }),
            },
          ),
      }}
    >
      <div className="flex flex-col gap-[12px]">
        <p className="text-table text-text-secondary">{t("mtNowSub")}</p>
        <ul className="flex flex-col gap-[8px] rounded-card bg-danger-bg p-[12px]">
          {cons.map(([icon, text]) => (
            <li key={text} className="flex items-center gap-[8px] text-body">
              <Icon icon={icon} className="shrink-0 text-danger" />
              {text}
            </li>
          ))}
        </ul>
        <label className="flex flex-col gap-[4px]">
          <span className="text-table font-medium text-text-secondary">{t("mtNowMessage")}</span>
          <textarea
            rows={3}
            maxLength={MESSAGE_MAX}
            value={message}
            onChange={(e) => setMessage(e.target.value)}
            className={cn(controlClass({ error: message.trim() === "" }), "h-auto py-[8px]")}
          />
        </label>
        <label className="flex flex-col gap-[4px]">
          <span className="text-table font-medium text-text-secondary">{t("mtNowMinutes")}</span>
          <input
            inputMode="numeric"
            value={minutes}
            onChange={(e) => {
              const next = e.target.value.replace(/\D/g, "");
              // Standart matn tahrirlanmagan boʻlsa — daqiqasi ham yangilanadi
              if (message === defaultNowText(Number(minutes))) setMessage(defaultNowText(Number(next)));
              setMinutes(next);
            }}
            className={cn(controlClass({ error: !minutesOk }), "w-[120px] font-mono tabular-nums")}
          />
          {!minutesOk ? <span className="text-table text-danger">{t("mtErrMinutes", { min: MINUTES_MIN, max: MINUTES_MAX })}</span> : null}
        </label>
        <label className="flex flex-col gap-[4px]">
          <span className="text-table font-medium text-text-secondary">{t("mtConfirmLabel", { word: confirmWord })}</span>
          <input value={word} autoComplete="off" onChange={(e) => setWord(e.target.value)} className={controlClass({ error: false })} />
        </label>
      </div>
    </Modal>
  );
}
