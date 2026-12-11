"use client";

import { useTranslations } from "next-intl";
import { ClipboardList, FileText, ImageIcon, Paperclip, Reply, Send, X } from "lucide-react";
import { useId, useRef, useState, type KeyboardEvent } from "react";
import { Button } from "@/components/ui/button";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { cn } from "@/lib/cn";
import {
  MAX_FILES,
  fileProblem,
  formatSize,
  mentionedIds,
  uploadMessageFile,
  useMentionables,
  type MentionScope,
  type MessageFile,
  type Person,
  type SendBody,
} from "./api";
import { VoiceButton } from "./voice";

/** Javob berilayotgan xabar (yozish maydoni ustida). */
export type ReplyTarget = { id: number; senderName: string; text: string | null };

/** Kursor oldidagi «@soʻz» — belgilash soʻrovi; yoʻq — null. */
export function mentionQuery(text: string, caret: number): { start: number; query: string } | null {
  const before = text.slice(0, caret);
  const m = /(^|\s)@([^\s@]{0,30})$/.exec(before);
  if (!m) return null;
  return { start: before.length - m[2].length - 1, query: m[2] };
}

export function filterPeople(people: readonly Person[], query: string): Person[] {
  const q = query.toLocaleLowerCase();
  return people
    .filter(
      (p) =>
        p.fullName
          .toLocaleLowerCase()
          .split(/\s+/)
          .some((w) => w.startsWith(q)) || p.fullName.toLocaleLowerCase().includes(q),
    )
    .slice(0, 6);
}

/** Vaqt oʻtib ketganmi (hozirgi vaqtga nisbatan). */
function isPast(iso: string): boolean {
  return Date.parse(iso) < Date.now();
}

/** Muddat maydoni (`datetime-local`) → ISO; boʻsh — null. */
export function dueToIso(value: string): string | null {
  if (!value) return null;
  const d = new Date(value);
  return Number.isNaN(d.getTime()) ? null : d.toISOString();
}

/**
 * Xabar yozish: matn (Enter — yuborish, Shift+Enter — yangi qator), fayl/rasm biriktirish (≤ 20 MB, koʻpi bilan 10 ta),
 * «Topshiriq sifatida yuborish» — sarlavha va muddat.
 */
export function Composer({
  onSend,
  pending,
  autoFocus,
  allowTask = true,
  mentionScope = null,
  replyTo = null,
  onCancelReply,
  placeholder,
}: {
  onSend: (body: SendBody) => Promise<unknown>;
  pending: boolean;
  autoFocus?: boolean;
  allowTask?: boolean;
  mentionScope?: MentionScope | null;
  replyTo?: ReplyTarget | null;
  onCancelReply?: () => void;
  placeholder?: string;
}) {
  const t = useTranslations("chat");
  const id = useId();
  const fileRef = useRef<HTMLInputElement>(null);
  const textRef = useRef<HTMLTextAreaElement>(null);
  const people = useMentionables(mentionScope);
  const [chosen, setChosen] = useState<Person[]>([]);
  const [mq, setMq] = useState<{ start: number; query: string } | null>(null);
  const [active, setActive] = useState(0);
  const suggestions = mq ? filterPeople(people.data ?? [], mq.query) : [];
  const [text, setText] = useState("");
  const [files, setFiles] = useState<MessageFile[]>([]);
  const [uploading, setUploading] = useState(0);
  const [asTask, setAsTask] = useState(false);
  const [title, setTitle] = useState("");
  const [due, setDue] = useState("");
  const [error, setError] = useState<string | null>(null);

  async function pick(list: FileList | null) {
    if (!list) return;
    const chosen = Array.from(list);
    if (files.length + chosen.length > MAX_FILES) {
      toast({ tone: "warning", title: t("tooManyFiles", { n: MAX_FILES }) });
      return;
    }
    for (const f of chosen) {
      const problem = fileProblem(f);
      if (problem) {
        toast({ tone: "danger", title: t(problem === "size" ? "fileTooBig" : "fileEmpty", { name: f.name }), description: t("fileHint") });
        continue;
      }
      setUploading((n) => n + 1);
      try {
        const up = await uploadMessageFile(f);
        setFiles((prev) => [...prev, up]);
      } catch {
        toast({ tone: "danger", title: t("uploadFailed", { name: f.name }), description: t("uploadRetry") });
      } finally {
        setUploading((n) => n - 1);
      }
    }
    if (fileRef.current) fileRef.current.value = "";
  }

  async function submit() {
    setError(null);
    if (asTask && !title.trim()) {
      setError(t("taskTitleRequired"));
      return;
    }
    if (!asTask && !text.trim() && files.length === 0) return;
    const dueAt = asTask ? dueToIso(due) : null;
    if (asTask && dueAt && isPast(dueAt)) {
      setError(t("duePast"));
      return;
    }
    const mentions = mentionedIds(text, chosen);
    await onSend({
      kind: asTask ? "TASK" : "MESSAGE",
      body: text.trim() || undefined,
      taskTitle: asTask ? title.trim() : undefined,
      dueAt: dueAt ?? undefined,
      fileIds: files.map((f) => f.id),
      replyToId: replyTo?.id,
      mentionIds: mentions.length > 0 ? mentions : undefined,
    });
    setText("");
    setChosen([]);
    setMq(null);
    onCancelReply?.();
    setFiles([]);
    setTitle("");
    setDue("");
    setAsTask(false);
  }

  function pickPerson(p: Person) {
    if (!mq) return;
    const caret = textRef.current?.selectionStart ?? text.length;
    const next = `${text.slice(0, mq.start)}@${p.fullName} ${text.slice(caret)}`;
    setText(next);
    setChosen((prev) => (prev.some((x) => x.id === p.id) ? prev : [...prev, p]));
    setMq(null);
    const pos = mq.start + p.fullName.length + 2;
    requestAnimationFrame(() => {
      textRef.current?.focus();
      textRef.current?.setSelectionRange(pos, pos);
    });
  }

  function onChangeText(value: string, caret: number) {
    setText(value);
    const next = mentionScope ? mentionQuery(value, caret) : null;
    setMq(next);
    setActive(0);
  }

  function onKey(e: KeyboardEvent<HTMLTextAreaElement>) {
    if (suggestions.length > 0) {
      if (e.key === "ArrowDown" || e.key === "ArrowUp") {
        e.preventDefault();
        setActive((i) => (i + (e.key === "ArrowDown" ? 1 : suggestions.length - 1)) % suggestions.length);
        return;
      }
      if (e.key === "Enter" || e.key === "Tab") {
        e.preventDefault();
        pickPerson(suggestions[Math.min(active, suggestions.length - 1)]);
        return;
      }
      if (e.key === "Escape") {
        e.preventDefault();
        setMq(null);
        return;
      }
    }
    if (e.key === "Enter" && !e.shiftKey && !e.nativeEvent.isComposing) {
      e.preventDefault();
      if (!pending && uploading === 0) void submit().catch(() => undefined);
    }
  }

  return (
    <div className="relative flex flex-col gap-2 border-t border-border bg-surface p-3">
      {replyTo ? (
        <div className="flex items-center gap-2 border-l-2 border-primary bg-background py-1 pr-1 pl-2 text-table" data-testid="reply-bar">
          <Reply size={16} strokeWidth={1.5} aria-hidden className="shrink-0 text-primary" />
          <span className="min-w-0 flex-1 truncate">
            <span className="font-medium">{replyTo.senderName}:</span> {replyTo.text ?? t("deleted")}
          </span>
          <Button variant="icon" size="sm" icon={X} aria-label={t("cancelReply")} onClick={onCancelReply} />
        </div>
      ) : null}
      {suggestions.length > 0 ? (
        <ul
          role="listbox"
          aria-label={t("mentionList")}
          className="absolute bottom-full left-3 z-10 mb-1 w-72 overflow-hidden rounded-control border border-border bg-surface shadow-overlay"
        >
          {suggestions.map((p, i) => (
            <li key={p.id} role="option" aria-selected={i === active}>
              <button
                type="button"
                onMouseDown={(e) => (e.preventDefault(), pickPerson(p))}
                className={cn("flex w-full flex-col px-3 py-1.5 text-left hover:bg-background", i === active && "bg-primary-soft")}
              >
                <span className="text-table">{p.fullName}</span>
                <span className="text-caption text-text-secondary">{[p.roleName, p.branchName].filter(Boolean).join(" · ")}</span>
              </button>
            </li>
          ))}
        </ul>
      ) : null}
      {asTask ? (
        <div className="grid gap-2 md:grid-cols-[1fr_14rem]">
          <TextField
            label={t("taskTitle")}
            value={title}
            onChange={setTitle}
            maxLength={200}
            error={error && !title.trim() ? error : undefined}
          />
          <div className="flex flex-col gap-1">
            <label htmlFor={`${id}-due`} className="text-table text-text-secondary">
              {t("due")}
            </label>
            <input
              id={`${id}-due`}
              type="datetime-local"
              value={due}
              onChange={(e) => setDue(e.target.value)}
              className="h-control-md rounded-control border border-border bg-surface px-3 text-body focus:border-primary focus:outline-2 focus:outline-offset-2 focus:outline-primary"
            />
          </div>
        </div>
      ) : null}
      {error && (!asTask || title.trim()) ? (
        <p role="alert" className="text-table text-danger">
          {error}
        </p>
      ) : null}
      {files.length > 0 || uploading > 0 ? (
        <ul className="flex flex-wrap gap-2" aria-label={t("attachments")}>
          {files.map((f) => (
            <li key={f.id} className="flex items-center gap-1 rounded-control border border-border bg-background py-1 pr-1 pl-2 text-table">
              {f.image ? <ImageIcon size={16} strokeWidth={1.5} aria-hidden /> : <FileText size={16} strokeWidth={1.5} aria-hidden />}
              <span className="max-w-48 truncate">{f.fileName}</span>
              <span className="text-text-secondary">{formatSize(f.sizeBytes)}</span>
              <button
                type="button"
                aria-label={t("removeFile", { name: f.fileName })}
                onClick={() => setFiles((prev) => prev.filter((x) => x.id !== f.id))}
                className="rounded-control p-1 text-text-secondary hover:bg-surface hover:text-text-primary"
              >
                <X size={14} strokeWidth={1.5} aria-hidden />
              </button>
            </li>
          ))}
          {uploading > 0 ? <li className="py-1 text-table text-text-secondary">{t("uploading")}</li> : null}
        </ul>
      ) : null}
      <div className="flex items-end gap-2">
        <input ref={fileRef} type="file" multiple hidden onChange={(e) => void pick(e.target.files)} data-testid="message-file" />
        <Button variant="icon" aria-label={t("attach")} title={t("attach")} icon={Paperclip} onClick={() => fileRef.current?.click()} />
        {allowTask ? (
          <button
            type="button"
            aria-pressed={asTask}
            title={t("asTask")}
            onClick={() => setAsTask((v) => !v)}
            className={cn(
              "flex h-control-md shrink-0 items-center gap-1 rounded-control px-2 text-table",
              asTask ? "bg-primary-soft text-link" : "text-text-secondary hover:bg-background",
            )}
          >
            <ClipboardList size={18} strokeWidth={1.5} aria-hidden />
            <span className="max-md:hidden">{t("asTask")}</span>
          </button>
        ) : null}
        <label htmlFor={`${id}-text`} className="sr-only">
          {asTask ? t("taskBody") : (placeholder ?? t("messagePlaceholder"))}
        </label>
        <textarea
          id={`${id}-text`}
          ref={textRef}
          rows={1}
          autoFocus={autoFocus}
          value={text}
          maxLength={4000}
          onChange={(e) => onChangeText(e.target.value, e.target.selectionStart)}
          onBlur={() => setMq(null)}
          aria-autocomplete={mentionScope ? "list" : undefined}
          onKeyDown={onKey}
          placeholder={asTask ? t("taskBody") : (placeholder ?? (mentionScope ? t("messagePlaceholderMention") : t("messagePlaceholder")))}
          className="max-h-40 min-h-control-md flex-1 resize-y rounded-control border border-border bg-surface px-3 py-2 text-body focus:border-primary focus:outline-2 focus:outline-offset-2 focus:outline-primary"
        />
        {!asTask && !text.trim() && files.length === 0 ? (
          <VoiceButton
            disabled={pending}
            onRecorded={(f) => onSend({ kind: "MESSAGE", fileIds: [f.id], replyToId: replyTo?.id }).then(() => onCancelReply?.())}
          />
        ) : null}
        <Button icon={Send} loading={pending} disabled={uploading > 0} onClick={() => void submit().catch(() => undefined)}>
          {t("send")}
        </Button>
      </div>
    </div>
  );
}
