import { describe, expect, it } from "vitest";
import type { CompanyRow, TariffRow } from "./api";
import {
  addDays,
  companyNotices,
  daysBetween,
  excessFor,
  latestTrialEnd,
  tashkentDay,
  trialDaysRemaining,
  trialTotalDays,
  usage,
} from "./company-card";

const start: TariffRow = {
  id: 1,
  code: "START",
  name: "Start",
  companies: 0,
  activeCompanies: 0,
  trialCompanies: 0,
  maxBranches: 1,
  maxUsers: 10,
  maxWarehouses: 1,
  modules: [],
  price: "750000.00",
  status: "ACTIVE",
};
const business: TariffRow = { ...start, id: 2, code: "BUSINESS", name: "Biznes", maxBranches: 3, maxUsers: 25, maxWarehouses: 3 };

const company = (over: Partial<CompanyRow> = {}): CompanyRow => ({
  id: 7,
  name: "Barakali",
  industry: "FMCG",
  status: "ACTIVE",
  tariff: "BUSINESS",
  createdAt: "2026-11-13T05:00:00Z",
  employees: 27,
  branches: 3,
  warehouses: 2,
  ...over,
});

describe("SA2-4 kompaniya kartasi hisoblari", () => {
  it("Toshkent kuni: UTC 20:00 — ertasi kun", () => {
    expect(tashkentDay(new Date("2026-11-26T20:00:00Z"))).toBe("2026-11-27");
    expect(daysBetween("2026-11-25", "2026-11-27")).toBe(2);
  });

  it("sinov qolgan kunlari (dizayn: 25.11 holatiga 27.11 — 2 kun)", () => {
    expect(trialDaysRemaining("2026-11-27T05:00:00Z", new Date("2026-11-25T11:40:00Z"))).toBe(2);
    expect(trialDaysRemaining("2026-11-27T05:00:00Z", new Date("2026-11-27T15:00:00Z"))).toBe(0);
    expect(trialDaysRemaining("2026-11-27T05:00:00Z", new Date("2026-11-28T15:00:00Z"))).toBe(-1);
  });

  it("uzaytirish: yangi sana, jami kun va eng kech sana", () => {
    const end = "2026-11-27T05:00:00Z";
    expect(tashkentDay(addDays(end, 7))).toBe("2026-12-04");
    expect(trialTotalDays("2026-11-13T05:00:00Z", addDays(end, 7))).toBe(21);
    expect(tashkentDay(latestTrialEnd("2026-11-13T05:00:00Z"))).toBe("2026-12-13");
  });

  it("ishlatilgan / limit: toʻlgan, oshgan, cheklovsiz", () => {
    expect(usage(18, 25)).toEqual({ used: 18, limit: 25, state: "ok", pct: 72 });
    expect(usage(3, 3)?.state).toBe("full");
    expect(usage(27, 25)).toMatchObject({ state: "over", pct: 100 });
    expect(usage(4, undefined)).toEqual({ used: 4, limit: null, state: "ok", pct: 0 });
    expect(usage(null, 3)).toBeNull();
  });

  it("pastroq tarifga sigʻmaydi — qaysi limitlar", () => {
    expect(excessFor(company(), start)).toEqual([
      { kind: "users", used: 27, limit: 10 },
      { kind: "branches", used: 3, limit: 1 },
      { kind: "warehouses", used: 2, limit: 1 },
    ]);
    expect(excessFor(company({ employees: 5 }), business)).toEqual([]);
  });

  it("ogohlantirishlar: toʻxtatilgan, limitdan oshgan (omborsiz), sinov", () => {
    const now = new Date("2026-11-25T11:40:00Z");
    expect(companyNotices(company(), business, now)).toEqual([{ kind: "over", excess: [{ kind: "users", used: 27, limit: 25 }] }]);
    expect(companyNotices(company({ status: "SUSPENDED", employees: 9 }), business, now)).toEqual([{ kind: "suspended", users: 9 }]);
    expect(companyNotices(company({ status: "TRIAL", employees: 6, trialEndsAt: "2026-11-27T05:00:00Z" }), business, now)).toEqual([
      { kind: "trial", until: "2026-11-27T05:00:00Z", left: 2 },
    ]);
    expect(companyNotices(company(), undefined, now)).toEqual([]);
  });
});
