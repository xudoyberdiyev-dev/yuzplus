import { describe, expect, it } from "vitest";
import { hasFeature, hasModule } from "./use-feature";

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

describe("hasModule (KS1)", () => {
  it("faqat yoqilgan modul; kalit va modul aralashmaydi", () => {
    expect(hasModule(undefined, "mod_marking")).toBe(false);
    expect(hasModule({ modules: ["mod_marking"] }, "mod_marking")).toBe(true);
    expect(hasModule({ modules: ["mod_batch_expiry"] }, "mod_marking")).toBe(false);
  });
});
