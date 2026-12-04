import { describe, expect, it } from "vitest";
import { changePct, chartSeries, type PlanFactView, statusTone } from "./plan";

const view = (over: Partial<PlanFactView> = {}): PlanFactView => ({
  today: "2026-12-03",
  month: "2026-12",
  elapsed: 3,
  days: 31,
  by: "BRANCH",
  total: {
    plan: "3100.00",
    fact: "300.00",
    factPct: 10,
    timePct: 10,
    forecast: "3200.00",
    forecastLow: "3000.00",
    forecastHigh: "3400.00",
    forecastPct: 103,
    left: "2800.00",
    neededPerDay: "100.00",
    currentPerDay: "100.00",
    status: "ON_TRACK",
  },
  factCum: ["100.00", "200.00", "300.00"],
  prevCum: Array.from({ length: 30 }, (_, i) => `${(i + 1) * 90}.00`),
  prevMonth: "2026-11",
  rows: [],
  hasHistory: true,
  ...over,
});

describe("plan-fact (DH5)", () => {
  it("grafik chiziqlari", () => {
    const s = chartSeries(view());
    expect(s.plan).toEqual([
      { day: 1, v: 100 },
      { day: 31, v: 3100 },
    ]);
    expect(s.fact.map((p) => p.v)).toEqual([100, 200, 300]);
    expect(s.forecast).toEqual([
      { day: 3, v: 300 },
      { day: 31, v: 3200 },
    ]);
    expect(s.prev).toHaveLength(30);
  });
  it("reja yoʻq va oy oxiri — reja/prognoz chizigʻi yoʻq", () => {
    const s = chartSeries(view({ elapsed: 31, total: { ...view().total, plan: undefined } }));
    expect(s.plan).toEqual([]);
    expect(s.forecast).toEqual([]);
  });
  it("oʻzgarish foizi va holat ohangi", () => {
    expect(changePct("110.00", "100.00")).toBe(10);
    expect(changePct("85.00", "100.00")).toBe(-15);
    expect(changePct("5.00", "0.00")).toBeNull();
    expect(statusTone("ON_TRACK")).toBe("success");
    expect(statusTone("NEAR")).toBe("warning");
    expect(statusTone("BEHIND")).toBe("danger");
    expect(statusTone("NO_PLAN")).toBe("muted");
  });
});
