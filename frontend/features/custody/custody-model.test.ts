import { describe, expect, it } from "vitest";
import {
  CUSTODY_TABS,
  daysTone,
  groupDebts,
  oneOf,
  overdueTone,
  entrySign,
  formatIsoDay,
  hasDebt,
  inHand,
  MIN_DAYS,
} from "./custody-model";

describe("custody-model", () => {
  it("tabs and filter", () => {
    expect(CUSTODY_TABS).toEqual(["waybills", "drivers", "goods", "unallocated", "disputes"]);
    expect(MIN_DAYS[0]).toBe(0);
  });

  it("daysTone", () => {
    expect(daysTone(0)).toBe("neutral");
    expect(daysTone(2)).toBe("neutral");
    expect(daysTone(3)).toBe("warning");
    expect(daysTone(6)).toBe("warning");
    expect(daysTone(7)).toBe("danger");
    expect(daysTone(400)).toBe("danger");
  });

  it("entrySign — to/from holder", () => {
    const e = { fromType: "CUSTOMER", fromId: 5, toType: "DRIVER", toId: 9 };
    expect(entrySign(e, "DRIVER", 9)).toBe(1);
    expect(entrySign(e, "DRIVER", 8)).toBe(-1);
    expect(entrySign({ fromType: "DRIVER", fromId: 9, toType: "CASHBOX", toId: 1 }, "DRIVER", 9)).toBe(-1);
  });

  it("formatIsoDay", () => {
    expect(formatIsoDay("2026-12-21")).toBe("21.12.2026");
    expect(formatIsoDay("x")).toBe("x");
  });

  it("inHand / hasDebt", () => {
    expect(inHand("1000.00")).toBe(true);
    expect(inHand("0.01")).toBe(true);
    expect(inHand("-300.00")).toBe(false);
    expect(inHand("0.00")).toBe(false);
    expect(hasDebt("0")).toBe(false);
    expect(hasDebt("500.00")).toBe(true);
    expect(hasDebt("-1500.00")).toBe(false);
  });

  it("groupDebts — odam boʻyicha yigʻadi, tiyin aniqligida, katta qarz avval", () => {
    const rows = [
      { debt: "100.10", overdueDays: 0, driverId: 1, driver: "Ali" },
      { debt: "0.20", overdueDays: 5, driverId: 1, driver: "Ali" },
      { debt: "500.00", overdueDays: 31, driverId: 2, driver: "Vali" },
      { debt: "50.00", overdueDays: 0, driverId: null, driver: null },
    ];
    expect(groupDebts(rows, "driver")).toEqual([
      { id: 2, name: "Vali", count: 1, debt: "500.00", overdue: "500.00" },
      { id: 1, name: "Ali", count: 2, debt: "100.30", overdue: "0.20" },
      { id: null, name: null, count: 1, debt: "50.00", overdue: "0.00" },
    ]);
    expect(groupDebts([], "manager")).toEqual([]);
  });

  it("overdueTone", () => {
    expect(overdueTone(0)).toBe("neutral");
    expect(overdueTone(1)).toBe("warning");
    expect(overdueTone(29)).toBe("warning");
    expect(overdueTone(30)).toBe("danger");
  });

  it("oneOf", () => {
    expect(oneOf(["CASH", "ONLINE"] as const, "CASH")).toBe("CASH");
    expect(oneOf(["CASH"] as const, "X")).toBeNull();
    expect(oneOf(["CASH"] as const, null)).toBeNull();
  });
});
