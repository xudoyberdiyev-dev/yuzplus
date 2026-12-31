import { describe, expect, it } from "vitest";
import { parseMoneyInput } from "@/features/counterparties/api";
import {
  applyImport,
  applyMarkup,
  discountCents,
  defaultTypeId,
  orderTypes,
  markupNetRounded,
  formatPct,
  fromCents,
  importIssues,
  markupBase,
  matchesFilter,
  parsePercent,
  roundUp,
  rowState,
  toCents,
  toInput,
  withoutVat,
  EMPTY_SET_FILTER,
  type GridRowLike,
} from "./price-set";

const row: GridRowLike = {
  productId: 1,
  code: "10001",
  name: "Paracetamol 500 mg",
  manufacturer: "Nobel",
  category: "Analgetik",
  searchText: "paracetamol 500 mg nobel 4780001",
  vatRate: "12",
  currentPrice: "10000.00",
  basePrice: "10000.00",
  avgCost: "8000.00",
  lastCost: "8500.00",
  costLimit: "9000.00",
};

describe("pul arifmetikasi (tiyin, BigInt)", () => {
  it("toCents / fromCents", () => {
    expect(toCents("1250.5")).toBe(125050n);
    expect(toCents("7")).toBe(700n);
    expect(toCents("1,5")).toBeNull();
    expect(fromCents(125050n)).toBe("1250.50");
  });
  it("yuqoriga yaxlitlash", () => {
    expect(roundUp(1234501n, 100)).toBe(1240000n);
    expect(roundUp(1240000n, 100)).toBe(1240000n);
    expect(roundUp(1234501n, 1000)).toBe(1300000n);
    expect(roundUp(1234501n, 0)).toBe(1234501n);
  });
  it("foiz kiritish", () => {
    expect(parsePercent("+25")).toBe(2500n);
    expect(parsePercent("−5")).toBe(-500n);
    expect(parsePercent("12,5")).toBe(1250n);
    expect(parsePercent("-100")).toBeNull();
    expect(parsePercent("abc")).toBeNull();
  });
  it("ustama: tiyingacha HALF_UP, keyin qadam", () => {
    expect(applyMarkup(800000n, 2500n, 0)).toBe(1000000n);
    expect(applyMarkup(333333n, 1000n, 0)).toBe(366666n); // 3666,663 → 3666,66
    expect(applyMarkup(333335n, 1000n, 0)).toBe(366669n); // 3666,685 → 3666,69
    expect(applyMarkup(333333n, 1000n, 100)).toBe(370000n);
  });
  it("QQSsiz", () => {
    expect(fromCents(withoutVat(1120000n, "12"))).toBe("10000.00");
  });
  it("foiz koʻrinishi", () => {
    expect(formatPct(12.34)).toBe("+12,3%");
    expect(formatPct(-5)).toBe("−5%");
    expect(formatPct(null)).toBe("—");
  });
});

describe("qator holati", () => {
  it("oʻzgarmagan / oʻzgargan / notoʻgʻri", () => {
    expect(rowState(row, undefined, parseMoneyInput).changed).toBe(false);
    expect(rowState(row, "10000", parseMoneyInput).changed).toBe(false);
    const s = rowState(row, "11.000", parseMoneyInput);
    expect(s).toMatchObject({ next: "11000.00", changed: true, chg: 10, below: false, big: false, markup: 37.5 });
    expect(rowState(row, "abc", parseMoneyInput).bad).toBe(true);
    expect(rowState(row, "0", parseMoneyInput).bad).toBe(true);
  });
  it("tannarxdan past va 20% dan koʻp", () => {
    expect(rowState(row, "8500", parseMoneyInput)).toMatchObject({ below: true, big: false });
    expect(rowState(row, "13000", parseMoneyInput)).toMatchObject({ below: false, big: true });
    expect(rowState({ ...row, costLimit: null }, "100", parseMoneyInput).below).toBe(false);
  });
  it("narxi yoʻq mahsulot — har qanday toʻgʻri narx oʻzgarish", () => {
    expect(rowState({ ...row, currentPrice: null }, "500", parseMoneyInput)).toMatchObject({ changed: true, chg: null });
  });
});

describe("filtr va asos", () => {
  it("qidiruv kirillda ham, chiplar", () => {
    expect(matchesFilter(row, { ...EMPTY_SET_FILTER, q: "парацетамол" })).toBe(true);
    expect(matchesFilter(row, { ...EMPTY_SET_FILTER, q: "4780001" })).toBe(true);
    expect(matchesFilter(row, { ...EMPTY_SET_FILTER, q: "ibuprofen" })).toBe(false);
    expect(matchesFilter(row, { ...EMPTY_SET_FILTER, makers: ["Nobel"] })).toBe(true);
    expect(matchesFilter(row, { ...EMPTY_SET_FILTER, countries: ["Hindiston"] })).toBe(false);
    expect(matchesFilter(row, { ...EMPTY_SET_FILTER, supply: ["—"] })).toBe(true);
  });
  it("ustama asosi", () => {
    expect(markupBase(row, "avg")).toBe(800000n);
    expect(markupBase(row, "last")).toBe(850000n);
    expect(markupBase({ ...row, basePrice: null }, "base")).toBeNull();
  });
  it("kiritish koʻrinishi", () => {
    expect(toInput("1250.00")).toBe("1250");
    expect(toInput("1250.50")).toBe("1250,50");
  });
});

describe("isBelowCost (NO hujjati)", () => {
  it("tannarxdan past — tiyin aniqligida", async () => {
    const { isBelowCost } = await import("./price-change-document");
    expect(isBelowCost({ newPrice: "11999.99", cost: "12000.00" })).toBe(true);
    expect(isBelowCost({ newPrice: "12000.00", cost: "12000" })).toBe(false);
    expect(isBelowCost({ newPrice: "100.00", cost: undefined })).toBe(false);
  });
});

describe("attachDiff (Biriktirish)", () => {
  it("faqat oʻzgarganlar: yangi belgi → attach, olib tashlangan → detach", async () => {
    const { attachDiff } = await import("./attach-customers-dialog");
    const m = new Map([
      [3, { on: true, was: false }],
      [1, { on: true, was: false }],
      [2, { on: false, was: true }],
      [4, { on: true, was: true }],
      [5, { on: false, was: false }],
    ]);
    expect(attachDiff(m)).toEqual({ attach: [1, 3], detach: [2] });
  });
});

describe("Excel importi", () => {
  it("faqat jadvaldagi mahsulotlarga narx qoʻyadi", () => {
    const r = applyImport({ 1: "100" }, new Set([1, 2]), [
      { productId: 2, price: "15500.50" },
      { productId: 1, price: "7777.00" },
      { productId: 9, price: "10.00" },
    ]);
    expect(r.raw).toEqual({ 1: "7777", 2: "15500,50" });
    expect(r.n).toBe(2);
    expect(r.outside).toBe(1);
    expect(parseMoneyInput(r.raw[2]!)).toBe("15500.50");
  });
  it("oʻtkazilgan qatorlar xulosasi", () => {
    const issues = [4, 5, 6, 7, 8, 9].map((row, i) => ({
      row,
      reason: i % 3 === 0 ? "CODE_UNKNOWN" : i % 3 === 1 ? "PRICE_BAD" : "DUPLICATE",
    }));
    expect(importIssues(issues)).toEqual({ k: 6, a: 2, b: 2, c: 2, rows: "4, 5, 6, 7, 8…" });
    expect(importIssues([]).rows).toBe("");
  });
});

describe("markupNetRounded (kirim boʻyicha ustama, FT6 namunasi)", () => {
  it("2 644,32 (2 361 + 12% QQS) + 15% → 3 040,80 (QQSsiz 2 715)", () => {
    expect(fromCents(markupNetRounded(264432n, 1500n, "12.00"))).toBe("3040.80");
  });
  it("namuna qatorlari: 8 102,68 → 9 318; 682 → 784; 490 → 564 (QQSsiz)", () => {
    const withVat = (c: bigint) => (c * 11200n + 5000n) / 10000n;
    expect(fromCents(markupNetRounded(withVat(810268n), 1500n, "12"))).toBe(fromCents((931800n * 112n) / 100n));
    expect(fromCents(markupNetRounded(withVat(68200n), 1500n, "12"))).toBe(fromCents((78400n * 112n) / 100n));
    expect(fromCents(markupNetRounded(withVat(49000n), 1500n, "12"))).toBe(fromCents((56400n * 112n) / 100n));
  });
  it("QQSsiz mahsulot: 1 400 + 15% → 1 610", () => {
    expect(fromCents(markupNetRounded(140000n, 1500n, "0"))).toBe("1610.00");
    expect(fromCents(markupNetRounded(140000n, 1500n, null))).toBe("1610.00");
  });
});

describe("narx turlari tartibi (BG1 N1)", () => {
  const types = [
    { id: 1, name: "Bazaviy", base: true, batch: false },
    { id: 2, name: "Ulgurji", base: false, batch: false },
    { id: 3, name: "Partiya A", base: false, batch: true },
    { id: 4, name: "Eski", base: false, batch: false, active: false },
    { id: 5, name: "Yangi partiya", base: false, batch: true },
  ];
  it("mahsulot rejimida oddiylar birinchi, partiyaviylar keyin, nofaol oxirida — hech biri yashirilmaydi", () => {
    expect(orderTypes(types, "prod").map((x) => x.id)).toEqual([1, 2, 3, 5, 4]);
  });
  it("kirim rejimida partiyaviylar birinchi", () => {
    expect(orderTypes(types, "rc").map((x) => x.id)).toEqual([3, 5, 1, 2, 4]);
  });
  it("standart tur", () => {
    expect(defaultTypeId(types, "prod")).toBe(1);
    expect(defaultTypeId(types, "rc")).toBe(3);
    expect(defaultTypeId([{ id: 9, name: "x", base: false, batch: false, active: false }], "prod")).toBeNull();
  });
});

describe("TK-2 discountCents", () => {
  it("joriy narxdan % past, butun soʻmgacha HALF_UP", () => {
    expect(fromCents(discountCents(toCents("12345.00")!, 15))).toBe("10493.00");
    expect(fromCents(discountCents(toCents("1000.00")!, 15))).toBe("850.00");
    expect(fromCents(discountCents(toCents("999.99")!, 10))).toBe("900.00");
    expect(fromCents(discountCents(toCents("15.00")!, 50))).toBe("8.00");
  });
});
