"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Check, ShieldQuestion, UserRoundX } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Modal } from "@/components/ui/modal";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { can } from "@/features/auth/can";
import { ensureCsrf, useMe } from "@/features/auth/session";
import { useFeature } from "@/features/auth/use-feature";
import { describeError } from "@/features/setup/form-error";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { formatDateTime, formatMoney } from "@/lib/format";

type DebtConfirmation = components["schemas"]["DebtConfirmation"];
type Decision = components["schemas"]["DebtConfirmDecideRequest"]["decision"];

/**
 * V2-M4-1: haydovchi bekatda qarzga bergan, lekin mijoz imzosi yoʻq summalar. Filial rahbari / Direktor mijoz bilan gaplashib
 * qaror qiladi: «Mijoz tasdiqladi» yoki «Haydovchiga toʻladim dedi» (haydovchi javobgarligi). «Yangi imkoniyatlar» kaliti ortida;
 * roʻyxat boʻsh boʻlsa blok koʻrinmaydi.
 */
export function DebtConfirmationsBlock({ branchId }: { branchId: number | null }) {
  const t = useTranslations("approvals.confirm");
  const me = useMe();
  const v2 = useFeature("new_features");
  const allowed = v2 && (can(me.data, "approvals.branch") || can(me.data, "approvals.director"));
  const q = useQuery({
    enabled: allowed,
    queryKey: ["debt-confirmations", branchId],
    queryFn: () =>
      unwrap(api.GET("/api/debt-confirmations", { params: { query: { branchId: branchId ?? undefined, status: "UNCONFIRMED" } } })),
    refetchInterval: 60_000,
  });
  const [open, setOpen] = useState<{ row: DebtConfirmation; decision: Decision } | null>(null);

  if (!allowed) return null;
  if (q.isError) {
    const err = describeError(q.error);
    return (
      <Alert tone="danger" title={t("loadError")}>
        {err.message}
      </Alert>
    );
  }
  if (!q.data || q.data.length === 0) return null;

  return (
    <section aria-label={t("title")} className="mb-4 flex flex-col gap-2 rounded-card border border-border bg-surface p-4">
      <h2 className="flex items-center gap-2 text-subtitle">
        <ShieldQuestion size={18} strokeWidth={1.5} aria-hidden />
        {t("title")} <span className="tabular font-normal text-text-secondary">{q.data.length}</span>
      </h2>
      <p className="text-table text-text-secondary">{t("sub")}</p>
      <ul className="flex flex-col gap-2">
        {q.data.map((r) => (
          <li key={r.id} className="flex flex-wrap items-center justify-between gap-3 rounded-card border border-border p-3">
            <div className="flex min-w-0 flex-col gap-0.5">
              <span className="font-semibold">
                {r.customer} · <span className="tabular">{formatMoney(r.amount)}</span>
              </span>
              <span className="text-caption text-text-secondary">
                {t("meta", { order: r.orderNumber, trip: r.tripNumber, driver: r.driver, at: formatDateTime(new Date(r.createdAt)) })}
              </span>
              <span className="text-caption text-warning">{t("noSignature")}</span>
            </div>
            <div className="flex gap-2">
              <Button size="sm" variant="secondary" icon={Check} onClick={() => setOpen({ row: r, decision: "CONFIRMED" })}>
                {t("confirm")}
              </Button>
              <Button size="sm" variant="secondary" icon={UserRoundX} onClick={() => setOpen({ row: r, decision: "CUSTOMER_CLAIMS_PAID" })}>
                {t("claimsPaid")}
              </Button>
            </div>
          </li>
        ))}
      </ul>
      {open ? <DecideDialog row={open.row} decision={open.decision} onClose={() => setOpen(null)} /> : null}
    </section>
  );
}

function DecideDialog({ row, decision, onClose }: { row: DebtConfirmation; decision: Decision; onClose: () => void }) {
  const t = useTranslations("approvals.confirm");
  const qc = useQueryClient();
  const [note, setNote] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const claims = decision === "CUSTOMER_CLAIMS_PAID";

  async function save() {
    setBusy(true);
    setError(null);
    try {
      await ensureCsrf();
      await unwrap(
        api.POST("/api/debt-confirmations/{id}/decide", { params: { path: { id: row.id } }, body: { decision, note: note.trim() } }),
      );
      toast({ tone: "success", title: t(claims ? "doneClaims" : "doneConfirm", { customer: row.customer }) });
      await qc.invalidateQueries({ queryKey: ["debt-confirmations"] });
      onClose();
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  }

  const err = describeError(error);
  return (
    <Modal
      open
      onClose={onClose}
      tone={claims ? "danger" : "default"}
      title={t(claims ? "claimsTitle" : "confirmTitle", { customer: row.customer, sum: formatMoney(row.amount) })}
      primaryAction={{ label: t(claims ? "claimsPaid" : "confirm"), onClick: () => void save(), loading: busy, disabled: !note.trim() }}
    >
      <div className="flex flex-col gap-3">
        <p className="text-table text-text-secondary">{t(claims ? "claimsHint" : "confirmHint", { driver: row.driver })}</p>
        <TextField label={t("note")} value={note} onChange={setNote} maxLength={300} autoFocus />
        {err.message ? <Alert tone="danger" title={err.message} /> : null}
      </div>
    </Modal>
  );
}
