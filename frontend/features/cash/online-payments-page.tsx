"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { CircleCheck, CircleX, Image as ImageIcon, Smartphone } from "lucide-react";
import { useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { Modal } from "@/components/ui/modal";
import { Select } from "@/components/ui/select";
import { EmptyState, ErrorState, ForbiddenState } from "@/components/ui/system-states";
import { Table, type TableColumn } from "@/components/ui/table";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { can } from "@/features/auth/can";
import { ensureCsrf, useMe } from "@/features/auth/session";
import { useAccounts } from "@/features/payments/api";
import { describeError } from "@/features/setup/form-error";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { formatDateTime, formatMoney } from "@/lib/format";
import { useBranchStore } from "@/lib/stores/branch";

type Online = components["schemas"]["OnlinePayment"];

export const ONLINE_PERM = "payments.mt";

/**
 * Pul → Kassa → «Tasdiqlanmagan online toʻlovlar» (HD5, egasi 01.12.2026): haydovchi bekatda olgan online toʻlov qarzni FAQAT
 * Kassir/Hisobchi pul tushganini tasdiqlagach yopadi (MT terminal/bank hisobiga). Tushmasa — rad (sabab), summa qarzda qoladi.
 */
export function OnlinePaymentsPage() {
  const t = useTranslations("cash.online");
  const me = useMe();
  const selectedBranch = useBranchStore((s) => s.branchId);
  const allowed = can(me.data, ONLINE_PERM);
  const branchId = me.data?.allBranches ? (selectedBranch ?? null) : (me.data?.branchId ?? null);
  const [confirm, setConfirm] = useState<Online | null>(null);
  const [reject, setReject] = useState<Online | null>(null);
  const q = useQuery({
    queryKey: ["trips", "online", branchId],
    queryFn: () => unwrap(api.GET("/api/trips/online", { params: { query: { branchId: branchId ?? undefined } } })),
    enabled: allowed,
    refetchInterval: 60_000,
  });

  if (me.data && !allowed) return <ForbiddenState />;

  const cols: TableColumn<Online>[] = [
    { key: "createdAt", title: t("cDate"), render: (r) => formatDateTime(new Date(r.createdAt)) },
    { key: "customer", title: t("cCustomer"), wrap: true },
    { key: "orderNumber", title: t("cOrder"), mono: true },
    { key: "tripNumber", title: t("cTrip"), mono: true, hideBelow: "xl" },
    { key: "driver", title: t("cDriver"), hideBelow: "xl" },
    { key: "method", title: t("cMethod"), render: (r) => t(`method.${r.method}`) },
    { key: "amount", title: t("cAmount"), align: "right", render: (r) => <span className="font-semibold">{formatMoney(r.amount)}</span> },
    {
      key: "receipt",
      title: t("cReceipt"),
      render: (r) =>
        r.receipt ? (
          <a
            href={`/api/trips/online/${r.id}/receipt`}
            target="_blank"
            rel="noreferrer"
            className="inline-flex items-center gap-1 text-link"
          >
            <ImageIcon size={16} strokeWidth={1.5} aria-hidden />
            {t("receiptOpen")}
          </a>
        ) : (
          <span className="text-text-secondary">—</span>
        ),
    },
  ];

  return (
    <div className="flex flex-col gap-4">
      <div className="flex flex-col gap-1">
        <h1 className="text-page-title">{t("title")}</h1>
        <p className="text-table text-text-secondary">{t("subtitle")}</p>
      </div>
      {q.isError ? (
        <Card>
          <ErrorState onRetry={() => void q.refetch()} />
        </Card>
      ) : (
        <Table
          caption={t("title")}
          columns={cols}
          rows={q.data ?? []}
          rowKey={(r) => String(r.id)}
          loading={q.isLoading}
          rowActions={(r) => (
            <span className="flex gap-2">
              <Button size="sm" variant="secondary" icon={CircleCheck} onClick={() => setConfirm(r)}>
                {t("confirm")}
              </Button>
              <Button size="sm" variant="secondary" icon={CircleX} onClick={() => setReject(r)}>
                {t("reject")}
              </Button>
            </span>
          )}
          emptyState={<EmptyState icon={Smartphone} title={t("emptyTitle")} description={t("emptyDescription")} />}
        />
      )}
      {confirm ? <ConfirmDialog p={confirm} branchId={branchId} onClose={() => setConfirm(null)} /> : null}
      {reject ? <RejectDialog p={reject} onClose={() => setReject(null)} /> : null}
    </div>
  );
}

function ConfirmDialog({ p, branchId, onClose }: { p: Online; branchId: number | null; onClose: () => void }) {
  const t = useTranslations("cash.online");
  const qc = useQueryClient();
  const accounts = useAccounts(branchId);
  const options = (accounts.data ?? []).filter((a) => a.kind !== "CASH" && a.active);
  const [account, setAccount] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const target = account ?? (options[0] ? String(options[0].id) : null);

  async function save() {
    if (!target) return;
    setBusy(true);
    setError(null);
    try {
      await ensureCsrf();
      const r = await unwrap(
        api.POST("/api/trips/online/{onlineId}/confirm", { params: { path: { onlineId: p.id } }, body: { accountId: Number(target) } }),
      );
      toast({ tone: "success", title: t("confirmed"), description: t("confirmedDesc", { n: r.payment, s: formatMoney(p.amount) }) });
      await qc.invalidateQueries({ queryKey: ["trips", "online"] });
      await qc.invalidateQueries({ queryKey: ["money-accounts"] });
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
      title={t("confirmTitle", { customer: p.customer })}
      primaryAction={{ label: t("confirm"), onClick: () => void save(), loading: busy, disabled: !target }}
    >
      <div className="flex flex-col gap-3">
        <p>{t("confirmText", { s: formatMoney(p.amount), m: t(`method.${p.method}`) })}</p>
        {accounts.data && options.length === 0 ? <Alert tone="warning" title={t("noAccount")} /> : null}
        <Select
          label={t("account")}
          value={target}
          onChange={setAccount}
          options={options.map((a) => ({ value: String(a.id), label: a.name, sub: a.code }))}
        />
        {err.message ? <Alert tone="danger" title={err.message} /> : null}
      </div>
    </Modal>
  );
}

function RejectDialog({ p, onClose }: { p: Online; onClose: () => void }) {
  const t = useTranslations("cash.online");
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
        api.POST("/api/trips/online/{onlineId}/reject", { params: { path: { onlineId: p.id } }, body: { reason: reason.trim() } }),
      );
      toast({ tone: "warning", title: t("rejected"), description: t("rejectedDesc", { s: formatMoney(p.amount), c: p.customer }) });
      await qc.invalidateQueries({ queryKey: ["trips", "online"] });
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
      title={t("rejectTitle", { customer: p.customer })}
      primaryAction={{ label: t("reject"), onClick: () => void save(), loading: busy, disabled: !reason.trim() }}
    >
      <div className="flex flex-col gap-3">
        <p>{t("rejectText", { s: formatMoney(p.amount) })}</p>
        <TextField label={t("reason")} value={reason} onChange={setReason} maxLength={300} autoFocus />
        {err.message ? <Alert tone="danger" title={err.message} /> : null}
      </div>
    </Modal>
  );
}
