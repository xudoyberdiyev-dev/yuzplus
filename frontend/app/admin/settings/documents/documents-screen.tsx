"use client";

import {
  Archive,
  CalendarClock,
  CircleCheck,
  FileDown,
  FilePlus,
  FileText,
  Megaphone,
  Pencil,
  Save,
  Trash2,
  Users,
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
  BODY_MAX,
  LEGAL_KINDS,
  SUMMARY_MAX,
  acceptedPct,
  draftToForm,
  isoDate,
  platformLegalPdfUrl,
  toDraftInput,
  toNewLegal,
  useDeleteLegalDraft,
  useLegal,
  useLegalDraft,
  useLegalNotAccepted,
  usePublishLegal,
  usePublishLegalDraft,
  useSaveLegalDraft,
  validateLegal,
  type LegalDocKind,
  type LegalDraft,
  type LegalField,
  type LegalForm,
  type LegalKind,
  type LegalOverview,
  type LegalStatus,
  type LegalVersion,
} from "@/features/platform/legal";
import { PlatformPage } from "@/features/platform/platform-shell";
import { SettingsLayout, SettingsNote, SETTINGS_LABEL } from "@/features/platform/settings-nav";
import { ApiError } from "@/lib/api/client";
import { cn } from "@/lib/cn";
import { formatDate, formatDateTime, formatQuantity } from "@/lib/format";
import { openFile } from "@/lib/files";

const STATUS_META: Record<LegalStatus, { tone: Tone; icon: LucideIcon }> = {
  CURRENT: { tone: "success", icon: CircleCheck },
  PLANNED: { tone: "info", icon: CalendarClock },
  ARCHIVED: { tone: "neutral", icon: Archive },
};

function errorText(e: unknown, fallback: string): string {
  return e instanceof ApiError ? e.message : fallback;
}

const openPdf = (id: number, lang: "uz" | "ru" = "uz") => void openFile(platformLegalPdfUrl(id, lang));

/** Panel: yangi versiya (`draftId` yoʻq) yoki qoralamani tahrirlash. */
type PanelState = { kind: LegalDocKind; draftId: number | null };

/** SA6-6: «Sozlamalar → Hujjatlar versiyalari» (dizayn «Sozlamalar 12b» F–I). Faqat Egasi (`settings.manage`). */
export function DocumentsScreen() {
  const t = useTranslations("platform");
  const router = useRouter();
  const me = usePlatformMe();
  const unauthorized = me.error instanceof ApiError && me.error.isUnauthorized;
  const allowed = me.data ? hasPlatformPermission(me.data, "settings.manage") : false;
  const legal = useLegal(allowed);
  const [kind, setKind] = useState<LegalDocKind>("OFFER");
  const [panel, setPanel] = useState<PanelState | null>(null);
  const [notAccepted, setNotAccepted] = useState<LegalVersion | null>(null);
  const [removing, setRemoving] = useState<{ kind: LegalDocKind; draft: LegalDraft } | null>(null);

  useEffect(() => {
    if (unauthorized) router.replace("/admin/login");
  }, [unauthorized, router]);

  const current = legal.data?.kinds.find((k) => k.kind === kind);

  return (
    <PlatformPage login={me.data?.login} active="settings" title={t(SETTINGS_LABEL.documents)}>
      <SettingsLayout active="documents">
        <div className="flex flex-wrap items-center justify-between gap-[16px]">
          <div className="flex min-w-0 flex-col gap-[4px]">
            <h1 className="text-page-title">{t("lgTitle")}</h1>
            <p className="text-table text-text-secondary">{t("lgSub", { n: 30 })}</p>
          </div>
          {allowed && legal.data ? (
            <Button icon={FilePlus} onClick={() => setPanel({ kind, draftId: current?.draft?.id ?? null })}>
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
            <VersionsTable
              data={legal.data}
              item={current}
              onNotAccepted={setNotAccepted}
              onEditDraft={(d) => setPanel({ kind: current.kind, draftId: d.id })}
              onDeleteDraft={(d) => setRemoving({ kind: current.kind, draft: d })}
            />
            <SettingsNote>{t("lgRule")}</SettingsNote>
          </>
        )}
      </SettingsLayout>
      {panel && legal.data ? (
        <PublishPanel
          key={panel.draftId ?? `new-${panel.kind}`}
          data={legal.data}
          kind={panel.kind}
          draftId={panel.draftId}
          onClose={() => setPanel(null)}
        />
      ) : null}
      {notAccepted ? <NotAcceptedPanel version={notAccepted} onClose={() => setNotAccepted(null)} /> : null}
      {removing ? <DeleteDraftModal kind={removing.kind} draft={removing.draft} onClose={() => setRemoving(null)} /> : null}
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

/** Dizayn: «46 / 49» va ostida 4 px progress chizigʻi; hali hamma qabul qilmagan boʻlsa — son ogohlantirish rangida. */
function AcceptedCell({ accepted, companies }: { accepted: number; companies: number }) {
  const t = useTranslations("platform");
  const pct = acceptedPct(accepted, companies);
  return (
    <span className="flex flex-col gap-[4px]">
      <span className={cn("font-mono text-caption tabular-nums", accepted < companies ? "text-warning" : "text-text-primary")}>
        {formatQuantity(accepted)} / {formatQuantity(companies)}
      </span>
      <span
        role="progressbar"
        aria-label={t("lgColAccepted")}
        aria-valuemin={0}
        aria-valuemax={100}
        aria-valuenow={pct}
        aria-valuetext={`${formatQuantity(accepted)} / ${formatQuantity(companies)} · ${pct}%`}
        className="h-[4px] overflow-hidden rounded-full bg-border"
      >
        <span className="block h-full rounded-full bg-primary" style={{ width: `${pct}%` }} />
      </span>
    </span>
  );
}

function VersionsTable({
  data,
  item,
  onNotAccepted,
  onEditDraft,
  onDeleteDraft,
}: {
  data: LegalOverview;
  item: LegalKind;
  onNotAccepted: (v: LegalVersion) => void;
  onEditDraft: (d: LegalDraft) => void;
  onDeleteDraft: (d: LegalDraft) => void;
}) {
  const t = useTranslations("platform");
  const draft = item.draft ?? null;
  const heads = ["lgColVersion", "lgColStatus", "lgColEffective", "lgColPublished", "lgColAccepted", "lgColChanges"] as const;
  return (
    <section className="relative overflow-x-auto rounded-card border border-border bg-surface">
      {item.versions.length === 0 && !draft ? (
        <div className="flex flex-col items-center gap-[8px] px-[16px] py-[32px] text-center">
          <Icon icon={FileText} size={20} className="text-text-secondary" />
          <p className="text-body font-semibold">{t("lgEmptyTitle")}</p>
          <p className="max-w-[520px] text-table text-text-secondary">{t("lgEmptyBody")}</p>
        </div>
      ) : (
        <table className="w-full min-w-[880px] table-fixed border-separate border-spacing-0 text-table">
          <colgroup>
            <col className="w-[96px]" />
            <col className="w-[160px]" />
            <col className="w-[128px]" />
            <col className="w-[128px]" />
            <col className="w-[144px]" />
            <col />
            <col className="w-[88px]" />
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
            {draft ? (
              <tr data-testid="legal-draft-row">
                <td className="h-[40px] border-b border-border px-[12px] font-mono font-semibold">{draft.version ?? "—"}</td>
                <td className="border-b border-border px-[12px]">
                  <Badge tone="neutral" icon={Pencil}>
                    {t("lgSt_DRAFT")}
                  </Badge>
                </td>
                <td className="border-b border-border px-[12px] font-mono tabular-nums">
                  {draft.effectiveOn ? isoDate(draft.effectiveOn) : "—"}
                </td>
                <td className="border-b border-border px-[12px] text-text-secondary">—</td>
                <td className="border-b border-border px-[12px] text-text-secondary">—</td>
                <td className="truncate border-b border-border px-[12px] text-text-secondary" title={draft.summaryLatn ?? undefined}>
                  {draft.summaryLatn ? draft.summaryLatn.split("\n")[0] : t("lgDraftNote", { name: draft.author })}
                </td>
                <td className="border-b border-border px-[8px]">
                  <span className="flex items-center justify-end gap-[4px]">
                    <Button variant="icon" size="sm" icon={Pencil} aria-label={t("lgDraftEdit")} onClick={() => onEditDraft(draft)} />
                    <Button variant="icon" size="sm" icon={Trash2} aria-label={t("lgDraftDelete")} onClick={() => onDeleteDraft(draft)} />
                  </span>
                </td>
              </tr>
            ) : null}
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
                  <td className="border-b border-border px-[12px]">
                    {archived ? (
                      <span className="text-text-secondary">—</span>
                    ) : (
                      <AcceptedCell accepted={v.accepted} companies={data.companies} />
                    )}
                  </td>
                  <td className="truncate border-b border-border px-[12px] text-text-secondary" title={v.summaryLatn}>
                    {v.summaryLatn.split("\n")[0]}
                  </td>
                  <td className="border-b border-border px-[8px]">
                    <span className="flex items-center justify-end gap-[4px]">
                      <Button
                        variant="icon"
                        size="sm"
                        icon={FileDown}
                        aria-label={t("lgPdf", { v: v.version })}
                        onClick={() => openPdf(v.id)}
                      />
                      {!archived && v.accepted < data.companies ? (
                        <Button variant="icon" size="sm" icon={Users} aria-label={t("lgNotAccepted")} onClick={() => onNotAccepted(v)} />
                      ) : null}
                    </span>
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
              <li key={c.companyId} className="flex items-start justify-between gap-[8px] px-[12px] py-[8px]">
                <span className="flex min-w-0 flex-col gap-[2px]">
                  <span className="truncate text-body font-medium">{c.name}</span>
                  <span className="truncate text-table">{c.adminName ? t("lgAdmin", { name: c.adminName }) : t("lgNoAdmin")}</span>
                  <span className="text-caption text-text-secondary">
                    {c.adminLastLoginAt ? (
                      <>
                        {t("lgLastLogin")} <span className="font-mono tabular-nums">{formatDateTime(new Date(c.adminLastLoginAt))}</span>
                      </>
                    ) : (
                      t("lgNeverLoggedIn")
                    )}
                  </span>
                </span>
                <span className="text-caption text-text-secondary">{c.status === "TRIAL" ? t("lgTrial") : t("lgActive")}</span>
              </li>
            ))}
          </ul>
        )}
      </div>
    </Drawer>
  );
}

/** Qoralamani tahrirlash — avval matn yuklanadi (yuklanish / xato holatlari panel ichida). */
function PublishPanel({
  data,
  kind,
  draftId,
  onClose,
}: {
  data: LegalOverview;
  kind: LegalDocKind;
  draftId: number | null;
  onClose: () => void;
}) {
  const t = useTranslations("platform");
  const draft = useLegalDraft(draftId);
  if (draftId == null) return <PublishForm data={data} kind={kind} draftId={null} onClose={onClose} />;
  if (draft.data) {
    return (
      <PublishForm
        data={data}
        kind={draft.data.kind}
        draftId={draftId}
        rowVersion={draft.data.rowVersion}
        initial={draftToForm(draft.data, data.earliestEffective)}
        onClose={onClose}
      />
    );
  }
  return (
    <Drawer
      open
      onClose={onClose}
      size="lg"
      title={t("lgPublish")}
      actions={
        <Button variant="secondary" onClick={onClose}>
          {t("mtBack")}
        </Button>
      }
    >
      {draft.isError ? (
        <ErrorState title={t("lgDraftLoadError")} onRetry={() => void draft.refetch()} />
      ) : (
        <div className="h-[320px] animate-pulse rounded-card bg-background" aria-busy />
      )}
    </Drawer>
  );
}

function PublishForm({
  data,
  kind: initialKind,
  draftId,
  rowVersion,
  initial,
  onClose,
}: {
  data: LegalOverview;
  kind: LegalDocKind;
  draftId: number | null;
  rowVersion?: number;
  initial?: LegalForm;
  onClose: () => void;
}) {
  const t = useTranslations("platform");
  const publish = usePublishLegal();
  const saveDraft = useSaveLegalDraft();
  const publishDraft = usePublishLegalDraft();
  const [kind, setKind] = useState<LegalDocKind>(initialKind);
  const [form, setForm] = useState<LegalForm>(
    initial ?? { version: "", effectiveOn: data.earliestEffective, summary: "", summaryRu: "", body: "", bodyRu: "" },
  );
  const [lang, setLang] = useState<"uz" | "ru">("uz");
  const [tried, setTried] = useState(false);
  const [confirm, setConfirm] = useState(false);
  const errors = validateLegal(form, data.earliestEffective);
  const shown: LegalField[] = tried ? errors : form.effectiveOn && form.effectiveOn < data.earliestEffective ? ["effectiveOn"] : [];
  const set = (k: keyof LegalForm, v: string) => setForm((f) => ({ ...f, [k]: v }));

  const failed = (e: unknown) => {
    setConfirm(false);
    toast({ tone: "danger", title: errorText(e, t("mtActionError")) });
  };
  const published = () => {
    toast({ tone: "success", title: t("lgPublished") });
    onClose();
  };

  const submit = () => {
    if (draftId == null) {
      publish.mutate(toNewLegal(kind, form), { onSuccess: published, onError: failed });
      return;
    }
    // Qoralamadan: avval oxirgi tahrir saqlanadi (rowVersion +1), keyin aynan shu holat eʼlon qilinadi
    saveDraft.mutate(
      { id: draftId, body: toDraftInput(null, form, rowVersion) },
      {
        onSuccess: () =>
          publishDraft.mutate(
            { id: draftId, rowVersion: rowVersion == null ? undefined : rowVersion + 1 },
            { onSuccess: published, onError: failed },
          ),
        onError: failed,
      },
    );
  };

  const save = () => {
    saveDraft.mutate(
      { id: draftId, body: toDraftInput(draftId == null ? kind : null, form, rowVersion) },
      {
        onSuccess: () => {
          toast({ tone: "success", title: t("lgDraftSaved") });
          onClose();
        },
        onError: (e) => toast({ tone: "danger", title: errorText(e, t("mtActionError")) }),
      },
    );
  };

  const label = (k: string) => <span className="text-table font-medium text-text-secondary">{k}</span>;

  return (
    <>
      <Drawer
        open
        onClose={onClose}
        size="lg"
        title={t("lgPublish")}
        subtitle={draftId != null ? t("lgFromDraft", { doc: t(`lgKind_${kind}`), v: form.version.trim() || "—" }) : undefined}
        actions={
          <>
            <Button variant="tertiary" onClick={onClose}>
              {t("mtBack")}
            </Button>
            <Button variant="secondary" icon={Save} onClick={save} loading={saveDraft.isPending && !confirm}>
              {t("lgDraftSave")}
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
            <select
              value={kind}
              disabled={draftId != null}
              onChange={(e) => setKind(e.target.value as LegalDocKind)}
              className={controlClass({})}
            >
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
          <span className="text-caption text-text-secondary">{t("lgDraftHint")}</span>
        </div>
      </Drawer>
      {confirm ? (
        <Modal
          open
          onClose={() => setConfirm(false)}
          size="sm"
          title={t("lgConfirmTitle", { doc: t(`lgKind_${kind}`), v: form.version.trim() })}
          primaryAction={{
            label: t("lgPublishSubmit"),
            onClick: submit,
            loading: publish.isPending || saveDraft.isPending || publishDraft.isPending,
          }}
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

function DeleteDraftModal({ kind, draft, onClose }: { kind: LegalDocKind; draft: LegalDraft; onClose: () => void }) {
  const t = useTranslations("platform");
  const remove = useDeleteLegalDraft();
  return (
    <Modal
      open
      onClose={onClose}
      size="sm"
      tone="danger"
      title={t("lgDraftDeleteTitle", { doc: t(`lgKind_${kind}`), v: draft.version ?? "—" })}
      primaryAction={{
        label: t("lgDraftDeleteSubmit"),
        loading: remove.isPending,
        onClick: () =>
          remove.mutate(draft.id, {
            onSuccess: () => {
              toast({ tone: "success", title: t("lgDraftDeleted") });
              onClose();
            },
            onError: (e) => toast({ tone: "danger", title: errorText(e, t("mtActionError")) }),
          }),
      }}
      secondaryAction={{ label: t("mtBack"), onClick: onClose }}
    >
      <p className="text-body">{t("lgDraftDeleteBody")}</p>
    </Modal>
  );
}
