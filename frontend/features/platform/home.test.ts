import { describe, expect, it } from "vitest";
import type { CompanyRow, TariffRow } from "./api";
import type { BillingDebtor, BillingInvoice } from "./billing";
import {
  addDays,
  clientStats,
  daysBetween,
  limitIssues,
  overdueIssues,
  sumMoney,
  tashkentIso,
  trialsEnding,
  upcomingPayments,
  upcomingRange,
} from "./home";

const company = (over: Partial<CompanyRow>): CompanyRow => ({
  id: 10,
  name: "Kompaniya",
  industry: "PHARMA",
  status: "ACTIVE",
  createdAt: "2026-06-01T05:00:00Z",
  employees: 5,
  tariff: "BUSINESS",
  ...over,
});

const invoice = (over: Partial<BillingInvoice>): BillingInvoice =>
  ({
    id: 1,
    number: "HF-1",
    companyId: 10,
    amount: "1000000.00",
    paid: "0.00",
    remaining: "1000000.00",
    status: "ISSUED",
    dueDate: "2026-12-28",
    periodStart: "2026-12-01",
    periodEnd: "2026-12-31",
    createdAt: "2026-12-01T05:00:00Z",
    tariff: "BUSINESS",
    lines: [],
    ...over,
  }) as BillingInvoice;

describe("SA-KARKAS bosh sahifa: sana yordamchilari", () => {
  it("Toshkent sanasi: UTC 20:00 — ertasi kun", () => {
    expect(tashkentIso(new Date("2026-12-26T20:00:00Z"))).toBe("2026-12-27");
  });
  it("kun qoʻshish va oraliq (oy/yil chegarasi)", () => {
    expect(addDays("2026-12-30", 3)).toBe("2027-01-02");
    expect(daysBetween("2026-12-27", "2027-01-03")).toBe(7);
    expect(upcomingRange("2026-12-27")).toEqual({ from: "2026-11-26", to: "2027-02-03" });
  });
});

describe("mijozlar koʻrsatkichlari", () => {
  const rows = [
    company({ id: 1, name: "Asosiy", createdAt: "2026-12-02T05:00:00Z" }),
    company({ id: 2, status: "ACTIVE", createdAt: "2026-12-05T05:00:00Z" }),
    company({ id: 3, status: "TRIAL", trialEndsAt: "2026-12-30T05:00:00Z", createdAt: "2026-11-20T05:00:00Z" }),
    company({ id: 4, status: "TRIAL", trialEndsAt: "2027-01-20T05:00:00Z", createdAt: "2026-11-30T20:30:00Z" }),
    company({ id: 5, status: "SUSPENDED", createdAt: "2026-05-01T05:00:00Z" }),
  ];
  it("asosiy kompaniya hisobga kirmaydi; yangi — Toshkent oyi boʻyicha", () => {
    expect(clientStats(rows, "2026-12-27")).toEqual({
      active: 1,
      trial: 2,
      trialEndingSoon: 1,
      newThisMonth: 2,
      newPrevMonth: 1,
      suspended: 1,
    });
  });
  it("sinov tugayotganlar: 7 kun ichida va tugaganlar, eng yaqini birinchi", () => {
    const list = trialsEnding(
      [...rows, company({ id: 6, name: "Eski", status: "TRIAL", trialEndsAt: "2026-12-20T05:00:00Z" })],
      "2026-12-27",
    );
    expect(list.map((t) => [t.id, t.daysLeft])).toEqual([
      [6, -7],
      [3, 3],
    ]);
  });
});

describe("toʻlovlar", () => {
  it("7 kun ichidagi ochiq hisob-fakturalar (toʻlangan, bekor, oʻtgan va uzoq — chiqmaydi)", () => {
    const list = upcomingPayments(
      [
        invoice({ id: 1, dueDate: "2027-01-03" }),
        invoice({ id: 2, dueDate: "2026-12-27", remaining: "250000.50", status: "PARTIAL" }),
        invoice({ id: 3, dueDate: "2026-12-28", status: "PAID", remaining: "0.00" }),
        invoice({ id: 4, dueDate: "2026-12-29", status: "CANCELLED" }),
        invoice({ id: 5, dueDate: "2026-12-26", status: "OVERDUE" }),
        invoice({ id: 6, dueDate: "2027-01-04" }),
      ],
      "2026-12-27",
    );
    expect(list.map((p) => [p.invoiceId, p.daysLeft])).toEqual([
      [2, 0],
      [1, 7],
    ]);
    expect(sumMoney(list.map((p) => p.remaining))).toBe("1250000.50");
  });
  it("pul yigʻindisi float’siz", () => {
    expect(sumMoney(["0.10", "0.20"])).toBe("0.30");
    expect(sumMoney(["100.5", "-0.75"])).toBe("99.75");
    expect(sumMoney([])).toBe("0.00");
  });
});

describe("diqqat talab qiladi", () => {
  it("limitdan oshish: foydalanuvchi va filial alohida; toʻxtatilgan va asosiy — yoʻq", () => {
    const tariffs = [{ code: "BUSINESS", name: "Biznes", maxUsers: 25, maxBranches: 3 }] as TariffRow[];
    const issues = limitIssues(
      [
        company({ id: 1, employees: 99 }),
        company({ id: 2, name: "A", employees: 27, branches: 4 }),
        company({ id: 3, employees: 30, status: "SUSPENDED" }),
        company({ id: 4, employees: 25, branches: 3 }),
      ],
      tariffs,
    );
    expect(issues.map((i) => [i.id, i.kind, i.used, i.limit])).toEqual([
      [2, "users", 27, 25],
      [2, "branches", 4, 3],
    ]);
  });
  it("muddati oʻtganlar: billing boʻlsa summa bilan, boʻlmasa kompaniya roʻyxatidan kunlar", () => {
    const debtors = [
      { companyId: 2, companyName: "B", daysOverdue: 3, overdueDebt: "750000.00" },
      { companyId: 3, companyName: "C", daysOverdue: 12, overdueDebt: "1200000.00" },
      { companyId: 4, companyName: "D", daysOverdue: 0, overdueDebt: "0.00" },
    ] as BillingDebtor[];
    expect(overdueIssues(debtors, []).map((o) => [o.id, o.days, o.amount])).toEqual([
      [3, 12, "1200000.00"],
      [2, 3, "750000.00"],
    ]);
    expect(overdueIssues(null, [company({ id: 5, paymentOverdueDays: 8 }), company({ id: 6 })])).toEqual([
      { id: 5, name: "Kompaniya", days: 8, amount: null },
    ]);
  });
});
