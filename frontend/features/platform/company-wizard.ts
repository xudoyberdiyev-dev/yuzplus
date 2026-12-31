import type { Industry, NewCompany, TariffRow } from "./api";

/**
 * SA2-5: «Yangi kompaniya» ustasi — sof mantiq (qadam tekshiruvi, narx, sinov tugashi).
 * Komponent faqat koʻrsatadi; xatolar — `platform` nomlar fazosidagi i18n kalitlari.
 */
export type WizardStep = 0 | 1 | 2 | 3;
export const WIZARD_STEPS = ["wzStepCompany", "wzStepTariff", "wzStepAdmin", "wzStepSummary"] as const;

export interface WizardForm {
  name: string;
  tin: string;
  industry: Industry;
  tariff: string;
  trialDays: string;
  directorName: string;
  offer: boolean;
}

export const EMPTY_WIZARD: WizardForm = {
  name: "",
  tin: "",
  industry: "PHARMA",
  tariff: "BUSINESS",
  trialDays: "14",
  directorName: "",
  offer: false,
};

/** Qoidalar «Sinov»: 14 kun, uzaytirish bilan jami koʻpi bilan 30 kun (backend: `company.trialDays`). */
export const TRIAL_MIN = 14;
export const TRIAL_MAX = 30;

export type WizardField = "name" | "tin" | "industry" | "tariff" | "trialDays" | "directorName" | "offer";
export type WizardErrors = Partial<Record<WizardField, string>>;

export function parseTrialDays(input: string): number | null {
  if (!/^\d{1,2}$/.test(input.trim())) return null;
  const n = Number(input.trim());
  return n >= TRIAL_MIN && n <= TRIAL_MAX ? n : null;
}

/** Shu STIR bilan platformada kompaniya bormi — bor boʻlsa uning id va nomi (server ham 409 `company.tinTaken` qaytaradi). */
export function duplicateTin(
  tin: string,
  companies: readonly { id?: number; name: string; tin?: string | null }[] | undefined,
): { id?: number; name: string } | null {
  const v = tin.trim();
  if (!v || !companies) return null;
  const c = companies.find((x) => x.tin === v);
  return c ? { id: c.id, name: c.name } : null;
}

/** Bitta qadam tekshiruvi; boʻsh obyekt — davom etish mumkin. */
export function validateStep(
  step: WizardStep,
  form: WizardForm,
  ctx: { ready: (industry: Industry) => boolean; tariffs?: readonly TariffRow[] } = { ready: () => true },
): WizardErrors {
  const e: WizardErrors = {};
  if (step === 0) {
    if (!form.name.trim()) e.name = "nameRequired";
    if (!/^\d{9}$/.test(form.tin.trim())) e.tin = "tinInvalid";
  }
  if (step === 1) {
    if (!ctx.ready(form.industry)) e.industry = "industrySoonShort";
    if (ctx.tariffs && !ctx.tariffs.some((p) => p.code === form.tariff && p.status === "ACTIVE")) e.tariff = "wzTariffRequired";
    if (parseTrialDays(form.trialDays) === null) e.trialDays = "wzTrialRange";
  }
  if (step === 2) {
    if (!form.directorName.trim()) e.directorName = "directorRequired";
  }
  if (step === 3) {
    Object.assign(e, validateStep(0, form, ctx), validateStep(1, form, ctx), validateStep(2, form, ctx));
    if (!form.offer) e.offer = "wzOfferRequired";
  }
  return e;
}

/** Xatoli maydon qaysi qadamda (server xatosidan keyin oʻsha qadamga qaytish uchun). */
export function stepOfField(field: WizardField): WizardStep {
  if (field === "name" || field === "tin") return 0;
  if (field === "industry" || field === "tariff" || field === "trialDays") return 1;
  if (field === "directorName") return 2;
  return 3;
}

/**
 * Taxminiy oylik narx — tarif narxi (qoʻshimcha modullar va limitdan oshish SA3 hisob-fakturasida).
 * Narx ruxsatsizlarga kelmaydi (null) — u holda null.
 */
export function monthlyPrice(tariffs: readonly TariffRow[] | undefined, code: string): string | null {
  return tariffs?.find((p) => p.code === code)?.price ?? null;
}

/** Sinov tugash sanasi: bugundan N kun keyin (birinchi toʻlov shu kundan). */
export function trialEndDate(now: Date, days: number): Date {
  const d = new Date(now.getTime());
  d.setDate(d.getDate() + days);
  return d;
}

/** Farmatsevtika + markirovkasiz tarif (Start) — ogohlantirish, davom etish mumkin. */
export function pharmaWithoutMarking(industry: Industry, plan: TariffRow | undefined): boolean {
  return industry === "PHARMA" && plan !== undefined && !plan.modules.includes("mod_marking");
}

export function toRequest(form: WizardForm): NewCompany {
  return {
    name: form.name.trim(),
    tin: form.tin.trim(),
    industry: form.industry,
    directorName: form.directorName.trim(),
    tariff: form.tariff,
    trialDays: parseTrialDays(form.trialDays) ?? TRIAL_MIN,
  };
}
