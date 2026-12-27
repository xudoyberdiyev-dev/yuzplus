import { describe, expect, it } from "vitest";
import { pageModuleOff } from "./route-guard";

describe("KS1-2 modul sahifalari", () => {
  it("oʻchiq modul sahifasi va ichki sahifalari yopiladi", () => {
    expect(pageModuleOff(["mod_driver_app"], "/marking")).toBe(true);
    expect(pageModuleOff(["mod_driver_app"], "/marking/351")).toBe(true);
    expect(pageModuleOff(["mod_driver_app"], "/reserve-codes")).toBe(true);
    expect(pageModuleOff(["mod_marking"], "/expiry")).toBe(true);
    // SERT: farmatsevtika boʻlmagan sohada «Sertifikatlar» yopiq
    expect(pageModuleOff(["mod_batch_expiry"], "/certificates")).toBe(true);
    expect(pageModuleOff(["mod_pharma"], "/certificates")).toBe(false);
  });

  it("yoqilgan modul, modulsiz sahifa va nomaʼlum modullar — ochiq", () => {
    expect(pageModuleOff(["mod_marking"], "/marking")).toBe(false);
    expect(pageModuleOff([], "/orders")).toBe(false);
    expect(pageModuleOff([], "/driver")).toBe(false);
    expect(pageModuleOff([], "/markings")).toBe(false);
    expect(pageModuleOff(undefined, "/marking")).toBe(false);
  });
});
