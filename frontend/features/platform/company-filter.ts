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

/** Dizayndagi «Toʻlov kutilmoqda» tabi — server holati emas: muddati oʻtgan hisob-faktura bor, kompaniya hali toʻxtatilmagan. */
export const PAYMENT_AWAITED = "PAYMENT_AWAITED";

type FilterRow = Pick<CompanyRow, "name" | "tin" | "status" | "tariff" | "industry" | "paymentOverdueDays">;

export function paymentAwaited(c: Pick<CompanyRow, "status" | "paymentOverdueDays">): boolean {
  return (c.paymentOverdueDays ?? 0) > 0 && c.status !== "SUSPENDED";
}

/** Tab boʻyicha moslik: «Faol» — toʻlovi kechikmaganlar (kechikkanlar «Toʻlov kutilmoqda» tabida). */
export function matchesStatus(c: Pick<CompanyRow, "status" | "paymentOverdueDays">, status: string | null): boolean {
  if (status === null) return true;
  if (status === PAYMENT_AWAITED) return paymentAwaited(c);
  if (status === "ACTIVE") return c.status === "ACTIVE" && !paymentAwaited(c);
  return c.status === status;
}

export function filterCompanies<T extends FilterRow>(rows: readonly T[], f: CompanyFilter): T[] {
  const q = f.query.trim().toLocaleLowerCase("uz");
  const digits = q.replace(/\s+/g, "");
  return rows.filter(
    (c) =>
      (q === "" || c.name.toLocaleLowerCase("uz").includes(q) || (digits !== "" && (c.tin ?? "").includes(digits))) &&
      matchesStatus(c, f.status) &&
      (f.tariff === null || c.tariff === f.tariff) &&
      (f.industry === null || c.industry === f.industry),
  );
}

/** Excel eksport havolasi — roʻyxatdagi filtrlar bilan bir xil. */
export function companiesExportHref(f: CompanyFilter): string {
  const p = new URLSearchParams();
  if (f.query.trim()) p.set("q", f.query.trim());
  // Tablar bilan bir xil: «Toʻlov kutilmoqda» — payment=OVERDUE; «Faol» — kechikmaganlar (payment=CURRENT). Server toʻlov filtrini
  // faqat billing.view bilan hisobga oladi — ruxsatsiz ekranda ham kechikish koʻrinmaydi.
  if (f.status === PAYMENT_AWAITED) p.set("payment", "OVERDUE");
  else if (f.status) {
    p.set("status", f.status);
    if (f.status === "ACTIVE") p.set("payment", "CURRENT");
  }
  if (f.tariff) p.set("tariff", f.tariff);
  if (f.industry) p.set("industry", f.industry);
  const q = p.toString();
  return q ? `/api/platform/companies/export?${q}` : "/api/platform/companies/export";
}
