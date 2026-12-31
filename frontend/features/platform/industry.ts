import type { useTranslations } from "next-intl";
import type { ModuleKey } from "@/features/auth/use-feature";

const INDUSTRY_KEYS = {
  PHARMA: "industryPHARMA",
  FMCG: "industryFMCG",
  HOUSEHOLD: "industryHOUSEHOLD",
  BUILDING: "industryBUILDING",
  OTHER: "industryOTHER",
} as const;

export function industryLabel(t: ReturnType<typeof useTranslations<"platform">>, industry: string): string {
  return industry in INDUSTRY_KEYS ? t(INDUSTRY_KEYS[industry as keyof typeof INDUSTRY_KEYS]) : industry;
}

/**
 * KS2: soha shablonlari — yangi kompaniyada yoqiladigan modullar va soha hozir yaratiladimi.
 * Backend nusxasi: `CompanyProvisioner.Industry` (ikkalasi bir xil boʻlishi shart).
 */
export const INDUSTRY_TEMPLATES: Record<keyof typeof INDUSTRY_KEYS, { ready: boolean; modules: ModuleKey[] }> = {
  PHARMA: { ready: true, modules: ["mod_batch_expiry", "mod_marking", "mod_driver_app", "mod_pharma"] },
  FMCG: { ready: true, modules: ["mod_batch_expiry", "mod_marking", "mod_driver_app"] },
  HOUSEHOLD: { ready: true, modules: ["mod_batch_expiry", "mod_marking", "mod_driver_app"] },
  BUILDING: { ready: false, modules: ["mod_driver_app"] },
  OTHER: { ready: false, modules: ["mod_driver_app"] },
};

export function industryTemplate(industry: string): { ready: boolean; modules: ModuleKey[] } {
  return industry in INDUSTRY_TEMPLATES ? INDUSTRY_TEMPLATES[industry as keyof typeof INDUSTRY_KEYS] : { ready: false, modules: [] };
}
