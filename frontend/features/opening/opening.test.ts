import { describe, expect, it } from "vitest";
import { duplicateKey, lineTotal, tiyinToMoney } from "./api";

describe("BQ summalari (float yoʻq)", () => {
  it("tannarx × soni tiyinda", () => {
    expect(lineTotal("12500.50", 100)).toBe(125005000n);
    expect(lineTotal("0.1", 3)).toBe(30n);
    // KS5: kichik birlik (g) — 12 345,67 × 1,5 kg = 18 518,505 → 18 518,51 (HALF_UP); 0,01 × 0,001 → 0
    expect(lineTotal("12345.67", 1500, 3)).toBe(1851851n);
    expect(lineTotal("0.01", 1, 3)).toBe(0n);
    expect(lineTotal("0.01", 500, 3)).toBe(1n);
    expect(lineTotal("40000", 3)).toBe(12000000n);
    expect(tiyinToMoney(125005000n + 6250250n + 12000000n)).toBe("1432552.50");
    expect(tiyinToMoney(5n)).toBe("0.05");
    expect(tiyinToMoney(0n)).toBe("0.00");
  });

  it("takror qator kaliti — partiya katta-kichik harf farqsiz", () => {
    const a = { productId: 1, batchNumber: " pr-1 ", zoneId: 2, bonus: false };
    expect(duplicateKey(a)).toBe(duplicateKey({ ...a, batchNumber: "PR-1" }));
    expect(duplicateKey(a)).not.toBe(duplicateKey({ ...a, bonus: true }));
    expect(duplicateKey(a)).not.toBe(duplicateKey({ ...a, zoneId: 3 }));
  });

  it("takror qator kaliti — server BatchNumbers.effectiveKey bilan bir xil (boʻsh joy, kirill, tire, «-B»)", () => {
    const a = { productId: 1, batchNumber: "AB-123", zoneId: 2, bonus: false };
    for (const s of ["ab -123", "\u0430\u0432\u2013123", "AB\u200B-123", "\uFF21\uFF22-123"]) {
      expect(duplicateKey({ ...a, batchNumber: s }), s).toBe(duplicateKey(a));
    }
    // Bonus: «X» va «X-B» — omborda bitta «X-B» partiya
    const b = { ...a, batchNumber: "X", bonus: true };
    expect(duplicateKey(b)).toBe(duplicateKey({ ...b, batchNumber: "x-\u0432" }));
    expect(duplicateKey(b)).not.toBe(duplicateKey({ ...b, bonus: false }));
  });
});
