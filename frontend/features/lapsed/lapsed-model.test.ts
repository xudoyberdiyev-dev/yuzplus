import { describe, expect, it } from "vitest";
import { lapsedKey, splitLapsed, telHref, type LapsedRow } from "./lapsed-model";

const row = (customerId: number, due: boolean): LapsedRow => ({
  branchId: 1,
  branchName: "Toshkent",
  customerId,
  name: `Apteka ${customerId}`,
  intervalDays: 7,
  lastOrderDate: "2026-12-09",
  daysSince: 12,
  overdueDays: 5,
  orders: 6,
  avgOrder: "1000000.00",
  due,
});

describe("TK-1 lapsed model", () => {
  it("splits due and called rows keeping order", () => {
    const { due, done } = splitLapsed([row(1, true), row(2, false), row(3, true)]);
    expect(due.map((r) => r.customerId)).toEqual([1, 3]);
    expect(done.map((r) => r.customerId)).toEqual([2]);
  });

  it("keys by branch and customer", () => {
    expect(lapsedKey({ branchId: 2, customerId: 5 })).toBe("2:5");
  });

  it("builds tel links", () => {
    expect(telHref("+998 (90) 123-45-67")).toBe("tel:+998901234567");
    expect(telHref("90 123 45 67, 71 200")).toBe("tel:901234567");
    expect(telHref(undefined)).toBeNull();
    expect(telHref("—")).toBeNull();
  });
});
