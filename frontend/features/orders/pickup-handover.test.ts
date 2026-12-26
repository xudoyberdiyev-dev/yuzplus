import { describe, expect, it } from "vitest";
import { HANDOVER_MAX_PHOTOS, handoverMissing } from "./pickup-handover-model";

describe("OLIB-RASM: topshirish oynasi tekshiruvi", () => {
  it("rasm va «Kim olib ketdi» majburiy", () => {
    expect(handoverMissing({ photos: 0, receiver: "" })).toEqual(["photo", "receiver"]);
    expect(handoverMissing({ photos: 1, receiver: "   " })).toEqual(["receiver"]);
    expect(handoverMissing({ photos: 0, receiver: "Dilshod" })).toEqual(["photo"]);
    expect(handoverMissing({ photos: 2, receiver: " Dilshod Karimov " })).toEqual([]);
  });

  it("rasm chegarasi server bilan bir xil", () => {
    expect(HANDOVER_MAX_PHOTOS).toBe(3);
  });
});
