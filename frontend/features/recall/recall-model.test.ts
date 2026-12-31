import { describe, expect, it } from "vitest";
import { recallKpis } from "./recall-model";

describe("TK-4/1 seriya izi koʻrsatkichlari", () => {
  it("sotuvda va aptekalarda qolgani — xavf", () => {
    const k = recallKpis({ stock: 12, sellable: 7, quarantine: 5, sold: 10, returned: 2, atCustomers: 8, customers: 3 });
    expect(k.map((x) => x.key)).toEqual(["stock", "sellable", "quarantine", "atCustomers", "customers", "returned"]);
    expect(k.filter((x) => x.danger).map((x) => x.key)).toEqual(["sellable", "atCustomers"]);
  });
  it("hammasi Karantinda va qaytgan — xavf yoʻq", () => {
    const k = recallKpis({ stock: 5, sellable: 0, quarantine: 5, sold: 3, returned: 3, atCustomers: 0, customers: 0 });
    expect(k.some((x) => x.danger)).toBe(false);
  });
});
