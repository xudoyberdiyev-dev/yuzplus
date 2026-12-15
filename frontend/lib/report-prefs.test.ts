import { describe, expect, it } from "vitest";
import {
  checkFilter,
  favoriteEntries,
  hrefFromFilter,
  MAX_FILTERS_PER_REPORT,
  paramsFromHref,
  reportKeyFromHref,
  type SavedFilterLike,
} from "./report-prefs";

describe("report-prefs (V1Y-5 K6)", () => {
  it("hisobot kaliti URL yoʻlidan", () => {
    expect(reportKeyFromHref("/reports/sales?period=week&groupBy=CUSTOMER")).toBe("sales");
    expect(reportKeyFromHref("/reports/director/profit-loss")).toBe("director/profit-loss");
    expect(reportKeyFromHref("/debts/customers")).toBeNull();
    expect(reportKeyFromHref("/reports/../x")).toBeNull();
    expect(reportKeyFromHref("/reports/a/b/c")).toBeNull();
  });

  it("parametrlar: boʻsh va notoʻgʻri kalitlar tashlanadi; qayta tiklanadi", () => {
    const p = paramsFromHref("/reports/sales?period=week&groupBy=PAYMENT_TYPE&empty=&%3Cx%3E=1");
    expect(p).toEqual({ period: "week", groupBy: "PAYMENT_TYPE" });
    expect(hrefFromFilter({ reportKey: "sales", params: p })).toBe("/reports/sales?period=week&groupBy=PAYMENT_TYPE");
    expect(hrefFromFilter({ reportKey: "returns", params: {} })).toBe("/reports/returns");
  });

  it("tekshiruv: nom, 20 ta cheklov, bir xil nom yangilanadi, 4 KB", () => {
    const list: SavedFilterLike[] = Array.from({ length: MAX_FILTERS_PER_REPORT }, (_, i) => ({
      id: i,
      reportKey: "sales",
      name: `F${i}`,
      params: {},
    }));
    expect(checkFilter([], "sales", "   ", {})).toEqual({ ok: false, error: "empty" });
    expect(checkFilter([], "sales", "a".repeat(61), {})).toEqual({ ok: false, error: "tooLong" });
    expect(checkFilter(list, "sales", "Yangi", {})).toEqual({ ok: false, error: "limit" });
    expect(checkFilter(list, "sales", " f3 ", {})).toEqual({ ok: true, name: "f3" });
    expect(checkFilter(list, "returns", "Yangi  nom", {})).toEqual({ ok: true, name: "Yangi nom" });
    expect(checkFilter([], "sales", "x", { q: "z".repeat(5000) })).toEqual({ ok: false, error: "tooLarge" });
  });

  it("sevimlilar — qoʻshilgan tartibda, koʻrinmaydiganlari tashlanadi", () => {
    const entries = [{ key: "sales" }, { key: "returns" }, { key: "expenses" }];
    expect(favoriteEntries(entries, ["expenses", "audit", "sales"]).map((e) => e.key)).toEqual(["expenses", "sales"]);
  });
});
