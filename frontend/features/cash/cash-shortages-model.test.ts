import { describe, expect, it } from "vitest";
import { cashShortagesFileName, dayLabel, shortageTrend } from "./cash-shortages-model";

describe("KASSA-KAM: oy jami oldingi oyga nisbatan", () => {
  it("tiyinigacha solishtiradi (float yoʻq)", () => {
    expect(shortageTrend("100.11", "30.00")).toEqual({ kind: "up", diff: "70.11" });
    expect(shortageTrend("0.10", "0.30")).toEqual({ kind: "down", diff: "0.20" });
    expect(shortageTrend("50.25", "50.25")).toEqual({ kind: "same" });
    expect(shortageTrend("0.00", "0.00")).toEqual({ kind: "none" });
    expect(shortageTrend("0.01", "0.00")).toEqual({ kind: "up", diff: "0.01" });
    expect(shortageTrend("9999999999999999.99", "0.01")).toEqual({ kind: "up", diff: "9999999999999999.98" });
  });

  it("ish kuni — vaqt zonasisiz (oy chegarasi surilmaydi)", () => {
    expect(dayLabel("2026-12-31")).toBe("31.12.2026");
    expect(dayLabel("2027-01-01")).toBe("01.01.2027");
  });

  it("Excel fayl nomi server bilan bir xil", () => {
    expect(cashShortagesFileName("2026-12")).toBe("kassa-kamomad-2026-12.xlsx");
  });
});
