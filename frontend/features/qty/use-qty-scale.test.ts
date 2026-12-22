import { describe, expect, it } from "vitest";
import { scaleOf } from "./use-qty-scale";

describe("scaleOf", () => {
  it("KS5-4: roʻyxatda yoʻq mahsulot — butun (0)", () => {
    const of = scaleOf({ "7": 3 });
    expect(of(7)).toBe(3);
    expect(of(8)).toBe(0);
    expect(scaleOf(undefined)(7)).toBe(0);
  });
});
