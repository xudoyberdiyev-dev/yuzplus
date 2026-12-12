import type { components } from "@/lib/api/schema";

type Branch = components["schemas"]["Branch"];

/** Hujjatlarda (faktura, akt sverka, nakladnoy, TTN, etiketka) chiqadigan rekvizit maydonlari. */
export type RequisiteField = "legalName" | "tin" | "address" | "bank" | "director" | "accountant";

/** Q12-5 (1): filial rekvizitlarida yetishmayotgan maydonlar — boʻsh boʻlsa, chop etiladigan hujjatda boʻsh joy qoladi. */
export function requisiteGaps(b: Pick<Branch, "legalName" | "tin" | "address" | "bankAccounts" | "directorName" | "accountantName">) {
  const gaps: RequisiteField[] = [];
  if (!b.legalName?.trim()) gaps.push("legalName");
  if (!b.tin?.trim()) gaps.push("tin");
  if (!b.address?.trim()) gaps.push("address");
  if (!b.bankAccounts?.length) gaps.push("bank");
  if (!b.directorName?.trim()) gaps.push("director");
  if (!b.accountantName?.trim()) gaps.push("accountant");
  return gaps;
}

/** Hujjatlarga tushadigan bank hisobi: asosiy, boʻlmasa birinchisi. */
export function mainBank(b: Pick<Branch, "bankAccounts">) {
  return b.bankAccounts.find((a) => a.main) ?? b.bankAccounts[0] ?? null;
}
