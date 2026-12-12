import { describe, expect, it } from "vitest";
import type { AvgSalesRow } from "./api";
import {
  addToOrder,
  barHeights,
  coverOverYear,
  boxesOf,
  formatDaily,
  levelTone,
  orderStorageKey,
  parseOrder,
  removeFromOrder,
  setOrderQty,
  stockChipTone,
  expiryTone,
  monthsLeft,
  parseSelection,
} from "./logic";

const row = (over: Partial<AvgSalesRow> = {}): AvgSalesRow => ({
  productId: 1,
  name: "Paratsetamol 500 mg №20",
  manufacturer: "Nika Pharm",
  supplierId: 7,
  supplier: "Nika Pharm",
  boxQty: 100,
  daily: "42.00",
  weekly: 294,
  monthly: 1260,
  weeks: [10, 20],
  stockoutWeeks: [false, false],
  trendPct: 18,
  onHand: 210,
  reserved: 40,
  usable: 170,
  inTransit: 0,
  coverDays: 4,
  coverUntil: "2026-12-12",
  level: "RED",
  leadDays: 5,
  need: 1470,
  orderQty: 1300,
  orderBoxes: 13,
  surplus: 0,
  stockoutDays: 0,
  ...over,
});

describe("T8-4 oʻrtacha sotuv", () => {
  it("rang: qizil / sariq / yashil / neytral", () => {
    expect(levelTone("RED")).toBe("danger");
    expect(levelTone("YELLOW")).toBe("warning");
    expect(levelTone("GREEN")).toBe("success");
    expect(levelTone("NONE")).toBe("neutral");
  });

  it("kunlik oʻrtacha koʻrinishi", () => {
    expect(formatDaily("42.00")).toBe("42");
    expect(formatDaily("1260.40")).toBe("1 260");
    expect(formatDaily("0.43")).toBe("0,4");
    expect(formatDaily("4.00")).toBe("4");
    expect(formatDaily("0.00")).toBe("0");
  });

  it("qutilar va grafik", () => {
    expect(boxesOf(1300, 100)).toBe(13);
    expect(boxesOf(1301, 100)).toBe(14);
    expect(boxesOf(5, null)).toBeNull();
    expect(barHeights([0, 50, 100])).toEqual([0, 50, 100]);
    expect(barHeights([1, 100])).toEqual([4, 100]);
    expect(barHeights([0, 0])).toEqual([0, 0]);
  });

  it("buyurtma roʻyxati: qoʻshish, soni, oʻchirish", () => {
    let list = addToOrder([], row());
    expect(list).toEqual([{ productId: 1, name: "Paratsetamol 500 mg №20", supplier: "Nika Pharm", qty: 1300, boxQty: 100 }]);
    list = addToOrder(list, row(), 1400);
    expect(list).toHaveLength(1);
    expect(list[0].qty).toBe(1400);
    // Tavsiya yoʻq (kerak emas) — bitta quti
    list = addToOrder(list, row({ productId: 2, orderQty: 0, boxQty: 10 }));
    expect(list[1].qty).toBe(10);
    list = setOrderQty(list, 2, 25.6);
    expect(list[1].qty).toBe(26);
    expect(setOrderQty(list, 2, Number.NaN)).toBe(list);
    list = removeFromOrder(list, 1);
    expect(list.map((x) => x.productId)).toEqual([2]);
  });

  it("saqlangan roʻyxat xavfsiz oʻqiladi", () => {
    expect(parseOrder(null)).toEqual([]);
    expect(parseOrder("{buzuq")).toEqual([]);
    expect(parseOrder('[{"productId":3,"name":"A","qty":5},{"x":1}]')).toEqual([
      { productId: 3, name: "A", supplier: null, qty: 5, boxQty: null },
    ]);
    expect(orderStorageKey(null)).toBe("yuzplus.avgSales.order.own");
    expect(orderStorageKey(4)).toBe("yuzplus.avgSales.order.4");
  });
});

describe("T9 oʻrtacha sotuv v2", () => {
  it("qidiruv chipi: tugagan, kam, yetarli", () => {
    expect(stockChipTone(0, "GREEN")).toBe("danger");
    expect(stockChipTone(85, "YELLOW")).toBe("warning");
    expect(stockChipTone(85, "RED")).toBe("warning");
    expect(stockChipTone(1240, "GREEN")).toBe("success");
    expect(stockChipTone(5, "NONE")).toBe("success");
  });
  it("seriya muddati rangi va oylar", () => {
    expect(expiryTone("2027-02-15", "2026-12-09", 90)).toBe("danger");
    expect(expiryTone("2027-06-30", "2026-12-09", 90)).toBe("success");
    expect(expiryTone("2027-05-30", "2026-12-09", 90)).toBe("warning");
    expect(expiryTone("2028-12-31", "2026-12-09", 90)).toBe("success");
    expect(monthsLeft("2027-02-15", "2026-12-09")).toBe(2);
    expect(monthsLeft("2026-01-01", "2026-12-09")).toBe(0);
  });
  it("URL tanlovi", () => {
    expect(parseSelection("42", "1,2")).toEqual({ single: 42, multi: [] });
    expect(parseSelection(null, "3,1,3,x,0")).toEqual({ single: null, multi: [3, 1] });
    expect(parseSelection("abc", null)).toEqual({ single: null, multi: [] });
  });
});

describe("OS3: necha kunga yetadi — 1 yildan ortiq", () => {
  it("365 kundan oshsa — «1 yildan ortiq», sana yoʻq", () => {
    expect(coverOverYear(212748)).toBe(true);
    expect(coverOverYear(366)).toBe(true);
    expect(coverOverYear(365)).toBe(false);
    expect(coverOverYear(12)).toBe(false);
    expect(coverOverYear(null)).toBe(false);
  });
});
