import { describe, expect, it } from "vitest";
import { managerOptions, managerQuery, NO_MANAGER } from "./manager-filter";
import { productSalesExportHref } from "./product-sales-report";
import { availableGroups, salesExportHref } from "./sales-report";

describe("V2-M2 menejer filtri", () => {
  it("tanlov → server parametrlari; kalit oʻchiq boʻlsa yuborilmaydi", () => {
    expect(managerQuery(null, true)).toEqual({});
    expect(managerQuery("12", true)).toEqual({ managerId: 12 });
    expect(managerQuery(NO_MANAGER, true)).toEqual({ noManager: true });
    expect(managerQuery("12", false)).toEqual({});
    expect(managerQuery(NO_MANAGER, false)).toEqual({});
    expect(managerQuery("abc", true)).toEqual({});
    expect(managerQuery("0", true)).toEqual({});
  });

  it("tanlov roʻyxati: avval «Masʼuli yoʻq», keyin server bergan menejerlar", () => {
    expect(managerOptions(null, "Masʼuli yoʻq")).toEqual([{ value: NO_MANAGER, label: "Masʼuli yoʻq" }]);
    expect(
      managerOptions(
        [
          { id: 3, name: "Aliyev" },
          { id: 7, name: "Karimova" },
        ],
        "Yoʻq",
      ),
    ).toEqual([
      { value: NO_MANAGER, label: "Yoʻq" },
      { value: "3", label: "Aliyev" },
      { value: "7", label: "Karimova" },
    ]);
  });

  it("«Menejer» guruhi faqat kalit yoqilganda; Operator/Filial — faqat toʻliq doira", () => {
    expect(availableGroups(true, true)).toContain("MANAGER");
    expect(availableGroups(true, false)).not.toContain("MANAGER");
    expect(availableGroups(false, true)).toContain("MANAGER");
    expect(availableGroups(false, true)).not.toContain("OPERATOR");
    expect(availableGroups(false, false)).not.toContain("BRANCH");
  });

  it("eksport havolasida menejer filtri", () => {
    const base = { branchId: 2, from: "2026-12-01", to: "2026-12-24", groupBy: "MANAGER" as const };
    expect(salesExportHref({ ...base, manager: { managerId: 5 } })).toContain("managerId=5");
    expect(salesExportHref({ ...base, manager: { noManager: true } })).toContain("noManager=true");
    const plain = salesExportHref(base);
    expect(plain).not.toContain("manager");
    expect(plain).toContain("groupBy=MANAGER");
  });

  it("mahsulotlar savdosi eksportida menejer filtri", () => {
    const base = { branchId: null, from: "2026-12-01", to: "2026-12-24", groupBy: "PRODUCT" as const };
    expect(productSalesExportHref({ ...base, manager: { managerId: 9 } })).toContain("managerId=9");
    expect(productSalesExportHref({ ...base, manager: {} })).not.toContain("anager");
  });
});
