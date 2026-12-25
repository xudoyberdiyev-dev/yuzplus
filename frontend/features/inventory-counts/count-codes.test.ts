import { describe, expect, it } from "vitest";
import { canScanCountCodes, countCodesShown } from "./count-codes-model";

describe("MK2 inventarizatsiya kod boʻyicha", () => {
  it("blok: kalit va modul kerak, qoralamada koʻrinmaydi", () => {
    expect(countCodesShown({ newFeatures: true, markingModule: true, status: "COUNTING" })).toBe(true);
    expect(countCodesShown({ newFeatures: true, markingModule: true, status: "POSTED" })).toBe(true);
    expect(countCodesShown({ newFeatures: true, markingModule: true, status: "DRAFT" })).toBe(false);
    expect(countCodesShown({ newFeatures: false, markingModule: true, status: "COUNTING" })).toBe(false);
    expect(countCodesShown({ newFeatures: true, markingModule: false, status: "COUNTING" })).toBe(false);
  });

  it("skanerlash: faqat «Sanoq» holatida va sanash ruxsati bilan", () => {
    expect(canScanCountCodes({ status: "COUNTING", canCount: true })).toBe(true);
    expect(canScanCountCodes({ status: "CHECK", canCount: true })).toBe(false);
    expect(canScanCountCodes({ status: "COUNTING", canCount: false })).toBe(false);
  });
});
