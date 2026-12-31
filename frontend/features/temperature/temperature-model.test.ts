import { describe, expect, it } from "vitest";
import { exportHref, formatDegrees, outside, parseTenths, rangeLabel } from "./temperature-model";

describe("TK-5 harorat qiymatlari", () => {
  it("vergul, nuqta, minus va plyus belgilarini tushunadi", () => {
    expect(parseTenths("4,5")).toBe(45);
    expect(parseTenths(" +8.0 ")).toBe(80);
    expect(parseTenths("−18")).toBe(-180);
    expect(parseTenths("-0,5")).toBe(-5);
    expect(parseTenths("60")).toBe(600);
  });

  it("notoʻgʻri va oraliqdan tashqari qiymatni rad etadi", () => {
    expect(parseTenths("")).toBeNull();
    expect(parseTenths("iliq")).toBeNull();
    expect(parseTenths("4,55")).toBeNull();
    expect(parseTenths("60,5")).toBeNull();
    expect(parseTenths("-41")).toBeNull();
  });

  it("chegaralar meʼyorga kiradi", () => {
    expect(outside(80, "2.0", "8.0")).toBe(false);
    expect(outside(20, "2.0", "8.0")).toBe(false);
    expect(outside(81, "2.0", "8.0")).toBe(true);
    expect(outside(-190, "-25.0", "-15.0")).toBe(false);
    expect(outside(-140, "-25.0", "-15.0")).toBe(true);
  });

  it("koʻrsatish: belgi va vergul", () => {
    expect(formatDegrees("4.5")).toBe("+4,5");
    expect(formatDegrees("-18.0")).toBe("−18,0");
    expect(formatDegrees("0.0")).toBe("0,0");
    expect(rangeLabel("2.0", "8.0")).toBe("+2,0 … +8,0 °C");
  });

  it("Excel havolasi", () => {
    expect(exportHref(3, "2026-12-01", "2026-12-21")).toBe("/api/temperature/readings/export?warehouseId=3&from=2026-12-01&to=2026-12-21");
    expect(exportHref(3, null, null)).toBe("/api/temperature/readings/export?warehouseId=3");
  });
});
