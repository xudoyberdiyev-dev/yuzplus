import { describe, expect, it } from "vitest";
import { EMPTY_COMPANY_FILTER, companiesExportHref, filterActive, filterCompanies } from "./company-filter";

const rows = [
  { name: "Shifo Dori", tin: "301234567", status: "ACTIVE", tariff: "CORPORATE", industry: "PHARMA" },
  { name: "Baraka Savdo", tin: "305555555", status: "TRIAL", tariff: "START", industry: "FMCG" },
  { name: "Uy Jihoz", tin: undefined, status: "SUSPENDED", tariff: "BUSINESS", industry: "HOUSEHOLD" },
];

describe("filterCompanies (SA2-3)", () => {
  it("filtrsiz — hammasi", () => {
    expect(filterCompanies(rows, EMPTY_COMPANY_FILTER)).toHaveLength(3);
    expect(filterActive(EMPTY_COMPANY_FILTER)).toBe(false);
  });
  it("nomi (katta-kichik harf farqsiz) va STIR boʻyicha qidiradi", () => {
    expect(filterCompanies(rows, { ...EMPTY_COMPANY_FILTER, query: "baraka" }).map((r) => r.name)).toEqual(["Baraka Savdo"]);
    expect(filterCompanies(rows, { ...EMPTY_COMPANY_FILTER, query: "301 234" }).map((r) => r.name)).toEqual(["Shifo Dori"]);
    expect(filterCompanies(rows, { ...EMPTY_COMPANY_FILTER, query: "yoʻq" })).toHaveLength(0);
  });
  it("holat, tarif va soha filtrlari birga ishlaydi", () => {
    expect(filterCompanies(rows, { ...EMPTY_COMPANY_FILTER, status: "TRIAL" }).map((r) => r.name)).toEqual(["Baraka Savdo"]);
    expect(filterCompanies(rows, { ...EMPTY_COMPANY_FILTER, tariff: "BUSINESS", industry: "HOUSEHOLD" })).toHaveLength(1);
    expect(filterCompanies(rows, { ...EMPTY_COMPANY_FILTER, tariff: "START", industry: "PHARMA" })).toHaveLength(0);
    expect(filterActive({ ...EMPTY_COMPANY_FILTER, industry: "PHARMA" })).toBe(true);
  });
});

describe("companiesExportHref (SA2-3)", () => {
  it("faqat berilgan filtrlarni qoʻshadi", () => {
    expect(companiesExportHref(EMPTY_COMPANY_FILTER)).toBe("/api/platform/companies/export");
    expect(companiesExportHref({ ...EMPTY_COMPANY_FILTER, query: " Shifo ", tariff: "START" })).toBe(
      "/api/platform/companies/export?q=Shifo&tariff=START",
    );
  });
});
