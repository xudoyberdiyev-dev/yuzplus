"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { LifeBuoy, Plus, Send } from "lucide-react";
import { useTranslations } from "next-intl";
import Link from "next/link";
import { useState } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { EmptyState, ErrorState, ForbiddenState, Skeleton } from "@/components/ui/system-states";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { ensureCsrf } from "@/features/auth/session";
import { useFeature } from "@/features/auth/use-feature";
import { STATUS_LOOK, asPublicEvent, asStatus, canCustomerWrite } from "@/features/platform/support";
import { SupportAccessCard } from "@/features/support-access/support-access-card";
import { ApiError, api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { cn } from "@/lib/cn";
import { formatDateTime } from "@/lib/format";

/** SA5-1: kompaniya ichidan «Yordam» — 100+ qoʻllab-quvvatlashga murojaat va javoblar («Yangi imkoniyatlar» kaliti ortida). */
export type CompanyTicketRow = components["schemas"]["CompanyTicketRow"];
export type CompanyTicketDetail = components["schemas"]["CompanyTicketDetail"];

const KEY = ["helpdesk"] as const;

type HelpdeskT = ReturnType<typeof useTranslations<"helpdesk">>;

function eventText(t: HelpdeskT, event: string | null | undefined, to: string | undefined): string {
  const ev = asPublicEvent(event);
  const st = asStatus(to);
  return ev === "STATUS" ? t("ev_STATUS", { to: st ? t(`st_${st}`) : "" }) : t(`ev_${ev}`);
}

function useTickets(enabled: boolean) {
  return useQuery({ queryKey: [...KEY, "list"], queryFn: () => unwrap(api.GET("/api/support/tickets")), enabled });
}

function useTicket(id: number | null) {
  return useQuery({
    queryKey: [...KEY, "ticket", id],
    queryFn: () => unwrap(api.GET("/api/support/tickets/{id}", { params: { path: { id: id ?? 0 } } })),
    enabled: id != null,
  });
}

/** Profil sahifasidagi havola (kalit yoqilgan boʻlsa). */
export function HelpdeskLinkCard() {
  const t = useTranslations("helpdesk");
  const on = useFeature("new_features");
  if (!on) return null;
  return (
    <Card title={t("title")}>
      <p className="mb-3 text-body text-text-secondary">{t("linkBody")}</p>
      <Link href="/help" className="inline-flex items-center gap-2 text-body font-medium text-link">
        <LifeBuoy size={16} strokeWidth={1.5} aria-hidden />
        {t("open")}
      </Link>
    </Card>
  );
}

export function HelpdeskPage() {
  const t = useTranslations("helpdesk");
  const on = useFeature("new_features");
  const qc = useQueryClient();
  const list = useTickets(on);
  const [selected, setSelected] = useState<number | null>(null);
  const [creating, setCreating] = useState(false);
  const [subject, setSubject] = useState("");
  const [body, setBody] = useState("");
  const create = useMutation({
    mutationFn: async () => {
      await ensureCsrf();
      return unwrap(api.POST("/api/support/tickets", { body: { subject: subject.trim(), body: body.trim() } }));
    },
    onSuccess: (r) => {
      setCreating(false);
      setSubject("");
      setBody("");
      setSelected(r.id);
      toast({ tone: "success", title: t("sent") });
      void qc.invalidateQueries({ queryKey: KEY });
    },
    onError: (e) => toast({ tone: "danger", title: t("failed"), description: e instanceof ApiError ? e.message : undefined }),
  });

  if (!on || (list.error instanceof ApiError && list.error.isForbidden)) return <ForbiddenState description={t("off")} />;

  return (
    <div className="flex max-w-6xl flex-col gap-6">
      <div className="grid grid-cols-1 items-start gap-4 lg:grid-cols-[360px_minmax(0,1fr)]">
        <div className="flex flex-col gap-3">
          <div className="flex items-center justify-between gap-3">
            <h1 className="text-page-title">{t("title")}</h1>
            <Button icon={Plus} onClick={() => setCreating(true)}>
              {t("new")}
            </Button>
          </div>
          <p className="text-caption text-text-secondary">{t("whoSees")}</p>
          {list.isPending ? (
            <Skeleton className="h-48 w-full" />
          ) : list.isError ? (
            <ErrorState error={list.error} onRetry={() => void list.refetch()} />
          ) : list.data.length === 0 ? (
            <EmptyState icon={LifeBuoy} title={t("emptyTitle")} description={t("emptyBody")} />
          ) : (
            <ul className="flex flex-col gap-2">
              {list.data.map((r) => {
                const st = STATUS_LOOK[r.status];
                return (
                  <li key={r.id}>
                    <button
                      type="button"
                      onClick={() => {
                        setSelected(r.id);
                        setCreating(false);
                      }}
                      aria-current={r.id === selected ? "true" : undefined}
                      className={cn(
                        "flex w-full flex-col gap-1 rounded-control border px-3 py-2 text-left",
                        r.id === selected ? "border-primary bg-primary-soft" : "border-border bg-surface hover:bg-background",
                      )}
                    >
                      <span className="flex items-center gap-2 text-caption text-text-secondary">
                        #{r.id}
                        <span className="ml-auto">{formatDateTime(new Date(r.lastMessageAt))}</span>
                      </span>
                      <span className="truncate text-body font-medium">{r.subject}</span>
                      <Badge tone={st.tone} icon={st.icon}>
                        {t(`st_${r.status}`)}
                      </Badge>
                    </button>
                  </li>
                );
              })}
            </ul>
          )}
        </div>
        {creating ? (
          <Card title={t("new")}>
            <div className="flex flex-col gap-3">
              <TextField label={t("subject")} value={subject} onChange={setSubject} maxLength={200} required />
              <label className="text-caption font-medium" htmlFor="hd-body">
                {t("body")}
              </label>
              <textarea
                id="hd-body"
                value={body}
                maxLength={4000}
                onChange={(e) => setBody(e.target.value)}
                placeholder={t("bodyPh")}
                className="min-h-[120px] rounded-control border border-border bg-surface px-3 py-2 text-body focus:border-primary focus:outline-none"
              />
              <div className="flex justify-end gap-2">
                <Button variant="secondary" onClick={() => setCreating(false)}>
                  {t("cancel")}
                </Button>
                <Button icon={Send} disabled={!subject.trim() || !body.trim()} loading={create.isPending} onClick={() => create.mutate()}>
                  {t("send")}
                </Button>
              </div>
            </div>
          </Card>
        ) : selected != null ? (
          <Conversation key={selected} id={selected} />
        ) : (
          <EmptyState icon={LifeBuoy} title={t("noSelTitle")} description={t("noSelBody")} />
        )}
      </div>
      {/* SA5-2: Direktor / Bosh administrator — yordam xizmatiga kirish ruxsati */}
      <SupportAccessCard />
    </div>
  );
}

function Conversation({ id }: { id: number }) {
  const t = useTranslations("helpdesk");
  const qc = useQueryClient();
  const d = useTicket(id);
  const [text, setText] = useState("");
  const write = useMutation({
    mutationFn: async () => {
      await ensureCsrf();
      return unwrap(api.POST("/api/support/tickets/{id}/messages", { params: { path: { id } }, body: { body: text.trim() } }));
    },
    onSuccess: () => {
      setText("");
      void qc.invalidateQueries({ queryKey: KEY });
    },
    onError: (e) => toast({ tone: "danger", title: t("failed"), description: e instanceof ApiError ? e.message : undefined }),
  });
  if (d.isPending) return <Skeleton className="h-64 w-full" />;
  if (d.isError) return <ErrorState error={d.error} onRetry={() => void d.refetch()} />;
  const tk = d.data;
  const st = STATUS_LOOK[tk.status];
  return (
    <Card title={`#${tk.id} · ${tk.subject}`}>
      <div className="mb-3">
        <Badge tone={st.tone} icon={st.icon}>
          {t(`st_${tk.status}`)}
        </Badge>
      </div>
      <ol className="flex flex-col gap-3">
        {tk.messages.map((m) =>
          m.kind === "SYSTEM" ? (
            <li key={m.id} className="text-center text-caption text-text-secondary">
              {eventText(t, m.event, m.params.to)} · {formatDateTime(new Date(m.createdAt))}
            </li>
          ) : (
            <li key={m.id} className={cn("flex flex-col gap-1", m.kind === "STAFF" ? "items-start" : "items-end")}>
              <span className="text-caption text-text-secondary">
                {m.kind === "STAFF" ? (m.authorName ? t("staff", { name: m.authorName }) : t("staffNoName")) : (m.authorName ?? "")} ·{" "}
                {formatDateTime(new Date(m.createdAt))}
              </span>
              <div
                className={cn(
                  "max-w-[85%] whitespace-pre-wrap rounded-card px-3 py-2 text-body",
                  m.kind === "STAFF" ? "bg-primary-soft" : "bg-background",
                )}
              >
                {m.body}
              </div>
            </li>
          ),
        )}
      </ol>
      {canCustomerWrite(tk.status) ? (
        <div className="mt-4 flex flex-col gap-2">
          <label className="sr-only" htmlFor="hd-reply">
            {t("replyPh")}
          </label>
          <textarea
            id="hd-reply"
            value={text}
            maxLength={4000}
            onChange={(e) => setText(e.target.value)}
            placeholder={t("replyPh")}
            className="min-h-[80px] rounded-control border border-border bg-surface px-3 py-2 text-body focus:border-primary focus:outline-none"
          />
          <div className="flex justify-end">
            <Button icon={Send} disabled={!text.trim()} loading={write.isPending} onClick={() => write.mutate()}>
              {t("write")}
            </Button>
          </div>
        </div>
      ) : (
        <p className="mt-4 text-caption text-text-secondary">{t("closed")}</p>
      )}
    </Card>
  );
}
