import { describe, expect, it } from "vitest";
import { limitState } from "./tariff-limits";

describe("limitState (SA2-2)", () => {
  it("cheklovsiz — koʻrsatilmaydi", () => {
    expect(limitState({ used: 50, max: undefined, over: false })).toBeNull();
  });
  it("limitdan kam — koʻrsatilmaydi", () => {
    expect(limitState({ used: 2, max: 3, over: false })).toBeNull();
  });
  it("toʻlgan va oshgan", () => {
    expect(limitState({ used: 3, max: 3, over: false })).toBe("full");
    expect(limitState({ used: 4, max: 3, over: true })).toBe("over");
  });
});
