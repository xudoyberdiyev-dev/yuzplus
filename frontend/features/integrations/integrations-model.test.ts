import { describe, expect, it } from "vitest";
import { daysLeft, expiryIcon, expiryTone, keyDays, keyProblem, maskedKey, statusOf } from "./integrations-model";

describe("integrations-model", () => {
  it("holat: ulangan / xato / ulanmagan / tez kunda", () => {
    expect(statusOf({ status: "CONNECTED", available: true }).key).toBe("connected");
    expect(statusOf({ status: "CONNECTED", available: true }).tone).toBe("success");
    expect(statusOf({ status: "ERROR", available: true }).tone).toBe("danger");
    expect(statusOf({ status: "NOT_CONNECTED", available: true }).key).toBe("notConnected");
    expect(statusOf({ status: "NOT_CONNECTED", available: false }).key).toBe("comingSoon");
  });

  it("kalit faqat oxirgi 4 belgi bilan", () => {
    expect(maskedKey("1234")).toBe("•••• 1234");
    expect(maskedKey(null)).toBeNull();
    expect(maskedKey(undefined)).toBeNull();
  });

  it("muddat: qolgan kun va ogohlantirish", () => {
    const now = new Date("2026-12-22T10:00:00+05:00");
    expect(daysLeft(null, now)).toBeNull();
    expect(daysLeft("2027-01-21T10:00:00+05:00", now)).toBe(30);
    // Toshkent kalendar kunlari: kech kirgan vaqt ham, erta tugaydigan muddat ham kun boʻyicha
    expect(daysLeft("2027-01-01T00:30:00+05:00", new Date("2026-12-22T23:50:00+05:00"))).toBe(10);
    expect(daysLeft("2027-01-01T23:00:00+05:00", new Date("2026-12-22T00:10:00+05:00"))).toBe(10);
    expect(daysLeft("2026-12-21T12:00:00+05:00", new Date("2026-12-22T09:00:00+05:00"))).toBe(-1);
    expect(daysLeft("notoʻgʻri", now)).toBeNull();
    expect(expiryTone(30)).toBeNull();
    expect(expiryTone(14)).toBe("warning");
    expect(expiryTone(0)).toBe("warning");
    expect(expiryTone(-1)).toBe("danger");
    expect(expiryTone(null)).toBeNull();
  });

  it("muddat: server hisobi ustun, ikonka bilan", () => {
    const now = new Date("2026-12-22T10:00:00+05:00");
    expect(keyDays({ keyDaysLeft: 3, keyExpiresAt: "2027-01-21T10:00:00+05:00" }, now)).toBe(3);
    expect(keyDays({ keyDaysLeft: undefined, keyExpiresAt: "2027-01-21T10:00:00+05:00" }, now)).toBe(30);
    expect(keyDays({ keyDaysLeft: undefined, keyExpiresAt: undefined }, now)).toBeNull();
    expect(expiryIcon("warning")).not.toBe(expiryIcon("danger"));
  });

  it("kalit tekshiruvi", () => {
    expect(keyProblem("   ")).toBe("empty");
    expect(keyProblem("abc def ghi")).toBe("spaces");
    expect(keyProblem("short")).toBe("length");
    expect(keyProblem("x".repeat(513))).toBe("length");
    expect(keyProblem("abcd\u200Befgh1234")).toBe("chars");
    expect(keyProblem("kalit-кириллица-1")).toBe("chars");
    expect(keyProblem("abcd\u0000efgh1234")).toBe("chars");
    expect(keyProblem("  kalit-12345678  ")).toBeNull();
  });
});
