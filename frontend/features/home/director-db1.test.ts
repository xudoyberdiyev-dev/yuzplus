import { describe, expect, it } from "vitest";
import { formatPct, planBar, planTone, runwayTone, timeShare } from "./director-db1";

describe("V1Y-6 DB1 — oy boshidan KPI koʻrinishi", () => {
  it("reja chizigʻi va oy oʻtgan qismi", () => {
    expect(planBar(47)).toBeCloseTo(0.47);
    expect(planBar(130)).toBe(1);
    expect(planBar(null)).toBe(0);
    expect(planBar(-5)).toBe(0);
    expect(timeShare(15, 31)).toBeCloseTo(15 / 31);
    expect(timeShare(3, 0)).toBe(0);
  });

  it("foiz yozuvi — oʻnli vergul va uzilmaydigan boʻsh joy", () => {
    expect(formatPct(47)).toBe("47 %");
    expect(formatPct("27.3")).toBe("27,3 %");
    expect(formatPct("-4.5")).toBe("−4,5 %");
    expect(formatPct(null)).toBe("—");
  });

  it("pul necha kunga yetadi: ≤ 3 — qizil, ≤ 7 — sariq, aks holda — yaxshi; hisoblanmagan — null", () => {
    expect(runwayTone(0, 7)).toBe("danger");
    expect(runwayTone(3, 7)).toBe("danger");
    expect(runwayTone(5, 7)).toBe("warning");
    expect(runwayTone(7, 7)).toBe("warning");
    expect(runwayTone(8, 7)).toBe("ok");
    expect(runwayTone(null, 7)).toBeNull();
  });

  it("reja holati prognoz boʻyicha", () => {
    expect(planTone(100)).toBe("ok");
    expect(planTone(92)).toBe("warning");
    expect(planTone(60)).toBe("danger");
    expect(planTone(null)).toBeNull();
  });
});
