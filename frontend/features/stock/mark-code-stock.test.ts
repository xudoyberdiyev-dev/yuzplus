import { describe, expect, it } from "vitest";
import {
  codesExceedStock,
  markCodeBalanceFileName,
  markCodeBalanceQuery,
  markCodeStockShown,
  markCodeStockTotals,
} from "./mark-code-stock-model";

describe("MK1 qoldiq ↔ kodlar", () => {
  it("kalit, modul va ruxsat — uchalasi ham kerak", () => {
    expect(markCodeStockShown({ newFeatures: true, markingModule: true, canView: true })).toBe(true);
    expect(markCodeStockShown({ newFeatures: false, markingModule: true, canView: true })).toBe(false);
    expect(markCodeStockShown({ newFeatures: true, markingModule: false, canView: true })).toBe(false);
    expect(markCodeStockShown({ newFeatures: true, markingModule: true, canView: false })).toBe(false);
  });

  it("jami va kodlar qoldiqdan koʻpligi", () => {
    const rows = [
      { stockQty: 5, codesInStock: 1, codesMarked: 1, withoutCodes: 3 },
      { stockQty: 1, codesInStock: 2, codesMarked: 0, withoutCodes: 0 },
    ];
    expect(markCodeStockTotals(rows)).toEqual({ stockQty: 6, codesInStock: 3, codesMarked: 1, withoutCodes: 3 });
    expect(markCodeStockTotals([])).toEqual({ stockQty: 0, codesInStock: 0, codesMarked: 0, withoutCodes: 0 });
    expect(codesExceedStock(rows[0])).toBe(false);
    expect(codesExceedStock(rows[1])).toBe(true);
  });

  it("MK2 kodlar qoldigʻi eksporti: boʻsh filtr yuborilmaydi, fayl nomi Toshkent sanasi bilan", () => {
    expect(markCodeBalanceQuery({ branchId: null, q: "  " })).toEqual({ branchId: undefined, q: undefined });
    expect(markCodeBalanceQuery({ branchId: 7, q: " Para " })).toEqual({ branchId: 7, q: "Para" });
    expect(markCodeBalanceFileName(new Date("2026-12-24T20:30:00Z"))).toBe("kodlar-qoldigi-2026-12-25.xlsx");
  });
});
