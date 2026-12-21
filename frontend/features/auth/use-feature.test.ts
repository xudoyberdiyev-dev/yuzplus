import { describe, expect, it } from "vitest";
import { hasFeature, hasModule, moduleShown } from "./use-feature";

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

describe("KS1-2 moduleShown", () => {
  it("modullar nomaʼlum — koʻrinadi; maʼlum boʻlsa faqat yoqilgani", () => {
    expect(moduleShown(undefined, "mod_pharma")).toBe(true);
    expect(moduleShown({}, "mod_pharma")).toBe(true);
    expect(moduleShown({ modules: [] }, "mod_pharma")).toBe(false);
    expect(moduleShown({ modules: ["mod_pharma"] }, "mod_pharma")).toBe(true);
  });
});
