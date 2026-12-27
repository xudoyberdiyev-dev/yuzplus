"use client";

import { ArrowLeft, ArrowRight, Apple, BrickWall, CircleCheck, FileText, type LucideIcon, Pill, Shapes, SprayCan, X } from "lucide-react";
import { useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useRef, useState, type ReactNode } from "react";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { Icon } from "@/components/ui/icon";
import { Modal } from "@/components/ui/modal";
import { Checkbox } from "@/components/ui/selection-controls";
import { Stepper } from "@/components/ui/stepper";
import { ErrorState, ForbiddenState, Skeleton } from "@/components/ui/system-states";
import { TextField } from "@/components/ui/text-field";
import { ApiError } from "@/lib/api/client";
import { cn } from "@/lib/cn";
import { formatDate, formatMoney, formatQuantity } from "@/lib/format";
import {
  INDUSTRIES,
  hasPlatformPermission,
  useCompanies,
  useCreateCompany,
  usePlatformMe,
  useTariffs,
  type CreatedCompany,
  type Industry,
} from "./api";
import {
  EMPTY_WIZARD,
  TRIAL_MAX,
  TRIAL_MIN,
  WIZARD_STEPS,
  duplicateTin,
  monthlyPrice,
  parseTrialDays,
  pharmaWithoutMarking,
  stepOfField,
  toRequest,
  trialEndDate,
  validateStep,
  type WizardErrors,
  type WizardField,
  type WizardForm,
  type WizardStep,
} from "./company-wizard";
import { industryLabel, industryTemplate } from "./industry";
import { platformLegalPdfUrl, sortCurrent, useLegalCurrent } from "./legal";
import { PlatformPage } from "./platform-shell";
import { Secret } from "./secret";

const INDUSTRY_ICONS: Record<Industry, LucideIcon> = {
  PHARMA: Pill,
  FMCG: Apple,
  HOUSEHOLD: SprayCan,
  BUILDING: BrickWall,
  OTHER: Shapes,
};

/** Tanlov plitkasi (soha, tarif): holat — chegara rangi + belgi + `aria-pressed`. */
function Tile({ selected, onClick, children }: { selected: boolean; onClick: () => void; children: ReactNode }) {
  return (
    <button
      type="button"
      aria-pressed={selected}
      onClick={onClick}
      className={cn(
        "flex min-h-[44px] flex-col gap-[4px] rounded-card border p-[12px] text-left transition-colors",
        selected ? "border-primary-button bg-primary-soft" : "border-border bg-surface hover:bg-table-header",
      )}
    >
      {children}
    </button>
  );
}

/**
 * SA2-5: «Yangi kompaniya» ustasi — 4 qadam (Kompaniya → Soha va tarif → Administrator → Xulosa) va natija.
 * Qadamlar orasida maʼlumot saqlanadi; server xatosi (masalan, STIR band) tegishli qadamga qaytaradi.
 * Natija — Direktor logini va vaqtinchalik parol, faqat shu ekranda bir marta.
 */
export function NewCompanyWizard() {
  const t = useTranslations("platform");
  const router = useRouter();
  const me = usePlatformMe();
  const unauthorized = me.error instanceof ApiError && (me.error.isUnauthorized || me.error.isForbidden);
  const allowed = hasPlatformPermission(me.data, "companies.create");
  const tariffs = useTariffs(me.isSuccess && allowed);
  const companies = useCompanies(me.isSuccess && allowed);
  const create = useCreateCompany();
  // SA6-6b: amaldagi hujjat versiyalari — mijoz tanishtiriladi, kompaniya yaratilganda uning nomidan qabul qilinadi
  const legal = useLegalCurrent(me.isSuccess && allowed);
  const legalDocs = sortCurrent(legal.data ?? []);

  const [step, setStep] = useState<WizardStep>(0);
  const [form, setForm] = useState<WizardForm>(EMPTY_WIZARD);
  const [errors, setErrors] = useState<WizardErrors>({});
  const [serverError, setServerError] = useState<string | null>(null);
  const [created, setCreated] = useState<CreatedCompany | null>(null);
  const [createdName, setCreatedName] = useState("");
  const [exiting, setExiting] = useState(false);
  const headingRef = useRef<HTMLHeadingElement>(null);

  useEffect(() => {
    if (unauthorized) router.replace("/admin/login");
  }, [unauthorized, router]);

  // Sarlavhaga fokus faqat qadam almashganda (birinchi yuklanishda maydonning autoFocus'i qoladi)
  const firstRender = useRef(true);
  useEffect(() => {
    if (firstRender.current) {
      firstRender.current = false;
      return;
    }
    headingRef.current?.focus();
  }, [step]);

  // 7: vaqtinchalik parol mutatsiya keshida qolmasin
  const resetCreate = create.reset;
  useEffect(() => () => resetCreate(), [resetCreate]);

  const plan = tariffs.data?.find((p) => p.code === form.tariff);
  const activePlans = (tariffs.data ?? []).filter((p) => p.status === "ACTIVE");
  const template = industryTemplate(form.industry);
  const modules = plan ? template.modules.filter((m) => plan.modules.includes(m)) : template.modules;
  const takenBy = duplicateTin(form.tin, companies.data?.companies);
  const price = monthlyPrice(tariffs.data, form.tariff);
  const days = parseTrialDays(form.trialDays);
  const trialEnd = days === null ? null : trialEndDate(new Date(), days);
  const ctx = { ready: (i: Industry) => industryTemplate(i).ready, tariffs: tariffs.data };
  const dirty = JSON.stringify(form) !== JSON.stringify(EMPTY_WIZARD);

  function set<K extends keyof WizardForm>(key: K, value: WizardForm[K]) {
    setForm((f) => ({ ...f, [key]: value }));
    setErrors((e) => ({ ...e, [key]: undefined }));
  }

  function next() {
    const e = validateStep(step, form, ctx);
    if (step === 0 && takenBy) e.tin = "wzTinTaken";
    setErrors(e);
    if (Object.keys(e).length > 0) {
      const first = Object.keys(e)[0] as WizardField;
      if (step === 3 && first !== "offer") setStep(stepOfField(first));
      return;
    }
    if (step < 3) {
      setStep((s) => (s + 1) as WizardStep);
      return;
    }
    if (!legal.data) {
      setErrors({ offer: "wzLegalLoadError" });
      if (legal.isError) void legal.refetch();
      return;
    }
    setServerError(null);
    const request = { ...toRequest(form), legalAccepted: legalDocs.map((d) => d.id) };
    create.mutate(request, {
      onSuccess: (r) => {
        setCreatedName(request.name);
        setCreated(r);
      },
      onError: (err) => {
        const msg = err instanceof ApiError ? err.message : "";
        if (err instanceof ApiError && err.code === "company.tinTaken") {
          setErrors({ tin: msg });
          setStep(0);
          return;
        }
        if (err instanceof ApiError && (err.code === "legal.onboardingStale" || err.code === "legal.onboardingRequired")) {
          setForm((f) => ({ ...f, offer: false }));
          setErrors({ offer: msg });
          void legal.refetch();
          return;
        }
        if (err instanceof ApiError && err.code === "company.trialDays") {
          setErrors({ trialDays: msg });
          setStep(1);
          return;
        }
        setServerError(msg ? `${msg} ${t("wzCreateFailed")}` : t("wzCreateFailed"));
      },
    });
  }

  function back() {
    setErrors({});
    setServerError(null);
    setStep((s) => Math.max(0, s - 1) as WizardStep);
  }

  function restart() {
    setForm(EMPTY_WIZARD);
    setErrors({});
    setServerError(null);
    setCreated(null);
    create.reset();
    setStep(0);
  }

  function exit() {
    if (dirty && !created) setExiting(true);
    else router.push("/admin/companies");
  }

  /** Xato matni: i18n kaliti (mahalliy tekshiruv) yoki server matni. */
  const err = (f: WizardField) => {
    const v = errors[f];
    if (!v) return undefined;
    if (v === "wzTinTaken") return t("wzTinTaken", { name: takenBy?.name ?? "" });
    if (v === "wzTrialRange") return t("wzTrialRange", { min: formatQuantity(TRIAL_MIN), max: formatQuantity(TRIAL_MAX) });
    return t.has(v as never) ? t(v as never) : v;
  };

  const money = (amount: string | null | undefined) => (amount ? t("perMonth", { sum: formatMoney(amount) }) : "—");

  const loading = me.isPending || (allowed && (tariffs.isPending || companies.isPending));

  return (
    <PlatformPage login={me.data?.login} active="companies" title={t("newCompany")}>
      <div className="mx-auto flex w-full max-w-[1280px] flex-col gap-[20px] p-[24px]">
        <div className="flex flex-wrap items-center gap-[12px]">
          <Link
            href="/admin/companies"
            onClick={(e) => {
              e.preventDefault();
              exit();
            }}
            className="inline-flex w-fit items-center gap-[6px] text-table text-link hover:underline"
          >
            <Icon icon={ArrowLeft} size={16} />
            {t("toCompanies")}
          </Link>
          <h1 className="flex-1 text-page-title">{t("wizardTitle")}</h1>
          {!created && me.isSuccess && allowed ? (
            <Button variant="secondary" icon={X} onClick={exit}>
              {t("wzExit")}
            </Button>
          ) : null}
        </div>

        {me.isError && !unauthorized ? (
          <ErrorState error={me.error} onRetry={() => void me.refetch()} />
        ) : me.isSuccess && !allowed ? (
          <ForbiddenState />
        ) : tariffs.isError ? (
          <ErrorState error={tariffs.error} onRetry={() => void tariffs.refetch()} />
        ) : loading ? (
          <div className="flex flex-col gap-[12px]" data-testid="wizard-loading">
            <Skeleton className="h-[40px] w-full" />
            <Skeleton className="h-[320px] w-full" />
          </div>
        ) : created ? (
          <Card>
            <div className="mx-auto flex max-w-[560px] flex-col items-center gap-[16px] py-[16px] text-center">
              <span className="flex size-[48px] items-center justify-center rounded-full bg-primary-soft text-success">
                <Icon icon={CircleCheck} size="md" />
              </span>
              <h2 className="text-subtitle">{t("wzCreated", { name: createdName })}</h2>
              {trialEnd ? <p className="text-body text-text-secondary">{t("wzTrialUntil", { date: formatDate(trialEnd) })}</p> : null}
              <div className="flex w-full flex-col gap-[16px] text-left">
                <Alert tone="warning" title={t("createdText")} />
                <Secret label={t("directorLogin")} value={created.directorLogin} copyLabel={t("copy")} copiedLabel={t("copied")} />
                <Secret label={t("tempPassword")} value={created.temporaryPassword} copyLabel={t("copy")} copiedLabel={t("copied")} />
              </div>
              <div className="flex flex-wrap justify-center gap-[12px]">
                <Button variant="secondary" onClick={restart}>
                  {t("wzAddAnother")}
                </Button>
                <Button
                  onClick={() => {
                    create.reset();
                    router.push(`/admin/companies/${created.id}`);
                  }}
                >
                  {t("wzOpenCard")}
                </Button>
              </div>
            </div>
          </Card>
        ) : (
          <>
            <Stepper
              steps={WIZARD_STEPS.map((k) => ({ key: k, label: t(k) }))}
              current={step}
              onStepClick={(i) => {
                setErrors({});
                setServerError(null);
                setStep(i as WizardStep);
              }}
            />
            <div className="grid gap-[20px] lg:grid-cols-[minmax(0,1fr)_320px]">
              <Card>
                <fieldset disabled={create.isPending} className="flex flex-col gap-[16px]">
                  <h2 ref={headingRef} tabIndex={-1} className="text-subtitle outline-none">
                    {t(WIZARD_STEPS[step])}
                  </h2>
                  {serverError ? (
                    <Alert tone="danger" title={t("wzCreateFailedTitle")}>
                      {serverError}
                    </Alert>
                  ) : null}

                  {step === 0 ? (
                    <>
                      <TextField
                        label={t("wzTin")}
                        value={form.tin}
                        onChange={(v) => set("tin", v.replace(/\D/g, "").slice(0, 9))}
                        hint={t("tinHint")}
                        error={err("tin")}
                        inputMode="numeric"
                        required
                        slashFocus={false}
                        autoFocus
                      />
                      {takenBy && !errors.tin ? (
                        <Alert
                          tone="warning"
                          title={t("wzTinTaken", { name: takenBy.name })}
                          action={
                            takenBy.id !== undefined ? (
                              <Link href={`/admin/companies/${takenBy.id}`} className="text-table text-link hover:underline">
                                {t("wzOpenCard")}
                              </Link>
                            ) : undefined
                          }
                        >
                          {t("wzTinTakenHint")}
                        </Alert>
                      ) : null}
                      <TextField
                        label={t("name")}
                        value={form.name}
                        onChange={(v) => set("name", v)}
                        placeholder={t("namePh")}
                        error={err("name")}
                        required
                        slashFocus={false}
                      />
                    </>
                  ) : null}

                  {step === 1 ? (
                    <>
                      <div role="group" aria-label={t("industry")} className="flex flex-col gap-[8px]">
                        <span className="text-table font-medium text-text-secondary">{t("industry")}</span>
                        <div className="grid grid-cols-2 gap-[8px] sm:grid-cols-3 lg:grid-cols-5">
                          {INDUSTRIES.map((i) => (
                            <Tile key={i} selected={form.industry === i} onClick={() => set("industry", i)}>
                              <Icon
                                icon={INDUSTRY_ICONS[i]}
                                size={20}
                                className={form.industry === i ? "text-link" : "text-text-secondary"}
                              />
                              <span className="text-table font-medium">{industryLabel(t, i)}</span>
                              {!industryTemplate(i).ready ? <span className="text-caption text-text-secondary">{t("wzSoon")}</span> : null}
                            </Tile>
                          ))}
                        </div>
                        {err("industry") ? <p className="text-caption text-danger">{err("industry")}</p> : null}
                        {template.ready ? (
                          <p className="text-caption text-text-secondary" data-testid="industry-modules">
                            {t("industryModules", { list: modules.map((m) => t(`m_${m}`)).join(" · ") })}
                          </p>
                        ) : (
                          <Alert tone="info" title={t("industrySoon")} />
                        )}
                      </div>

                      <div role="group" aria-label={t("colTariff")} className="flex flex-col gap-[8px]">
                        <span className="text-table font-medium text-text-secondary">{t("colTariff")}</span>
                        <div className="grid gap-[8px] sm:grid-cols-3">
                          {activePlans.map((p) => (
                            <Tile key={p.code} selected={form.tariff === p.code} onClick={() => set("tariff", p.code)}>
                              <span className="text-body font-semibold">{p.name}</span>
                              <span className="tabular text-table">{money(p.price)}</span>
                              <span className="text-caption text-text-secondary">
                                {t("tariffLimitsShort", {
                                  b: p.maxBranches,
                                  u: p.maxUsers,
                                  w: p.maxWarehouses,
                                })}
                              </span>
                            </Tile>
                          ))}
                        </div>
                        {err("tariff") ? <p className="text-caption text-danger">{err("tariff")}</p> : null}
                      </div>

                      {pharmaWithoutMarking(form.industry, plan) ? <Alert tone="warning" title={t("pharmaNoMarking")} /> : null}

                      <TextField
                        label={t("wzTrial")}
                        value={form.trialDays}
                        onChange={(v) => set("trialDays", v.replace(/\D/g, "").slice(0, 2))}
                        hint={t("wzTrialHint", { min: formatQuantity(TRIAL_MIN), max: formatQuantity(TRIAL_MAX) })}
                        error={err("trialDays")}
                        inputMode="numeric"
                        suffix={t("wzDays")}
                        required
                        slashFocus={false}
                      />
                    </>
                  ) : null}

                  {step === 2 ? (
                    <>
                      <p className="text-body text-text-secondary">{t("wzAdminText")}</p>
                      <TextField
                        label={t("directorName")}
                        value={form.directorName}
                        onChange={(v) => set("directorName", v)}
                        placeholder={t("directorPh")}
                        error={err("directorName")}
                        required
                        slashFocus={false}
                        autoFocus
                      />
                      <Alert tone="info" title={t("wzAdminLogin")} />
                    </>
                  ) : null}

                  {step === 3 ? (
                    <>
                      <dl className="grid grid-cols-[minmax(0,180px)_1fr] gap-x-[16px] gap-y-[8px] text-table" data-testid="wizard-review">
                        <dt className="text-text-secondary">{t("name")}</dt>
                        <dd>{form.name.trim()}</dd>
                        <dt className="text-text-secondary">{t("wzTin")}</dt>
                        <dd className="tabular">{form.tin}</dd>
                        <dt className="text-text-secondary">{t("industry")}</dt>
                        <dd>{industryLabel(t, form.industry)}</dd>
                        <dt className="text-text-secondary">{t("colTariff")}</dt>
                        <dd>{plan ? `${plan.name} · ${money(plan.price)}` : form.tariff}</dd>
                        <dt className="text-text-secondary">{t("wzTrial")}</dt>
                        <dd>
                          {days !== null && trialEnd ? t("wzTrialSummary", { n: formatQuantity(days), date: formatDate(trialEnd) }) : "—"}
                        </dd>
                        <dt className="text-text-secondary">{t("directorName")}</dt>
                        <dd>{form.directorName.trim()}</dd>
                      </dl>
                      {pharmaWithoutMarking(form.industry, plan) ? <Alert tone="warning" title={t("pharmaNoMarking")} /> : null}
                      <div className="flex flex-col gap-[4px]">
                        <Checkbox
                          label={
                            legalDocs.length > 0
                              ? t("wzOfferVersions", {
                                  docs: legalDocs.map((d) => t("wzOfferDoc", { doc: t(`lgKind_${d.kind}`), v: d.version })).join(", "),
                                })
                              : t("wzOffer")
                          }
                          checked={form.offer}
                          onChange={(v) => set("offer", v)}
                          error={!!errors.offer}
                        />
                        {legalDocs.length > 0 ? (
                          <ul className="flex flex-wrap gap-x-[16px] gap-y-[4px] pl-[24px]" data-testid="wizard-legal-docs">
                            {legalDocs.map((d) => (
                              <li key={d.id}>
                                <a
                                  href={platformLegalPdfUrl(d.id)}
                                  target="_blank"
                                  rel="noopener"
                                  className="inline-flex min-h-[32px] items-center gap-[4px] text-table text-link underline-offset-2 hover:underline"
                                >
                                  <Icon icon={FileText} size={16} />
                                  {t("wzOfferPdf", { doc: t(`lgKind_${d.kind}`), v: d.version })}
                                </a>
                              </li>
                            ))}
                          </ul>
                        ) : null}
                        {legal.isError ? (
                          <Alert
                            tone="danger"
                            title={t("wzLegalLoadError")}
                            action={
                              <Button variant="tertiary" size="sm" onClick={() => void legal.refetch()}>
                                {t("wzLegalRetry")}
                              </Button>
                            }
                          />
                        ) : null}
                        {err("offer") ? <p className="text-caption text-danger">{err("offer")}</p> : null}
                      </div>
                    </>
                  ) : null}

                  <div className="flex flex-wrap items-center gap-[12px] border-t border-border pt-[16px]">
                    {step > 0 ? (
                      <Button variant="secondary" icon={ArrowLeft} onClick={back}>
                        {t("back")}
                      </Button>
                    ) : null}
                    <span className="flex-1 text-caption text-text-secondary">
                      {t("wzStepOf", { n: formatQuantity(step + 1), total: formatQuantity(4) })}
                    </span>
                    <Button
                      icon={step < 3 ? ArrowRight : undefined}
                      onClick={next}
                      loading={create.isPending}
                      disabled={step === 0 && takenBy !== null}
                    >
                      {step < 3 ? t("wzNext") : create.isPending ? t("wzCreating") : t("create")}
                    </Button>
                  </div>
                </fieldset>
              </Card>

              <aside aria-label={t("wzSummary")}>
                <Card title={t("wzSummary")}>
                  <div className="flex flex-col gap-[12px] text-table">
                    <SummaryRow
                      title={`1 · ${t("wzStepCompany")}`}
                      rows={form.name.trim() ? [form.name.trim(), form.tin ? `${t("wzTin")} ${form.tin}` : ""] : []}
                      empty={t("wzEmpty")}
                    />
                    <SummaryRow
                      title={`2 · ${t("wzStepTariff")}`}
                      rows={
                        step >= 1
                          ? [
                              `${industryLabel(t, form.industry)} · ${plan?.name ?? form.tariff}`,
                              trialEnd ? t("wzTrialSummary", { n: formatQuantity(days ?? 0), date: formatDate(trialEnd) }) : "",
                            ]
                          : []
                      }
                      empty={t("wzEmpty")}
                    />
                    <SummaryRow
                      title={`3 · ${t("wzStepAdmin")}`}
                      rows={form.directorName.trim() ? [form.directorName.trim()] : []}
                      empty={t("wzEmpty")}
                    />
                    <div className="flex flex-col gap-[4px] border-t border-border pt-[12px]">
                      <span className="text-text-secondary">{t("wzPrice")}</span>
                      <span className="tabular text-subtitle" data-testid="wizard-price">
                        {step >= 1 && price ? t("perMonth", { sum: formatMoney(price) }) : "—"}
                      </span>
                      <span className="text-caption text-text-secondary">
                        {step >= 1 && trialEnd ? t("wzPriceNote", { date: formatDate(trialEnd) }) : t("wzPriceLater")}
                      </span>
                    </div>
                  </div>
                </Card>
              </aside>
            </div>
          </>
        )}
      </div>

      <Modal
        open={exiting}
        onClose={() => setExiting(false)}
        title={t("wzExitTitle")}
        tone="danger"
        size="sm"
        primaryAction={{ label: t("wzExit"), onClick: () => router.push("/admin/companies") }}
        secondaryAction={{ label: t("back"), onClick: () => setExiting(false) }}
      >
        <p className="text-body text-text-secondary">{t("wzExitText")}</p>
      </Modal>
    </PlatformPage>
  );
}

function SummaryRow({ title, rows, empty }: { title: string; rows: string[]; empty: string }) {
  const filled = rows.filter(Boolean);
  return (
    <div className="flex flex-col gap-[2px]">
      <span className="font-medium">{title}</span>
      {filled.length === 0 ? (
        <span className="text-caption text-text-secondary">{empty}</span>
      ) : (
        filled.map((r) => (
          <span key={r} className="text-text-secondary">
            {r}
          </span>
        ))
      )}
    </div>
  );
}
