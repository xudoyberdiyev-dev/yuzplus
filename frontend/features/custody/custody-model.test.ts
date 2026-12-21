import { describe, expect, it } from "vitest";
import { CUSTODY_TABS, daysTone, entrySign, formatIsoDay, hasDebt, inHand, MIN_DAYS } from "./custody-model";

describe("custody-model", () => {
  it("tabs and filter", () => {
    expect(CUSTODY_TABS).toEqual(["drivers", "goods", "unallocated"]);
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
});
