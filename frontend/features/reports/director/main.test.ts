import { describe, expect, it } from "vitest";
import { agingMax, attentionKinds, daysBetween, dayMonth, prevToDate, sparkPath, worstRow } from "./main";
import type { PlanFactRow, PlanFactView } from "./plan";

const row = (over: Partial<PlanFactRow>): PlanFactRow => ({
  key: 1,
  code: "TSH",
  name: "Toshkent",
  plan: "100.00",
  fact: "50.00",
  factPct: 50,
  forecast: "90.00",
  forecastPct: 90,
  neededPerDay: "10.00",
  prevToDate: "40.00",
  behindOperators: 0,
  status: "BEHIND",
  ...over,
});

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
  prevCum: ["90.00", "180.00", "270.00", "360.00"],
  prevMonth: "2026-11",
  rows: [],
  hasHistory: true,
  ...over,
});

describe("direktor analitikasi (DH6)", () => {
  it("sanalar", () => {
    expect(daysBetween("2026-12-04", "2026-12-24")).toBe(20);
    expect(daysBetween("2026-12-30", "2027-01-02")).toBe(3);
    expect(dayMonth("2026-12-24")).toBe("24.12");
  });

  it("oʻtgan oyning shu kunigacha", () => {
    expect(prevToDate(view())).toBe("270.00");
    expect(prevToDate(view({ elapsed: 10 }))).toBe("360.00");
    expect(prevToDate(view({ hasHistory: false }))).toBeNull();
  });

  it("eng orqada qolgan qator — faqat BEHIND, eng past prognoz", () => {
    expect(worstRow(view())).toBeNull();
    const r = worstRow(
      view({
        rows: [row({ key: 1, forecastPct: 90 }), row({ key: 2, forecastPct: 70 }), row({ key: 3, forecastPct: 60, status: "NEAR" })],
      }),
    );
    expect(r?.key).toBe(2);
  });

  it("sparkline yoʻli", () => {
    expect(sparkPath(["1.00"], 100, 20)).toBe("");
    expect(sparkPath(["0.00", "10.00"], 100, 20)).toBe("M0.0 18.0 L100.0 2.0");
  });

  it("eʼtibor roʻyxati tartibi", () => {
    expect(attentionKinds({})).toEqual([]);
    expect(attentionKinds({ plan: view({ rows: [row({})] }) }).map((a) => a.kind)).toEqual(["PLAN"]);
  });

  it("muddat guruhlarining eng kattasi", () => {
    const aging = { notDue: "5.00", d1to30: "12.50", d31to60: "0.00", d61to90: "3.00", d90plus: "1.00" };
    expect(agingMax({ aging } as Parameters<typeof agingMax>[0])).toBe("12.50");
  });
});
