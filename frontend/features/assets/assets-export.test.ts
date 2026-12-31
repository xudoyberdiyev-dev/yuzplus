import { describe, expect, it } from "vitest";
import { exportFileName, exportQuery } from "./assets-export";

describe("inventar Excel eksporti", () => {
  it("roʻyxat filtrlarini yuboradi, boʻshlarini tashlab ketadi", () => {
    expect(exportQuery({ q: "  noutbuk ", status: "REPAIR", category: "Kompyuter", branchId: 3, holderId: 7 })).toEqual({
      q: "noutbuk",
      status: "REPAIR",
      category: "Kompyuter",
      branchId: 3,
      holderId: 7,
    });
    expect(exportQuery({ q: " ", status: null, category: null, branchId: null, holderId: null })).toEqual({
      q: undefined,
      status: undefined,
      category: undefined,
      branchId: undefined,
      holderId: undefined,
    });
  });

  it("fayl nomi — Toshkent sanasi bilan", () => {
    // 23.12 21:30 UTC = 24.12 02:30 Toshkent
    expect(exportFileName(new Date("2026-12-23T21:30:00Z"))).toBe("inventar-2026-12-24.xlsx");
  });
});
