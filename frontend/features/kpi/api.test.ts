import { describe, expect, it } from "vitest";
import { kpiExportHref, monthRange, weekRange } from "./api";

describe("KPI davrlari", () => {
  it("oy va hafta chegaralari", () => {
    expect(monthRange("2026-12-01")).toEqual(["2026-12-01", "2026-12-31"]);
    expect(monthRange("2026-02-15")).toEqual(["2026-02-01", "2026-02-28"]);
    expect(weekRange("2026-12-03")).toEqual(["2026-11-30", "2026-12-06"]);
    expect(kpiExportHref("2026-12-01", "2026-12-31")).toBe("/api/kpi/operators/export?from=2026-12-01&to=2026-12-31");
  });
});
