import { describe, expect, it } from "vitest";
import { daysLeft, expiryTone, keyProblem, maskedKey, statusOf } from "./integrations-model";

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
    expect(expiryTone(30)).toBeNull();
    expect(expiryTone(14)).toBe("warning");
    expect(expiryTone(0)).toBe("warning");
    expect(expiryTone(-1)).toBe("danger");
    expect(expiryTone(null)).toBeNull();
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
