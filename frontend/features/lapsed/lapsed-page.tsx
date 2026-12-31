"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { CircleCheck, PhoneCall, PhoneMissed } from "lucide-react";
import { useTranslations } from "next-intl";
import Link from "next/link";
import { type ReactNode, useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { Modal } from "@/components/ui/modal";
import { EmptyState, ErrorState, ForbiddenState } from "@/components/ui/system-states";
import { Table, type TableColumn } from "@/components/ui/table";
import { toast } from "@/components/ui/toast";
import { can } from "@/features/auth/can";
import { ensureCsrf, useMe } from "@/features/auth/session";
import { useFeature } from "@/features/auth/use-feature";
import { describeError } from "@/features/setup/form-error";
import { api, unwrap } from "@/lib/api/client";
import { cn } from "@/lib/cn";
import { formatDate, formatDateTime, formatMoney } from "@/lib/format";
import { useBranchStore } from "@/lib/stores/branch";
import { type LapsedRow, lapsedKey, splitLapsed, telHref } from "./lapsed-model";

type Outcome = "REACHED" | "NO_ANSWER";

const day = (iso: string) => formatDate(new Date(`${iso}T00:00:00+05:00`));

/** TK-1: «Odatda oladi, lekin bu hafta olmadi» — operatorga qoʻngʻiroq roʻyxati («Yangi imkoniyatlar», `clients.lapsed`). */
export function LapsedPage() {
  const t = useTranslations("lapsed");
  const me = useMe();
  const v2 = useFeature("new_features");
  const selected = useBranchStore((s) => s.branchId);
  const allowed = !!me.data && v2 && can(me.data, "clients.lapsed");
  // Barcha filiallarni koʻradigan xodim — tepada tanlangan filial; qolganlar — server oʻz filialini oladi
  const branchId = me.data?.allBranches ? (selected ?? undefined) : undefined;
  const [calling, setCalling] = useState<LapsedRow | null>(null);

  const list = useQuery({
    queryKey: ["lapsed-customers", branchId ?? null],
    enabled: allowed,
    queryFn: () => unwrap(api.GET("/api/lapsed-customers", { params: { query: { branchId } } })),
  });

  if (me.data && !allowed) return <ForbiddenState />;

  const rows = list.data?.rows ?? [];
  const { due, done } = splitLapsed(rows);
  const showBranch = !!me.data?.allBranches && branchId === undefined;

  return (
    <>
      <div className="mb-4">
        <h1 className="text-page-title">{t("title")}</h1>
        <p className="mt-1 text-[13px] text-text-secondary">{t("lead")}</p>
        <p className="mt-1 text-caption text-text-secondary">{t("how")}</p>
      </div>

      {list.data?.truncated ? (
        <div className="mb-4">
          <Alert tone="warning" title={t("truncated", { n: rows.length })} />
        </div>
      ) : null}

      {list.isError ? (
        <Card>
          <ErrorState error={list.error} onRetry={() => void list.refetch()} />
        </Card>
      ) : (
        <>
          <Card
            title={t("dueTitle")}
            actions={
              list.data ? (
                <Badge tone={due.length > 0 ? "warning" : "success"} icon={due.length > 0 ? PhoneCall : CircleCheck}>
                  {t("count", { n: due.length })}
                </Badge>
              ) : null
            }
            flush
          >
            <LapsedTable
              rows={due}
              loading={list.isLoading}
              showBranch={showBranch}
              caption={t("dueTitle")}
              onCall={setCalling}
              emptyState={<EmptyState icon={CircleCheck} title={t("emptyTitle")} description={t("emptyText")} />}
            />
          </Card>

          <div className="mt-6">
            <Card title={t("doneTitle")} actions={list.data ? <Badge tone="neutral">{t("count", { n: done.length })}</Badge> : null} flush>
              <LapsedTable
                rows={done}
                loading={list.isLoading}
                showBranch={showBranch}
                caption={t("doneTitle")}
                onCall={setCalling}
                muted
                emptyState={<EmptyState icon={PhoneCall} title={t("doneEmpty")} description={t("doneEmptyText")} />}
              />
            </Card>
          </div>
        </>
      )}

      {calling ? <CallModal row={calling} onClose={() => setCalling(null)} /> : null}
    </>
  );
}

function LapsedTable({
  rows,
  loading,
  showBranch,
  caption,
  onCall,
  muted = false,
  emptyState,
}: {
  rows: LapsedRow[];
  loading: boolean;
  showBranch: boolean;
  caption: string;
  onCall: (r: LapsedRow) => void;
  muted?: boolean;
  emptyState: ReactNode;
}) {
  const t = useTranslations("lapsed");
  const first = rows[0];
  const cols: TableColumn<LapsedRow>[] = [
    {
      key: "name",
      title: t("col.customer"),
      wrap: true,
      render: (r) => (
        <div className="min-w-0">
          <Link href={`/customers/${r.customerId}`} className="font-medium text-text-primary hover:text-primary hover:underline">
            {r.name}
          </Link>
          <div className="text-caption text-text-secondary">{t("rhythm", { interval: r.intervalDays, days: r.daysSince })}</div>
        </div>
      ),
    },
    {
      key: "phone",
      title: t("col.phone"),
      render: (r) => {
        const href = telHref(r.phone);
        return href ? (
          <a href={href} className="whitespace-nowrap text-primary hover:underline">
            {r.phone}
          </a>
        ) : (
          <span className="text-text-secondary">—</span>
        );
      },
    },
    ...(showBranch ? [{ key: "branchName", title: t("col.branch"), hideBelow: "xl" as const }] : []),
    { key: "zone", title: t("col.zone"), hideBelow: "xl", render: (r) => r.zone ?? "—" },
    { key: "lastOrderDate", title: t("col.lastOrder"), hideBelow: "2xl", render: (r) => day(r.lastOrderDate) },
    { key: "avgOrder", title: t("col.avg"), align: "right", render: (r) => formatMoney(r.avgOrder) },
    {
      key: "lastCall",
      title: t("col.call"),
      render: (r) =>
        r.lastCall ? (
          <div className="flex flex-col gap-0.5">
            <span>
              <Badge
                tone={r.lastCall.outcome === "REACHED" ? "success" : "warning"}
                icon={r.lastCall.outcome === "REACHED" ? CircleCheck : PhoneMissed}
              >
                {t(`outcome.${r.lastCall.outcome}`)}
              </Badge>
            </span>
            <span className="text-caption text-text-secondary">
              {t("callBy", { when: formatDateTime(new Date(r.lastCall.at)), by: r.lastCall.by })}
            </span>
            {r.lastCall.note ? <span className="text-caption text-text-secondary">«{r.lastCall.note}»</span> : null}
          </div>
        ) : (
          <span className="text-caption text-text-secondary">{t("noCall")}</span>
        ),
    },
  ];
  return (
    <div className={cn(muted && "[&_tbody]:text-text-secondary")}>
      <Table
        caption={caption}
        columns={cols}
        rows={rows}
        rowKey={lapsedKey}
        loading={loading}
        emptyState={emptyState}
        rowActions={(r) => (
          // Bir ekranda bitta asosiy tugma — roʻyxatning birinchi qatorida (dizayn: TK-1 kartasi)
          <Button
            size="sm"
            variant={!muted && first && lapsedKey(r) === lapsedKey(first) ? "primary" : "secondary"}
            onClick={() => onCall(r)}
          >
            {t("action")}
          </Button>
        )}
      />
    </div>
  );
}

function CallModal({ row, onClose }: { row: LapsedRow; onClose: () => void }) {
  const t = useTranslations("lapsed");
  const qc = useQueryClient();
  const [outcome, setOutcome] = useState<Outcome>("REACHED");
  const [note, setNote] = useState("");
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const err = describeError(error);

  async function save() {
    setSaving(true);
    setError(null);
    try {
      await ensureCsrf();
      await unwrap(
        api.POST("/api/lapsed-customers/{customerId}/calls", {
          params: { path: { customerId: row.customerId } },
          body: { branchId: row.branchId, outcome, note: note.trim() },
        }),
      );
      await qc.invalidateQueries({ queryKey: ["lapsed-customers"] });
      toast({
        tone: "success",
        title: t("saved", { name: row.name }),
        description: outcome === "REACHED" ? t("savedReached") : t("savedNoAnswer"),
      });
      onClose();
    } catch (e) {
      setError(e);
    } finally {
      setSaving(false);
    }
  }

  return (
    <Modal
      open
      onClose={onClose}
      title={t("modalTitle", { name: row.name })}
      primaryAction={{ label: t("save"), onClick: () => void save(), loading: saving }}
    >
      <div className="flex flex-col gap-4">
        {err.message ? <Alert tone="danger" title={err.message} /> : null}
        <p className="text-caption text-text-secondary">{t("rhythm", { interval: row.intervalDays, days: row.daysSince })}</p>
        <div className="flex flex-col gap-1.5">
          <span className="text-caption font-medium">{t("outcomeLabel")}</span>
          <div
            role="radiogroup"
            aria-label={t("outcomeLabel")}
            className="inline-flex w-fit rounded-control border border-border bg-background p-0.5"
          >
            {(["REACHED", "NO_ANSWER"] as const).map((o) => {
              const on = outcome === o;
              const Icon = o === "REACHED" ? CircleCheck : PhoneMissed;
              return (
                <button
                  key={o}
                  type="button"
                  role="radio"
                  aria-checked={on}
                  onClick={() => setOutcome(o)}
                  className={cn(
                    "inline-flex h-8 items-center gap-1.5 rounded-control px-3 text-body font-medium whitespace-nowrap transition-colors duration-150",
                    on ? "bg-surface text-text-primary shadow-xs" : "text-text-secondary hover:text-text-primary",
                  )}
                >
                  <Icon className="size-4" strokeWidth={1.5} aria-hidden />
                  {t(`outcome.${o}`)}
                </button>
              );
            })}
          </div>
        </div>
        <label className="flex flex-col gap-1.5">
          <span className="text-caption font-medium">{t("note")}</span>
          <textarea
            value={note}
            onChange={(e) => setNote(e.target.value)}
            rows={2}
            maxLength={300}
            placeholder={t("noteHint")}
            className={cn(
              "resize-y rounded-control border bg-surface px-3 py-[7px] text-body outline-none focus:border-primary",
              err.fields.note ? "border-danger" : "border-border",
            )}
          />
          {err.fields.note ? <span className="text-caption text-danger">{err.fields.note}</span> : null}
        </label>
      </div>
    </Modal>
  );
}
