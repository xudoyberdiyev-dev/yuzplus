"use client";

import { useQueryClient } from "@tanstack/react-query";
import { Camera, CircleCheck, RefreshCw } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { TextField } from "@/components/ui/text-field";
import { ensureCsrf } from "@/features/auth/session";
import { describeError } from "@/features/setup/form-error";
import { api, unwrap } from "@/lib/api/client";
import { cn } from "@/lib/cn";
import { formatMoney } from "@/lib/format";
import { debtApproval, fromTiyin, ONLINE_METHODS, type PayInput, type PayMethod, type PayMode, type PayPlan } from "./driver-pay";

const MODES: PayMode[] = ["full", "partial", "debt"];
const METHODS: PayMethod[] = ["cash", "online", "mixed"];

/**
 * HD2–HD5 (egasi 01.12.2026): bekatda toʻlov — «Toʻliq toʻlov» / «Qisman» / «Toʻliq qarzga», usul naqd / online / aralash.
 * Qolgani mijoz qarziga; online — Kassir tasdigʻini kutadi (chek rasmi tavsiya); naqd buyurtma toʻliq qarzga — menejer ruxsati.
 */
export function DriverPayFields(props: {
  tripId: number;
  stopId: number;
  paymentType: string;
  debtRequest: string | null | undefined;
  due: bigint;
  value: PayInput;
  plan: PayPlan;
  onChange: (v: PayInput) => void;
  receipt: boolean;
  onReceipt: (file: File) => void;
}) {
  const tr = useTranslations("orders");
  const qc = useQueryClient();
  const { value, plan } = props;
  const [asking, setAsking] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const approval = debtApproval(props.paymentType, value.mode, props.debtRequest);
  const showCash = value.mode !== "debt" && value.method !== "online" && !(value.mode === "full" && value.method === "cash");
  const showOnline = value.mode === "partial" && value.method !== "cash";
  const needsKind = value.mode !== "debt" && value.method !== "cash";

  async function ask() {
    setAsking(true);
    setError(null);
    try {
      await ensureCsrf();
      await unwrap(
        api.POST("/api/trips/{id}/stops/{stopId}/debt-request", {
          params: { path: { id: props.tripId, stopId: props.stopId } },
          body: {},
        }),
      );
      await qc.invalidateQueries({ queryKey: ["trips", "mine"] });
    } catch (e) {
      setError(e);
    } finally {
      setAsking(false);
    }
  }

  const err = describeError(error);
  return (
    <div className="flex flex-col gap-3 rounded-card bg-background p-3">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <span className="font-semibold">{tr("driverPay.title")}</span>
        <span className="text-caption text-text-secondary">{tr("driverPay.due", { amount: formatMoney(fromTiyin(props.due)) })}</span>
      </div>
      <Segment
        label={tr("driverPay.title")}
        items={MODES.map((m) => [m, tr(`driverPay.mode.${m}`)] as const)}
        value={value.mode}
        onChange={(m) => props.onChange({ ...value, mode: m })}
      />
      {value.mode !== "debt" ? (
        <Segment
          label={tr("driverPay.methodLabel")}
          items={METHODS.map((m) => [m, tr(`driverPay.method.${m}`)] as const)}
          value={value.method}
          onChange={(m) => props.onChange({ ...value, method: m })}
        />
      ) : null}
      {needsKind ? (
        <div role="radiogroup" aria-label={tr("driverPay.onlineLabel")} className="flex flex-wrap gap-2">
          {ONLINE_METHODS.map((k) => (
            <button
              key={k}
              type="button"
              role="radio"
              aria-checked={value.onlineMethod === k}
              onClick={() => props.onChange({ ...value, onlineMethod: k })}
              className={cn(
                "min-h-10 rounded-full border px-3.5 font-semibold",
                value.onlineMethod === k ? "border-primary text-link" : "border-border text-text-primary",
              )}
            >
              {tr(`driverPay.online.${k}`)}
            </button>
          ))}
        </div>
      ) : null}
      {showCash ? (
        <TextField
          label={tr("driverPay.cashAmount")}
          variant="amount"
          value={value.cash}
          onChange={(v) => props.onChange({ ...value, cash: v })}
          error={plan.error === "over" ? tr("driverPay.error.over") : undefined}
        />
      ) : null}
      {showOnline ? (
        <TextField
          label={tr("driverPay.onlineAmount")}
          variant="amount"
          value={value.online}
          onChange={(v) => props.onChange({ ...value, online: v })}
        />
      ) : null}
      <dl className="flex flex-col gap-1 text-caption">
        {plan.cash > 0n ? <Row label={tr("driverPay.cash")} value={plan.cash} /> : null}
        {plan.online > 0n ? <Row label={tr("driverPay.onlineWait")} value={plan.online} /> : null}
        {plan.debt > 0n ? <Row label={tr("driverPay.debt")} value={plan.debt} warn /> : null}
      </dl>
      {plan.error && plan.error !== "over" ? <span className="text-caption text-danger">{tr(`driverPay.error.${plan.error}`)}</span> : null}
      {plan.online > 0n ? (
        <>
          <label className="inline-flex min-h-12 cursor-pointer items-center gap-2 self-start rounded-control border border-border bg-surface px-3.5 font-semibold text-link">
            {props.receipt ? <CircleCheck size={18} strokeWidth={1.5} aria-hidden /> : <Camera size={18} strokeWidth={1.5} aria-hidden />}
            {props.receipt ? tr("driverPay.receiptDone") : tr("driverPay.receipt")}
            <input
              type="file"
              accept="image/jpeg,image/png,image/webp"
              capture="environment"
              className="sr-only"
              onChange={(e) => {
                const f = e.target.files?.[0];
                if (f) props.onReceipt(f);
                e.target.value = "";
              }}
            />
          </label>
          <span className="text-caption text-text-secondary">{tr("driverPay.onlineHint")}</span>
        </>
      ) : null}
      {err.message ? <Alert tone="danger" title={err.message} /> : null}
      {approval === "ask" || approval === "rejected" ? (
        <div className="flex flex-col gap-2">
          {approval === "rejected" ? <Badge tone="danger">{tr("driverPay.debtRejected")}</Badge> : null}
          <span className="text-caption text-text-secondary">{tr("driverPay.debtNeedsApproval")}</span>
          <Button variant="secondary" loading={asking} onClick={() => void ask()}>
            {tr("driverPay.askDebt")}
          </Button>
        </div>
      ) : null}
      {approval === "pending" ? (
        <div className="flex items-center gap-2">
          <Badge tone="warning">{tr("driverPay.debtPending")}</Badge>
          <Button variant="tertiary" size="sm" icon={RefreshCw} onClick={() => void qc.invalidateQueries({ queryKey: ["trips", "mine"] })}>
            {tr("driverPay.refresh")}
          </Button>
        </div>
      ) : null}
      {approval === "approved" ? (
        <Badge tone="success" icon={CircleCheck}>
          {tr("driverPay.debtApproved")}
        </Badge>
      ) : null}
    </div>
  );
}

function Segment<K extends string>(props: { label: string; items: readonly (readonly [K, string])[]; value: K; onChange: (k: K) => void }) {
  return (
    <div role="radiogroup" aria-label={props.label} className="grid auto-cols-fr grid-flow-col gap-1 rounded-control bg-border/60 p-1">
      {props.items.map(([k, label]) => (
        <button
          key={k}
          type="button"
          role="radio"
          aria-checked={props.value === k}
          onClick={() => props.onChange(k)}
          className={cn(
            "min-h-10 rounded-control px-2 text-caption font-semibold transition-colors",
            props.value === k ? "bg-surface text-link shadow-sm" : "text-text-secondary hover:text-text-primary",
          )}
        >
          {label}
        </button>
      ))}
    </div>
  );
}

function Row(props: { label: string; value: bigint; warn?: boolean }) {
  return (
    <div className="flex justify-between gap-2">
      <dt className="text-text-secondary">{props.label}</dt>
      <dd className={cn("font-mono font-semibold", props.warn && "text-warning")}>{formatMoney(fromTiyin(props.value))}</dd>
    </div>
  );
}
