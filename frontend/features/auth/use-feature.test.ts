import { describe, expect, it } from "vitest";
import { hasFeature } from "./use-feature";

describe("hasFeature", () => {
  it("standart — oʻchiq", () => {
    expect(hasFeature(undefined, "new_features")).toBe(false);
    expect(hasFeature({}, "new_features")).toBe(false);
    expect(hasFeature({ features: [] }, "new_features")).toBe(false);
  });
  it("yoqilgan kalit", () => {
    expect(hasFeature({ features: ["new_features"] }, "new_features")).toBe(true);
  });
});
