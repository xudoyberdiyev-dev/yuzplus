import type { useTranslations } from "next-intl";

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
