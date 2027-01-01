import { afterEach, describe, expect, it, vi } from "vitest";
import {
  NO_EXPIRY,
  formatDate,
  hasExpiry,
  formatDateTime,
  formatDateTimeSeconds,
  formatMoney,
  formatQuantity,
  parseQuantity,
  tashkentIsoDate,
  todayTashkentIso,
} from "./format";

describe("formatMoney", () => {
  it.each([
    ["0", "0,00"],
    ["5", "5,00"],
    ["999.5", "999,50"],
    ["1000", "1\u00a0000,00"],
    ["1250000", "1\u00a0250\u00a0000,00"],
    ["1250000.5", "1\u00a0250\u00a0000,50"],
    ["48250000.00", "48\u00a0250\u00a0000,00"],
    ["-4200000", "-4\u00a0200\u00a0000,00"],
    ["123456789012.34", "123\u00a0456\u00a0789\u00a0012,34"],
    ["10.005", "10,01"],
    ["10.004", "10,00"],
    ["999.995", "1\u00a0000,00"],
  ])("%s → %s", (input, expected) => {
    expect(formatMoney(input)).toBe(expected);
  });

  it("accepts bigint and rejects garbage", () => {
    expect(formatMoney(1250000n)).toBe("1\u00a0250\u00a0000,00");
    expect(() => formatMoney("12,5")).toThrow();
    expect(() => formatMoney("abc")).toThrow();
  });
});

describe("formatQuantity", () => {
  it("T8-2: minglar U+00A0 boʻsh joy bilan", () => {
    expect(formatQuantity(1240)).toBe("1\u00a0240");
    expect(formatQuantity(25)).toBe("25");
    expect(formatQuantity(-1000000)).toBe("-1\u00a0000\u00a0000");
    expect(() => formatQuantity(1.5)).toThrow();
  });

  it("KS5: kasr miqdor — butun kichik birlikdan", () => {
    expect(formatQuantity(1250, 3)).toBe("1,250");
    expect(formatQuantity(5, 3)).toBe("0,005");
    expect(formatQuantity(1234500, 3)).toBe("1\u00a0234,500");
    expect(formatQuantity(-1250, 2)).toBe("-12,50");
    expect(formatQuantity(1240, 0)).toBe("1\u00a0240");
    expect(() => formatQuantity(1, 4)).toThrow();
  });
});

describe("parseQuantity", () => {
  it("KS5: kiritilgan matn → kichik birlik (yaxlitlamaydi)", () => {
    expect(parseQuantity("1,25", 3)).toBe(1250);
    expect(parseQuantity("1.250", 3)).toBe(1250);
    expect(parseQuantity("1\u00a0234,5", 3)).toBe(1234500);
    expect(parseQuantity("7", 3)).toBe(7000);
    expect(parseQuantity("12", 0)).toBe(12);
    expect(parseQuantity("1,5", 0)).toBeNull();
    expect(parseQuantity("1,2505", 3)).toBeNull();
    expect(parseQuantity("-1", 0)).toBeNull();
    expect(parseQuantity("", 0)).toBeNull();
    expect(parseQuantity("abc", 3)).toBeNull();
  });
});

describe("dates in Asia/Tashkent", () => {
  it("formats as KK.OO.YYYY and HH:mm", () => {
    const d = new Date("2026-10-04T11:40:00Z"); // 16:40 Toshkent
    expect(formatDate(d)).toBe("04.10.2026");
    expect(formatDateTime(d)).toBe("04.10.2026, 16:40");
  });

  it("uses Tashkent date near midnight UTC", () => {
    expect(formatDate(new Date("2026-10-31T20:30:00Z"))).toBe("01.11.2026");
  });
});

describe("formatMoneyOrDash (U8)", () => {
  it("nol — «—», qolgani odatdagidek", async () => {
    const { formatMoneyOrDash } = await import("./format");
    expect(formatMoneyOrDash("0.00")).toBe("—");
    expect(formatMoneyOrDash("0")).toBe("—");
    expect(formatMoneyOrDash("0.004")).toBe("—");
    expect(formatMoneyOrDash("1250.5")).toBe("1\u00a0250,50");
  });
});

describe("KS4 muddatsiz partiya", () => {
  it("9999-12-31 — «—»", () => {
    expect(formatDate(new Date(`${NO_EXPIRY}T00:00:00+05:00`))).toBe("—");
    expect(formatDate(new Date("2028-06-30T00:00:00+05:00"))).toBe("30.06.2028");
  });
});

describe("KS4 hasExpiry", () => {
  it("muddatsiz partiya va boʻsh qiymat — muddat yoʻq", () => {
    expect(hasExpiry(NO_EXPIRY)).toBe(false);
    expect(hasExpiry(null)).toBe(false);
    expect(hasExpiry(undefined)).toBe(false);
    expect(hasExpiry("2028-06-30")).toBe(true);
  });
});

describe("formatDateTimeSeconds", () => {
  it("Toshkent vaqtida sekund bilan", () => {
    expect(formatDateTimeSeconds(new Date("2026-11-25T11:32:10Z"))).toBe("25.11.2026, 16:32:10");
  });
});

describe("todayTashkentIso — «bugun» Toshkent kuni (UTC emas)", () => {
  afterEach(() => vi.useRealTimers());

  it("UTC 19:30 — Toshkentda ertangi kun boshlangan", () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date("2026-12-31T19:30:00Z"));
    expect(todayTashkentIso()).toBe("2027-01-01");
  });

  it("UTC 18:59 — Toshkentda hali oʻsha kun", () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date("2026-12-31T18:59:00Z"));
    expect(todayTashkentIso()).toBe("2026-12-31");
  });

  it("tashkentIsoDate berilgan lahza uchun", () => {
    expect(tashkentIsoDate(new Date("2026-10-04T19:00:00Z"))).toBe("2026-10-05");
    expect(tashkentIsoDate(new Date("2026-10-04T18:59:59Z"))).toBe("2026-10-04");
  });
});
