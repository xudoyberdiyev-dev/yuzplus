import { describe, expect, it } from "vitest";
import { bulkTotal, validPlaces } from "./bulk-check";

describe("V1T-4 ommaviy hisobdan oʻtkazish", () => {
  it("jami summa tiyinlarda (float yoʻq)", () => {
    expect(bulkTotal([{ total: "0.10" }, { total: "0.20" }, { total: "1250000.5" }])).toBe("1250000.80");
    expect(bulkTotal([])).toBe("0.00");
  });
  it("joylar soni 1…10 000", () => {
    expect(validPlaces("1")).toBe(true);
    expect(validPlaces("10000")).toBe(true);
    expect(validPlaces("0")).toBe(false);
    expect(validPlaces("10001")).toBe(false);
    expect(validPlaces("2,5")).toBe(false);
    expect(validPlaces("")).toBe(false);
    expect(validPlaces(undefined)).toBe(false);
  });
});
