"use client";

import { useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Modal } from "@/components/ui/modal";
import { Select } from "@/components/ui/select";
import { Skeleton } from "@/components/ui/system-states";
import { toast } from "@/components/ui/toast";
import { ensureCsrf } from "@/features/auth/session";
import type { MoneyAccount } from "@/features/payments/api";
import { describeError } from "@/features/setup/form-error";
import { api, unwrap } from "@/lib/api/client";
import { useCashierOptions } from "./api";

const NONE = "none";
export const CASHIER_ROLE = "CASHIER";

/** V1T-6: tepada Kassir roli, pastda boshqa rollar (rol nomi, keyin ism boʻyicha). Kim tanlanishi mumkinligi — serverda. */
export function cashierGroups<T extends { fullName: string; roleCode: string; roleName: string }>(list: T[]): T[] {
  const rank = (o: T) => (o.roleCode === CASHIER_ROLE ? 0 : 1);
  return [...list].sort(
    (a, b) => rank(a) - rank(b) || a.roleName.localeCompare(b.roleName, "uz") || a.fullName.localeCompare(b.fullName, "uz"),
  );
}

/** Kassalarga kassir biriktirish (Filial rahbari, Direktor, Admin). Kassir amallarni faqat oʻz kassasida bajaradi. */
export function CashierDialog(props: { branchId: number; accounts: MoneyAccount[]; onClose: () => void }) {
  const t = useTranslations("cash.cashiers");
  const tc = useTranslations("common");
  const qc = useQueryClient();
  const kassas = props.accounts.filter((a) => a.kind === "CASH" && a.active);
  const options = useCashierOptions(props.branchId, true);
  const initial = Object.fromEntries(kassas.map((a) => [a.id, a.cashierId != null ? String(a.cashierId) : NONE]));
  const [values, setValues] = useState<Record<number, string>>(initial);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const changed = kassas.filter((a) => values[a.id] !== initial[a.id]);

  async function save() {
    setPending(true);
    setError(null);
    try {
      await ensureCsrf();
      for (const a of changed) {
        const v = values[a.id];
        await unwrap(
          api.PUT("/api/money-accounts/{id}/cashier", {
            params: { path: { id: a.id } },
            body: { cashierId: v === NONE || v == null ? undefined : Number(v) },
          }),
        );
      }
      await qc.invalidateQueries({ queryKey: ["money-accounts"] });
      toast({ tone: "success", title: t("saved") });
      props.onClose();
    } catch (e) {
      setError(e);
    } finally {
      setPending(false);
    }
  }

  const err = describeError(error);
  const people = [
    { value: NONE, label: t("none"), sub: t("noneSub") },
    ...cashierGroups(options.data ?? []).map((o) => ({
      value: String(o.id),
      label: o.fullName,
      sub: o.cashName ?? undefined,
      meta: o.roleName,
      group: o.roleCode === CASHIER_ROLE ? t("groupCashier") : t("groupOther"),
    })),
  ];
  return (
    <Modal
      open
      size="lg"
      onClose={props.onClose}
      title={t("title")}
      primaryAction={{ label: tc("save"), onClick: () => void save(), loading: pending, disabled: changed.length === 0 }}
      secondaryAction={{ label: tc("cancel"), onClick: props.onClose }}
    >
      <div className="flex min-h-[26rem] flex-col gap-4">
        <p className="text-text-secondary">{t("hint")}</p>
        {err.message ? <Alert tone="danger" title={err.message} /> : null}
        {options.error ? (
          <Alert tone="danger" title={t("loadError")} />
        ) : options.isPending ? (
          <Skeleton className="h-20 w-full" />
        ) : (
          kassas.map((a) => (
            <Select
              key={a.id}
              label={`${a.name} · ${a.code}`}
              value={values[a.id] ?? NONE}
              onChange={(v) => setValues((s) => ({ ...s, [a.id]: v ?? NONE }))}
              options={people}
            />
          ))
        )}
      </div>
    </Modal>
  );
}
