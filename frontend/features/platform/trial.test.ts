import { describe, expect, it } from "vitest";
import { trialDaysLeft } from "./api";

describe("trialDaysLeft (SA2: sinov jami ≤ 30 kun)", () => {
  it("14 kunlik sinovga yana 16 kun qoʻshish mumkin", () => {
    expect(trialDaysLeft("2026-12-01T10:00:00Z", "2026-12-15T10:00:00Z")).toBe(16);
  });
  it("30 kun toʻlgan — 0", () => {
    expect(trialDaysLeft("2026-12-01T10:00:00Z", "2026-12-31T10:00:00Z")).toBe(0);
  });
  it("sinov tugashi yoʻq — 0", () => {
    expect(trialDaysLeft("2026-12-01T10:00:00Z", null)).toBe(0);
  });
});
