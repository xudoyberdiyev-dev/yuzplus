import { describe, expect, it } from "vitest";
import { BELOW_COST_REASONS, belowCostValid } from "./below-cost-dialog";

describe("TK-9: tannarxdan past sotuv sababi", () => {
  it("sabab majburiy, «Boshqa» — izoh bilan", () => {
    expect(belowCostValid(null, "")).toBe(false);
    expect(belowCostValid("NEAR_EXPIRY", "")).toBe(true);
    expect(belowCostValid("OTHER", "   ")).toBe(false);
    expect(belowCostValid("OTHER", "Mijoz bilan kelishuv")).toBe(true);
  });
  it("backend BelowCostReason bilan bir xil roʻyxat", () => {
    expect(BELOW_COST_REASONS).toEqual(["NEAR_EXPIRY", "PROMO", "REGULAR", "OTHER"]);
  });
});
