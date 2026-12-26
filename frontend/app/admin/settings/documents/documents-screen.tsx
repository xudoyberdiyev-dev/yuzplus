"use client";

import { Archive, CalendarClock, CircleCheck, FilePlus, FileText, Info, Megaphone, Users, type LucideIcon } from "lucide-react";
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
  BODY_MAX,
  LEGAL_KINDS,
  SUMMARY_MAX,
  acceptedPct,
  isoDate,
  toNewLegal,
  useLegal,
  useLegalNotAccepted,
  usePublishLegal,
  validateLegal,
  type LegalDocKind,
  type LegalField,
  type LegalForm,
  type LegalKind,
  type LegalOverview,
  type LegalStatus,
  type LegalVersion,
} from "@/features/platform/legal";
import { PlatformPage } from "@/features/platform/platform-shell";
import { SettingsLayout } from "@/features/platform/settings-nav";
import { ApiError } from "@/lib/api/client";
import { cn } from "@/lib/cn";
import { formatDate } from "@/lib/format";

const STATUS_META: Record<LegalStatus, { tone: Tone; icon: LucideIcon }> = {
  CURRENT: { tone: "success", icon: CircleCheck },
  PLANNED: { tone: "info", icon: CalendarClock },
  ARCHIVED: { tone: "neutral", icon: Archive },
};

function errorText(e: unknown, fallback: string): string {
  return e instanceof ApiError ? e.message : fallback;
}

/** SA6-6: «Sozlamalar → Hujjatlar versiyalari» (dizayn «Sozlamalar 12b» F–I). Faqat Egasi (`settings.manage`). */
export function DocumentsScreen() {
  const t = useTranslations("platform");
  const router = useRouter();
  const me = usePlatformMe();
  const unauthorized = me.error instanceof ApiError && me.error.isUnauthorized;
  const allowed = me.data ? hasPlatformPermission(me.data, "settings.manage") : false;
  const legal = useLegal(allowed);
  const [kind, setKind] = useState<LegalDocKind>("OFFER");
  const [publish, setPublish] = useState(false);
  const [notAccepted, setNotAccepted] = useState<LegalVersion | null>(null);

  useEffect(() => {
    if (unauthorized) router.replace("/admin/login");
  }, [unauthorized, router]);

  const current = legal.data?.kinds.find((k) => k.kind === kind);

  return (
    <PlatformPage login={me.data?.login} active="settings">
      <SettingsLayout active="documents">
        <div className="flex flex-wrap items-center justify-between gap-[16px]">
          <div className="flex min-w-0 flex-col gap-[4px]">
            <h1 className="text-page-title">{t("lgTitle")}</h1>
            <p className="text-table text-text-secondary">{t("lgSub", { n: 30 })}</p>
          </div>
          {allowed && legal.data ? (
            <Button icon={FilePlus} onClick={() => setPublish(true)}>
              {t("lgPublish")}
            </Button>
          ) : null}
        </div>
        {me.isError && !unauthorized ? (
          <ErrorState error={me.error} onRetry={() => void me.refetch()} />
        ) : me.data && !allowed ? (
          <ForbiddenState />
        ) : legal.isError ? (
          <section className="rounded-card border border-border bg-surface">
            <ErrorState title={t("lgLoadErrorTitle")} description={t("lgLoadErrorBody")} onRetry={() => void legal.refetch()} />
          </section>
        ) : !legal.data || !current ? (
          <section className="h-[160px] animate-pulse rounded-card border border-border bg-surface" aria-busy />
        ) : (
          <>
            <KindTabs data={legal.data} kind={kind} onSelect={setKind} />
            <VersionsTable data={legal.data} item={current} onNotAccepted={setNotAccepted} />
            <Alert tone="info" icon={Info} title={t("lgRule")} />
          </>
        )}
      </SettingsLayout>
      {publish && legal.data ? <PublishPanel data={legal.data} kind={kind} onClose={() => setPublish(false)} /> : null}
      {notAccepted ? <NotAcceptedPanel version={notAccepted} onClose={() => setNotAccepted(null)} /> : null}
    </PlatformPage>
  );
}

function KindTabs({ data, kind, onSelect }: { data: LegalOverview; kind: LegalDocKind; onSelect: (k: LegalDocKind) => void }) {
  const t = useTranslations("platform");
  return (
    <div role="tablist" aria-label={t("lgTitle")} className="grid gap-[12px] md:grid-cols-3">
      {data.kinds.map((k) => (
        <button
          key={k.kind}
          type="button"
          role="tab"
          aria-selected={k.kind === kind}
          onClick={() => onSelect(k.kind)}
          className={cn(
            "flex flex-col gap-[4px] rounded-card border px-[16px] py-[12px] text-left",
            k.kind === kind ? "border-primary bg-primary-soft" : "border-border bg-surface hover:bg-table-header",
          )}
        >
          <span className="flex items-center gap-[8px] text-body font-semibold">
            <Icon icon={FileText} size={16} className="text-text-secondary" />
            {t(`lgKind_${k.kind}`)}
          </span>
          <span className="text-table text-text-secondary">
            {k.current ? (
              <>
                {t("lgCurrent")} <span className="font-mono text-text-primary">{k.current}</span> ·{" "}
                <span className="font-mono text-text-primary tabular-nums">
                  {k.acceptedCurrent} / {data.companies}
                </span>{" "}
                {t("lgAccepted")}
              </>
            ) : (
              t("lgNoCurrent")
            )}
          </span>
        </button>
      ))}
    </div>
  );
}

function VersionsTable({ data, item, onNotAccepted }: { data: LegalOverview; item: LegalKind; onNotAccepted: (v: LegalVersion) => void }) {
  const t = useTranslations("platform");
  const heads = ["lgColVersion", "lgColStatus", "lgColEffective", "lgColPublished", "lgColAccepted", "lgColChanges"] as const;
  return (
    <section className="overflow-x-auto rounded-card border border-border bg-surface">
      {item.versions.length === 0 ? (
        <div className="flex flex-col items-center gap-[8px] px-[16px] py-[32px] text-center">
          <Icon icon={FileText} size={24} className="text-text-secondary" />
          <p className="text-body font-semibold">{t("lgEmptyTitle")}</p>
          <p className="max-w-[520px] text-table text-text-secondary">{t("lgEmptyBody")}</p>
        </div>
      ) : (
        <table className="w-full min-w-[960px] table-fixed border-separate border-spacing-0 text-table">
          <colgroup>
            <col className="w-[96px]" />
            <col className="w-[168px]" />
            <col className="w-[128px]" />
            <col className="w-[128px]" />
            <col className="w-[200px]" />
            <col />
            <col className="w-[56px]" />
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
            {item.versions.map((v) => {
              const st = STATUS_META[v.status];
              const archived = v.status === "ARCHIVED";
              return (
                <tr key={v.id}>
                  <td className="h-[40px] border-b border-border px-[12px] font-mono font-semibold">{v.version}</td>
                  <td className="border-b border-border px-[12px]">
                    <Badge tone={st.tone} icon={st.icon}>
                      {t(`lgSt_${v.status}`)}
                    </Badge>
                  </td>
                  <td className="border-b border-border px-[12px] font-mono tabular-nums">{isoDate(v.effectiveOn)}</td>
                  <td className="border-b border-border px-[12px] font-mono tabular-nums">{formatDate(new Date(v.publishedAt))}</td>
                  <td
                    className={cn(
                      "border-b border-border px-[12px] font-mono tabular-nums",
                      !archived && v.accepted < data.companies ? "text-warning" : undefined,
                    )}
                  >
                    {archived ? "—" : `${v.accepted} / ${data.companies} · ${acceptedPct(v.accepted, data.companies)}%`}
                  </td>
                  <td className="truncate border-b border-border px-[12px] text-text-secondary" title={v.summaryLatn}>
                    {v.summaryLatn.split("\n")[0]}
                  </td>
                  <td className="border-b border-border px-[4px]">
                    {!archived && v.accepted < data.companies ? (
                      <Button variant="icon" size="sm" icon={Users} aria-label={t("lgNotAccepted")} onClick={() => onNotAccepted(v)} />
                    ) : null}
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      )}
    </section>
  );
}

function NotAcceptedPanel({ version, onClose }: { version: LegalVersion; onClose: () => void }) {
  const t = useTranslations("platform");
  const list = useLegalNotAccepted(version.id);
  return (
    <Drawer
      open
      onClose={onClose}
      title={`${t("lgNotAccepted")} · ${list.data?.length ?? "…"}`}
      subtitle={`${t(`lgKind_${version.kind}`)} ${version.version} · ${t("lgFrom", { date: isoDate(version.effectiveOn) })}`}
      actions={
        <Button variant="secondary" onClick={onClose}>
          {t("mtBack")}
        </Button>
      }
    >
      <div className="flex flex-col gap-[12px]">
        <p className="text-table text-text-secondary">{t("lgNotAcceptedNote")}</p>
        {list.isError ? (
          <ErrorState onRetry={() => void list.refetch()} />
        ) : !list.data ? (
          <div className="h-[120px] animate-pulse rounded-card bg-background" aria-busy />
        ) : list.data.length === 0 ? (
          <p className="py-[16px] text-center text-body text-text-secondary">{t("lgAllAccepted")}</p>
        ) : (
          <ul className="flex flex-col divide-y divide-border rounded-card border border-border">
            {list.data.map((c) => (
              <li key={c.companyId} className="flex items-center justify-between gap-[8px] px-[12px] py-[8px]">
                <span className="truncate text-body font-medium">{c.name}</span>
                <span className="text-caption text-text-secondary">{c.status === "TRIAL" ? t("lgTrial") : t("lgActive")}</span>
              </li>
            ))}
          </ul>
        )}
      </div>
    </Drawer>
  );
}

function PublishPanel({ data, kind: initial, onClose }: { data: LegalOverview; kind: LegalDocKind; onClose: () => void }) {
  const t = useTranslations("platform");
  const publish = usePublishLegal();
  const [kind, setKind] = useState<LegalDocKind>(initial);
  const [form, setForm] = useState<LegalForm>({
    version: "",
    effectiveOn: data.earliestEffective,
    summary: "",
    summaryRu: "",
    body: "",
    bodyRu: "",
  });
  const [lang, setLang] = useState<"uz" | "ru">("uz");
  const [tried, setTried] = useState(false);
  const [confirm, setConfirm] = useState(false);
  const errors = validateLegal(form, data.earliestEffective);
  const shown: LegalField[] = tried ? errors : form.effectiveOn && form.effectiveOn < data.earliestEffective ? ["effectiveOn"] : [];
  const set = (k: keyof LegalForm, v: string) => setForm((f) => ({ ...f, [k]: v }));

  const submit = () => {
    publish.mutate(toNewLegal(kind, form), {
      onSuccess: () => {
        toast({ tone: "success", title: t("lgPublished") });
        onClose();
      },
      onError: (e) => {
        setConfirm(false);
        toast({ tone: "danger", title: errorText(e, t("mtActionError")) });
      },
    });
  };

  const label = (k: string) => <span className="text-table font-medium text-text-secondary">{k}</span>;

  return (
    <>
      <Drawer
        open
        onClose={onClose}
        size="lg"
        title={t("lgPublish")}
        actions={
          <>
            <Button variant="secondary" onClick={onClose}>
              {t("mtBack")}
            </Button>
            <Button
              icon={Megaphone}
              onClick={() => {
                setTried(true);
                if (errors.length === 0) setConfirm(true);
              }}
            >
              {t("lgPublishSubmit")}
            </Button>
          </>
        }
      >
        <div className="flex flex-col gap-[16px]">
          <label className="flex flex-col gap-[4px]">
            {label(t("lgKindLabel"))}
            <select value={kind} onChange={(e) => setKind(e.target.value as LegalDocKind)} className={controlClass({})}>
              {LEGAL_KINDS.map((k) => (
                <option key={k} value={k}>
                  {t(`lgKind_${k}`)}
                </option>
              ))}
            </select>
          </label>
          <div className="grid gap-[16px] sm:grid-cols-2">
            <label className="flex flex-col gap-[4px]">
              {label(t("lgVersion"))}
              <input
                value={form.version}
                onChange={(e) => set("version", e.target.value)}
                inputMode="decimal"
                placeholder="2.2"
                maxLength={20}
                className={cn(controlClass({ error: shown.includes("version") }), "font-mono")}
              />
              {shown.includes("version") ? <span className="text-table text-danger">{t("lgErrVersion")}</span> : null}
            </label>
            <label className="flex flex-col gap-[4px]">
              {label(t("lgEffective"))}
              <input
                type="date"
                value={form.effectiveOn}
                min={data.earliestEffective}
                onChange={(e) => set("effectiveOn", e.target.value)}
                className={controlClass({ error: shown.includes("effectiveOn") })}
              />
            </label>
          </div>
          {shown.includes("effectiveOn") ? (
            <Alert tone="danger" title={t("lgErrEarly", { date: isoDate(data.earliestEffective), n: 30 })} />
          ) : (
            <span className="text-caption text-text-secondary">{t("lgEarliest", { date: isoDate(data.earliestEffective) })}</span>
          )}

          <div role="tablist" aria-label={t("lgChanges")} className="flex w-fit gap-[4px] rounded-control bg-background p-[2px]">
            {(["uz", "ru"] as const).map((l) => (
              <button
                key={l}
                type="button"
                role="tab"
                aria-selected={lang === l}
                onClick={() => setLang(l)}
                className={cn(
                  "flex min-h-[32px] items-center rounded-control px-[12px] text-table",
                  lang === l ? "bg-surface font-semibold shadow-sm" : "text-text-secondary",
                )}
              >
                {t(l === "uz" ? "lgLangUz" : "lgLangRu")}
              </button>
            ))}
          </div>
          <label className="flex flex-col gap-[4px]">
            {label(t("lgChanges"))}
            <textarea
              rows={4}
              maxLength={SUMMARY_MAX}
              value={lang === "uz" ? form.summary : form.summaryRu}
              onChange={(e) => set(lang === "uz" ? "summary" : "summaryRu", e.target.value)}
              placeholder={t("lgChangesHint")}
              className={controlClass({ error: lang === "uz" && shown.includes("summary") })}
            />
          </label>
          <label className="flex flex-col gap-[4px]">
            {label(t("lgBody"))}
            <textarea
              rows={10}
              maxLength={BODY_MAX}
              value={lang === "uz" ? form.body : form.bodyRu}
              onChange={(e) => set(lang === "uz" ? "body" : "bodyRu", e.target.value)}
              className={controlClass({ error: lang === "uz" && shown.includes("body") })}
            />
          </label>
          {shown.includes("summary") || shown.includes("body") ? <span className="text-table text-danger">{t("lgErrText")}</span> : null}
          <span className="text-caption text-text-secondary">{t("lgCompaniesNote", { n: data.companies })}</span>
        </div>
      </Drawer>
      {confirm ? (
        <Modal
          open
          onClose={() => setConfirm(false)}
          size="sm"
          title={t("lgConfirmTitle", { doc: t(`lgKind_${kind}`), v: form.version.trim() })}
          primaryAction={{ label: t("lgPublishSubmit"), onClick: submit, loading: publish.isPending }}
          secondaryAction={{ label: t("mtBack"), onClick: () => setConfirm(false) }}
        >
          <ul className="flex list-disc flex-col gap-[4px] pl-[20px] text-body">
            <li>
              {t("lgConfirmEffective")} <span className="font-mono">{isoDate(form.effectiveOn)}</span>
            </li>
            <li>{t("lgConfirmBlock", { date: isoDate(form.effectiveOn) })}</li>
            <li>{t("lgConfirmImmutable")}</li>
          </ul>
        </Modal>
      ) : null}
    </>
  );
}
