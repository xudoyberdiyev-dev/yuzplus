"use client";

import { AlertTriangle, ArrowUp, Check, CircleHelp, X } from "lucide-react";
import { useTranslations } from "next-intl";
import { usePathname } from "next/navigation";
import { useEffect, useRef, useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Spinner } from "@/components/ui/spinner";
import { toast } from "@/components/ui/toast";
import { useMe } from "@/features/auth/session";
import { useFeature } from "@/features/auth/use-feature";
import { ProblemDialog } from "@/features/feedback/problem-button";
import { captureScreen, EXCLUDE_ATTR, safePagePath } from "@/features/feedback/screenshot";
import { ApiError } from "@/lib/api/errors";
import { cn } from "@/lib/cn";
import { MAX_QUESTION, suggestionGroup, useAsk, useHelpful } from "./api";
import { HELP_ATTR, shouldDock, useHelpDock } from "./dock";

type Msg =
  | { kind: "user"; text: string }
  | { kind: "answer"; id: number; text: string; helped?: boolean }
  | { kind: "unknown" }
  | { kind: "error"; title: string; text: string };

/**
 * YAI + TK-14: har sahifada pastki oʻngda «Yordam» tugmasi → oyna (design/yordam/1–3). Avval AI javob beradi, «Muammo yuborish»
 * javobdan keyin chiqadi; AI oʻchiq, xato yoki chegara tugagan boʻlsa — darhol. «Yangi imkoniyatlar» kaliti ortida.
 * Oyna ekran rasmiga tushmaydi (`EXCLUDE_ATTR`).
 */
export function HelpWidget() {
  const v2 = useFeature("new_features");
  const t = useTranslations("shell.help");
  const { open, docked, setOpen, setDocked } = useHelpDock();
  const pathname = usePathname();

  // Tugma sahifa tugmasini toʻssa (yoki boshqa oyna ochiq boʻlsa) — yashiriladi, topbarda belgi chiqadi
  useEffect(() => {
    if (!v2) return;
    let frame = 0;
    const check = () => {
      cancelAnimationFrame(frame);
      frame = requestAnimationFrame(() => setDocked(shouldDock(document, window.innerWidth, window.innerHeight)));
    };
    check();
    const mo = new MutationObserver(check);
    mo.observe(document.body, { childList: true, subtree: true });
    window.addEventListener("resize", check);
    window.addEventListener("scroll", check, true);
    return () => {
      cancelAnimationFrame(frame);
      mo.disconnect();
      window.removeEventListener("resize", check);
      window.removeEventListener("scroll", check, true);
    };
  }, [v2, pathname, setDocked]);

  if (!v2 || (docked && !open)) return null;
  return (
    <div
      {...{ [EXCLUDE_ATTR]: "", [HELP_ATTR]: "" }}
      className="pointer-events-none fixed right-6 bottom-6 z-40 flex flex-col items-end gap-3 print:hidden"
    >
      {open ? (
        <div className="pointer-events-auto">
          <HelpPanel onClose={() => setOpen(false)} />
        </div>
      ) : null}
      {docked ? null : (
        <button
          type="button"
          onClick={() => setOpen(!open)}
          aria-expanded={open}
          aria-controls="help-panel"
          className="pointer-events-auto flex h-control-lg items-center gap-2 rounded-full bg-primary-button px-5 text-body font-medium text-white shadow-lg hover:bg-primary-button-hover"
        >
          {open ? <X size={18} strokeWidth={1.5} aria-hidden /> : <CircleHelp size={18} strokeWidth={1.5} aria-hidden />}
          {open ? t("close") : t("button")}
        </button>
      )}
    </div>
  );
}

/** Pastki tugma toʻsganda — topbardagi kichik «Yordam» belgisi. */
export function HelpTopbarButton() {
  const v2 = useFeature("new_features");
  const t = useTranslations("shell.help");
  const { open, docked, setOpen } = useHelpDock();
  if (!v2 || !docked) return null;
  return (
    <button
      type="button"
      onClick={() => setOpen(!open)}
      aria-expanded={open}
      aria-label={t("button")}
      title={t("button")}
      className="flex size-control-md items-center justify-center rounded-control text-text-secondary hover:bg-background"
    >
      <CircleHelp size={20} strokeWidth={1.5} aria-hidden />
    </button>
  );
}

export function HelpPanel({ onClose }: { onClose: () => void }) {
  const t = useTranslations("shell.help");
  const ai = useFeature("ai_assistant");
  const me = useMe();
  const pathname = usePathname();
  const ask = useAsk();
  const helpful = useHelpful();
  const [messages, setMessages] = useState<Msg[]>([]);
  const [question, setQuestion] = useState("");
  const [shot, setShot] = useState<{ blob: Blob; url: string } | null>(null);
  const [capturing, setCapturing] = useState(false);
  const end = useRef<HTMLDivElement>(null);
  const tooLong = question.length > MAX_QUESTION;
  const firstName = me.data?.fullName?.split(" ")[0] ?? "";
  const group = suggestionGroup(pathname);
  const suggestions = [1, 2, 3].map((i) => t(`suggest.${group}.${i}` as "suggest.default.1"));
  const last = messages.at(-1);
  // «Muammo yuborish»: AI oʻchiq — darhol; aks holda faqat javobdan (yoki xato/«bilmayman»dan) keyin
  const showProblem = !ai || (last !== undefined && last.kind !== "user");

  useEffect(() => {
    end.current?.scrollIntoView?.({ block: "end" });
  }, [messages, ask.isPending]);

  function send(text: string) {
    const q = text.trim();
    if (!q || tooLong || ask.isPending) return;
    setMessages((m) => [...m, { kind: "user", text: q }]);
    setQuestion("");
    ask.mutate(
      { question: q, page: safePagePath(pathname) },
      {
        onSuccess: (r) =>
          setMessages((m) => [...m, r.answered && r.answer ? { kind: "answer", id: r.id, text: r.answer } : { kind: "unknown" }]),
        onError: (e) =>
          setMessages((m) => [
            ...m,
            {
              kind: "error",
              title: e instanceof ApiError && e.status === 429 ? t("limitTitle") : t("failed"),
              text: e instanceof ApiError ? e.message : t("networkFailed"),
            },
          ]),
      },
    );
  }

  function markHelpful(id: number) {
    helpful.mutate(
      { id, helpful: true },
      { onSuccess: () => setMessages((m) => m.map((x) => (x.kind === "answer" && x.id === id ? { ...x, helped: true } : x))) },
    );
  }

  async function report() {
    if (capturing) return;
    setCapturing(true);
    try {
      const blob = await captureScreen();
      setShot({ blob, url: URL.createObjectURL(blob) });
    } catch {
      toast({ tone: "danger", title: t("captureFailed") });
    } finally {
      setCapturing(false);
    }
  }

  return (
    <section
      id="help-panel"
      role="dialog"
      aria-label={t("title")}
      className="flex max-h-[calc(100dvh-120px)] w-[min(400px,calc(100vw-48px))] flex-col overflow-hidden rounded-card border border-border bg-surface shadow-lg"
    >
      <header className="flex items-start gap-3 border-b border-border px-5 py-4">
        <span className="flex size-control-md flex-none items-center justify-center rounded-control bg-primary-soft text-primary">
          <CircleHelp size={20} strokeWidth={1.5} aria-hidden />
        </span>
        <div className="min-w-0 flex-1">
          <h2 className="text-body font-semibold">{t("title")}</h2>
          <p className="text-caption text-text-secondary">{ai ? t("subtitle") : t("subtitleOff")}</p>
        </div>
        <button
          type="button"
          onClick={onClose}
          aria-label={t("close")}
          className="flex size-control-sm items-center justify-center rounded-control text-text-secondary hover:bg-background"
        >
          <X size={18} strokeWidth={1.5} aria-hidden />
        </button>
      </header>

      <div className="flex min-h-[280px] flex-1 flex-col gap-3 overflow-y-auto px-5 py-4" aria-live="polite">
        {!ai ? (
          <p className="rounded-card bg-background px-4 py-3 text-body">{t("off")}</p>
        ) : (
          <>
            <p className="max-w-[90%] rounded-card bg-background px-4 py-3 text-body">
              {firstName ? t("greeting", { name: firstName }) : t("greetingNoName")}
            </p>
            {messages.length === 0
              ? suggestions.map((s) => (
                  <button
                    key={s}
                    type="button"
                    onClick={() => send(s)}
                    className="rounded-card border border-border bg-surface px-4 py-3 text-left text-body hover:border-primary hover:bg-primary-soft"
                  >
                    {s}
                  </button>
                ))
              : null}
            {messages.map((m, i) => {
              if (m.kind === "user")
                return (
                  <p key={i} className="max-w-[85%] self-end rounded-card bg-primary-button px-4 py-3 text-body text-white">
                    {m.text}
                  </p>
                );
              if (m.kind === "answer")
                return (
                  <div key={i} className="flex flex-col gap-2">
                    <p className="max-w-[90%] rounded-card bg-background px-4 py-3 text-body whitespace-pre-line">{m.text}</p>
                    {m.helped ? (
                      <p className="flex items-center gap-1.5 text-caption text-success">
                        <Check size={14} strokeWidth={1.5} aria-hidden />
                        {t("thanks")}
                      </p>
                    ) : i === messages.length - 1 ? (
                      <button
                        type="button"
                        onClick={() => markHelpful(m.id)}
                        disabled={helpful.isPending}
                        className="flex h-control-md items-center gap-2 self-start rounded-control border border-border bg-surface px-4 text-body hover:bg-background"
                      >
                        <Check size={16} strokeWidth={1.5} aria-hidden />
                        {t("helpful")}
                      </button>
                    ) : null}
                  </div>
                );
              if (m.kind === "unknown")
                return (
                  <p key={i} className="max-w-[90%] rounded-card bg-background px-4 py-3 text-body">
                    {t("unknown")}
                  </p>
                );
              return (
                <Alert key={i} tone="warning" title={m.title}>
                  {m.text}
                </Alert>
              );
            })}
            {ask.isPending ? (
              <p className="flex items-center gap-2 text-caption text-text-secondary" role="status">
                <Spinner className="size-4" />
                {t("thinking")}
              </p>
            ) : null}
          </>
        )}
        {showProblem ? (
          <button
            type="button"
            onClick={report}
            disabled={capturing}
            aria-busy={capturing || undefined}
            className="flex h-control-md items-center gap-2 self-start rounded-control border border-border bg-surface px-4 text-body text-link hover:bg-background disabled:cursor-progress"
          >
            <AlertTriangle size={16} strokeWidth={1.5} aria-hidden />
            {capturing ? t("capturing") : t("problem")}
          </button>
        ) : null}
        <div ref={end} />
      </div>

      {ai ? (
        <form
          className="flex flex-col gap-1.5 border-t border-border px-5 py-4"
          onSubmit={(e) => {
            e.preventDefault();
            send(question);
          }}
        >
          <div
            className={cn(
              "flex items-center gap-2 rounded-control border bg-surface py-1 pr-1 pl-3 focus-within:border-primary",
              tooLong ? "border-danger" : "border-border",
            )}
          >
            <input
              value={question}
              onChange={(e) => setQuestion(e.target.value)}
              placeholder={t("placeholder")}
              aria-label={t("placeholder")}
              aria-invalid={tooLong || undefined}
              aria-describedby="help-hint"
              maxLength={MAX_QUESTION + 50}
              className="min-w-0 flex-1 bg-transparent text-body outline-none"
            />
            <button
              type="submit"
              aria-label={t("send")}
              disabled={!question.trim() || tooLong || ask.isPending}
              className="flex size-control-md flex-none items-center justify-center rounded-control bg-primary-button text-white hover:bg-primary-button-hover disabled:bg-text-disabled"
            >
              <ArrowUp size={18} strokeWidth={1.5} aria-hidden />
            </button>
          </div>
          <p id="help-hint" className={cn("text-caption", tooLong ? "text-danger" : "text-text-secondary")}>
            {tooLong ? t("tooLong", { max: MAX_QUESTION }) : t("reminder")}
          </p>
        </form>
      ) : null}

      {shot ? (
        <ProblemDialog
          image={shot.blob}
          previewUrl={shot.url}
          page={safePagePath(pathname)}
          onClose={() => {
            URL.revokeObjectURL(shot.url);
            setShot(null);
          }}
        />
      ) : null}
    </section>
  );
}
