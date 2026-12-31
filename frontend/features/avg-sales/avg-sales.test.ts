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
  byRisk,
  groupCounts,
  groupOf,
  isChecked,
  lineQty,
  matchesGroup,
  needsOrder,
  orderSummary,
  reserveOptions,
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
    // KS5: kg (aniqlik 3) — kunlik 1500 g → «1,5»
    expect(formatDaily("1500.0", 3)).toBe("1,5");
    expect(formatDaily("0", 3)).toBe("0");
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

describe("V1Y-8 «Buyurtma berish kerak» (A varianti)", () => {
  const row = (p: Partial<AvgSalesRow> & { productId: number }): AvgSalesRow =>
    ({
      name: `D${p.productId}`,
      level: "GREEN",
      orderQty: 0,
      boxQty: undefined,
      coverDays: 30,
      supplier: undefined,
      ...p,
    }) as AvgSalesRow;
  const none = new Set<number>();
  const noOv = new Map<number, number>();

  it("guruhlar: qizil — shoshilinch, sariq — yaqinda, qolgani — yetarli", () => {
    expect(groupOf({ level: "RED" })).toBe("URGENT");
    expect(groupOf({ level: "YELLOW" })).toBe("SOON");
    expect(groupOf({ level: "GREEN" })).toBe("ENOUGH");
    expect(groupOf({ level: "NONE" })).toBe("ENOUGH");
    const rows = [row({ productId: 1, level: "RED" }), row({ productId: 2, level: "YELLOW" }), row({ productId: 3, level: "NONE" })];
    expect(groupCounts(rows)).toEqual({ URGENT: 1, SOON: 1, ENOUGH: 1 });
  });

  it("jadvalga: qizil/sariq yoki tavsiya > 0", () => {
    expect(needsOrder({ level: "GREEN", orderQty: 5 })).toBe(true);
    expect(needsOrder({ level: "RED", orderQty: 0 })).toBe(true);
    expect(needsOrder({ level: "GREEN", orderQty: 0 })).toBe(false);
  });

  it("xavf boʻyicha tartib: kam kun birinchi, sotuvsiz oxirida", () => {
    const rows = [
      row({ productId: 1, coverDays: 14, name: "B" }),
      row({ productId: 2, coverDays: undefined, name: "A" }),
      row({ productId: 3, coverDays: 4, name: "C" }),
      row({ productId: 4, coverDays: 14, name: "A" }),
    ];
    expect(rows.sort(byRisk).map((r) => r.productId)).toEqual([3, 4, 1, 2]);
  });

  it("belgilash: standart belgilangan, belgini olib tashlash va soni 0 — belgilanmagan", () => {
    const r = row({ productId: 1, level: "RED", orderQty: 140, boxQty: 20 });
    expect(isChecked(r, none, noOv)).toBe(true);
    expect(isChecked(r, new Set([1]), noOv)).toBe(false);
    expect(isChecked(row({ productId: 2, level: "RED", orderQty: 0 }), none, noOv)).toBe(false);
    // yetarli dori — faqat yon paneldan qoʻshilsa
    const g = row({ productId: 3, orderQty: 0 });
    expect(isChecked(g, none, noOv)).toBe(false);
    expect(isChecked(g, none, new Map([[3, 10]]))).toBe(true);
    expect(lineQty(r, new Map([[1, 60]]))).toBe(60);
  });

  it("Buyurtma roʻyxati kartasi: dori, quti, dona, taʼminotchilar", () => {
    const rows = [
      row({ productId: 1, level: "RED", orderQty: 140, boxQty: 20, supplier: "Grand Pharm" }),
      row({ productId: 2, level: "RED", orderQty: 200, boxQty: 50, supplier: "Nika Pharm" }),
      row({ productId: 3, level: "YELLOW", orderQty: 80, boxQty: 20, supplier: "Grand Pharm" }),
      row({ productId: 4, level: "YELLOW", orderQty: 7 }),
      row({ productId: 5, level: "GREEN", orderQty: 0 }),
    ];
    expect(orderSummary(rows, none, noOv)).toEqual({ products: 4, boxes: 15, pieces: 7, suppliers: 3 });
    expect(orderSummary(rows, new Set([2, 4]), noOv)).toEqual({ products: 2, boxes: 11, pieces: 0, suppliers: 1 });
    // KS5: kasr birlikdagi dori quti/dona yigʻindisiga qoʻshilmaydi, lekin dori va taʼminotchi sanaladi
    expect(orderSummary(rows, none, noOv, (id) => (id === 1 ? 3 : 0))).toEqual({ products: 4, boxes: 8, pieces: 7, suppliers: 3 });
    expect(rows.filter((r) => matchesGroup(r, "ORDER", new Set([2, 4]), noOv)).map((r) => r.productId)).toEqual([1, 3]);
    expect(rows.filter((r) => matchesGroup(r, "SOON", none, noOv)).map((r) => r.productId)).toEqual([3, 4]);
  });

  it("zaxira tanlovi sozlamadagi qiymatni ham oʻz ichiga oladi", () => {
    expect(reserveOptions(30)).toEqual([7, 14, 21, 30, 45, 60, 90]);
    expect(reserveOptions(35)).toEqual([7, 14, 21, 30, 35, 45, 60, 90]);
  });
});

describe("KS5: «Nega shuncha?» xabarlari", () => {
  it("frac bilan uchala tilda ham formatlanadi", async () => {
    const { createTranslator } = await import("next-intl");
    for (const locale of ["uz-Latn", "uz-Cyrl", "ru"] as const) {
      const messages = (await import(`@/messages/${locale}/avgSales.json`)).default;
      const t = createTranslator({ locale, messages: { avgSales: messages }, namespace: "avgSales" });
      const b = (c: unknown) => String(c);
      for (const frac of ["yes", "no"]) {
        expect(t("detail.why", { qty: "1,5 kg", frac })).toContain("1,5 kg");
        const s = String(t.rich("detail.step4NoBox", { need: "3", have: "1", diff: "2", frac, b }));
        expect(s).toContain("2");
        expect(s.includes("ta") || s.includes("шт") || s.includes("та")).toBe(frac === "no");
      }
    }
  });
});
