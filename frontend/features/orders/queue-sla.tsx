"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { can } from "@/features/auth/can";
import { ensureCsrf, useMe } from "@/features/auth/session";
import { describeError } from "@/features/setup/form-error";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";

type BranchSla = components["schemas"]["BranchSla"];

/** Chegaralar toʻgʻrimi: butun son, 1 ≤ sariq < qizil ≤ 720 (server ham tekshiradi). */
export function slaValid(warn: string, alert: string): boolean {
  if (!/^\d+$/.test(warn) || !/^\d+$/.test(alert)) return false;
  const w = Number(warn);
  const a = Number(alert);
  return w >= 1 && a > w && a <= 720;
}

/** NQ2: filial boʻyicha kutish chegaralari (sariq/qizil, soat) — orders.queueSla (Direktor, Filial rahbari — oʻz filiali). */
export function QueueSlaCard() {
  const t = useTranslations("orders");
  const me = useMe();
  const allowed = can(me.data, "orders.queueSla");
  const q = useQuery({
    queryKey: ["orders", "queue-sla"],
    queryFn: () => unwrap(api.GET("/api/orders/queue/sla")),
    enabled: allowed,
  });
  if (!allowed) return null;
  return (
    <section className="flex flex-col gap-3 rounded-card border border-border bg-surface p-4" aria-label={t("queue.slaTitle")}>
      <div>
        <h2 className="text-section-title">{t("queue.slaTitle")}</h2>
        <p className="mt-1 text-table text-text-secondary">{t("queue.slaHint")}</p>
      </div>
      {q.error ? <Alert tone="danger" title={describeError(q.error).message ?? ""} /> : null}
      {(q.data ?? []).map((b) => (
        <SlaRow key={b.branchId} row={b} />
      ))}
    </section>
  );
}

function SlaRow({ row }: { row: BranchSla }) {
  const t = useTranslations("orders");
  const qc = useQueryClient();
  const [warn, setWarn] = useState(String(row.warnHours));
  const [alert, setAlert] = useState(String(row.alertHours));
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const dirty = warn !== String(row.warnHours) || alert !== String(row.alertHours);
  const valid = slaValid(warn, alert);
  async function save() {
    setPending(true);
    setError(null);
    try {
      await ensureCsrf();
      await unwrap(
        api.PUT("/api/orders/queue/sla/{branchId}", {
          params: { path: { branchId: row.branchId } },
          body: { warnHours: Number(warn), alertHours: Number(alert) },
        }),
      );
      await qc.invalidateQueries({ queryKey: ["orders"] });
      toast({ tone: "success", title: t("queue.slaSaved", { branch: row.branch }) });
    } catch (e) {
      setError(e);
    } finally {
      setPending(false);
    }
  }
  const err = describeError(error);
  return (
    <div className="flex flex-wrap items-end gap-3 border-t border-border pt-3">
      <div className="min-w-40 flex-1">
        <div className="font-medium">{row.branch}</div>
        <Badge tone={row.custom ? "info" : "neutral"}>{row.custom ? t("queue.slaCustom") : t("queue.slaDefault")}</Badge>
      </div>
      <TextField label={t("queue.slaWarn")} value={warn} onChange={setWarn} inputMode="numeric" className="w-32" />
      <TextField
        label={t("queue.slaAlert")}
        value={alert}
        onChange={setAlert}
        inputMode="numeric"
        className="w-32"
        error={dirty && !valid ? t("queue.slaInvalid") : undefined}
      />
      <Button variant="secondary" loading={pending} disabled={!dirty || !valid} onClick={() => void save()}>
        {t("queue.slaSave")}
      </Button>
      {err.message ? <Alert tone="danger" title={err.message} className="w-full" /> : null}
    </div>
  );
}
