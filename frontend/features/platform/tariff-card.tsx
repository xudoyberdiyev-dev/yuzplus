"use client";

import { useTranslations } from "next-intl";
import { useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { Modal } from "@/components/ui/modal";
import { Select } from "@/components/ui/select";
import { Skeleton } from "@/components/ui/system-states";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import type { ModuleKey } from "@/features/auth/use-feature";
import { ApiError } from "@/lib/api/client";
import { formatDate, formatMoney, formatQuantity } from "@/lib/format";
import { trialDaysLeft, useCompanyTariff, useCompanyTrial, useTariffs, type CompanyRow, type TariffRow } from "./api";

const TRIAL_STEPS = [3, 7, 14, 16];

/**
 * SA2: kompaniya kartasida «Tarif va limitlar» — tarif, narx (ruxsat bilan), filial/foydalanuvchi/ombor limitlari, sinov muddati;
 * tarifni oʻzgartirish va sinovni uzaytirish (sabab majburiy, auditga). Ruxsatsiz tugmalar yashiriladi — tekshiruv serverda.
 */
export function TariffCard({ company, permissions }: { company: CompanyRow; permissions: readonly string[] }) {
  const t = useTranslations("platform");
  const tariffs = useTariffs(true);
  const [dialog, setDialog] = useState<"tariff" | "trial" | null>(null);
  const plan = tariffs.data?.find((p) => p.code === company.tariff);
  const canTariff = permissions.includes("companies.tariff");
  const canTrial = permissions.includes("companies.trial") && company.status === "TRIAL";
  const left = trialDaysLeft(company.createdAt, company.trialEndsAt);

  return (
    <Card
      title={t("tariffTitle")}
      actions={
        <div className="flex gap-[8px]">
          {canTrial && left > 0 ? (
            <Button variant="secondary" size="sm" onClick={() => setDialog("trial")}>
              {t("trialExtend")}
            </Button>
          ) : null}
          {canTariff ? (
            <Button variant="secondary" size="sm" onClick={() => setDialog("tariff")} disabled={!tariffs.data}>
              {t("tariffChange")}
            </Button>
          ) : null}
        </div>
      }
    >
      {tariffs.isError ? (
        <Alert tone="danger" title={t("tariffsError")} />
      ) : !tariffs.data ? (
        <Skeleton className="h-[72px] w-full" />
      ) : (
        <dl className="grid grid-cols-1 gap-x-[24px] gap-y-[12px] text-table sm:grid-cols-3">
          <Item label={t("colTariff")} value={plan?.name ?? company.tariff} />
          <Item label={t("tariffPrice")} value={plan?.price ? t("perMonth", { sum: formatMoney(plan.price) }) : "—"} />
          <Item
            label={t("trialUntil")}
            value={company.status === "TRIAL" && company.trialEndsAt ? formatDate(new Date(company.trialEndsAt)) : "—"}
          />
          <Item label={t("colBranches")} value={usage(company.branches, plan?.maxBranches, t("overLimit"))} />
          <Item label={t("colEmployees")} value={usage(company.employees, plan?.maxUsers, t("overLimit"))} />
          <Item label={t("warehouses")} value={usage(company.warehouses, plan?.maxWarehouses, t("overLimit"))} />
        </dl>
      )}
      {dialog === "tariff" && tariffs.data ? (
        <TariffDialog company={company} tariffs={tariffs.data} onClose={() => setDialog(null)} />
      ) : null}
      {dialog === "trial" ? <TrialDialog company={company} left={left} onClose={() => setDialog(null)} /> : null}
    </Card>
  );
}

/** «ishlatilgan / limit»; {@code over} — limitdan oshgan belgisi matni. */
function usage(used: number | null | undefined, limit: number | undefined, over: string): string {
  if (used === null || used === undefined) return "—";
  if (limit === undefined) return formatQuantity(used);
  const text = `${formatQuantity(used)} / ${formatQuantity(limit)}`;
  return used > limit ? `${text} · ${over}` : text;
}

function Item({ label, value }: { label: string; value: string }) {
  return (
    <div className="flex flex-col gap-[2px]">
      <dt className="text-caption text-text-secondary">{label}</dt>
      <dd className="text-text-primary">{value}</dd>
    </div>
  );
}

function errorText(e: unknown, fallback: string): string {
  return e instanceof ApiError ? e.message : fallback;
}

function TariffDialog({ company, tariffs, onClose }: { company: CompanyRow; tariffs: TariffRow[]; onClose: () => void }) {
  const t = useTranslations("platform");
  const change = useCompanyTariff();
  const [code, setCode] = useState(company.tariff);
  const [reason, setReason] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [serverError, setServerError] = useState<string | null>(null);
  const options = tariffs
    .filter((p) => p.status === "ACTIVE" || p.code === company.tariff)
    .map((p) => ({ value: p.code, label: p.price ? `${p.name} · ${t("perMonth", { sum: formatMoney(p.price) })}` : p.name }));
  const target = tariffs.find((p) => p.code === code);
  const current = tariffs.find((p) => p.code === company.tariff);
  const losing = current && target ? current.modules.filter((m) => !target.modules.includes(m)) : [];

  function submit() {
    if (!reason.trim()) {
      setError(t("reasonRequired"));
      return;
    }
    setError(null);
    setServerError(null);
    change.mutate(
      { id: company.id, tariff: code, reason: reason.trim() },
      {
        onSuccess: (r) => {
          toast({
            tone: "success",
            title: t("tariffChanged"),
            description: r.disabledModules.length ? t("tariffModulesOff", { n: r.disabledModules.length }) : undefined,
          });
          onClose();
        },
        onError: (e) => setServerError(errorText(e, t("tariffsError"))),
      },
    );
  }

  return (
    <Modal
      open
      onClose={onClose}
      title={t("tariffChangeTitle", { name: company.name })}
      size="md"
      primaryAction={{ label: t("save"), onClick: submit, loading: change.isPending, disabled: code === company.tariff }}
      secondaryAction={{ label: t("back"), onClick: onClose }}
    >
      <div className="flex flex-col gap-[16px]">
        {serverError ? <Alert tone="danger" title={serverError} /> : null}
        <Select label={t("colTariff")} value={code} onChange={(v) => v && setCode(v)} options={options} />
        {target ? (
          <p className="text-body text-text-secondary">
            {t("tariffLimits", {
              b: formatQuantity(target.maxBranches),
              u: formatQuantity(target.maxUsers),
              w: formatQuantity(target.maxWarehouses),
            })}
          </p>
        ) : null}
        {losing.length > 0 ? (
          <Alert tone="warning" title={t("tariffLosingTitle")}>
            {losing.map((k) => t(`m_${k as ModuleKey}`)).join(", ")}
          </Alert>
        ) : null}
        <TextField
          label={t("reason")}
          value={reason}
          onChange={setReason}
          placeholder={t("tariffReasonPh")}
          error={error ?? undefined}
          required
          slashFocus={false}
        />
      </div>
    </Modal>
  );
}

function TrialDialog({ company, left, onClose }: { company: CompanyRow; left: number; onClose: () => void }) {
  const t = useTranslations("platform");
  const extend = useCompanyTrial();
  const steps = [...TRIAL_STEPS.filter((d) => d < left), left].filter((d, i, a) => d > 0 && a.indexOf(d) === i);
  const [days, setDays] = useState(String(steps[0] ?? left));
  const [reason, setReason] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [serverError, setServerError] = useState<string | null>(null);

  function submit() {
    if (!reason.trim()) {
      setError(t("reasonRequired"));
      return;
    }
    setError(null);
    setServerError(null);
    extend.mutate(
      { id: company.id, days: Number(days), reason: reason.trim() },
      {
        onSuccess: (r) => {
          toast({ tone: "success", title: t("trialExtended", { date: formatDate(new Date(r.trialEndsAt)) }) });
          onClose();
        },
        onError: (e) => setServerError(errorText(e, t("tariffsError"))),
      },
    );
  }

  return (
    <Modal
      open
      onClose={onClose}
      title={t("trialExtendTitle", { name: company.name })}
      size="md"
      primaryAction={{ label: t("trialExtend"), onClick: submit, loading: extend.isPending }}
      secondaryAction={{ label: t("back"), onClick: onClose }}
    >
      <div className="flex flex-col gap-[16px]">
        <p className="text-body text-text-secondary">{t("trialExtendText", { n: left })}</p>
        {serverError ? <Alert tone="danger" title={serverError} /> : null}
        <Select
          label={t("trialDays")}
          value={days}
          onChange={(v) => v && setDays(v)}
          options={steps.map((d) => ({ value: String(d), label: t("daysN", { n: d }) }))}
        />
        <TextField
          label={t("reason")}
          value={reason}
          onChange={setReason}
          placeholder={t("trialReasonPh")}
          error={error ?? undefined}
          required
          slashFocus={false}
        />
      </div>
    </Modal>
  );
}
