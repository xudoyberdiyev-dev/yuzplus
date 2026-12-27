"use client";

import { useTranslations } from "next-intl";
import { ClipboardList, Clock, MessageSquarePlus, MessagesSquare } from "lucide-react";
import { usePathname, useRouter, useSearchParams } from "next/navigation";
import { useState } from "react";
import { Avatar } from "@/components/ui/avatar";
import { Button } from "@/components/ui/button";
import { Checkbox } from "@/components/ui/selection-controls";
import { Select } from "@/components/ui/select";
import { EmptyState, ErrorState, ForbiddenState, NoResultsState, Skeleton } from "@/components/ui/system-states";
import { Tabs } from "@/components/ui/tabs";
import { TextField } from "@/components/ui/text-field";
import { useMe } from "@/features/auth/session";
import { useSupportActive } from "@/features/support-access/support-session-banner";
import { cn } from "@/lib/cn";
import { formatDate, formatDateTime, formatTime } from "@/lib/format";
import {
  MESSAGES_USE,
  useMessageSearch,
  useTasks,
  useThreads,
  useUnread,
  type SearchResult,
  type TaskScope,
  type TaskStatus,
  type ThreadSummary,
} from "./api";
import { Conversation, TaskBadge } from "./conversation";
import { threadAvatarName, threadTitle } from "./labels";
import { NewMessage } from "./new-message";

type View = "chats" | "tasks";

/** O12 «Xabarlar»: chapda suhbatlar (yoki topshiriqlar), oʻngda suhbat. Telefonda — bittadan. Holat URL'da (?thread=, ?view=tasks). */
export function MessagesPage() {
  const t = useTranslations("chat");
  const me = useMe();
  const router = useRouter();
  const pathname = usePathname();
  const params = useSearchParams();
  const threadId = params.get("thread") ? Number(params.get("thread")) : null;
  const focusId = params.get("m") ? Number(params.get("m")) : null;
  const view: View = params.get("view") === "tasks" ? "tasks" : "chats";
  const [composing, setComposing] = useState(false);
  const permitted = me.data?.permissions.includes(MESSAGES_USE) ?? false;
  // SA5-2: nomidan kirish seansida ruxsat bergan xodimning shaxsiy suhbatlari ochilmaydi
  const support = useSupportActive();
  const allowed = permitted && support === false;
  const unread = useUnread(allowed);

  function go(next: { thread?: number | null; view?: View; message?: number | null }) {
    const sp = new URLSearchParams(params.toString());
    if (next.message != null) sp.set("m", String(next.message));
    else sp.delete("m");
    if (next.thread !== undefined) {
      if (next.thread == null) sp.delete("thread");
      else sp.set("thread", String(next.thread));
    }
    if (next.view !== undefined) {
      if (next.view === "chats") sp.delete("view");
      else sp.set("view", next.view);
    }
    const qs = sp.toString();
    router.replace(qs ? `${pathname}?${qs}` : pathname, { scroll: false });
  }

  if (support === true) return <ForbiddenState description={t("supportPrivate")} />;
  if (me.data && !permitted) return <ForbiddenState />;
  if (!allowed) return null;

  return (
    <div className="flex min-h-0 flex-1 overflow-hidden">
      <aside
        className={cn(
          "flex w-full min-w-0 flex-col border-r border-border bg-surface md:w-96 md:shrink-0",
          threadId != null && "max-md:hidden",
        )}
      >
        <div className="flex items-center justify-between gap-2 px-4 pt-4">
          <h1 className="text-section-title">{t("title")}</h1>
          <Button variant="secondary" icon={MessageSquarePlus} onClick={() => setComposing(true)}>
            {t("newMessage")}
          </Button>
        </div>
        <div className="px-4">
          <Tabs
            aria-label={t("title")}
            value={view}
            onChange={(k) => go({ view: k as View })}
            items={[
              { key: "chats", label: t("chats"), icon: MessagesSquare, count: unread.data?.messages || undefined },
              { key: "tasks", label: t("tasks"), icon: ClipboardList, count: unread.data?.openTasks || undefined },
            ]}
          />
        </div>
        {view === "chats" ? (
          <ThreadList activeId={threadId} onOpen={(id, message) => go({ thread: id, message })} onCompose={() => setComposing(true)} />
        ) : (
          <TaskList activeThread={threadId} onOpen={(id) => go({ thread: id })} />
        )}
      </aside>
      <div className={cn("flex min-w-0 flex-1 flex-col", threadId == null && "max-md:hidden")}>
        {threadId != null ? (
          <Conversation key={`${threadId}-${focusId ?? ""}`} threadId={threadId} focusId={focusId} onBack={() => go({ thread: null })} />
        ) : (
          <div className="flex flex-1 items-center justify-center bg-background">
            <EmptyState icon={MessagesSquare} title={t("pickThread")} description={t("pickThreadHint")} />
          </div>
        )}
      </div>
      <NewMessage
        open={composing}
        onClose={() => setComposing(false)}
        onCreated={(id) => {
          setComposing(false);
          go({ thread: id, view: "chats" });
        }}
      />
    </div>
  );
}

function when(iso: string): string {
  const d = new Date(iso);
  return formatDate(d) === formatDate(new Date()) ? formatTime(d) : formatDate(d);
}

function ThreadList({
  activeId,
  onOpen,
  onCompose,
}: {
  activeId: number | null;
  onOpen: (id: number, message?: number) => void;
  onCompose: () => void;
}) {
  const t = useTranslations("chat");
  const [q, setQ] = useState("");
  const list = useThreads(q);
  const found = useMessageSearch(q);
  const searching = q.trim().length >= 2;
  const items = list.data?.items ?? [];
  const hits = searching ? (found.data?.hits ?? []) : [];
  return (
    <>
      <div className="px-4 py-3">
        <TextField variant="search" label={t("search")} value={q} onChange={setQ} placeholder={t("searchPlaceholder")} />
      </div>
      <div className="min-h-0 flex-1 overflow-y-auto">
        {list.isPending ? (
          <div className="flex flex-col gap-2 px-4">
            {[0, 1, 2, 3].map((i) => (
              <Skeleton key={i} className="h-14 w-full" />
            ))}
          </div>
        ) : list.error ? (
          <ErrorState error={list.error} onRetry={() => void list.refetch()} />
        ) : items.length === 0 && hits.length === 0 ? (
          q.trim() ? (
            <NoResultsState onClearFilters={() => setQ("")} />
          ) : (
            <EmptyState
              icon={MessagesSquare}
              title={t("emptyTitle")}
              description={t("emptyHint")}
              action={
                <Button variant="secondary" icon={MessageSquarePlus} onClick={onCompose}>
                  {t("newMessage")}
                </Button>
              }
            />
          )
        ) : (
          <>
            {searching && items.length > 0 ? <h2 className="px-4 pt-2 pb-1 text-caption text-text-secondary">{t("searchChats")}</h2> : null}
            <ul>
              {items.map((th) => (
                <ThreadRow key={th.id} th={th} active={th.id === activeId} onOpen={() => onOpen(th.id)} />
              ))}
            </ul>
            {hits.length > 0 && found.data ? <SearchHits result={found.data} term={q.trim()} onOpen={onOpen} /> : null}
          </>
        )}
      </div>
    </>
  );
}

/** Topilgan soʻzni ajratib koʻrsatish. */
function Highlight({ text, term }: { text: string; term: string }) {
  const i = text.toLocaleLowerCase().indexOf(term.toLocaleLowerCase());
  if (i < 0 || !term) return <>{text}</>;
  return (
    <>
      {text.slice(0, i)}
      <mark className="rounded-sm bg-warning-bg px-0.5 text-text-primary">{text.slice(i, i + term.length)}</mark>
      {text.slice(i + term.length)}
    </>
  );
}

/** CHT-4: xabarlar ichidan topilganlar — qaysi suhbatda, kim, qachon; bosilsa — oʻsha joyga oʻtadi. */
function SearchHits({ result, term, onOpen }: { result: SearchResult; term: string; onOpen: (id: number, message?: number) => void }) {
  const t = useTranslations("chat");
  const threads = new Map(result.threads.map((th) => [th.id, th]));
  return (
    <section aria-label={t("searchMessages")} data-testid="search-hits">
      <h2 className="px-4 pt-3 pb-1 text-caption text-text-secondary">{t("searchMessages")}</h2>
      <ul>
        {result.hits.map((h) => {
          const th = threads.get(h.threadId);
          return (
            <li key={h.messageId}>
              <button
                type="button"
                onClick={() => onOpen(h.threadId, h.messageId)}
                className="flex w-full flex-col gap-0.5 border-b border-border px-4 py-2 text-left hover:bg-background"
              >
                <span className="truncate text-table">
                  <span className="font-medium">{th ? threadTitle(th, t) : ""}</span>
                  <span className="text-text-secondary">
                    {" "}
                    · {formatDate(new Date(h.createdAt)).slice(0, 5)} · {h.senderName}
                  </span>
                </span>
                <span className="line-clamp-2 text-table text-text-secondary">
                  <Highlight text={h.snippet} term={term} />
                </span>
              </button>
            </li>
          );
        })}
      </ul>
    </section>
  );
}

function ThreadRow({ th, active, onOpen }: { th: ThreadSummary; active: boolean; onOpen: () => void }) {
  const t = useTranslations("chat");
  const title = threadTitle(th, t);
  const preview = th.lastText == null ? t("deleted") : `${th.lastKind === "TASK" ? `${t("task")}: ` : ""}${th.lastText}`;
  return (
    <li>
      <button
        type="button"
        onClick={onOpen}
        aria-current={active || undefined}
        className={cn(
          "flex w-full items-center gap-3 border-b border-border px-4 py-3 text-left hover:bg-background",
          active && "bg-primary-soft hover:bg-primary-soft",
        )}
      >
        <Avatar name={threadAvatarName(th, t)} decorative />
        <span className="min-w-0 flex-1">
          <span className="flex items-baseline justify-between gap-2">
            <span className={cn("truncate", th.unread > 0 && "font-medium")}>{title}</span>
            <time dateTime={th.lastMessageAt} className="shrink-0 text-caption text-text-secondary">
              {when(th.lastMessageAt)}
            </time>
          </span>
          <span className="flex items-center justify-between gap-2">
            <span className={cn("truncate text-table", th.unread > 0 ? "text-text-primary" : "text-text-secondary")}>
              {th.kind === "GROUP" && th.lastSenderName ? `${th.lastSenderName}: ` : ""}
              {preview}
            </span>
            {th.unread > 0 ? (
              <span
                className="min-w-5 shrink-0 rounded-full bg-primary-button px-1.5 text-center text-caption leading-5 text-white"
                aria-label={t("unreadCount", { n: th.unread })}
              >
                {th.unread > 99 ? "99+" : th.unread}
              </span>
            ) : null}
          </span>
        </span>
      </button>
    </li>
  );
}

const STATUSES: TaskStatus[] = ["NEW", "IN_PROGRESS", "DONE", "CANCELLED"];

function TaskList({ activeThread, onOpen }: { activeThread: number | null; onOpen: (threadId: number) => void }) {
  const t = useTranslations("chat");
  const [scope, setScope] = useState<TaskScope>("MINE");
  const [status, setStatus] = useState<TaskStatus | null>(null);
  const [overdue, setOverdue] = useState(false);
  const list = useTasks(scope, status, overdue);
  const items = list.data ?? [];
  const filtered = status != null || overdue;
  return (
    <>
      <div className="flex flex-col gap-3 px-4 py-3">
        <div className="flex gap-1 rounded-control bg-background p-1" role="group" aria-label={t("tasks")}>
          {(["MINE", "GIVEN"] as const).map((s) => (
            <button
              key={s}
              type="button"
              aria-pressed={scope === s}
              onClick={() => setScope(s)}
              className={cn(
                "flex-1 rounded-control px-3 py-1.5 text-table",
                scope === s ? "bg-surface font-medium shadow-overlay" : "text-text-secondary hover:text-text-primary",
              )}
            >
              {t(s === "MINE" ? "tasksMine" : "tasksGiven")}
            </button>
          ))}
        </div>
        <div className="flex items-end gap-3">
          <Select
            className="flex-1"
            size="sm"
            label={t("statusFilter")}
            value={status}
            onChange={(v) => setStatus(v as TaskStatus | null)}
            options={STATUSES.map((s) => ({ value: s, label: t(`status.${s}`) }))}
            placeholder={t("allStatuses")}
          />
          <Checkbox className="pb-1.5" label={t("overdueOnly")} checked={overdue} onChange={setOverdue} />
        </div>
      </div>
      <div className="min-h-0 flex-1 overflow-y-auto">
        {list.isPending ? (
          <div className="flex flex-col gap-2 px-4">
            {[0, 1, 2].map((i) => (
              <Skeleton key={i} className="h-16 w-full" />
            ))}
          </div>
        ) : list.error ? (
          <ErrorState error={list.error} onRetry={() => void list.refetch()} />
        ) : items.length === 0 ? (
          filtered ? (
            <NoResultsState onClearFilters={() => (setStatus(null), setOverdue(false))} />
          ) : (
            <EmptyState icon={ClipboardList} title={t("noTasks")} description={t(scope === "MINE" ? "noTasksMine" : "noTasksGiven")} />
          )
        ) : (
          <ul>
            {items.map((task) => (
              <li key={task.messageId}>
                <button
                  type="button"
                  onClick={() => onOpen(task.threadId)}
                  aria-current={task.threadId === activeThread || undefined}
                  className={cn(
                    "flex w-full flex-col gap-1 border-b border-border px-4 py-3 text-left hover:bg-background",
                    task.threadId === activeThread && "bg-primary-soft hover:bg-primary-soft",
                  )}
                >
                  <span className="flex items-start justify-between gap-2">
                    <span className="font-medium break-words">{task.title}</span>
                    <TaskBadge status={task.status} />
                  </span>
                  <span className="text-table text-text-secondary">
                    {scope === "MINE"
                      ? t("from", { name: task.senderName })
                      : t("toNames", {
                          names: task.assignees
                            .slice(0, 3)
                            .map((a) => a.fullName)
                            .join(", "),
                          rest: Math.max(0, task.assignees.length - 3),
                        })}
                  </span>
                  {task.dueAt ? (
                    <span className={cn("flex items-center gap-1 text-caption", task.overdue ? "text-danger" : "text-text-secondary")}>
                      <Clock size={14} strokeWidth={1.5} aria-hidden />
                      {t("dueAt", { date: formatDateTime(new Date(task.dueAt)) })}
                      {task.overdue ? ` · ${t("overdue")}` : ""}
                    </span>
                  ) : null}
                </button>
              </li>
            ))}
          </ul>
        )}
      </div>
    </>
  );
}
