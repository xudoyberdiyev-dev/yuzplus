"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { ensureCsrf } from "@/features/auth/session";
import { toCyrillic } from "@/i18n/translit";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { PLATFORM_AUDIT_KEY } from "./api";

/** SA4-1: platforma xabar shablonlari (dizayn «Sozlamalar 12b» → Shablonlar). Yuborish — SA4-2; SMS/Email xizmati — egasi. */
export type MessageTemplateList = components["schemas"]["MessageTemplateList"];
export type MessageTemplateRow = components["schemas"]["MessageTemplateRow"];
export type MessageTemplateDetail = components["schemas"]["MessageTemplateDetail"];
export type MessageTemplateText = components["schemas"]["MessageTemplateText"];
export type MessageTextUpdate = components["schemas"]["MessageTextUpdate"];
export type MessageChannel = MessageTemplateText["channel"];
export type MessageChannelState = components["schemas"]["MessageChannelState"]["state"];
export type TemplateGroup = MessageTemplateRow["group"];
export type TextLang = "latn" | "cyrl" | "ru";
/** SA4-2: yuborishlar jurnali va sinov xabari. */
export type MessageLogRow = components["schemas"]["MessageLogRow"];
export type MessageSendResult = components["schemas"]["MessageSendResult"];
export type MessageSendStatus = MessageSendResult["status"];
export type MessageSendReason = NonNullable<MessageSendResult["reason"]>;
export type MessageRecipientKind = MessageLogRow["recipientKind"];

export { TEMPLATE_CODES, isTemplateCode, type TemplateCode } from "./message-codes";

export const MESSAGE_CHANNELS: MessageChannel[] = ["EMAIL", "SMS", "TELEGRAM"];
export const TEMPLATE_GROUPS: TemplateGroup[] = ["BILLING", "TRIAL", "INVITES", "SUPPORT", "PLATFORM"];

export const PLATFORM_TEMPLATES_KEY = ["platform", "message-templates"] as const;
export const platformTemplateKey = (code: string) => ["platform", "message-templates", code] as const;
export const platformTemplateLogKey = (code: string) => ["platform", "message-templates", code, "log"] as const;

/** Backend bilan bir xil: SMS koʻpi bilan 10 qism. */
export const SMS_MAX_PARTS = 10;

const VARIABLE = /\{([a-z_]+)\}/g;
/** Kirillga oʻgirilmaydigan qismlar (backend `MessageTexts.KEEP_LATIN` bilan bir xil): oʻzgaruvchi, qisqartma, havola. */
const KEEP_LATIN = /\{[a-z_]+\}|\b[A-Z]{2,}\b|https?:\/\/\S+|\b[a-z0-9-]+\.uz\S*/g;

/** Matndagi ruxsat etilmagan oʻzgaruvchilar (birinchi uchrash tartibida, takrorsiz). */
export function unknownVariables(text: string, allowed: readonly string[]): string[] {
  const bad: string[] = [];
  for (const m of text.matchAll(VARIABLE)) {
    const name = m[1]!;
    if (!allowed.includes(name) && !bad.includes(name)) bad.push(name);
  }
  return bad;
}

/** «Koʻrinish namunasi»: oʻzgaruvchilar namuna qiymati bilan; nomaʼlumi oʻzgarmaydi. */
export function renderSample(text: string, sample: Record<string, string>): string {
  return text.replace(VARIABLE, (whole, name: string) => (Object.hasOwn(sample, name) ? sample[name]! : whole));
}

/** SMS qismlari (UCS-2): ≤ 70 belgi — 1, aks holda 67 lik qismlar (dizayn: «70 belgi, koʻp qismlida 67»). */
export function smsParts(text: string): number {
  const n = [...text].length;
  if (n === 0) return 0;
  return n <= 70 ? 1 : Math.ceil(n / 67);
}

/** Lotin → kirill; oʻzgaruvchi, qisqartma (ERP, SMS) va havolalar lotincha qoladi — server avtomatik matni bilan bir xil. */
export function autoCyrl(text: string): string {
  let out = "";
  let last = 0;
  for (const m of text.matchAll(KEEP_LATIN)) {
    out += plainCyrl(text.slice(last, m.index)) + m[0];
    last = m.index + m[0].length;
  }
  return out + plainCyrl(text.slice(last));
}

/** `toCyrillic` ICU xabarini kutadi: oddiy matndagi yolgʻiz qavslar argument deb oʻqilmasin — ular oʻgirilmaydi. */
function plainCyrl(s: string): string {
  return s
    .split(/([{}])/)
    .map((p) => (p === "{" || p === "}" ? p : toCyrillic(p)))
    .join("");
}

/** Toʻlov shablonida toʻlov havolasi yoʻq — ogohlantirish (saqlashga toʻsqinlik qilmaydi). */
export function missingPaymentLink(payment: boolean, text: string): boolean {
  return payment && text.trim() !== "" && !text.includes("{tolov_havolasi}");
}

/** Tahrir holati: kanal → matnlar; uz-Cyrl `null` — avtomatik (lotinchadan). */
export interface DraftText {
  enabled: boolean;
  subjectLatn: string;
  subjectRu: string;
  subjectCyrl: string | null;
  bodyLatn: string;
  bodyCyrl: string | null;
  bodyRu: string;
  /** Faqat Telegram: tugma matni (uz-Cyrl `null` — avtomatik) va havolasi; hammasi boʻsh — tugmasiz. */
  buttonLatn: string;
  buttonCyrl: string | null;
  buttonRu: string;
  buttonUrl: string;
}

/**
 * Tugma havolasi qoidasi (backend `PlatformMessages.Links` bilan bir xil): ruxsat etilgan xostlar («*.» — subdomenlari) va havolada
 * ishlatish mumkin boʻlgan oʻzgaruvchilar (avtomatik yuborishda qiymati beriladiganlari). Ekranda — shablon tafsilotidan.
 */
export interface ButtonRules {
  hosts: readonly string[];
  variables: readonly string[];
}

export const DEFAULT_BUTTON_RULES: ButtonRules = { hosts: ["100plus.uz", "*.100plus.uz"], variables: ["tolov_havolasi"] };

/**
 * Tugma havolasi (backend `PlatformMessages.BUTTON_URL` bilan bir xil): `https://…` yoki havola boshida `{…_havolasi}` oʻzgaruvchisi,
 * undan keyin — hech narsa yoki `/`, `?`, `#` bilan boshlanadigan qism; boshqa joyda oʻzgaruvchi, jingalak qavs va boʻsh joy yoʻq.
 */
const BUTTON_URL = /^(?:https:\/\/[^\s{}]+|\{([a-z_]+_havolasi)\}(?:[/?#][^\s{}]*)?)$/;
/** Yakuniy havolada boʻlmasligi kerak boʻlgan belgilar (backend `java.net.URI` ularni rad etadi). */
const URL_FORBIDDEN = /[\s\u00a0{}<>"`\\|^[\]]/;
/** Xost — faqat ASCII (backend bilan bir xil). */
const ASCII_HOST = /^[a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9-]*[a-z0-9])?)*$/;

export function buttonHostAllowed(host: string, hosts: readonly string[]): boolean {
  return hosts.some((h) => (h.startsWith("*.") ? host.endsWith(h.slice(1)) : host === h));
}

/**
 * Yakuniy tugma havolasi namuna qiymatlari bilan (sxemasiz boʻlsa https:// qoʻshiladi): faqat https, ASCII xost ruxsat etilganlardan,
 * foydalanuvchi qismi va boʻsh joy yoʻq; yaroqsiz — `null` (backend bilan bir xil qoida).
 */
export function buttonFinalUrl(template: string, sample: Record<string, string>, rules: ButtonRules = DEFAULT_BUTTON_RULES): string | null {
  const tpl = template.trim();
  const m = BUTTON_URL.exec(tpl);
  if (!m) return null;
  if (m[1] !== undefined && !rules.variables.includes(m[1])) return null;
  let url = renderSample(tpl, sample).trim();
  if (url === "" || URL_FORBIDDEN.test(url)) return null;
  if (!url.includes(":")) url = `https://${url}`;
  if (!url.startsWith("https://")) return null;
  const authority = url.slice("https://".length).split(/[/?#]/, 1)[0] ?? "";
  if (authority.includes("@")) return null;
  const host = authority.replace(/:\d*$/, "").toLowerCase();
  if (!ASCII_HOST.test(host) || !buttonHostAllowed(host, rules.hosts)) return null;
  try {
    const parsed = new URL(url);
    if (parsed.protocol !== "https:" || parsed.hostname !== host || parsed.username !== "" || parsed.password !== "") return null;
  } catch {
    return null;
  }
  return url;
}
/** Backend bilan bir xil: tugma matni koʻpi bilan 40 belgi. */
export const BUTTON_TEXT_MAX = 40;

export function hasButton(t: DraftText): boolean {
  return [t.buttonLatn, t.buttonCyrl ?? "", t.buttonRu, t.buttonUrl].some((v) => v.trim() !== "");
}

export type Draft = Partial<Record<MessageChannel, DraftText>>;

export function draftOf(detail: MessageTemplateDetail): Draft {
  const d: Draft = {};
  for (const t of detail.texts) {
    d[t.channel] = {
      enabled: t.enabled,
      subjectLatn: t.subjectLatn ?? "",
      subjectRu: t.subjectRu ?? "",
      subjectCyrl: t.subjectCyrlAuto ? null : (t.subjectCyrl ?? null),
      bodyLatn: t.bodyLatn,
      bodyCyrl: t.bodyCyrlAuto ? null : t.bodyCyrl,
      bodyRu: t.bodyRu,
      buttonLatn: t.button?.textLatn ?? "",
      buttonCyrl: !t.button || t.button.textCyrlAuto ? null : t.button.textCyrl,
      buttonRu: t.button?.textRu ?? "",
      buttonUrl: t.button?.url ?? "",
    };
  }
  return d;
}

/** Kanal matnining birinchi xatosi (maydon xatosi — saqlash oʻchiq). */
export type DraftField = "subject" | "body" | "button" | "buttonUrl";
export type DraftError =
  | { kind: "unknownVariable"; channel: MessageChannel; lang: TextLang; field: DraftField; variable: string }
  | { kind: "required"; channel: MessageChannel; lang: TextLang; field: DraftField }
  | { kind: "smsTooLong"; channel: MessageChannel; lang: TextLang; field: DraftField }
  | { kind: "buttonUrl"; channel: MessageChannel; lang: TextLang; field: DraftField }
  | { kind: "noChannel" };

export function draftErrors(
  draft: Draft,
  allowed: readonly string[],
  sample: Record<string, string>,
  rules: ButtonRules = DEFAULT_BUTTON_RULES,
): DraftError[] {
  const errors: DraftError[] = [];
  const channels = MESSAGE_CHANNELS.filter((c) => draft[c]);
  if (channels.length > 0 && channels.every((c) => !draft[c]!.enabled)) errors.push({ kind: "noChannel" });
  for (const channel of channels) {
    const t = draft[channel]!;
    const fields: [TextLang, DraftField, string, boolean][] = [
      ["latn", "body", t.bodyLatn, true],
      ["ru", "body", t.bodyRu, true],
      ["cyrl", "body", t.bodyCyrl ?? "", false],
    ];
    if (channel === "EMAIL") {
      fields.push(
        ["latn", "subject", t.subjectLatn, true],
        ["ru", "subject", t.subjectRu, true],
        ["cyrl", "subject", t.subjectCyrl ?? "", false],
      );
    }
    const button = channel === "TELEGRAM" && hasButton(t);
    if (button) {
      fields.push(
        ["latn", "button", t.buttonLatn, true],
        ["ru", "button", t.buttonRu, true],
        ["cyrl", "button", t.buttonCyrl ?? "", false],
        ["latn", "buttonUrl", t.buttonUrl, true],
      );
    }
    for (const [lang, field, value, required] of fields) {
      if (required && value.trim() === "") {
        errors.push({ kind: "required", channel, lang, field });
        continue;
      }
      const bad = unknownVariables(value, allowed);
      if (bad.length > 0) errors.push({ kind: "unknownVariable", channel, lang, field, variable: bad[0]! });
      if (field === "buttonUrl" && buttonFinalUrl(value, sample, rules) === null) {
        errors.push({ kind: "buttonUrl", channel, lang, field });
        continue;
      }
      if (channel === "SMS" && smsParts(renderSample(value.trim(), sample)) > SMS_MAX_PARTS) {
        errors.push({ kind: "smsTooLong", channel, lang, field });
      }
    }
  }
  return errors;
}

export function updateOf(draft: Draft): MessageTextUpdate[] {
  return MESSAGE_CHANNELS.filter((c) => draft[c]).map((channel) => {
    const t = draft[channel]!;
    const email = channel === "EMAIL";
    return {
      channel,
      enabled: t.enabled,
      subjectLatn: email ? t.subjectLatn.trim() : undefined,
      subjectRu: email ? t.subjectRu.trim() : undefined,
      subjectCyrl: email && t.subjectCyrl?.trim() ? t.subjectCyrl.trim() : undefined,
      bodyLatn: t.bodyLatn.trim(),
      bodyCyrl: t.bodyCyrl?.trim() ? t.bodyCyrl.trim() : undefined,
      bodyRu: t.bodyRu.trim(),
      button:
        channel === "TELEGRAM" && hasButton(t)
          ? {
              textLatn: t.buttonLatn.trim(),
              textCyrl: t.buttonCyrl?.trim() ? t.buttonCyrl.trim() : undefined,
              textRu: t.buttonRu.trim(),
              url: t.buttonUrl.trim(),
            }
          : undefined,
    };
  });
}

/** Matnni kursor joyiga qoʻshish (oʻzgaruvchi chipi bosilganda). */
export function insertAt(text: string, start: number, end: number, insert: string): { text: string; caret: number } {
  const s = Math.max(0, Math.min(start, text.length));
  const e = Math.max(s, Math.min(end, text.length));
  return { text: text.slice(0, s) + insert + text.slice(e), caret: s + insert.length };
}

export function useMessageTemplates(enabled: boolean) {
  return useQuery({
    queryKey: PLATFORM_TEMPLATES_KEY,
    queryFn: () => unwrap(api.GET("/api/platform/message-templates")),
    enabled,
  });
}

export function useMessageTemplate(code: string, enabled: boolean) {
  return useQuery({
    queryKey: platformTemplateKey(code),
    queryFn: () => unwrap(api.GET("/api/platform/message-templates/{code}", { params: { path: { code } } })),
    enabled,
  });
}

export function useSaveMessageTemplate(code: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ version, texts }: { version: number; texts: MessageTextUpdate[] }) => {
      await ensureCsrf();
      return unwrap(api.PUT("/api/platform/message-templates/{code}", { params: { path: { code } }, body: { version, texts } }));
    },
    onSuccess: (detail) => {
      qc.setQueryData(platformTemplateKey(code), detail);
      void qc.invalidateQueries({ queryKey: PLATFORM_TEMPLATES_KEY, exact: true });
      void qc.invalidateQueries({ queryKey: PLATFORM_AUDIT_KEY });
    },
  });
}

export function useResetMessageTemplate(code: string) {
  const qc = useQueryClient();
  return useMutation({
    /** `version` — ekrandagi versiya: boshqa oynada oʻzgargan boʻlsa server 409 (`msgTemplate.stale`) qaytaradi. */
    mutationFn: async (version: number) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/platform/message-templates/{code}/reset", { params: { path: { code }, query: { version } } }));
    },
    onSuccess: (detail) => {
      qc.setQueryData(platformTemplateKey(code), detail);
      void qc.invalidateQueries({ queryKey: PLATFORM_TEMPLATES_KEY, exact: true });
      void qc.invalidateQueries({ queryKey: PLATFORM_AUDIT_KEY });
    },
  });
}

/** Ekran tili → server tili (sinov xabari matni). */
export const LANG_LOCALE: Record<TextLang, "uz-Latn" | "uz-Cyrl" | "ru"> = { latn: "uz-Latn", cyrl: "uz-Cyrl", ru: "ru" };

/** Holat koʻrinishi: ikonka nomi + rang (design/system: holat = ikonka + soʻz + rang). */
export function sendStatusTone(status: MessageSendStatus): "success" | "danger" | "neutral" {
  return status === "SENT" ? "success" : status === "FAILED" ? "danger" : "neutral";
}

/** Sinov natijasi xabari kaliti (`platform.tplTest_*`) va toast rangi. */
export function testResultMessage(r: MessageSendResult): {
  key: `tplTest_${"SENT" | MessageSendReason}`;
  tone: "success" | "warning" | "danger";
} {
  if (r.status === "SENT") return { key: "tplTest_SENT", tone: "success" };
  const reason: MessageSendReason = r.reason ?? "SEND_ERROR";
  return { key: `tplTest_${reason}`, tone: r.status === "FAILED" ? "danger" : "warning" };
}

export interface MessageLogFilter {
  status: MessageSendStatus | null;
  channel: MessageChannel | null;
}

export function useMessageLog(code: string, filter: MessageLogFilter, enabled: boolean) {
  return useQuery({
    queryKey: [...platformTemplateLogKey(code), filter.status, filter.channel],
    queryFn: () =>
      unwrap(
        api.GET("/api/platform/message-templates/{code}/log", {
          params: {
            path: { code },
            query: { status: filter.status ?? undefined, channel: filter.channel ?? undefined, limit: 50 },
          },
        }),
      ),
    enabled,
  });
}

export function useSendTestMessage(code: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ channel, lang }: { channel: MessageChannel; lang: TextLang }) => {
      await ensureCsrf();
      return unwrap(
        api.POST("/api/platform/message-templates/{code}/test", {
          params: { path: { code } },
          body: { channel, locale: LANG_LOCALE[lang] },
        }),
      );
    },
    onSettled: () => {
      void qc.invalidateQueries({ queryKey: platformTemplateLogKey(code) });
    },
  });
}
