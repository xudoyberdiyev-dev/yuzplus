import { describe, expect, it } from "vitest";
import { bonusUseAmount } from "./act-bonus";

describe("bonusUseAmount (CH1)", () => {
  it("bonus hisobidan olingan tovar musbat koʻrsatiladi", () => {
    expect(bonusUseAmount("-30000.00")).toBe("30000.00");
  });
  it("qaytarish / bekor qilish — manfiy", () => {
    expect(bonusUseAmount("5000.00")).toBe("-5000.00");
    expect(bonusUseAmount("0.00")).toBe("0.00");
  });
});
