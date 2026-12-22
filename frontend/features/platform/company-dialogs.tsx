"use client";

import { CalendarCheck } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Icon } from "@/components/ui/icon";
import { Consequences, Modal } from "@/components/ui/modal";
import { Radio } from "@/components/ui/selection-controls";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import type { ModuleKey } from "@/features/auth/use-feature";
import { parseUzDate } from "@/features/counterparties/api";
import { ApiError } from "@/lib/api/client";
import { formatDate, formatMoney, formatQuantity } from "@/lib/format";
import { trialDaysLeft, useCompanyStatus, useCompanyTariff, useCompanyTrial, type CompanyRow, type TariffRow } from "./api";
import { addDays, daysBetween, excessFor, latestTrialEnd, tashkentDay, trialTotalDays, type LimitExcess } from "./company-card";

/**
 * SA2-4: kompaniya kartasining tasdiqlash oynalari (dizayn `design/superadmin/Kompaniya kartasi 3c.dc.html`, 1–4-ramkalar):
 * tarifni oʻzgartirish, sinovni uzaytirish, toʻxtatish va qayta faollashtirish. Sabab hamma joyda majburiy — auditga yoziladi.
 * «Qachondan» (keyingi davr/darhol) va hisob-faktura — SA3 toʻlovlari bilan; hozir tarif darhol oʻzgaradi.
 */

function errorText(e: unknown, fallback: string): string {
  return e instanceof ApiError ? e.message : fallback;
}

function limitsText(t: ReturnType<typeof useTranslations<"platform">>, p: TariffRow): string {
  return t("tariffLimitsShort", {
    b: formatQuantity(p.maxBranches),
    u: formatQuantity(p.maxUsers),
    w: formatQuantity(p.maxWarehouses),
  });
}

function ReasonField({
  value,
  onChange,
  error,
  placeholder,
}: {
  value: string;
  onChange: (v: string) => void;
  error: string | null;
  placeholder: string;
}) {
  const t = useTranslations("platform");
  return (
    <TextField
      label={t("reasonRequiredLabel")}
      value={value}
      onChange={onChange}
      placeholder={placeholder}
      error={error ?? undefined}
      required
      maxLength={500}
      slashFocus={false}
    />
  );
}

export function TariffDialog({ company, tariffs, onClose }: { company: CompanyRow; tariffs: TariffRow[]; onClose: () => void }) {
  const t = useTranslations("platform");
  const change = useCompanyTariff();
  const [code, setCode] = useState(company.tariff);
  const [reason, setReason] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [serverError, setServerError] = useState<string | null>(null);
  const current = tariffs.find((p) => p.code === company.tariff);
  const plans = tariffs.filter((p) => p.status === "ACTIVE" || p.code === company.tariff);
  const target = tariffs.find((p) => p.code === code);
  const losing = current && target ? current.modules.filter((m) => !target.modules.includes(m)) : [];
  const excess = target && code !== company.tariff ? excessFor(company, target) : [];
  const archived = current !== undefined && current.status !== "ACTIVE";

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
            description: r.disabledModules.length ? t("tariffModulesOff", { n: formatQuantity(r.disabledModules.length) }) : undefined,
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
      title={t("tariffChange")}
      size="md"
      primaryAction={{
        label: t("tariffChange"),
        onClick: submit,
        loading: change.isPending,
        disabled: code === company.tariff || excess.length > 0,
      }}
      secondaryAction={{ label: t("back"), onClick: onClose }}
    >
      <div className="flex flex-col gap-[16px]">
        <p className="text-body text-text-secondary">{company.name}</p>
        {serverError ? (
          <Alert tone="danger" title={t("tariffNotChanged")}>
            {serverError}
          </Alert>
        ) : null}
        <fieldset className="flex flex-col gap-[8px]">
          <legend className="mb-[8px] text-caption text-text-secondary">{t("tariffNew")}</legend>
          {plans.map((p) => (
            <div key={p.code} className="rounded-card border border-border px-[12px] py-[6px]" data-testid={`plan-${p.code}`}>
              <Radio
                name="tariff"
                value={p.code}
                checked={code === p.code}
                onChange={setCode}
                label={p.code === company.tariff ? `${p.name} · ${archived ? t("tariffCurrentArchived") : t("tariffCurrent")}` : p.name}
                description={[p.price ? t("perMonth", { sum: formatMoney(p.price) }) : null, limitsText(t, p)].filter(Boolean).join(" · ")}
              />
            </div>
          ))}
        </fieldset>
        {archived && code !== company.tariff ? (
          <Alert tone="warning" title={t("tariffArchivedTitle")}>
            {t("tariffArchivedText")}
          </Alert>
        ) : null}
        {target && excess.length > 0 ? (
          <Alert tone="warning" title={t("tariffNoFit", { name: target.name, list: excessList(t, excess) })}>
            {t("tariffNoFitText")}
          </Alert>
        ) : target && code !== company.tariff ? (
          <p className="text-body text-text-secondary" data-testid="tariff-compare">
            {t("tariffUsageNew", {
              u: formatQuantity(company.employees),
              lu: formatQuantity(target.maxUsers),
              b: formatQuantity(company.branches ?? 0),
              lb: formatQuantity(target.maxBranches),
            })}
          </p>
        ) : null}
        {losing.length > 0 && excess.length === 0 ? (
          <Alert tone="warning" title={t("tariffLosingTitle")}>
            {losing.map((k) => t(`m_${k as ModuleKey}`)).join(", ")}
          </Alert>
        ) : null}
        <ReasonField value={reason} onChange={setReason} error={error} placeholder={t("tariffReasonPh")} />
      </div>
    </Modal>
  );
}

function excessList(t: ReturnType<typeof useTranslations<"platform">>, excess: LimitExcess[]): string {
  return excess.map((e) => t(`excess_${e.kind}`, { n: formatQuantity(e.used), limit: formatQuantity(e.limit) })).join(", ");
}

type TrialChoice = "7" | "14" | "custom";

export function TrialDialog({ company, onClose }: { company: CompanyRow; onClose: () => void }) {
  const t = useTranslations("platform");
  const extend = useCompanyTrial();
  const left = trialDaysLeft(company.createdAt, company.trialEndsAt);
  const end = company.trialEndsAt ?? addDays(company.createdAt, 14).toISOString();
  const latest = latestTrialEnd(company.createdAt);
  const [choice, setChoice] = useState<TrialChoice>(left >= 7 ? "7" : "custom");
  const [dateText, setDateText] = useState("");
  const [reason, setReason] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [serverError, setServerError] = useState<string | null>(null);

  const customDay = choice === "custom" ? parseUzDate(dateText) : undefined;
  const days = choice === "custom" ? (customDay ? daysBetween(tashkentDay(new Date(end)), customDay) : null) : Number(choice);
  const dateError =
    choice !== "custom" || !dateText.trim()
      ? null
      : customDay === null
        ? t("trialDateInvalid")
        : days !== null && days < 1
          ? t("trialDateEarly", { date: formatDate(new Date(end)) })
          : days !== null && days > left
            ? t("trialDateLate", { date: formatDate(latest) })
            : null;
  const valid = days !== null && days >= 1 && days <= left && dateError === null;
  const newEnd = valid ? addDays(end, days) : null;

  function submit() {
    if (!reason.trim()) {
      setError(t("reasonRequired"));
      return;
    }
    if (!valid || days === null) return;
    setError(null);
    setServerError(null);
    extend.mutate(
      { id: company.id, days, reason: reason.trim() },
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
      title={t("trialExtendLong")}
      size="sm"
      primaryAction={{ label: t("trialExtendBtn"), onClick: submit, loading: extend.isPending, disabled: !valid }}
      secondaryAction={{ label: t("back"), onClick: onClose }}
    >
      <div className="flex flex-col gap-[16px]">
        <p className="text-body text-text-secondary">{company.name}</p>
        {serverError ? <Alert tone="danger" title={serverError} /> : null}
        <div className="flex flex-col gap-[2px]" data-testid="trial-current">
          <span className="text-caption text-text-secondary">{t("trialCurrent")}</span>
          <span className="text-body text-text-primary">
            {t("trialRange", {
              from: formatDate(new Date(company.createdAt)),
              to: formatDate(new Date(end)),
              n: formatQuantity(trialTotalDays(company.createdAt, new Date(end))),
            })}
          </span>
        </div>
        <fieldset className="flex flex-col gap-[4px]">
          <legend className="mb-[4px] text-caption text-text-secondary">{t("trialExtendBy")}</legend>
          <div className="flex flex-wrap gap-x-[20px]">
            {(["7", "14"] as const).map((d) => (
              <Radio
                key={d}
                name="trial"
                value={d}
                checked={choice === d}
                disabled={Number(d) > left}
                onChange={() => setChoice(d)}
                label={t("plusDays", { n: formatQuantity(Number(d)) })}
              />
            ))}
            <Radio
              name="trial"
              value="custom"
              checked={choice === "custom"}
              onChange={() => setChoice("custom")}
              label={t("trialOtherDate")}
            />
          </div>
        </fieldset>
        {choice === "custom" ? (
          <TextField
            variant="date"
            label={t("trialNewEnd")}
            value={dateText}
            onChange={setDateText}
            placeholder={formatDate(latest)}
            hint={t("trialLatest", { date: formatDate(latest) })}
            error={dateError ?? undefined}
            slashFocus={false}
          />
        ) : null}
        {newEnd ? (
          <p className="inline-flex items-center gap-[8px] text-body text-text-primary" data-testid="trial-new-end">
            <Icon icon={CalendarCheck} size={16} className="text-success" />
            {t("trialNewEndText", { date: formatDate(newEnd), n: formatQuantity(trialTotalDays(company.createdAt, newEnd)) })}
          </p>
        ) : null}
        <ReasonField value={reason} onChange={setReason} error={error} placeholder={t("trialReasonPh")} />
      </div>
    </Modal>
  );
}

/** Toʻxtatish (nomni yozib tasdiqlash) yoki qayta faollashtirish. */
export function StatusDialog({ company, onClose }: { company: CompanyRow; onClose: () => void }) {
  const t = useTranslations("platform");
  const status = useCompanyStatus();
  const suspending = company.status !== "SUSPENDED";
  const [reason, setReason] = useState("");
  const [confirm, setConfirm] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [serverError, setServerError] = useState<string | null>(null);
  const confirmed = !suspending || confirm.trim() === company.name.trim();

  function submit() {
    if (!reason.trim()) {
      setError(t("reasonRequired"));
      return;
    }
    if (!confirmed) return;
    setError(null);
    setServerError(null);
    status.mutate(
      { id: company.id, status: suspending ? "SUSPENDED" : "ACTIVE", reason: reason.trim() },
      {
        onSuccess: () => {
          toast({ tone: "success", title: suspending ? t("suspended") : t("activated") });
          onClose();
        },
        onError: (e) => setServerError(errorText(e, t("actionFailed"))),
      },
    );
  }

  return (
    <Modal
      open
      onClose={onClose}
      tone={suspending ? "danger" : "default"}
      size="sm"
      title={suspending ? t("stopTitle") : t("reactTitle")}
      primaryAction={{
        label: suspending ? t("stopTitle") : t("reactTitle"),
        onClick: submit,
        loading: status.isPending,
        disabled: !confirmed,
      }}
      secondaryAction={{ label: t("back"), onClick: onClose }}
    >
      <div className="flex flex-col gap-[16px]">
        <p className="text-body text-text-secondary">{suspending ? t("stopSub", { name: company.name }) : company.name}</p>
        {serverError ? <Alert tone="danger" title={serverError} /> : null}
        {suspending ? (
          <div className="text-body text-text-primary">
            <span className="font-semibold">{t("stopIf")}</span>
            <Consequences
              items={[
                t("stopUsers", { n: formatQuantity(company.employees) }),
                t("stopBranches", { b: formatQuantity(company.branches ?? 0), w: formatQuantity(company.warehouses ?? 0) }),
                t("stopData"),
              ]}
            />
          </div>
        ) : null}
        <ReasonField value={reason} onChange={setReason} error={error} placeholder={suspending ? t("stopReasonPh") : t("reactReasonPh")} />
        {suspending ? (
          <TextField
            label={t("stopConfirm", { name: company.name })}
            value={confirm}
            onChange={setConfirm}
            placeholder={company.name}
            autoComplete="off"
            slashFocus={false}
          />
        ) : (
          <p className="text-body text-text-secondary">{t("reactNote", { n: formatQuantity(company.employees) })}</p>
        )}
      </div>
    </Modal>
  );
}
