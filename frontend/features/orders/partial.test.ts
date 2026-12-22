import { describe, expect, it } from "vitest";
import { partialTotals } from "./partial";

const lines = [
  { id: 1, qty: 5, price: "1000.00" },
  { id: 2, qty: 2, price: "12345.67" },
];

describe("partialTotals", () => {
  it("qaytgan summa va mijoz toʻlaydigan qism (tiyinlarda, float yoʻq)", () => {
    const r = partialTotals(lines, { 1: "2", 2: "1" }, "29691.34");
    expect(r.returned).toBe("14345.67");
    expect(r.net).toBe("15345.67");
    expect(r.units).toBe(3);
    expect(r.invalid).toBe(false);
    expect(r.all).toBe(false);
  });

  it("boʻsh maydon — 0, sotilgandan koʻp — xato, hammasi qaytsa — belgi", () => {
    expect(partialTotals(lines, {}, "29691.34").units).toBe(0);
    expect(partialTotals(lines, { 1: "6" }, "29691.34").invalid).toBe(true);
    expect(partialTotals(lines, { 1: "5", 2: "2" }, "29691.34").all).toBe(true);
    expect(partialTotals([{ id: 1, qty: 1, price: "0.50" }], { 1: "1" }, "0.50").net).toBe("0.00");
  });

  it("KS5: kasr birlik — «1,25» kg kichik birlikda, summa qator boʻyicha HALF_UP", () => {
    // 2,500 kg × 1 000,05 soʻm; 1,255 kg qaytdi → 1 255,06275 → 1 255,06
    const kg = [{ id: 1, qty: 2500, price: "1000.05", productId: 7 }];
    const r = partialTotals(kg, { 1: "1,255" }, "2500.13", (p) => (p === 7 ? 3 : 0));
    expect(r.returned).toBe("1255.06");
    expect(r.units).toBe(1255);
    expect(r.invalid).toBe(false);
    // aniqlikdan koʻp xona yoki dona mahsulotda vergul — xato
    expect(partialTotals(kg, { 1: "1,2555" }, "2500.13", () => 3).invalid).toBe(true);
    expect(partialTotals(kg, { 1: "1,5" }, "2500.13").invalid).toBe(true);
  });
});
