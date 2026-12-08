import { describe, expect, it } from "vitest";
import { customRangeFromParams } from "@/lib/saved-reports";
import { absPct, drillHref, formatDecimal, formatScaled, isNegative, maxCents, pickUnit, previousMonth, share, type PnlMonth } from "./pnl";

const month = (ym: string, partial: boolean): PnlMonth => ({
  month: ym,
  from: `${ym}-01`,
  to: `${ym}-28`,
  partial,
  sales: "0.00",
  returns: "0.00",
  cost: "0.00",
  gross: "0.00",
  bonusReceived: "0.00",
  bonusGoodsProfit: "0.00",
  salary: "0.00",
  delivery: "0.00",
  rent: "0.00",
  other: "0.00",
  expenses: "0.00",
  net: "0.00",
});

describe("DH1 foyda va zarar yordamchilari", () => {
  it("birlik: ≥ 10 mln — million, aks holda ming", () => {
    expect(pickUnit(["9999999.99", "-5"])).toBe("k");
    expect(pickUnit(["1000", "-10000000.00"])).toBe("mln");
  });

  it("million/ming koʻrinishi HALF_UP, manfiy — «−»", () => {
    expect(formatScaled("3410000000.00", "mln")).toBe("3\u00a0410");
    expect(formatScaled("1499999.99", "mln")).toBe("1");
    expect(formatScaled("1500000.00", "mln")).toBe("2");
    expect(formatScaled("-41200000.00", "mln")).toBe("−41");
    expect(formatScaled("-400000.00", "mln")).toBe("0");
    expect(formatScaled("260000.00", "k")).toBe("260");
  });

  it("oʻnli vergul, foiz moduli, manfiylik", () => {
    expect(formatDecimal("13.4")).toBe("13,4");
    expect(absPct("-4.5")).toBe("4,5");
    expect(isNegative("-0.00")).toBe(false);
    expect(isNegative("-1.00")).toBe(true);
  });

  it("ustun ulushi va eng katta qiymat", () => {
    const max = maxCents(["100.00", "50.00", "-300.00"]);
    expect(max).toBe(10000n);
    expect(share("50.00", max)).toBe(0.5);
    expect(share("-5.00", max)).toBe(0);
    expect(share("1.00", 0n)).toBe(0);
  });

  it("oldingi tugagan oy — joriy oydan oldingisi", () => {
    expect(previousMonth([month("2026-11", false), month("2026-12", true)])?.month).toBe("2026-11");
    expect(previousMonth([month("2026-12", true)])).toBeNull();
  });

  it("drill-down havolasi va URL davri", () => {
    expect(drillHref("/reports/sales", "2026-11-01", "2026-11-30")).toBe("/reports/sales?from=2026-11-01&to=2026-11-30");
    expect(customRangeFromParams("2026-11-01", "2026-11-30")).toEqual({ from: "2026-11-01", to: "2026-11-30" });
    expect(customRangeFromParams("2026-12-01", "2026-11-30")).toBeUndefined();
    expect(customRangeFromParams("01.11.2026", "2026-11-30")).toBeUndefined();
    expect(customRangeFromParams(null, null)).toBeUndefined();
  });
});
