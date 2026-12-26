import { describe, expect, it } from "vitest";
import { expectedPercent, isPositiveAmount, keyFromHash, moneyIn, percent, percentOf, screenLink, shortMoney, waited } from "./tv-math";

describe("televizor: summalar «mln soʻm»", () => {
  it("bir kasr, HALF_UP, minglar uzilmaydigan boʻsh joy bilan", () => {
    expect(shortMoney("186512345.67")).toEqual({ value: "186,5", unit: "mln" });
    expect(shortMoney("186550000.00")).toEqual({ value: "186,6", unit: "mln" });
    expect(shortMoney("49999.99")).toEqual({ value: "0,0", unit: "mln" });
    expect(shortMoney("0")).toEqual({ value: "0,0", unit: "mln" });
    expect(shortMoney("5300000000.00")).toEqual({ value: "5,3", unit: "mlrd" });
    expect(shortMoney("1234567000000.00")).toEqual({ value: "1\u00a0234,6", unit: "mlrd" });
    expect(shortMoney("-2500000.00")).toEqual({ value: "−2,5", unit: "mln" });
    expect(shortMoney("notoʻgʻri")).toEqual({ value: "0,0", unit: "mln" });
  });

  it("foiz: butun, HALF_UP; boʻluvchi yoʻq — null", () => {
    expect(percent("142300000.00", "186500000.00")).toBe(76);
    expect(percent("1.00", "8.00")).toBe(13);
    expect(percent("5", "0")).toBeNull();
    expect(percentOf(77, 84)).toBe(92);
    expect(percentOf(1, 0)).toBeNull();
    expect(expectedPercent(16, 31)).toBe(52);
  });
});

describe("televizor: kutish vaqti va kalit", () => {
  it("kun, soat, daqiqa", () => {
    const now = Date.parse("2026-12-16T14:32:00+05:00");
    expect(waited("2026-12-15T08:32:00+05:00", now)).toEqual({ days: 1, hours: 6, minutes: 0 });
    expect(waited("2026-12-16T14:20:00+05:00", now)).toEqual({ days: 0, hours: 0, minutes: 12 });
    expect(waited("2026-12-17T00:00:00+05:00", now)).toEqual({ days: 0, hours: 0, minutes: 0 });
  });

  it("kalit faqat # qismidan", () => {
    expect(keyFromHash("#k=tv1.1.abc_-x")).toBe("tv1.1.abc_-x");
    expect(keyFromHash("")).toBeNull();
    expect(keyFromHash("#k=")).toBeNull();
    const link = screenLink("https://erp.example", "tv1.1.a_b-c");
    expect(link).toBe("https://erp.example/tv#k=tv1.1.a_b-c");
    expect(keyFromHash(new URL(link).hash)).toBe("tv1.1.a_b-c");
  });
});

describe("televizor: muddati oʻtgan qarz bormi", () => {
  it("xom qiymat > 0 — «0,0 mln» koʻrinsa ham", () => {
    expect(isPositiveAmount("12345.00")).toBe(true);
    expect(isPositiveAmount("0.01")).toBe(true);
    expect(isPositiveAmount("0.00")).toBe(false);
    expect(isPositiveAmount("0")).toBe(false);
    expect(isPositiveAmount("-500.00")).toBe(false);
    expect(isPositiveAmount("")).toBe(false);
  });
});

describe("moneyIn", () => {
  it("boʻlinmani jami birligida koʻrsatadi", () => {
    expect(moneyIn("38512345.00", "mln")).toBe("38,5");
    expect(moneyIn("0.00", "mln")).toBe("0,0");
    expect(moneyIn("96800000.00", "mlrd")).toBe("0,1");
    expect(moneyIn("1250000000.00", "mln")).toBe("1\u00a0250,0");
  });
});
