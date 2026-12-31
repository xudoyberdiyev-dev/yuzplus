import { describe, expect, it } from "vitest";
import { fracOf, qtyTotals, scaleOf, unitOf } from "./use-qty-scale";

describe("scaleOf", () => {
  it("KS5-4: roʻyxatda yoʻq mahsulot — butun (0)", () => {
    const of = scaleOf({ "7": 3 });
    expect(of(7)).toBe(3);
    expect(of(8)).toBe(0);
    expect(scaleOf(undefined)(7)).toBe(0);
  });
});

describe("qtyTotals", () => {
  const of = scaleOf({ "1": 3, "2": 3, "3": 2 });
  const unit = unitOf({ "1": "kg", "2": "kg", "3": "l" });

  it("KS5-5: butun birliklar — oddiy son", () => {
    expect(
      qtyTotals(
        [
          { productId: 9, qty: 1200 },
          { productId: 8, qty: 40 },
        ],
        of,
        unit,
      ),
    ).toBe("1\u00a0240");
    expect(qtyTotals([], of, unit)).toBe("0");
  });

  it("KS5-5: kasr birliklar alohida guruhlanadi, turli birliklar qoʻshilmaydi", () => {
    const lines = [
      { productId: 9, qty: 12 },
      { productId: 1, qty: 1500 },
      { productId: 2, qty: 2000 },
      { productId: 3, qty: 75 },
    ];
    expect(qtyTotals(lines, of, unit)).toBe("12 · 3,500\u00a0kg · 0,75\u00a0l");
  });

  it("KS5-5: faqat kasr qatorlar — butun «0» yozilmaydi; birlik nomi yoʻq — faqat son", () => {
    expect(qtyTotals([{ productId: 1, qty: 250 }], of, unit)).toBe("0,250\u00a0kg");
    expect(qtyTotals([{ productId: 1, qty: 250 }], of, unitOf(undefined))).toBe("0,250");
  });
});

describe("fracOf", () => {
  it("KS5-5: bitta kasr qator — «yes»", () => {
    const of = scaleOf({ "1": 3 });
    expect(fracOf([{ productId: 2 }], of)).toBe("no");
    expect(fracOf([{ productId: 2 }, { productId: 1 }], of)).toBe("yes");
    expect(fracOf([], of)).toBe("no");
  });
});
