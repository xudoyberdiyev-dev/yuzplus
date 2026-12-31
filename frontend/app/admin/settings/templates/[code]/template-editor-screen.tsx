"use client";

import { ArrowLeft, CircleCheck, CircleMinus, Eye, RotateCcw, Send, TriangleAlert, X } from "lucide-react";
import { useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useMemo, useRef, useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Icon } from "@/components/ui/icon";
import { Modal } from "@/components/ui/modal";
import { Switch } from "@/components/ui/selection-controls";
import { ErrorState, ForbiddenState, Skeleton } from "@/components/ui/system-states";
import { Tabs } from "@/components/ui/tabs";
import { toast } from "@/components/ui/toast";
import { hasPlatformPermission, usePlatformMe } from "@/features/platform/api";
import {
  BUTTON_TEXT_MAX,
  SMS_MAX_PARTS,
  autoCyrl,
  buttonFinalUrl,
  draftErrors,
  draftOf,
  insertAt,
  missingPaymentLink,
  renderSample,
  smsParts,
  testResultMessage,
  updateOf,
  useMessageTemplate,
  useMessageTemplates,
  useResetMessageTemplate,
  useSaveMessageTemplate,
  useSendTestMessage,
  type Draft,
  type DraftError,
  type DraftField,
  type DraftText,
  type MessageChannel,
  type MessageChannelState,
  type MessageTemplateDetail,
  type TemplateCode,
  type TextLang,
} from "@/features/platform/messages";
import { PlatformPage } from "@/features/platform/platform-shell";
import { useTemplatePreviewOpen } from "@/features/platform/preview-pref";
import { ApiError } from "@/lib/api/client";
import { cn } from "@/lib/cn";
import { formatDateTime } from "@/lib/format";
import { CHANNEL_ICONS } from "../templates-screen";
import { TemplateLog } from "./template-log";

const LANGS: TextLang[] = ["latn", "cyrl", "ru"];
const LANG_KEYS = { latn: "langLatn", cyrl: "langCyrl", ru: "langRu" } as const;
const LANG_SHORT_KEYS = { latn: "langLatnShort", cyrl: "langCyrlShort", ru: "langRuShort" } as const;

/** SA4-1: shablon tahriri (dizayn 12b, B–E): kanal va til varaqlari, oʻzgaruvchilar, xato/ogohlantirish, SMS hisobi, namuna, standartga qaytarish. */
export function TemplateEditorScreen({ code }: { code: TemplateCode }) {
  const t = useTranslations("platform");
  const router = useRouter();
  const me = usePlatformMe();
  const unauthorized = me.error instanceof ApiError && me.error.isUnauthorized;
  const allowed = me.data ? hasPlatformPermission(me.data, "settings.manage") : false;
  const detail = useMessageTemplate(code, allowed);
  const list = useMessageTemplates(allowed);

  useEffect(() => {
    if (unauthorized) router.replace("/admin/login");
  }, [unauthorized, router]);

  const states = useMemo(() => {
    const m: Partial<Record<MessageChannel, MessageChannelState>> = {};
    for (const s of list.data?.channelStates ?? []) m[s.channel] = s.state;
    return m;
  }, [list.data]);

  return (
    <PlatformPage login={me.data?.login} active="settings">
      <div className="mx-auto flex w-full max-w-[1280px] flex-col gap-[20px] p-[16px] md:p-[24px]">
        <Link href="/admin/settings/templates" className="inline-flex items-center gap-[6px] text-table text-link hover:underline">
          <Icon icon={ArrowLeft} size={16} />
          {t("tplBack")}
        </Link>
        {me.isError && !unauthorized ? (
          <ErrorState error={me.error} onRetry={() => void me.refetch()} />
        ) : me.data && !allowed ? (
          <ForbiddenState />
        ) : detail.isError ? (
          <div className="rounded-card border border-border bg-surface">
            <ErrorState error={detail.error} onRetry={() => void detail.refetch()} />
          </div>
        ) : !detail.data ? (
          <div className="flex flex-col gap-[12px]" aria-busy>
            <Skeleton className="h-[32px] w-[320px]" />
            <Skeleton className="h-[360px] w-full" />
          </div>
        ) : (
          <Editor key={detail.data.version} code={code} detail={detail.data} states={states} autoSend={list.data?.autoSend ?? false} />
        )}
      </div>
    </PlatformPage>
  );
}

function fieldValue(d: DraftText, lang: TextLang, field: DraftField): string {
  if (field === "buttonUrl") return d.buttonUrl;
  if (field === "button") {
    return lang === "latn" ? d.buttonLatn : lang === "ru" ? d.buttonRu : (d.buttonCyrl ?? autoCyrl(d.buttonLatn));
  }
  if (field === "subject") {
    return lang === "latn" ? d.subjectLatn : lang === "ru" ? d.subjectRu : (d.subjectCyrl ?? autoCyrl(d.subjectLatn));
  }
  return lang === "latn" ? d.bodyLatn : lang === "ru" ? d.bodyRu : (d.bodyCyrl ?? autoCyrl(d.bodyLatn));
}

function withField(d: DraftText, lang: TextLang, field: DraftField, value: string): DraftText {
  if (field === "buttonUrl") return { ...d, buttonUrl: value };
  if (field === "button") {
    if (lang === "latn") return { ...d, buttonLatn: value };
    if (lang === "ru") return { ...d, buttonRu: value };
    return { ...d, buttonCyrl: value };
  }
  if (field === "subject") {
    if (lang === "latn") return { ...d, subjectLatn: value };
    if (lang === "ru") return { ...d, subjectRu: value };
    return { ...d, subjectCyrl: value };
  }
  if (lang === "latn") return { ...d, bodyLatn: value };
  if (lang === "ru") return { ...d, bodyRu: value };
  return { ...d, bodyCyrl: value };
}

function Editor({
  code,
  detail,
  states,
  autoSend,
}: {
  code: TemplateCode;
  detail: MessageTemplateDetail;
  states: Partial<Record<MessageChannel, MessageChannelState>>;
  autoSend: boolean;
}) {
  const t = useTranslations("platform");
  const initial = useMemo(() => draftOf(detail), [detail]);
  const [draft, setDraft] = useState<Draft>(initial);
  const channels = detail.texts.map((x) => x.channel);
  const [channel, setChannel] = useState<MessageChannel>(channels[0]!);
  const [lang, setLang] = useState<TextLang>("latn");
  const [resetOpen, setResetOpen] = useState(false);
  const [focus, setFocus] = useState<DraftField>("body");
  const [previewOpen, setPreviewOpen] = useTemplatePreviewOpen();
  const bodyRef = useRef<HTMLTextAreaElement>(null);
  const subjectRef = useRef<HTMLInputElement>(null);
  const save = useSaveMessageTemplate(detail.code);
  const reset = useResetMessageTemplate(detail.code);
  const sendTest = useSendTestMessage(detail.code);

  const current = draft[channel]!;
  const buttonRules = { hosts: detail.buttonHosts, variables: detail.buttonVariables };
  const errors = draftErrors(draft, detail.variables, detail.sample, buttonRules);
  const dirty = JSON.stringify(draft) !== JSON.stringify(initial);
  const name = t(`tpl_${code}_t`);
  const email = channel === "EMAIL";
  const body = fieldValue(current, lang, "body");
  const subject = email ? fieldValue(current, lang, "subject") : "";
  const rendered = renderSample(body.trim(), detail.sample);
  const state = states[channel];

  const update = (next: DraftText) => setDraft((d) => ({ ...d, [channel]: next }));
  const setField = (field: DraftField, value: string) => update(withField(current, lang, field, value));

  const errorText = (e: DraftError): string => {
    if (e.kind === "unknownVariable") return t("tplErrUnknown", { variable: `{${e.variable}}` });
    if (e.kind === "buttonUrl") return t("tplErrButtonUrl");
    if (e.kind === "required" && (e.field === "button" || e.field === "buttonUrl")) return t("tplErrButtonIncomplete");
    if (e.kind === "required") return t("tplErrRequired");
    if (e.kind === "smsTooLong") return t("tplErrSmsLong", { max: SMS_MAX_PARTS });
    return t("tplErrNoChannel");
  };
  const fieldError = (field: DraftField) =>
    errors.find((e) => e.kind !== "noChannel" && e.channel === channel && (field === "buttonUrl" || e.lang === lang) && e.field === field);
  const countFor = (pred: (e: DraftError) => boolean) => errors.filter(pred).length;
  const channelStatus = (c: MessageChannel) => {
    const on = draft[c]?.enabled ?? false;
    return {
      icon: on ? CircleCheck : CircleMinus,
      tone: on ? ("success" as const) : ("neutral" as const),
      label: t(on ? "chOn" : "chOff", { channel: t(`ch${c}`) }),
    };
  };

  const insertVariable = (v: string) => {
    const token = `{${v}}`;
    const el = focus === "subject" && email ? subjectRef.current : bodyRef.current;
    const field: DraftField = focus === "subject" && email ? "subject" : "body";
    const value = fieldValue(current, lang, field);
    const { text, caret } = insertAt(value, el?.selectionStart ?? value.length, el?.selectionEnd ?? value.length, token);
    setField(field, text);
    requestAnimationFrame(() => {
      el?.focus();
      el?.setSelectionRange(caret, caret);
    });
  };

  const onSave = () =>
    save.mutate(
      { version: detail.version, texts: updateOf(draft) },
      {
        onSuccess: () => toast({ tone: "success", title: t("tplSaved") }),
        onError: (e) => toast({ tone: "danger", title: e instanceof ApiError ? e.message : t("actionFailed") }),
      },
    );
  const onReset = () =>
    reset.mutate(detail.version, {
      onSuccess: () => {
        setResetOpen(false);
        toast({ tone: "success", title: t("tplResetDone") });
      },
      onError: (e) => toast({ tone: "danger", title: e instanceof ApiError ? e.message : t("actionFailed") }),
    });

  const onTest = () =>
    sendTest.mutate(
      { channel, lang },
      {
        onSuccess: (r) => {
          const m = testResultMessage(r);
          toast({ tone: m.tone, title: t(m.key, { channel: t(`ch${channel}`) }) });
        },
        onError: (e) => toast({ tone: "danger", title: e instanceof ApiError ? e.message : t("actionFailed") }),
      },
    );

  const bodyError = fieldError("body");
  const subjectError = fieldError("subject");
  const noChannel = errors.some((e) => e.kind === "noChannel");
  const cyrlAuto = lang === "cyrl" && current.bodyCyrl === null && (!email || current.subjectCyrl === null) && current.buttonCyrl === null;
  const telegram = channel === "TELEGRAM";
  const buttonError = fieldError("button");
  const buttonUrlError = fieldError("buttonUrl");
  const buttonText = renderSample(fieldValue(current, lang, "button").trim(), detail.sample);
  const buttonUrl = buttonFinalUrl(current.buttonUrl, detail.sample, buttonRules);

  return (
    <>
      <div className="flex min-w-0 flex-col gap-[4px]">
        <div className="flex items-start justify-between gap-[12px]">
          <h1 className="text-page-title">{name}</h1>
          <Button
            variant="secondary"
            icon={Eye}
            className="lg:hidden"
            aria-expanded={previewOpen}
            aria-controls="template-preview-panel"
            onClick={() => setPreviewOpen(!previewOpen)}
          >
            {t("tplPreviewToggle")}
          </Button>
        </div>
        <p className="text-body text-text-secondary">
          {t(`tpl_${code}_d`)} · {t(`tpl_${code}_w`)}
        </p>
        {detail.updatedAt ? (
          <p className="text-caption text-text-secondary">
            {t("colChanged")}: {t("tplChangedBy", { date: formatDateTime(new Date(detail.updatedAt)), by: detail.updatedBy ?? "—" })}
          </p>
        ) : null}
      </div>
      <div className="grid grid-cols-1 gap-[20px] lg:grid-cols-[minmax(0,1fr)_380px]">
        <div className="flex min-w-0 flex-col gap-[16px] rounded-card border border-border bg-surface p-[16px] md:p-[20px]">
          <Tabs
            aria-label={t("colChannels")}
            value={channel}
            onChange={(k) => setChannel(k as MessageChannel)}
            items={channels.map((c) => ({
              key: c,
              label: t(`ch${c}`),
              icon: CHANNEL_ICONS[c],
              status: channelStatus(c),
              alert: countFor((e) => e.kind !== "noChannel" && e.channel === c),
            }))}
          />
          {state && state !== "READY" ? <Alert tone="warning" title={t(`tplNotReady${channel}`)} /> : null}
          <Switch label={t("tplEnabled")} checked={current.enabled} onChange={(on) => update({ ...current, enabled: on })} />
          {noChannel ? <Alert tone="danger" title={t("tplErrNoChannel")} /> : null}
          <Tabs
            aria-label={t("tplBody")}
            value={lang}
            onChange={(k) => setLang(k as TextLang)}
            items={LANGS.map((l) => ({
              key: l,
              label: t(LANG_KEYS[l]),
              short: t(LANG_SHORT_KEYS[l]),
              alert: countFor((e) => e.kind !== "noChannel" && e.channel === channel && e.lang === l),
            }))}
          />
          {lang === "cyrl" ? (
            <div className="flex flex-wrap items-center justify-between gap-[8px] text-caption text-text-secondary">
              <span>{cyrlAuto ? t("tplCyrlAuto") : null}</span>
              {!cyrlAuto ? (
                <Button
                  variant="secondary"
                  size="sm"
                  icon={RotateCcw}
                  onClick={() => update({ ...current, bodyCyrl: null, subjectCyrl: null, buttonCyrl: null })}
                >
                  {t("tplCyrlUseAuto")}
                </Button>
              ) : null}
            </div>
          ) : null}
          {email ? (
            <label className="flex flex-col gap-[6px]">
              <span className="text-caption font-medium">{t("tplSubject")}</span>
              <input
                ref={subjectRef}
                value={subject}
                maxLength={200}
                onFocus={() => setFocus("subject")}
                onChange={(e) => setField("subject", e.target.value)}
                aria-invalid={subjectError ? true : undefined}
                className={cn(
                  "h-[36px] rounded-control border bg-surface px-[12px] text-body outline-none focus:border-primary",
                  subjectError ? "border-danger" : "border-border",
                )}
              />
              {subjectError ? <span className="text-caption text-danger">{errorText(subjectError)}</span> : null}
            </label>
          ) : null}
          <label className="flex flex-col gap-[6px]">
            <span className="text-caption font-medium">{t("tplBody")}</span>
            <textarea
              ref={bodyRef}
              value={body}
              rows={6}
              maxLength={4000}
              onFocus={() => setFocus("body")}
              onChange={(e) => setField("body", e.target.value)}
              aria-invalid={bodyError ? true : undefined}
              className={cn(
                "resize-y rounded-control border bg-surface px-[12px] py-[8px] text-body outline-none focus:border-primary",
                bodyError ? "border-danger" : "border-border",
              )}
            />
            {bodyError ? <span className="text-caption text-danger">{errorText(bodyError)}</span> : null}
          </label>
          {telegram ? (
            <div className="grid grid-cols-1 gap-[12px] md:grid-cols-2">
              <label className="flex flex-col gap-[6px]">
                <span className="text-caption font-medium">
                  {t("tplButtonText")} <span className="font-normal text-text-secondary">· {t("tplOptional")}</span>
                </span>
                <input
                  value={fieldValue(current, lang, "button")}
                  maxLength={BUTTON_TEXT_MAX}
                  onChange={(e) => setField("button", e.target.value)}
                  aria-invalid={buttonError ? true : undefined}
                  className={cn(
                    "h-[36px] rounded-control border bg-surface px-[12px] text-body outline-none focus:border-primary",
                    buttonError ? "border-danger" : "border-border",
                  )}
                />
                {buttonError ? <span className="text-caption text-danger">{errorText(buttonError)}</span> : null}
              </label>
              <label className="flex flex-col gap-[6px]">
                <span className="text-caption font-medium">{t("tplButtonUrl")}</span>
                <input
                  value={current.buttonUrl}
                  maxLength={500}
                  placeholder="{tolov_havolasi}"
                  onChange={(e) => setField("buttonUrl", e.target.value)}
                  aria-invalid={buttonUrlError ? true : undefined}
                  className={cn(
                    "h-[36px] rounded-control border bg-surface px-[12px] font-mono text-body outline-none focus:border-primary",
                    buttonUrlError ? "border-danger" : "border-border",
                  )}
                />
                {buttonUrlError ? <span className="text-caption text-danger">{errorText(buttonUrlError)}</span> : null}
              </label>
            </div>
          ) : null}
          {channel === "SMS" ? (
            <p className="text-caption text-text-secondary">
              {t("tplSmsHint")} ·{" "}
              <span className="font-medium text-text-primary">
                {t("tplSmsCount", { chars: [...rendered].length, parts: smsParts(rendered) })}
              </span>
            </p>
          ) : null}
          {missingPaymentLink(detail.payment, body) ? (
            <Alert tone="warning" icon={TriangleAlert} title={t("tplWarnPay")}>
              {t("tplWarnPayBody", { link: "{tolov_havolasi}" })}
            </Alert>
          ) : null}
          <div className="flex flex-col gap-[6px]">
            <span className="text-caption font-medium">
              {t("tplVars")} <span className="font-normal text-text-secondary">· {t("tplVarsHint")}</span>
            </span>
            <div className="flex flex-wrap gap-[6px]">
              {detail.variables.map((v) => (
                <button
                  key={v}
                  type="button"
                  onMouseDown={(e) => e.preventDefault()}
                  onClick={() => insertVariable(v)}
                  className="rounded-control border border-border bg-background px-[8px] py-[2px] font-mono text-caption hover:border-primary"
                >
                  {`{${v}}`}
                </button>
              ))}
            </div>
          </div>
          <div className="flex flex-wrap items-center justify-between gap-[8px] border-t border-border pt-[16px]">
            <Button variant="tertiary" icon={RotateCcw} onClick={() => setResetOpen(true)}>
              {t("tplReset")}
            </Button>
            <div className="flex flex-wrap items-center gap-[8px]">
              <Button
                variant="secondary"
                icon={Send}
                loading={sendTest.isPending}
                disabled={dirty}
                title={dirty ? t("tplTestSaveFirst") : t("tplTestHint")}
                onClick={onTest}
              >
                {t("tplTest")}
              </Button>
              <Button loading={save.isPending} disabled={!dirty || errors.length > 0} onClick={onSave}>
                {t("tplSave")}
              </Button>
            </div>
          </div>
          {dirty ? <p className="text-caption text-text-secondary">{t("tplTestSaveFirst")}</p> : null}
        </div>
        <aside
          id="template-preview-panel"
          aria-label={t("tplPreview")}
          className={cn(
            "h-fit flex-col gap-[12px] rounded-card border border-border bg-surface p-[16px] lg:flex",
            previewOpen ? "flex" : "hidden",
          )}
        >
          <div className="flex items-center justify-between gap-[8px]">
            <h2 className="text-section-title">{t("tplPreview")}</h2>
            <button
              type="button"
              aria-label={t("tplPreviewClose")}
              onClick={() => setPreviewOpen(false)}
              className="flex size-[36px] items-center justify-center rounded-control text-text-secondary hover:bg-background lg:hidden"
            >
              <Icon icon={X} size={16} />
            </button>
          </div>
          <div className="flex flex-wrap items-center gap-[6px] text-caption text-text-secondary">
            <span
              className={cn("inline-flex items-center gap-[4px] font-medium", current.enabled ? "text-success" : "text-text-secondary")}
            >
              <Icon icon={current.enabled ? CircleCheck : CircleMinus} size={14} />
              {t(current.enabled ? "chOn" : "chOff", { channel: t(`ch${channel}`) })}
            </span>
            · {t(LANG_KEYS[lang])}
          </div>
          <div className="flex flex-col gap-[8px] rounded-card bg-background p-[12px]">
            {email ? <p className="text-body font-medium">{renderSample(subject.trim(), detail.sample)}</p> : null}
            <p className="whitespace-pre-wrap break-words text-body" data-testid="template-preview">
              {rendered}
            </p>
            {telegram && buttonText && buttonUrl ? (
              <>
                <span
                  data-testid="template-preview-button"
                  className="flex h-[32px] items-center justify-center rounded-control bg-info-bg px-[12px] text-body font-medium text-info"
                >
                  {buttonText}
                </span>
                <span data-testid="template-preview-url" className="break-all text-caption text-text-secondary">
                  {buttonUrl}
                </span>
              </>
            ) : null}
          </div>
        </aside>
      </div>
      <TemplateLog code={detail.code} channels={channels} autoSend={autoSend} />
      <Modal
        open={resetOpen}
        onClose={() => setResetOpen(false)}
        title={t("tplResetTitle")}
        size="sm"
        primaryAction={{ label: t("tplReset"), onClick: onReset, loading: reset.isPending }}
      >
        <p className="text-body">{t("tplResetBody", { name })}</p>
      </Modal>
    </>
  );
}
