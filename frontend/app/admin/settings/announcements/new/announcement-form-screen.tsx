"use client";

import {
  ArrowLeft,
  Building2,
  CalendarClock,
  Check,
  CircleAlert,
  Info,
  MessageSquare,
  PanelTop,
  Save,
  Send,
  Smartphone,
  TriangleAlert,
  X,
  type LucideIcon,
} from "lucide-react";
import { useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useMemo, useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { controlClass } from "@/components/ui/field";
import { Icon } from "@/components/ui/icon";
import { Checkbox } from "@/components/ui/selection-controls";
import { ErrorState, ForbiddenState, Skeleton } from "@/components/ui/system-states";
import { toast } from "@/components/ui/toast";
import {
  ANNOUNCEMENT_TONES,
  BODY_MAX,
  TITLE_MAX,
  isoToTashkentLocal,
  toNewAnnouncement,
  useAnnouncements,
  useCreateAnnouncement,
  validateAnnouncement,
  type AnnouncementForm,
  type AnnouncementFormError,
  type AnnouncementTone,
} from "@/features/platform/announcements";
import { hasPlatformPermission, useCompanies, usePlatformMe } from "@/features/platform/api";
import { PlatformPage } from "@/features/platform/platform-shell";
import { SettingsLayout } from "@/features/platform/settings-nav";
import { ApiError } from "@/lib/api/client";
import { cn } from "@/lib/cn";

export const TONE_ICONS: Record<AnnouncementTone, LucideIcon> = { INFO: Info, WARNING: TriangleAlert, DANGER: CircleAlert };
export const TONE_BANNER: Record<AnnouncementTone, string> = {
  INFO: "bg-info-bg text-info",
  WARNING: "bg-warning-bg text-warning",
  DANGER: "bg-danger-bg text-danger",
};

const WORKING = new Set(["ACTIVE", "TRIAL"]);

function initialForm(): AnnouncementForm {
  const end = new Date(Date.now() + 7 * 24 * 3600_000);
  end.setUTCMinutes(0, 0, 0);
  return {
    tone: "INFO",
    dismissible: true,
    audience: "ALL",
    companyIds: [],
    titleLatn: "",
    bodyLatn: "",
    titleRu: "",
    bodyRu: "",
    startNow: true,
    startsAt: "",
    endsAt: isoToTashkentLocal(end.toISOString()),
  };
}

/** SA6-4: «Yangi eʼlon» (dizayn «Sozlamalar» B, C, D). Kanal — faqat ERP banneri; qolganlari keyingi qismlarda. */
export function AnnouncementFormScreen() {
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
    <PlatformPage login={me.data?.login} active="settings">
      <SettingsLayout active="announcements">
        <div className="flex flex-col gap-[4px]">
          <Link
            href="/admin/settings/announcements"
            className="inline-flex w-fit items-center gap-[4px] text-table font-semibold text-link"
          >
            <Icon icon={ArrowLeft} />
            {t("annTitle")}
          </Link>
          <h1 className="text-page-title">{t("annNew")}</h1>
        </div>
        {me.isError && !unauthorized ? (
          <ErrorState error={me.error} onRetry={() => void me.refetch()} />
        ) : me.data && !allowed ? (
          <ForbiddenState />
        ) : !me.data ? (
          <Skeleton className="h-[480px] w-full" />
        ) : (
          <FormBody counts={list.data ? { all: list.data.recipients, active: list.data.active, trial: list.data.trial } : null} />
        )}
      </SettingsLayout>
    </PlatformPage>
  );
}

function FormBody({ counts }: { counts: { all: number; active: number; trial: number } | null }) {
  const t = useTranslations("platform");
  const router = useRouter();
  const create = useCreateAnnouncement();
  const companies = useCompanies(true);
  const [form, setForm] = useState<AnnouncementForm>(initialForm);
  const [lang, setLang] = useState<"uz" | "ru">("uz");
  const [query, setQuery] = useState("");
  const [shown, setShown] = useState<AnnouncementFormError[]>([]);
  const set = <K extends keyof AnnouncementForm>(k: K, v: AnnouncementForm[K]) => setForm((f) => ({ ...f, [k]: v }));

  const working = useMemo(() => (companies.data?.companies ?? []).filter((c) => WORKING.has(c.status)), [companies.data]);
  const names = useMemo(() => new Map(working.map((c) => [c.id, c.name])), [working]);
  const options = useMemo(() => {
    const q = query.trim().toLowerCase();
    if (!q) return [];
    return working.filter((c) => !form.companyIds.includes(c.id) && c.name.toLowerCase().includes(q)).slice(0, 8);
  }, [working, query, form.companyIds]);

  const recipients = form.audience === "ALL" ? counts?.all : form.companyIds.length;
  const title = lang === "ru" && form.titleRu.trim() ? form.titleRu : form.titleLatn;
  const body = lang === "ru" && form.bodyRu.trim() ? form.bodyRu : form.bodyLatn;

  const submit = (draft: boolean) => {
    const errors = validateAnnouncement(form);
    setShown(errors);
    if (errors.length > 0) return;
    create.mutate(toNewAnnouncement(form, draft), {
      onSuccess: () => {
        toast({ tone: "success", title: t(draft ? "annSavedDraft" : form.startNow ? "annSent" : "annPlanned") });
        router.push("/admin/settings/announcements");
      },
    });
  };

  const err = (k: AnnouncementFormError) => (shown.includes(k) ? t(`annErr_${k}`) : undefined);
  const channels: [
    "annChBannerFull" | "annChLogin" | "annChTelegram" | "annChSms",
    LucideIcon,
    "annChLater" | "annChSmsOff" | null,
    boolean,
  ][] = [
    ["annChBannerFull", PanelTop, null, true],
    ["annChLogin", MessageSquare, "annChLater", false],
    ["annChTelegram", Send, "annChLater", false],
    ["annChSms", Smartphone, "annChSmsOff", false],
  ];

  return (
    <>
      {create.error ? <Alert tone="danger" title={create.error instanceof ApiError ? create.error.message : t("annActionError")} /> : null}
      <div className="grid items-start gap-[24px] lg:grid-cols-[minmax(0,1fr)_400px]">
        <div className="flex min-w-0 flex-col gap-[16px]">
          <section className="flex flex-col gap-[12px] rounded-card border border-border bg-surface p-[16px]">
            <h2 className="text-subtitle">{t("annChannels")}</h2>
            <div className="grid gap-[8px] sm:grid-cols-2">
              {channels.map(([key, icon, note, on]) => (
                <div
                  key={key}
                  aria-disabled={!on}
                  className={cn(
                    "flex items-start gap-[8px] rounded-control border px-[12px] py-[8px] text-body",
                    on ? "border-primary bg-primary-soft" : "border-border bg-surface text-text-secondary",
                  )}
                >
                  <span
                    className={cn(
                      "mt-[2px] flex size-[16px] flex-none items-center justify-center rounded-sm",
                      on ? "bg-primary-button text-white" : "border border-text-disabled bg-surface",
                    )}
                  >
                    {on ? <Icon icon={Check} size={14} /> : null}
                  </span>
                  <span className="flex flex-col gap-[2px]">
                    <span className="flex items-center gap-[4px]">
                      <Icon icon={icon} className="text-text-secondary" />
                      {t(key)}
                    </span>
                    {note ? <span className="text-caption text-text-secondary">{t(note)}</span> : null}
                  </span>
                </div>
              ))}
            </div>
            <div className="flex flex-wrap items-center gap-[16px]">
              <span className="text-table font-semibold">{t("annTone")}</span>
              <div role="radiogroup" aria-label={t("annTone")} className="flex gap-[4px] rounded-control bg-background p-[2px]">
                {ANNOUNCEMENT_TONES.map((tone) => (
                  <button
                    key={tone}
                    type="button"
                    role="radio"
                    aria-checked={form.tone === tone}
                    onClick={() => set("tone", tone)}
                    className={cn(
                      "flex h-[32px] items-center gap-[4px] rounded-control px-[12px] text-table",
                      form.tone === tone ? "bg-surface font-semibold shadow-[0_0_0_1px_var(--color-border)]" : "text-text-secondary",
                    )}
                  >
                    <Icon icon={TONE_ICONS[tone]} className={TONE_BANNER[tone].split(" ")[1]} />
                    {t(`annTone_${tone}`)}
                  </button>
                ))}
              </div>
              <Checkbox label={t("annDismissible")} checked={form.dismissible} onChange={(v) => set("dismissible", v)} />
            </div>
          </section>

          <section className="flex flex-col gap-[12px] rounded-card border border-border bg-surface p-[16px]">
            <h2 className="text-subtitle">{t("annWho")}</h2>
            <div role="radiogroup" aria-label={t("annWho")} className="flex flex-wrap gap-[8px]">
              {(
                [
                  ["ALL", "annWhoAll", true],
                  ["INDUSTRY", "annWhoIndustry", false],
                  ["TARIFF", "annWhoTariff", false],
                  ["SELECTED", "annWhoSelected", true],
                ] as const
              ).map(([key, label, enabled]) => {
                const on = form.audience === key;
                return (
                  <button
                    key={key}
                    type="button"
                    role="radio"
                    aria-checked={on}
                    disabled={!enabled}
                    title={enabled ? undefined : t("annChLater")}
                    onClick={() => (key === "ALL" || key === "SELECTED") && set("audience", key)}
                    className={cn(
                      "flex h-[32px] items-center gap-[8px] rounded-control px-[12px] text-table disabled:cursor-not-allowed disabled:text-text-disabled",
                      on
                        ? "bg-primary-soft font-semibold text-primary shadow-[inset_0_0_0_1px_var(--color-primary)]"
                        : "shadow-[inset_0_0_0_1px_var(--color-border)]",
                    )}
                  >
                    <span
                      className={cn(
                        "size-[12px] rounded-full bg-surface",
                        on ? "border-[4px] border-primary-button" : "border border-text-disabled",
                      )}
                    />
                    {t(label)}
                  </button>
                );
              })}
            </div>
            {form.audience === "SELECTED" ? (
              <div className="relative flex flex-col gap-[8px]">
                <div
                  className={cn(
                    controlClass({ error: shown.includes("companies") }),
                    "flex h-auto min-h-[36px] flex-wrap items-center gap-[4px] px-[8px] py-[4px]",
                  )}
                >
                  {form.companyIds.map((id) => (
                    <span key={id} className="flex items-center gap-[4px] rounded-control bg-background px-[8px] py-[2px] text-table">
                      {names.get(id) ?? `#${id}`}
                      <button
                        type="button"
                        aria-label={t("annRemoveCompany", { name: names.get(id) ?? `#${id}` })}
                        className="flex text-text-secondary"
                        onClick={() =>
                          set(
                            "companyIds",
                            form.companyIds.filter((x) => x !== id),
                          )
                        }
                      >
                        <Icon icon={X} />
                      </button>
                    </span>
                  ))}
                  <input
                    value={query}
                    onChange={(e) => setQuery(e.target.value)}
                    placeholder={t("annCompanySearch")}
                    aria-label={t("annCompanySearch")}
                    className="min-w-[160px] flex-1 bg-transparent text-body outline-none"
                  />
                </div>
                {companies.isPending ? (
                  <div aria-busy="true" aria-label={t("annCompaniesLoading")} className="flex flex-col gap-[8px] py-[4px]">
                    <Skeleton className="h-[16px] w-3/5" />
                    <Skeleton className="h-[16px] w-2/5" />
                  </div>
                ) : companies.isError ? (
                  <ErrorState
                    error={companies.error}
                    title={t("annCompaniesErrorTitle")}
                    description={t("annCompaniesErrorBody")}
                    onRetry={() => void companies.refetch()}
                  />
                ) : options.length > 0 ? (
                  <div role="listbox" className="flex flex-col rounded-control border border-border bg-surface py-[4px] shadow-sm">
                    {options.map((c) => (
                      <button
                        key={c.id}
                        type="button"
                        role="option"
                        aria-selected={false}
                        className="flex h-[36px] items-center justify-between px-[12px] text-left text-body hover:bg-background"
                        onClick={() => {
                          set("companyIds", [...form.companyIds, c.id]);
                          setQuery("");
                        }}
                      >
                        <span className="truncate">{c.name}</span>
                        <span className="text-caption text-text-secondary">{t(c.status === "TRIAL" ? "annCoTrial" : "annCoActive")}</span>
                      </button>
                    ))}
                  </div>
                ) : null}
                {err("companies") ? <span className="text-table text-danger">{err("companies")}</span> : null}
              </div>
            ) : null}
            <span className="flex items-center gap-[8px] text-table text-text-secondary">
              <Icon icon={Building2} />
              <span>
                <span className="font-mono font-semibold text-text-primary tabular-nums">{recipients ?? "—"}</span> {t("annToN")}
                {form.audience === "ALL" && counts ? ` · ${t("annToNote", { active: counts.active, trial: counts.trial })}` : null}
              </span>
            </span>
          </section>

          <section className="flex flex-col gap-[12px] rounded-card border border-border bg-surface p-[16px]">
            <h2 className="text-subtitle">{t("annText")}</h2>
            <div role="tablist" className="flex gap-[16px] border-b border-border">
              {(["uz", "ru"] as const).map((l) => (
                <button
                  key={l}
                  type="button"
                  role="tab"
                  aria-selected={lang === l}
                  onClick={() => setLang(l)}
                  className={cn(
                    "-mb-px border-b-2 pb-[8px] text-body",
                    lang === l ? "border-primary font-semibold text-text-primary" : "border-transparent text-text-secondary",
                  )}
                >
                  {t(l === "uz" ? "annLangUz" : "annLangRu")}
                  <span className="text-text-secondary">{t(l === "uz" ? "annRequired" : "annOptional")}</span>
                </button>
              ))}
            </div>
            <label className="flex flex-col gap-[4px]">
              <span className="text-table font-medium text-text-secondary">{t("annFieldTitle")}</span>
              <input
                value={lang === "uz" ? form.titleLatn : form.titleRu}
                maxLength={TITLE_MAX}
                onChange={(e) => set(lang === "uz" ? "titleLatn" : "titleRu", e.target.value)}
                className={controlClass({ error: lang === "uz" ? shown.includes("textRequired") : shown.includes("ruPair") })}
              />
            </label>
            <label className="flex flex-col gap-[4px]">
              <span className="text-table font-medium text-text-secondary">{t("annFieldBody")}</span>
              <textarea
                value={lang === "uz" ? form.bodyLatn : form.bodyRu}
                maxLength={BODY_MAX}
                rows={4}
                onChange={(e) => set(lang === "uz" ? "bodyLatn" : "bodyRu", e.target.value)}
                className={cn(
                  controlClass({ error: lang === "uz" ? shown.includes("textRequired") : shown.includes("ruPair") }),
                  "h-auto py-[8px]",
                )}
              />
              <span className="self-end font-mono text-caption text-text-secondary tabular-nums">
                {(lang === "uz" ? form.bodyLatn : form.bodyRu).length} / {BODY_MAX}
              </span>
            </label>
            {err("textRequired") ? <span className="text-table text-danger">{err("textRequired")}</span> : null}
            {err("ruPair") ? <span className="text-table text-danger">{err("ruPair")}</span> : null}
          </section>

          <section className="flex flex-col gap-[12px] rounded-card border border-border bg-surface p-[16px]">
            <h2 className="text-subtitle">{t("annPeriod")}</h2>
            <div className="grid gap-[16px] sm:grid-cols-2">
              <div className="flex flex-col gap-[8px]">
                <span className="text-table font-medium text-text-secondary">{t("annStart")}</span>
                <div role="radiogroup" aria-label={t("annStart")} className="flex w-fit gap-[4px] rounded-control bg-background p-[2px]">
                  {([true, false] as const).map((now) => (
                    <button
                      key={String(now)}
                      type="button"
                      role="radio"
                      aria-checked={form.startNow === now}
                      onClick={() => set("startNow", now)}
                      className={cn(
                        "h-[32px] rounded-control px-[12px] text-table",
                        form.startNow === now ? "bg-surface font-semibold shadow-[0_0_0_1px_var(--color-border)]" : "text-text-secondary",
                      )}
                    >
                      {t(now ? "annStartNow" : "annStartAt")}
                    </button>
                  ))}
                </div>
                {!form.startNow ? (
                  <input
                    type="datetime-local"
                    aria-label={t("annStartAt")}
                    value={form.startsAt}
                    onChange={(e) => set("startsAt", e.target.value)}
                    className={controlClass({ error: shown.includes("startsAt") })}
                  />
                ) : null}
              </div>
              <label className="flex flex-col gap-[8px]">
                <span className="text-table font-medium text-text-secondary">{t("annEnd")}</span>
                <input
                  type="datetime-local"
                  value={form.endsAt}
                  onChange={(e) => set("endsAt", e.target.value)}
                  className={controlClass({ error: shown.includes("endsAt") || shown.includes("period") })}
                />
              </label>
            </div>
            <span className="text-caption text-text-secondary">{t("annTzHint")}</span>
            {(["startsAt", "endsAt", "period"] as const).map((k) =>
              err(k) ? (
                <span key={k} className="text-table text-danger">
                  {err(k)}
                </span>
              ) : null,
            )}
          </section>
        </div>

        <aside
          aria-label={t("annPreview")}
          className="flex flex-col gap-[12px] rounded-card border border-border bg-surface p-[16px] lg:sticky lg:top-[16px]"
        >
          <div className="flex items-center justify-between">
            <h2 className="text-subtitle">{t("annPreview")}</h2>
            <div className="flex gap-[4px] rounded-control bg-background p-[2px]">
              {(["uz", "ru"] as const).map((l) => (
                <button
                  key={l}
                  type="button"
                  aria-pressed={lang === l}
                  onClick={() => setLang(l)}
                  className={cn(
                    "h-[24px] rounded-sm px-[8px] font-mono text-caption",
                    lang === l ? "bg-surface font-semibold shadow-[0_0_0_1px_var(--color-border)]" : "text-text-secondary",
                  )}
                >
                  {l.toUpperCase()}
                </button>
              ))}
            </div>
          </div>
          <span className="text-caption font-semibold text-text-secondary">{t("annPreviewErp")}</span>
          <div className="overflow-hidden rounded-card border border-border">
            <div className={cn("flex items-start gap-[8px] px-[12px] py-[8px] text-caption", TONE_BANNER[form.tone].split(" ")[0])}>
              <Icon icon={TONE_ICONS[form.tone]} className={TONE_BANNER[form.tone].split(" ")[1]} />
              <span className="flex-1 text-pretty break-words whitespace-pre-line text-text-primary">
                <span className={cn("font-semibold", TONE_BANNER[form.tone].split(" ")[1])}>{title.trim() || t("annPreviewTitle")}.</span>{" "}
                {body.trim() || t("annPreviewBody")}
              </span>
              {form.dismissible ? <Icon icon={X} className="text-text-secondary" /> : null}
            </div>
            <div className="flex h-[40px] items-center gap-[8px] border-t border-border bg-surface px-[12px] text-caption">
              <span className="font-semibold">100+</span>
              <span className="text-text-secondary">· {t("annPreviewCompany")}</span>
              <span className="flex-1" />
              <span className="size-[24px] rounded-control bg-background" />
            </div>
            <div className="h-[64px] bg-background" />
          </div>
        </aside>
      </div>
      <div className="flex flex-wrap justify-end gap-[8px] border-t border-border pt-[16px]">
        <Button variant="secondary" icon={Save} loading={create.isPending} onClick={() => submit(true)}>
          {t("annSaveDraft")}
        </Button>
        <Button icon={form.startNow ? Send : CalendarClock} loading={create.isPending} onClick={() => submit(false)}>
          {t(form.startNow ? "annSend" : "annSchedule")}
        </Button>
      </div>
    </>
  );
}
