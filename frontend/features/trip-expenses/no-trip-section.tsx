"use client";

import { Check, ImageIcon, X } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Alert } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Modal } from "@/components/ui/modal";
import { Select } from "@/components/ui/select";
import { ErrorState } from "@/components/ui/system-states";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { ensureCsrf } from "@/features/auth/session";
import { describeError } from "@/features/setup/form-error";
import { api, unwrap } from "@/lib/api/client";
import { formatDateTime, formatMoney } from "@/lib/format";
import { expensePhotosUrl, KIND_ICON, type TripExpense } from "./api";
import { FileLink } from "@/components/ui/file-link";

type Kassa = { id: number; name: string };

/** T8-1: tasdiq kutayotgan reyssiz xarajatlar (kassa). Faqat roʻyxat boʻsh boʻlmasa koʻrinadi. */
export function NoTripExpensesSection({ branchId, kassas }: { branchId: number | null; kassas: Kassa[] }) {
  const t = useTranslations("cash.tripExpenses");
  const list = useQuery({
    queryKey: ["trip-expenses", "no-trip", branchId],
    queryFn: () => unwrap(api.GET("/api/trip-expenses/no-trip", { params: { query: { branchId: branchId ?? undefined } } })),
  });
  const [deciding, setDeciding] = useState<{ x: TripExpense; approve: boolean } | null>(null);
  if (list.error)
    return (
      <section className="rounded-card border border-border bg-surface">
        <ErrorState onRetry={() => list.refetch()} />
      </section>
    );
  const rows = list.data ?? [];
  if (rows.length === 0) return null;
  return (
    <section className="rounded-card border border-border bg-surface" aria-labelledby="no-trip-title">
      <header className="border-b border-border px-4 py-3">
        <h2 id="no-trip-title" className="text-section-title">
          {t("noTrip.title")}
        </h2>
        <p className="text-caption text-text-secondary">{t("noTrip.hint")}</p>
      </header>
      <ul className="divide-y divide-border">
        {rows.map((x) => {
          const Icon = KIND_ICON[x.kind];
          return (
            <li key={x.id} className="flex flex-wrap items-center gap-3 px-4 py-3">
              <div className="flex min-w-0 flex-1 flex-col">
                <span className="flex items-center gap-1.5 font-medium">
                  <Icon size={16} strokeWidth={1.5} aria-hidden />
                  {t(`kind.${x.kind}`)}
                  {x.note ? <span className="text-text-secondary">· {x.note}</span> : null}
                  <Badge tone="neutral">{t("noTrip.badge")}</Badge>
                </span>
                <span className="text-caption text-text-secondary">
                  {x.driver} · {formatDateTime(new Date(x.spentAt))}
                </span>
              </div>
              <Photos expense={x} />
              <span className="font-semibold tabular-nums">{formatMoney(x.amount)}</span>
              <div className="flex gap-2">
                <Button size="sm" variant="secondary" icon={Check} onClick={() => setDeciding({ x, approve: true })}>
                  {t("approve")}
                </Button>
                <Button size="sm" variant="secondary" icon={X} onClick={() => setDeciding({ x, approve: false })}>
                  {t("reject")}
                </Button>
              </div>
            </li>
          );
        })}
      </ul>
      {deciding ? <DecideDialog expense={deciding.x} approve={deciding.approve} kassas={kassas} onClose={() => setDeciding(null)} /> : null}
    </section>
  );
}

function Photos({ expense }: { expense: TripExpense }) {
  const t = useTranslations("cash.tripExpenses");
  const ids = useQuery({
    queryKey: ["trip-expenses", "photos", expense.id],
    queryFn: () => unwrap(api.GET("/api/trip-expenses/{expenseId}/photos", { params: { path: { expenseId: expense.id } } })),
    enabled: expense.photos > 0,
  });
  if (expense.photos === 0) return <span className="text-caption text-danger">{t("noReceipt")}</span>;
  return (
    <span className="flex gap-1">
      {(ids.data ?? []).map((p, i) => (
        <FileLink
          key={p}
          href={expensePhotosUrl(expense.id, p)}
          className="inline-flex items-center gap-1 text-link underline"
          aria-label={`${t("receipt")} ${i + 1}`}
        >
          <ImageIcon size={14} strokeWidth={1.5} aria-hidden />
          {i + 1}
        </FileLink>
      ))}
    </span>
  );
}

function DecideDialog({
  expense,
  approve,
  kassas,
  onClose,
}: {
  expense: TripExpense;
  approve: boolean;
  kassas: Kassa[];
  onClose: () => void;
}) {
  const t = useTranslations("cash.tripExpenses");
  const qc = useQueryClient();
  const [account, setAccount] = useState<string | null>(kassas.length === 1 ? String(kassas[0].id) : null);
  const [reason, setReason] = useState("");
  const [local, setLocal] = useState<string | undefined>();
  const m = useMutation({
    mutationFn: async () => {
      await ensureCsrf();
      return unwrap(
        api.POST("/api/trip-expenses/{expenseId}/decide", {
          params: { path: { expenseId: expense.id } },
          body: { approve, accountId: approve && account ? Number(account) : undefined, reason: approve ? undefined : reason.trim() },
        }),
      );
    },
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: ["trip-expenses"] });
      void qc.invalidateQueries({ queryKey: ["cash"] });
      toast({ tone: "success", title: approve ? t("noTrip.approved") : t("noTrip.rejected") });
      onClose();
    },
  });
  const err = describeError(m.error);
  function submit() {
    if (approve && !account) return setLocal(t("noTrip.eKassa"));
    if (!approve && !reason.trim()) return setLocal(t("eReason"));
    setLocal(undefined);
    m.mutate();
  }
  return (
    <Modal
      open
      onClose={onClose}
      title={approve ? t("noTrip.approveTitle") : t("noTrip.rejectTitle")}
      tone={approve ? undefined : "danger"}
      primaryAction={{ label: approve ? t("approve") : t("reject"), loading: m.isPending, onClick: submit }}
    >
      <p className="mb-3">
        {expense.driver} · {t(`kind.${expense.kind}`)} · <span className="font-semibold tabular-nums">{formatMoney(expense.amount)}</span>
      </p>
      {approve ? (
        <Select
          label={t("advanceKassa")}
          required
          value={account}
          onChange={setAccount}
          options={kassas.map((k) => ({ value: String(k.id), label: k.name }))}
          error={local}
        />
      ) : (
        <TextField label={t("rejectReason")} required value={reason} onChange={setReason} maxLength={300} error={local} />
      )}
      {err.message ? <Alert tone="danger" title={err.message} className="mt-3" /> : null}
    </Modal>
  );
}
