import { describe, expect, it } from "vitest";
import { type LaunchItem, nextStep } from "./launch-model";

const item = (step: LaunchItem["step"], done: boolean, optional = false): LaunchItem => ({
  step,
  done,
  optional,
  count: done ? 1 : 0,
  extra: 0,
  link: "/",
});

describe("UI-2 ishga tushirish roʻyxati", () => {
  it("keyingi qadam — birinchi bajarilmagan majburiy qadam", () => {
    const c = {
      donePercent: 50,
      complete: false,
      items: [item("COMPANY", true), item("BRANCHES", false), item("RESERVE_CODES", false, true)],
    };
    expect(nextStep(c)?.step).toBe("BRANCHES");
  });

  it("ixtiyoriy qadam (zaxira kodlar) keyingi qadam boʻlmaydi", () => {
    const c = { donePercent: 100, complete: true, items: [item("COMPANY", true), item("RESERVE_CODES", false, true)] };
    expect(nextStep(c)).toBeUndefined();
    expect(nextStep(undefined)).toBeUndefined();
  });
});
