"use client";

import { useTranslations } from "next-intl";
import { MessageSquareText } from "lucide-react";
import { useEffect, useState } from "react";
import { EmptyState, ErrorState, ForbiddenState, Skeleton } from "@/components/ui/system-states";
import { toast } from "@/components/ui/toast";
import { useMe } from "@/features/auth/session";
import { ApiError } from "@/lib/api/client";
import { MESSAGES_USE, markRead, useComment, useDocComments, useDocCommentCount, type DocType, type FileInfo } from "./api";
import { Composer, type ReplyTarget } from "./composer";
import { Bubble, ImagePreview, flashMessage, replyTarget } from "./conversation";

/** Karta tabi nomi: «Izohlar · 3». */
export function useCommentsTabLabel(type: DocType, id: number | null | undefined): string {
  const t = useTranslations("chat");
  const me = useMe();
  const allowed = me.data?.permissions.includes(MESSAGES_USE) ?? false;
  const count = useDocCommentCount(type, id ?? 0, allowed && id != null);
  const n = count.data?.count ?? 0;
  return n > 0 ? t("commentsTabCount", { n }) : t("commentsTab");
}

/**
 * CHT-1 (egasi 11.12.2026): hujjat ichidagi izohlar — buyurtma, kirim, KK va mijoz kartasida. Gap hujjatga bogʻlanib qoladi;
 * hujjatni koʻrish huquqi bor har kim koʻradi va yozadi (server tekshiradi). @ — xodimni belgilash, javob berish, ovozli xabar.
 */
export function DocComments({ type, id }: { type: DocType; id: number }) {
  const t = useTranslations("chat");
  const me = useMe();
  const allowed = me.data?.permissions.includes(MESSAGES_USE) ?? false;
  const q = useDocComments(type, id, allowed);
  const comment = useComment(type, id);
  const [replyTo, setReplyTo] = useState<ReplyTarget | null>(null);
  const [preview, setPreview] = useState<FileInfo | null>(null);
  const threadId = q.data?.threadId ?? null;
  const lastId = q.data?.messages.at(-1)?.id;

  useEffect(() => {
    if (threadId != null && lastId != null) void markRead(threadId, lastId).catch(() => undefined);
  }, [threadId, lastId]);

  if (me.data && !allowed) return <ForbiddenState />;
  if (q.isPending) {
    return (
      <div className="flex flex-col gap-3 p-4">
        <Skeleton className="h-14 w-2/3" />
        <Skeleton className="ml-auto h-14 w-2/3" />
      </div>
    );
  }
  if (q.error) {
    if (q.error instanceof ApiError && q.error.status === 404) return <ForbiddenState />;
    return <ErrorState error={q.error} onRetry={() => void q.refetch()} />;
  }
  const messages = q.data.messages;
  const myId = me.data?.id;

  return (
    <section
      aria-label={t("commentsTab")}
      className="flex flex-col rounded-card border border-border bg-surface"
      data-testid="doc-comments"
    >
      <div className="flex max-h-[60vh] min-h-40 flex-col overflow-y-auto bg-background px-3 py-4">
        {messages.length === 0 ? (
          <EmptyState icon={MessageSquareText} title={t("commentsEmpty")} description={t("commentsEmptyHint")} />
        ) : (
          <ol className="flex flex-col gap-2">
            {messages.map((m, i) => (
              <li key={m.id} className="flex flex-col">
                <Bubble
                  m={m}
                  mine={m.senderId === myId}
                  showSender={m.senderId !== myId && messages[i - 1]?.senderId !== m.senderId}
                  group
                  myId={myId}
                  onPreview={setPreview}
                  onReply={(x) => setReplyTo(replyTarget(x))}
                  onJump={(mid) => {
                    if (!flashMessage(mid)) toast({ tone: "info", title: t("messageGone") });
                  }}
                />
              </li>
            ))}
          </ol>
        )}
      </div>
      <Composer
        key={`${type}-${id}`}
        pending={comment.isPending}
        allowTask={false}
        mentionScope={{ docType: type, docId: id }}
        replyTo={replyTo}
        onCancelReply={() => setReplyTo(null)}
        placeholder={t("commentPlaceholder")}
        onSend={(body) =>
          comment.mutateAsync(body).catch((e: unknown) => {
            toast({ tone: "danger", title: e instanceof ApiError && e.message ? e.message : t("sendFailed") });
            throw e;
          })
        }
      />
      <ImagePreview file={preview} onClose={() => setPreview(null)} />
    </section>
  );
}
