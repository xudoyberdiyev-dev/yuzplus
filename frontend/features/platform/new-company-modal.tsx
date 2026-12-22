"use client";

import { Copy } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Modal } from "@/components/ui/modal";
import { Select } from "@/components/ui/select";
import { TextField } from "@/components/ui/text-field";
import { ApiError } from "@/lib/api/client";
import { formatMoney, formatQuantity } from "@/lib/format";
import { INDUSTRIES, isValidTin, useCreateCompany, useTariffs, type CreatedCompany, type Industry } from "./api";
import { industryLabel, industryTemplate } from "./industry";

type Errors = Partial<Record<"name" | "tin" | "directorName", string>>;

const EMPTY = { name: "", tin: "", industry: "PHARMA" as Industry, directorName: "", tariff: "BUSINESS", trialDays: "14" };

/** SA2: sinov 14–30 kun (Qoidalar «Sinov»). */
const TRIAL_OPTIONS = ["14", "21", "30"];

/**
 * «Yangi kompaniya» (SA0-5 minimal ustasi): nomi, STIR, soha, Direktor ismi → boʻsh kompaniya.
 * Natija — Direktor logini va vaqtinchalik parol, faqat shu oynada bir marta koʻrsatiladi.
 * KS2: sohaga qarab yoqiladigan modullar koʻrsatiladi; tayyor boʻlmagan soha — «Tez kunda», yaratib boʻlmaydi.
 */
export function NewCompanyModal({ open, onClose }: { open: boolean; onClose: () => void }) {
  const t = useTranslations("platform");
  const create = useCreateCompany();
  const [form, setForm] = useState(EMPTY);
  const [errors, setErrors] = useState<Errors>({});
  const [created, setCreated] = useState<CreatedCompany | null>(null);
  const [serverError, setServerError] = useState<string | null>(null);
  const template = industryTemplate(form.industry);
  const tariffs = useTariffs(open);
  const plan = tariffs.data?.find((p) => p.code === form.tariff);
  // SA2: soha shablonidan faqat tarifga kirgan modullar yoqiladi
  const modules = plan ? template.modules.filter((m) => plan.modules.includes(m)) : template.modules;
  const pharmaWithoutMarking = form.industry === "PHARMA" && plan !== undefined && !plan.modules.includes("mod_marking");

  function close() {
    setForm(EMPTY);
    setErrors({});
    setCreated(null);
    setServerError(null);
    create.reset();
    onClose();
  }

  function submit() {
    const next: Errors = {};
    if (!form.name.trim()) next.name = t("nameRequired");
    if (!isValidTin(form.tin)) next.tin = t("tinInvalid");
    if (!form.directorName.trim()) next.directorName = t("directorRequired");
    setErrors(next);
    if (Object.keys(next).length > 0) return;
    setServerError(null);
    create.mutate(
      {
        name: form.name.trim(),
        tin: form.tin.trim() || undefined,
        industry: form.industry,
        directorName: form.directorName.trim(),
        tariff: form.tariff,
        trialDays: Number(form.trialDays),
      },
      {
        onSuccess: setCreated,
        onError: (e) => setServerError(e instanceof ApiError ? e.message : t("nameRequired")),
      },
    );
  }

  if (created) {
    return (
      <Modal
        open={open}
        onClose={close}
        title={t("createdTitle")}
        size="md"
        primaryAction={{ label: t("done"), onClick: close }}
        hideSecondary
      >
        <div className="flex flex-col gap-[16px]">
          <Alert tone="warning" title={t("createdText")} />
          <Secret label={t("directorLogin")} value={created.directorLogin} copyLabel={t("copy")} copiedLabel={t("copied")} />
          <Secret label={t("tempPassword")} value={created.temporaryPassword} copyLabel={t("copy")} copiedLabel={t("copied")} />
        </div>
      </Modal>
    );
  }

  return (
    <Modal
      open={open}
      onClose={close}
      title={t("wizardTitle")}
      size="md"
      primaryAction={{ label: t("create"), onClick: submit, loading: create.isPending, disabled: !template.ready }}
      secondaryAction={{ label: t("back"), onClick: close }}
    >
      <div className="flex flex-col gap-[16px]">
        <p className="text-body text-text-secondary">{t("wizardSub")}</p>
        {serverError ? <Alert tone="danger" title={serverError} /> : null}
        <TextField
          label={t("name")}
          value={form.name}
          onChange={(v) => setForm((f) => ({ ...f, name: v }))}
          placeholder={t("namePh")}
          error={errors.name}
          required
          slashFocus={false}
          autoFocus
        />
        <TextField
          label={t("tinLabel")}
          value={form.tin}
          onChange={(v) => setForm((f) => ({ ...f, tin: v.replace(/\D/g, "").slice(0, 9) }))}
          hint={t("tinHint")}
          error={errors.tin}
          inputMode="numeric"
          slashFocus={false}
        />
        <Select
          label={t("industry")}
          options={INDUSTRIES.map((i) => ({ value: i, label: industryLabel(t, i) }))}
          value={form.industry}
          onChange={(v) => setForm((f) => ({ ...f, industry: (v as Industry | null) ?? "OTHER" }))}
          required
        />
        {template.ready ? (
          <p className="-mt-[8px] text-caption text-text-secondary" data-testid="industry-modules">
            {t("industryModules", { list: modules.map((m) => t(`m_${m}`)).join(" · ") })}
          </p>
        ) : (
          <Alert tone="info" title={t("industrySoon")} />
        )}
        <Select
          label={t("colTariff")}
          options={(tariffs.data ?? [])
            .filter((p) => p.status === "ACTIVE")
            .map((p) => ({ value: p.code, label: p.price ? `${p.name} · ${t("perMonth", { sum: formatMoney(p.price) })}` : p.name }))}
          value={form.tariff}
          onChange={(v) => v && setForm((f) => ({ ...f, tariff: v }))}
          disabled={!tariffs.data}
          required
        />
        {plan ? (
          <p className="-mt-[8px] text-caption text-text-secondary">
            {t("tariffLimitsShort", {
              b: formatQuantity(plan.maxBranches),
              u: formatQuantity(plan.maxUsers),
              w: formatQuantity(plan.maxWarehouses),
            })}
          </p>
        ) : null}
        {pharmaWithoutMarking ? <Alert tone="warning" title={t("pharmaNoMarking")} /> : null}
        <Select
          label={t("trialDays")}
          options={TRIAL_OPTIONS.map((d) => ({ value: d, label: t("daysN", { n: Number(d) }) }))}
          value={form.trialDays}
          onChange={(v) => v && setForm((f) => ({ ...f, trialDays: v }))}
          required
        />
        <TextField
          label={t("directorName")}
          value={form.directorName}
          onChange={(v) => setForm((f) => ({ ...f, directorName: v }))}
          placeholder={t("directorPh")}
          error={errors.directorName}
          required
          slashFocus={false}
        />
      </div>
    </Modal>
  );
}

export function Secret({ label, value, copyLabel, copiedLabel }: { label: string; value: string; copyLabel: string; copiedLabel: string }) {
  const [copied, setCopied] = useState(false);
  return (
    <div className="flex flex-col gap-[6px]">
      <span className="text-table font-medium text-text-secondary">{label}</span>
      <div className="flex items-center gap-[8px]">
        <code className="flex-1 rounded-card bg-table-header px-[12px] py-[8px] font-mono text-mono break-all">{value}</code>
        <Button
          type="button"
          variant="secondary"
          size="sm"
          icon={Copy}
          onClick={() => {
            void navigator.clipboard?.writeText(value).then(() => setCopied(true));
          }}
        >
          {copied ? copiedLabel : copyLabel}
        </Button>
      </div>
    </div>
  );
}
