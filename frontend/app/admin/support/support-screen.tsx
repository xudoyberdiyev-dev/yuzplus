"use client";

import { Building2, CircleCheck, CirclePause, Inbox, Lock, MessageSquareText, Plus, Send, Timer } from "lucide-react";
import { useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useRef, useState, type KeyboardEvent } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Icon } from "@/components/ui/icon";
import { Modal } from "@/components/ui/modal";
import { Select } from "@/components/ui/select";
import { EmptyState, ErrorState, ForbiddenState, Skeleton } from "@/components/ui/system-states";
import { Tabs } from "@/components/ui/tabs";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { hasPlatformPermission, useCompanies, usePlatformMe } from "@/features/platform/api";
import { AppliedFilters, FilterMenu, FilterSearch, type AppliedFilter } from "@/features/platform/filter-menu";
import { PlatformPage } from "@/features/platform/platform-shell";
import {
  CHANNEL_ICON,
  PRIORITY_LOOK,
  STATUS_LOOK,
  SUPPORT_CHANNELS,
  SUPPORT_PRIORITIES,
  STAFF_CHANNELS,
  SUPPORT_SEGMENTS,
  SUPPORT_STATUSES,
  defaultReplyNext,
  durationParts,
  groupTickets,
  isOpen,
  replyNextOptions,
  slaLook,
  statusActions,
  asChannel,
  asEvent,
  asPriority,
  asStatus,
  shortStamp,
  type SupportPriority,
  type SupportChannel,
  type SupportSegment,
  type SupportStatus,
} from "@/features/platform/support";
import {
  useSupportAssign,
  useSupportCreate,
  useSupportReply,
  useSupportStaff,
  useSupportStatus,
  useSupportTicket,
  useSupportTickets,
  type SupportMessage,
  type SupportTicketRow,
} from "@/features/platform/support-api";
import { ApiError } from "@/lib/api/client";
import { cn } from "@/lib/cn";
import { formatDate, formatDateTime } from "@/lib/format";

/**
 * SA5-1: «Qoʻllab-quvvatlash» (dizayn `design/superadmin/Qoʻllab-quvvatlash.dc.html`): chapda murojaatlar (segment, qidiruv, holat va
 * ustuvorlik filtri, SLA belgisi), oʻrtada suhbat va javob/ichki eslatma, oʻngda murojaat maʼlumoti (masʼul, holat). Kompaniya nomidan
 * kirish — SA5-2.
 */
export function SupportScreen() {
  const t = useTranslations("platform");
  const router = useRouter();
  const me = usePlatformMe();
  const unauthorized = me.error instanceof ApiError && me.error.isUnauthorized;
  const canWork = me.data ? hasPlatformPermission(me.data, "support.work") : false;
  const canAssign = me.data ? hasPlatformPermission(me.data, "support.assign") : false;
  const [segment, setSegment] = useState<SupportSegment>("ALL");
  const [status, setStatus] = useState<SupportStatus | null>(null);
  const [priority, setPriority] = useState<SupportPriority | null>(null);
  const [channel, setChannel] = useState<SupportChannel | null>(null);
  const [q, setQ] = useState("");
  const [selected, setSelected] = useState<number | null>(null);
  const [creating, setCreating] = useState(false);
  // «bugun» — roʻyxatdagi qisqa vaqt uchun; har daqiqada yangilanadi (yarim tundan keyin kecha «24.11» koʻrinishiga oʻtsin)
  const today = useToday();
  const list = useSupportTickets(
    { segment, status: status ?? undefined, priority: priority ?? undefined, channel: channel ?? undefined, q: q.trim() || undefined },
    me.isSuccess && canWork,
  );

  useEffect(() => {
    if (unauthorized) router.replace("/admin/login");
  }, [unauthorized, router]);

  const forbidden = (me.isSuccess && !canWork) || (list.error instanceof ApiError && list.error.isForbidden);
  const counts = list.data?.counts;
  const groups = groupTickets(list.data?.tickets ?? []);
  const appliedFilters: AppliedFilter[] = [];
  if (status)
    appliedFilters.push({ key: "status", label: t("supStatus"), value: t(STATUS_LOOK[status].key), onClear: () => setStatus(null) });
  if (priority)
    appliedFilters.push({
      key: "priority",
      label: t("supPriority"),
      value: t(PRIORITY_LOOK[priority].key),
      onClear: () => setPriority(null),
    });
  if (channel)
    appliedFilters.push({ key: "channel", label: t("supChannel"), value: t(`sup_ch_${channel}`), onClear: () => setChannel(null) });

  return (
    <PlatformPage login={me.data?.login} active="support">
      <div className="flex flex-col gap-[16px] p-[16px] md:p-[24px]">
        {/* Dizayn: «Murojaatlar» sarlavhasi chap ustun ichida; ustun koʻrinmaganda (xato, ruxsat yoʻq) — sahifa tepasida */}
        {(me.isError && !unauthorized) || forbidden ? <h1 className="text-page-title text-text-primary">{t("supTitle")}</h1> : null}
        {creating ? (
          <CreateTicketModal
            onClose={() => setCreating(false)}
            onCreated={(id) => {
              setCreating(false);
              setSelected(id);
            }}
          />
        ) : null}
        {me.isError && !unauthorized ? (
          <ErrorState error={me.error} onRetry={() => void me.refetch()} />
        ) : forbidden ? (
          <ForbiddenState description={t("supForbidden")} />
        ) : (
          <div className="grid min-h-[600px] grid-cols-1 gap-[16px] lg:grid-cols-[360px_minmax(0,1fr)_300px]">
            <section
              className="flex min-w-0 flex-col gap-[12px] rounded-card border border-border bg-surface p-[12px]"
              aria-label={t("supListLabel")}
            >
              <div className="flex items-center justify-between gap-[8px]">
                <h1 className="text-section-title text-text-primary">{t("supTitle")}</h1>
                {canWork ? (
                  <Button variant="secondary" size="sm" icon={Plus} onClick={() => setCreating(true)}>
                    {t("supCreate")}
                  </Button>
                ) : null}
              </div>
              <Segments
                label={t("supSegments")}
                value={segment}
                onChange={setSegment}
                items={SUPPORT_SEGMENTS.map((s) => ({
                  key: s,
                  label: t(`sup_seg_${s}`),
                  count: counts ? (s === "MINE" ? counts.mine : s === "UNASSIGNED" ? counts.unassigned : counts.all) : undefined,
                }))}
              />
              <FilterSearch label={t("supSearch")} placeholder={t("supSearchPh")} value={q} onChange={setQ} />
              <div className="flex flex-wrap gap-[8px]">
                <FilterMenu
                  label={t("supStatus")}
                  options={SUPPORT_STATUSES.map((s) => ({ value: s, label: t(STATUS_LOOK[s].key) }))}
                  value={status ? [status] : []}
                  onChange={(v) => setStatus(asStatus(v[0]))}
                />
                <FilterMenu
                  label={t("supPriority")}
                  options={SUPPORT_PRIORITIES.map((p) => ({ value: p, label: t(PRIORITY_LOOK[p].key) }))}
                  value={priority ? [priority] : []}
                  onChange={(v) => setPriority(asPriority(v[0]))}
                />
                <FilterMenu
                  label={t("supChannel")}
                  options={SUPPORT_CHANNELS.map((c) => ({ value: c, label: t(`sup_ch_${c}`) }))}
                  value={channel ? [channel] : []}
                  onChange={(v) => setChannel(asChannel(v[0]))}
                />
              </div>
              <AppliedFilters
                items={appliedFilters}
                onClearAll={() => {
                  setStatus(null);
                  setPriority(null);
                  setChannel(null);
                }}
              />
              {list.isPending ? (
                <div className="flex flex-col gap-[8px]" aria-busy="true">
                  {[0, 1, 2, 3, 4, 5].map((i) => (
                    <Skeleton key={i} className="h-[72px]" />
                  ))}
                </div>
              ) : list.isError ? (
                <ErrorState title={t("supLoadErrorTitle")} description={t("supLoadErrorBody")} onRetry={() => void list.refetch()} />
              ) : groups.open.length + groups.done.length === 0 ? (
                <EmptyState
                  icon={Inbox}
                  title={segment === "MINE" ? t("supEmptyMineTitle") : t("supEmptyTitle")}
                  description={segment === "MINE" ? t("supEmptyMineBody") : t("supEmptyBody")}
                  action={
                    segment !== "ALL" ? (
                      <Button variant="secondary" onClick={() => setSegment("ALL")}>
                        {t("supShowAll")}
                      </Button>
                    ) : undefined
                  }
                />
              ) : (
                <div className="flex flex-col gap-[12px] overflow-y-auto">
                  {(
                    [
                      [t("supGroupOpen"), groups.open],
                      [t("supGroupDone"), groups.done],
                    ] as const
                  ).map(([title, rows]) =>
                    rows.length === 0 ? null : (
                      <div key={title} className="flex flex-col gap-[4px]">
                        <p className="text-caption font-medium text-text-secondary">
                          {title} · {rows.length}
                        </p>
                        {rows.map((r) => (
                          <TicketItem key={r.id} row={r} today={today} active={r.id === selected} onSelect={() => setSelected(r.id)} />
                        ))}
                      </div>
                    ),
                  )}
                </div>
              )}
            </section>
            {selected == null ? (
              <section className="lg:col-span-2">
                <EmptyState icon={MessageSquareText} title={t("supNoSelTitle")} description={t("supNoSelBody")} />
              </section>
            ) : (
              <TicketPanel key={selected} id={selected} canAssign={canAssign} />
            )}
          </div>
        )}
      </div>
    </PlatformPage>
  );
}

function SlaBadge({ row }: { row: Pick<SupportTicketRow, "sla" | "slaMinutes"> }) {
  const t = useTranslations("platform");
  const look = slaLook(row.sla);
  if (!look) return null;
  const p = durationParts(row.slaMinutes);
  const span = p.d > 0 ? t("supDurDays", { d: p.d }) : p.h > 0 ? t("supDurHours", { h: p.h, m: p.m }) : t("supDurMinutes", { m: p.m });
  return (
    <Badge tone={look.tone} icon={look.icon}>
      {t(look.key, { span })}
    </Badge>
  );
}

/** Bugungi sana (Asia/Tashkent, «27.12.2026»); daqiqada bir tekshiriladi, oʻzgarsa — qayta render. */
function useToday(): string {
  const [today, setToday] = useState(() => formatDate(new Date()));
  useEffect(() => {
    const id = window.setInterval(() => setToday(formatDate(new Date())), 60_000);
    return () => window.clearInterval(id);
  }, []);
  return today;
}

/** Dizayn: ixcham segment tugmalari (360 px ustunga sigʻadi); semantika — tablar. */
function Segments({
  label,
  items,
  value,
  onChange,
}: {
  label: string;
  items: { key: SupportSegment; label: string; count: number | undefined }[];
  value: SupportSegment;
  onChange: (k: SupportSegment) => void;
}) {
  const ref = useRef<HTMLDivElement>(null);
  // Tablar klaviaturasi (components/ui/tabs.tsx bilan bir xil): ←/→, Home/End; fokus faqat tanlangan tabda (roving tabIndex)
  function onKeyDown(e: KeyboardEvent<HTMLDivElement>) {
    const i = items.findIndex((it) => it.key === value);
    let next: SupportSegment | undefined;
    if (e.key === "ArrowRight") next = items[(i + 1) % items.length]?.key;
    else if (e.key === "ArrowLeft") next = items[(i - 1 + items.length) % items.length]?.key;
    else if (e.key === "Home") next = items[0]?.key;
    else if (e.key === "End") next = items[items.length - 1]?.key;
    if (!next) return;
    e.preventDefault();
    onChange(next);
    ref.current?.querySelector<HTMLButtonElement>(`[data-key="${next}"]`)?.focus();
  }
  return (
    <div ref={ref} role="tablist" aria-label={label} onKeyDown={onKeyDown} className="flex gap-[2px] rounded-control bg-background p-[2px]">
      {items.map((it) => {
        const on = it.key === value;
        return (
          <button
            key={it.key}
            data-key={it.key}
            type="button"
            role="tab"
            aria-selected={on}
            tabIndex={on ? 0 : -1}
            onClick={() => onChange(it.key)}
            className={cn(
              "flex flex-auto items-center justify-center gap-[4px] whitespace-nowrap rounded-control px-[6px] py-[6px] text-caption",
              on ? "border border-border bg-surface font-semibold text-text-primary" : "text-text-secondary hover:text-text-primary",
            )}
          >
            {it.label}
            {it.count !== undefined ? <span className={cn("tabular-nums", on && "text-link")}>{it.count}</span> : null}
          </button>
        );
      })}
    </div>
  );
}

function TicketItem({ row, today, active, onSelect }: { row: SupportTicketRow; today: string; active: boolean; onSelect: () => void }) {
  const t = useTranslations("platform");
  const st = STATUS_LOOK[row.status];
  const pri = PRIORITY_LOOK[row.priority];
  return (
    <button
      type="button"
      onClick={onSelect}
      aria-current={active ? "true" : undefined}
      className={cn(
        "flex w-full flex-col gap-[6px] rounded-control border px-[12px] py-[10px] text-left",
        active ? "border-primary bg-primary-soft" : "border-border bg-surface hover:bg-background",
      )}
    >
      <span className="flex items-center gap-[8px] text-caption text-text-secondary">
        <span className="font-medium text-text-primary">#{row.id}</span>
        <Icon icon={CHANNEL_ICON[row.channel]} size={14} />
        <span className="ml-auto tabular-nums" title={formatDateTime(new Date(row.lastMessageAt))}>
          {shortStamp(row.lastMessageAt, today)}
        </span>
      </span>
      <span className="truncate text-body font-medium text-text-primary">{row.subject}</span>
      <span className="truncate text-caption text-text-secondary">{row.companyName}</span>
      <span className="flex flex-wrap items-center gap-[6px]">
        <Badge tone={pri.tone} icon={pri.icon}>
          {t(pri.key)}
        </Badge>
        <Badge tone={st.tone} icon={st.icon}>
          {t(st.key)}
        </Badge>
        <SlaBadge row={row} />
        {row.assigneeName ? <span className="ml-auto text-caption text-text-secondary">{row.assigneeName}</span> : null}
      </span>
    </button>
  );
}

function TicketPanel({ id, canAssign }: { id: number; canAssign: boolean }) {
  const t = useTranslations("platform");
  const detail = useSupportTicket(id);
  const staff = useSupportStaff(canAssign);
  const reply = useSupportReply(id);
  const setStatus = useSupportStatus(id);
  const assign = useSupportAssign(id);
  const [note, setNote] = useState(false);
  const [text, setText] = useState("");
  const [next, setNext] = useState<SupportStatus | null>(null);

  if (detail.isPending) {
    return (
      <section className="flex flex-col gap-[12px] lg:col-span-2" aria-busy="true">
        <Skeleton className="h-[48px]" />
        <Skeleton className="h-[320px]" />
      </section>
    );
  }
  if (detail.isError) {
    return (
      <section className="lg:col-span-2">
        <ErrorState error={detail.error} onRetry={() => void detail.refetch()} />
      </section>
    );
  }
  const d = detail.data;
  const tk = d.ticket;
  const open = isOpen(tk.status);
  const after = next ?? defaultReplyNext(tk.status);
  const onError = (e: unknown) =>
    toast({ tone: "danger", title: t("supActionFailed"), description: e instanceof ApiError ? e.message : undefined });

  function send() {
    const body = text.trim();
    if (!body) return;
    reply.mutate(
      { body, note, next: note ? undefined : after },
      {
        onSuccess: () => {
          setText("");
          setNext(null);
          toast({ tone: "success", title: note ? t("supNoteSaved") : t("supReplySent") });
        },
        onError,
      },
    );
  }

  return (
    <>
      <section className="flex min-w-0 flex-col rounded-card border border-border bg-surface" aria-label={t("supConversation")}>
        <header className="flex flex-wrap items-center gap-[8px] border-b border-border px-[16px] py-[12px]">
          <span className="text-caption text-text-secondary">#{tk.id}</span>
          <h2 className="min-w-0 flex-1 truncate text-section-title text-text-primary">{tk.subject}</h2>
          <Badge tone={STATUS_LOOK[tk.status].tone} icon={STATUS_LOOK[tk.status].icon}>
            {t(STATUS_LOOK[tk.status].key)}
          </Badge>
          <SlaBadge row={tk} />
        </header>
        <ol className="flex flex-1 flex-col gap-[12px] overflow-y-auto px-[16px] py-[12px]">
          {d.messages.map((m) => (
            <MessageItem key={m.id} m={m} />
          ))}
        </ol>
        {open || tk.status === "RESOLVED" ? (
          <div className={cn("flex flex-col gap-[8px] border-t border-border p-[12px]", note && "bg-background")}>
            <Tabs
              aria-label={t("supComposeMode")}
              value={note ? "note" : "reply"}
              onChange={(k) => setNote(k === "note")}
              items={[
                { key: "reply", label: t("supModeReply"), icon: Send },
                { key: "note", label: t("supModeNote"), icon: Lock },
              ]}
            />
            <label className="sr-only" htmlFor="sup-text">
              {note ? t("supNotePh") : t("supReplyPh")}
            </label>
            <textarea
              id="sup-text"
              value={text}
              maxLength={4000}
              onChange={(e) => setText(e.target.value)}
              placeholder={note ? t("supNotePh") : t("supReplyPh")}
              className="min-h-[96px] w-full resize-y rounded-control border border-border bg-surface px-[12px] py-[8px] text-body text-text-primary placeholder:text-text-disabled focus:border-primary focus:outline-none"
            />
            <p className="flex items-center gap-[6px] text-caption text-text-secondary">
              <Icon icon={note ? Lock : CHANNEL_ICON[tk.channel]} size={14} />
              {note ? t("supNoteHint") : t(`sup_hint_${tk.channel}`)}
            </p>
            <div className="flex flex-wrap items-end gap-[8px]">
              {!note ? (
                <Select
                  label={t("supAfter")}
                  size="sm"
                  className="w-[220px]"
                  value={after}
                  onChange={(v) => setNext(v as SupportStatus | null)}
                  options={replyNextOptions(canAssign).map((s) => ({ value: s, label: t(STATUS_LOOK[s].key) }))}
                />
              ) : null}
              <Button className="ml-auto" icon={note ? Lock : Send} disabled={!text.trim()} loading={reply.isPending} onClick={send}>
                {note ? t("supSaveNote") : t("supSendReply")}
              </Button>
            </div>
          </div>
        ) : null}
      </section>
      <aside className="flex flex-col gap-[12px] rounded-card border border-border bg-surface p-[16px]" aria-label={t("supContext")}>
        <h3 className="text-body font-medium text-text-primary">{t("supTicket")}</h3>
        <dl className="grid grid-cols-[auto_1fr] gap-x-[12px] gap-y-[8px] text-caption">
          <dt className="text-text-secondary">{t("supStatus")}</dt>
          <dd>
            <Badge tone={STATUS_LOOK[tk.status].tone} icon={STATUS_LOOK[tk.status].icon}>
              {t(STATUS_LOOK[tk.status].key)}
            </Badge>
          </dd>
          <dt className="text-text-secondary">{t("supPriority")}</dt>
          <dd>
            <Badge tone={PRIORITY_LOOK[tk.priority].tone} icon={PRIORITY_LOOK[tk.priority].icon}>
              {t(PRIORITY_LOOK[tk.priority].key)}
            </Badge>
          </dd>
          <dt className="text-text-secondary">{t("supChannel")}</dt>
          <dd className="text-text-primary">{t(`sup_ch_${tk.channel}`)}</dd>
          <dt className="text-text-secondary">{t("supRequester")}</dt>
          <dd className="text-text-primary">
            {tk.requesterName}
            {d.requesterContact ? ` · ${d.requesterContact}` : ""}
          </dd>
          <dt className="text-text-secondary">{t("supCreated")}</dt>
          <dd className="text-text-primary">{formatDateTime(new Date(tk.createdAt))}</dd>
          <dt className="text-text-secondary">{t("supFirstResponse")}</dt>
          <dd className="text-text-primary">
            {tk.firstResponseAt
              ? t("supRespondedAt", { at: formatDateTime(new Date(tk.firstResponseAt)) })
              : t("supDueAt", { at: formatDateTime(new Date(tk.firstResponseDueAt)) })}
          </dd>
        </dl>
        {canAssign && open ? (
          <Select
            label={t("supAssignee")}
            placeholder={t("supUnassigned")}
            value={tk.assigneeId != null ? String(tk.assigneeId) : null}
            loading={staff.isPending}
            onChange={(v) => assign.mutate({ assigneeId: v ? Number(v) : null, version: d.version }, { onError })}
            options={(staff.data ?? []).map((s) => ({ value: String(s.accountId), label: s.name }))}
          />
        ) : (
          <p className="text-caption text-text-secondary">
            {t("supAssignee")}: <span className="text-text-primary">{tk.assigneeName ?? t("supUnassigned")}</span>
          </p>
        )}
        <div className="flex flex-wrap gap-[8px]">
          {statusActions(tk.status, canAssign).map((s) => (
            <Button
              key={s}
              variant="secondary"
              size="sm"
              icon={STATUS_LOOK[s].icon}
              loading={setStatus.isPending && setStatus.variables?.status === s}
              onClick={() => setStatus.mutate({ status: s, version: d.version }, { onError })}
            >
              {t(`sup_to_${s as Exclude<SupportStatus, "NEW">}`)}
            </Button>
          ))}
        </div>
        {/* Dizayn: alohida «Kompaniya» bloki — nomi, holati va kartaga havola */}
        <div className="flex flex-col gap-[8px] border-t border-border pt-[12px]" data-testid="sup-company">
          <h3 className="text-body font-medium text-text-primary">{t("supCompany")}</h3>
          <Link href={`/admin/companies/${tk.companyId}`} className="text-body font-medium text-link hover:underline">
            {tk.companyName}
          </Link>
          <CompanyStatusBadge status={d.companyStatus} />
          <Link
            href={`/admin/companies/${tk.companyId}`}
            className="inline-flex w-fit items-center gap-[6px] text-table font-medium text-link hover:underline"
          >
            <Icon icon={Building2} size={16} />
            {t("wzOpenCard")}
          </Link>
        </div>
      </aside>
    </>
  );
}

function CompanyStatusBadge({ status }: { status: string | undefined }) {
  const t = useTranslations("platform");
  if (status === "TRIAL")
    return (
      <Badge tone="info" icon={Timer} className="w-fit">
        {t("statusTrial")}
      </Badge>
    );
  if (status === "SUSPENDED")
    return (
      <Badge tone="neutral" icon={CirclePause} className="w-fit">
        {t("statusSuspended")}
      </Badge>
    );
  if (status === "ACTIVE")
    return (
      <Badge tone="success" icon={CircleCheck} className="w-fit">
        {t("statusActive")}
      </Badge>
    );
  return null;
}

function MessageItem({ m }: { m: SupportMessage }) {
  const t = useTranslations("platform");
  const at = formatDateTime(new Date(m.createdAt));
  if (m.kind === "SYSTEM") {
    const p = m.params;
    const ev = asEvent(m.event);
    const to = ev === "STATUS" ? asStatus(p.to) : null;
    const pri = ev === "PRIORITY" ? asPriority(p.to) : null;
    const ch = asChannel(p.channel);
    const label = to
      ? t("sup_ev_STATUS", { to: t(STATUS_LOOK[to].key) })
      : pri
        ? t("sup_ev_PRIORITY", { to: t(PRIORITY_LOOK[pri].key) })
        : ev === "STATUS" || ev === "PRIORITY"
          ? t(`sup_ev_${ev}`, { to: "" })
          : t(`sup_ev_${ev}`, { name: p.name ?? "", channel: ch ? t(`sup_ch_${ch}`) : "" });
    return (
      <li className="text-center text-caption text-text-secondary">
        {label} · {at}
      </li>
    );
  }
  const staff = m.kind === "STAFF" || m.kind === "NOTE";
  return (
    <li className={cn("flex flex-col gap-[4px]", staff ? "items-end" : "items-start")}>
      <span className="text-caption text-text-secondary">
        {m.authorName ?? "—"} · {at}
      </span>
      <div
        className={cn(
          "max-w-[85%] whitespace-pre-wrap rounded-card px-[12px] py-[8px] text-body text-text-primary",
          m.kind === "NOTE" ? "border border-dashed border-primary bg-background" : staff ? "bg-primary-soft" : "bg-background",
        )}
      >
        {m.kind === "NOTE" ? (
          <span className="mb-[4px] flex items-center gap-[4px] text-caption text-text-secondary">
            <Icon icon={Lock} size={12} />
            {t("supNoteBadge")}
          </span>
        ) : null}
        {m.body}
      </div>
    </li>
  );
}

function CreateTicketModal({ onClose, onCreated }: { onClose: () => void; onCreated: (id: number) => void }) {
  const t = useTranslations("platform");
  const companies = useCompanies(true);
  const create = useSupportCreate();
  const [companyId, setCompanyId] = useState<string | null>(null);
  const [channel, setChannel] = useState<SupportChannel>("PHONE");
  const [name, setName] = useState("");
  const [contact, setContact] = useState("");
  const [subject, setSubject] = useState("");
  const [body, setBody] = useState("");
  const [priority, setPriority] = useState<SupportPriority>("MEDIUM");
  const ready = companyId != null && name.trim() !== "" && subject.trim() !== "" && body.trim() !== "";
  return (
    <Modal
      open
      size="lg"
      onClose={onClose}
      title={t("supCreate")}
      primaryAction={{
        label: t("supCreate"),
        disabled: !ready,
        loading: create.isPending,
        onClick: () =>
          create.mutate(
            {
              companyId: Number(companyId),
              channel,
              requesterName: name.trim(),
              requesterContact: contact.trim() || undefined,
              subject: subject.trim(),
              body: body.trim(),
              priority,
            },
            {
              onSuccess: (r) => {
                toast({ tone: "success", title: t("supCreatedToast") });
                onCreated(r.id);
              },
              onError: (e) =>
                toast({ tone: "danger", title: t("supActionFailed"), description: e instanceof ApiError ? e.message : undefined }),
            },
          ),
      }}
    >
      <div className="flex flex-col gap-[12px]">
        <p className="text-caption text-text-secondary">{t("supCreateHint")}</p>
        <Select
          label={t("supCompany")}
          required
          searchable
          loading={companies.isPending}
          value={companyId}
          onChange={setCompanyId}
          options={(companies.data?.companies ?? []).map((c) => ({ value: String(c.id), label: c.name }))}
        />
        <Select
          label={t("supChannel")}
          value={channel}
          onChange={(v) => v && setChannel(v as SupportChannel)}
          options={STAFF_CHANNELS.map((c) => ({ value: c, label: t(`sup_ch_${c}`) }))}
        />
        <div className="grid grid-cols-1 gap-[12px] sm:grid-cols-2">
          <TextField label={t("supRequester")} required value={name} onChange={setName} maxLength={200} />
          <TextField label={t("supContact")} value={contact} onChange={setContact} maxLength={64} />
        </div>
        <TextField label={t("supSubject")} required value={subject} onChange={setSubject} maxLength={200} />
        <label className="text-caption font-medium text-text-primary" htmlFor="sup-new-body">
          {t("supBody")}
        </label>
        <textarea
          id="sup-new-body"
          value={body}
          maxLength={4000}
          onChange={(e) => setBody(e.target.value)}
          placeholder={t("supBodyPh")}
          className="min-h-[96px] w-full resize-y rounded-control border border-border bg-surface px-[12px] py-[8px] text-body text-text-primary placeholder:text-text-disabled focus:border-primary focus:outline-none"
        />
        <Select
          label={t("supPriority")}
          value={priority}
          onChange={(v) => v && setPriority(v as SupportPriority)}
          options={SUPPORT_PRIORITIES.map((p) => ({ value: p, label: t(PRIORITY_LOOK[p].key) }))}
          hint={t(`sup_due_${priority}`)}
        />
      </div>
    </Modal>
  );
}
