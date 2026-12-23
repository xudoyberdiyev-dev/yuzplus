import { describe, expect, it } from "vitest";
import {
  accountingLinks,
  type AccountingSummary,
  currentMonth,
  isEmptyMonth,
  isMonth,
  monthParts,
  monthRange,
  shiftMonth,
} from "./accounting-model";

const base: AccountingSummary = {
  month: "2026-12",
  from: "2026-12-01",
  to: "2026-12-31",
  branchId: 1,
  receipts: { count: 0, amount: "0.00" },
  supplierReturns: { count: 0, amount: "0.00" },
  sales: { count: 0, amount: "0.00" },
  salesVat: "0.00",
  salesReturns: { count: 0, amount: "0.00" },
  netSales: "0.00",
  invoices: { pending: 0, sent: 0, pendingAll: 0, overdueAll: 0 },
};

describe("Buxgalteriya paneli — oy", () => {
  it("YYYY-MM tekshiruvi", () => {
    expect(isMonth("2026-12")).toBe(true);
    expect(isMonth("2026-01")).toBe(true);
    expect(isMonth("2026-13")).toBe(false);
    expect(isMonth("2026-00")).toBe(false);
    expect(isMonth("2026-1")).toBe(false);
    expect(isMonth(null)).toBe(false);
  });

  it("joriy oy — Toshkent vaqti boʻyicha (UTC 31-dekabr 20:00 = Toshkentda 1-yanvar)", () => {
    expect(currentMonth(new Date("2026-12-31T20:00:00Z"))).toBe("2027-01");
    expect(currentMonth(new Date("2026-12-31T18:00:00Z"))).toBe("2026-12");
  });

  it("oyni siljitish yil chegarasidan oʻtadi", () => {
    expect(shiftMonth("2026-01", -1)).toBe("2025-12");
    expect(shiftMonth("2026-12", 1)).toBe("2027-01");
    expect(shiftMonth("2026-06", -18)).toBe("2024-12");
  });

  it("oy chegaralari (kabisa yili)", () => {
    expect(monthRange("2028-02")).toEqual({ from: "2028-02-01", to: "2028-02-29" });
    expect(monthRange("2026-02")).toEqual({ from: "2026-02-01", to: "2026-02-28" });
    expect(monthRange("2026-12")).toEqual({ from: "2026-12-01", to: "2026-12-31" });
    expect(monthParts("2026-03")).toEqual({ key: "m3", year: 2026 });
  });

  it("kartalar mavjud roʻyxatlarga shu oy oraligʻi bilan olib boradi", () => {
    const l = accountingLinks("2026-11");
    expect(l.receipts).toBe("/receipts?status=posted&from=2026-11-01&to=2026-11-30");
    expect(l.sales).toBe("/reports/sales?from=2026-11-01&to=2026-11-30&vat=gross");
    expect(l.supplierReturns).toBe("/supplier-returns?status=POSTED");
    expect(l.salesReturns).toBe("/reports/returns?from=2026-11-01&to=2026-11-30");
    expect(l.invoicesPending).toBe("/invoices?status=pending&from=2026-11-01&to=2026-11-30");
    expect(l.invoicesSent).toBe("/invoices?status=sent&from=2026-11-01&to=2026-11-30");
    expect(l.invoicesPendingAll).toBe("/invoices?status=pending");
  });

  it("fakturalar havolasida tanlangan filial (musbat butun son)", () => {
    const l = accountingLinks("2026-11", 5);
    expect(l.invoicesPending).toBe("/invoices?status=pending&from=2026-11-01&to=2026-11-30&branchId=5");
    expect(l.invoicesSent).toBe("/invoices?status=sent&from=2026-11-01&to=2026-11-30&branchId=5");
    expect(l.invoicesPendingAll).toBe("/invoices?status=pending&branchId=5");
    expect(l.receipts).not.toContain("branchId");
    expect(accountingLinks("2026-11", -1).invoicesPendingAll).toBe("/invoices?status=pending");
    expect(accountingLinks("2026-11", null).invoicesSent).not.toContain("branchId");
  });

  it("boʻsh oy: hujjat yoʻq; hozir kutilayotgan eski fakturalar oyni boʻsh emas qilmaydi", () => {
    expect(isEmptyMonth(base)).toBe(true);
    expect(isEmptyMonth({ ...base, invoices: { ...base.invoices, pendingAll: 4, overdueAll: 2 } })).toBe(true);
    expect(isEmptyMonth({ ...base, sales: { count: 1, amount: "100.00" } })).toBe(false);
    expect(isEmptyMonth({ ...base, receipts: { count: 2 } })).toBe(false);
    expect(isEmptyMonth({ ...base, invoices: { ...base.invoices, sent: 1 } })).toBe(false);
  });
});
