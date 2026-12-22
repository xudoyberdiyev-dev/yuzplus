import type { CompanyRow } from "@/features/platform/api";

/** SA2-3: kompaniyalar roʻyxati filtri (qidiruv — nomi yoki STIR; holat, tarif, soha). */
export interface CompanyFilter {
  query: string;
  status: string | null;
  tariff: string | null;
  industry: string | null;
}

export const EMPTY_COMPANY_FILTER: CompanyFilter = { query: "", status: null, tariff: null, industry: null };

export function filterActive(f: CompanyFilter): boolean {
  return f.query.trim() !== "" || f.status !== null || f.tariff !== null || f.industry !== null;
}

export function filterCompanies<T extends Pick<CompanyRow, "name" | "tin" | "status" | "tariff" | "industry">>(
  rows: readonly T[],
  f: CompanyFilter,
): T[] {
  const q = f.query.trim().toLocaleLowerCase("uz");
  const digits = q.replace(/\s+/g, "");
  return rows.filter(
    (c) =>
      (q === "" || c.name.toLocaleLowerCase("uz").includes(q) || (digits !== "" && (c.tin ?? "").includes(digits))) &&
      (f.status === null || c.status === f.status) &&
      (f.tariff === null || c.tariff === f.tariff) &&
      (f.industry === null || c.industry === f.industry),
  );
}

/** Excel eksport havolasi — roʻyxatdagi filtrlar bilan bir xil. */
export function companiesExportHref(f: CompanyFilter): string {
  const p = new URLSearchParams();
  if (f.query.trim()) p.set("q", f.query.trim());
  if (f.status) p.set("status", f.status);
  if (f.tariff) p.set("tariff", f.tariff);
  if (f.industry) p.set("industry", f.industry);
  const q = p.toString();
  return q ? `/api/platform/companies/export?${q}` : "/api/platform/companies/export";
}
