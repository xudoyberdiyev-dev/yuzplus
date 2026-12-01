"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Check, HandCoins, X } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Modal } from "@/components/ui/modal";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { can } from "@/features/auth/can";
import { ensureCsrf, useMe } from "@/features/auth/session";
import { describeError } from "@/features/setup/form-error";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { formatDateTime, formatMoney } from "@/lib/format";

type DebtRequest = components["schemas"]["DebtRequest"];

/**
 * HD4 (egasi 01.12.2026): haydovchi naqd buyurtmani «Toʻliq qarzga» bermoqchi — menejer (Filial rahbari) yoki Direktor ruxsati.
 * Soʻrov boʻlmasa blok koʻrinmaydi.
 */
export function DebtRequestsBlock({ branchId }: { branchId: number | null }) {
  const t = useTranslations("approvals.debt");
  const me = useMe();
  const qc = useQueryClient();
  const allowed = can(me.data, "approvals.branch") || can(me.data, "approvals.director");
  const q = useQuery({
    enabled: allowed,
    queryKey: ["trips", "debt-requests", branchId],
    queryFn: () => unwrap(api.GET("/api/trips/debt-requests", { params: { query: { branchId: branchId ?? undefined } } })),
    refetchInterval: 30_000,
  });
  const [busy, setBusy] = useState<number | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [reject, setReject] = useState<DebtRequest | null>(null);

  if (!allowed || !q.data || q.data.length === 0) return null;

  async function approve(r: DebtRequest) {
    setBusy(r.id);
    setError(null);
    try {
      await ensureCsrf();
      await unwrap(api.POST("/api/trips/debt-requests/{requestId}/approve", { params: { path: { requestId: r.id } } }));
      toast({ tone: "success", title: t("approved", { customer: r.customer }) });
      await qc.invalidateQueries({ queryKey: ["trips", "debt-requests"] });
    } catch (e) {
      setError(e);
    } finally {
      setBusy(null);
    }
  }

  const err = describeError(error);
  return (
    <section aria-label={t("title")} className="mb-4 flex flex-col gap-2 rounded-card border border-warning/40 bg-warning-bg p-4">
      <h2 className="flex items-center gap-2 text-subtitle">
        <HandCoins size={18} strokeWidth={1.5} aria-hidden />
        {t("title")} <span className="tabular font-normal text-text-secondary">{q.data.length}</span>
      </h2>
      <p className="text-table text-text-secondary">{t("sub")}</p>
      {err.message ? <Alert tone="danger" title={err.message} /> : null}
      <ul className="flex flex-col gap-2">
        {q.data.map((r) => (
          <li key={r.id} className="flex flex-wrap items-center justify-between gap-3 rounded-card border border-border bg-surface p-3">
            <div className="flex min-w-0 flex-col gap-0.5">
              <span className="font-semibold">{r.customer}</span>
              <span className="text-caption text-text-secondary">
                {t("meta", { order: r.orderNumber, trip: r.tripNumber, driver: r.driver, at: formatDateTime(new Date(r.requestedAt)) })}
              </span>
              <span className="text-caption">
                {t("amounts", { total: formatMoney(r.total), debt: formatMoney(r.debt ?? "0") })}
                {r.limit ? ` · ${t("limit", { limit: formatMoney(r.limit) })}` : ""}
              </span>
              {r.note ? <span className="text-caption text-text-secondary">«{r.note}»</span> : null}
            </div>
            <div className="flex gap-2">
              <Button size="sm" variant="secondary" icon={Check} loading={busy === r.id} onClick={() => void approve(r)}>
                {t("approve")}
              </Button>
              <Button size="sm" variant="secondary" icon={X} disabled={busy !== null} onClick={() => setReject(r)}>
                {t("reject")}
              </Button>
            </div>
          </li>
        ))}
      </ul>
      {reject ? <RejectDialog r={reject} onClose={() => setReject(null)} /> : null}
    </section>
  );
}

function RejectDialog({ r, onClose }: { r: DebtRequest; onClose: () => void }) {
  const t = useTranslations("approvals.debt");
  const qc = useQueryClient();
  const [reason, setReason] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);

  async function save() {
    setBusy(true);
    setError(null);
    try {
      await ensureCsrf();
      await unwrap(
        api.POST("/api/trips/debt-requests/{requestId}/reject", { params: { path: { requestId: r.id } }, body: { reason: reason.trim() } }),
      );
      await qc.invalidateQueries({ queryKey: ["trips", "debt-requests"] });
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
      tone="danger"
      title={t("rejectTitle", { customer: r.customer })}
      primaryAction={{ label: t("reject"), onClick: () => void save(), loading: busy, disabled: !reason.trim() }}
    >
      <div className="flex flex-col gap-3">
        <TextField label={t("reason")} value={reason} onChange={setReason} maxLength={300} autoFocus />
        {err.message ? <Alert tone="danger" title={err.message} /> : null}
      </div>
    </Modal>
  );
}
