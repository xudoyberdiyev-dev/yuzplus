import { describe, expect, it } from "vitest";
import {
  type BranchIntegrations,
  type ConnectionView,
  daysLeft,
  expiryIcon,
  expiryTone,
  firstUrgentCard,
  isKeyExpired,
  isKeyUrgent,
  keyDays,
  keyProblem,
  maskedKey,
  statusOf,
} from "./integrations-model";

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

  const conn = (over: Partial<ConnectionView>): ConnectionView => ({
    provider: "ASL_BELGISI",
    available: true,
    status: "CONNECTED",
    strictCodes: false,
    keyExpiringSoon: false,
    ...over,
  });

  it("muddat tugagani: bugun ertalab tugagan (days = 0) ham", () => {
    const now = new Date("2026-12-23T09:00:00+05:00");
    expect(isKeyExpired(conn({ keyDaysLeft: 0, keyExpiresAt: "2026-12-23T07:00:00+05:00" }), now)).toBe(true);
    expect(isKeyExpired(conn({ keyDaysLeft: 0, keyExpiresAt: "2026-12-23T20:00:00+05:00" }), now)).toBe(false);
    expect(isKeyExpired(conn({ keyDaysLeft: 5, keyExpiresAt: "2026-12-28T12:00:00+05:00" }), now)).toBe(false);
    expect(isKeyExpired(conn({ status: "ERROR", lastErrorCode: "integration.keyExpired" }), now)).toBe(true);
    expect(isKeyUrgent(conn({ keyDaysLeft: 0, keyExpiresAt: "2026-12-23T07:00:00+05:00" }), now)).toBe(true);
    expect(isKeyUrgent(conn({ status: "NOT_CONNECTED", keyExpiringSoon: true }), now)).toBe(false);
  });

  it("bitta asosiy tugma: faqat birinchi shoshilinch karta", () => {
    const now = new Date("2026-12-23T09:00:00+05:00");
    const branch = (id: number, connections: ConnectionView[]): BranchIntegrations => ({
      branchId: id,
      branchName: `F${id}`,
      tin: "1",
      connections,
    });
    const ok = conn({ keyDaysLeft: 60, keyExpiresAt: "2027-02-21T12:00:00+05:00" });
    const soon = conn({ keyDaysLeft: 3, keyExpiresAt: "2026-12-26T12:00:00+05:00", keyExpiringSoon: true });
    expect(firstUrgentCard([branch(1, [ok]), branch(2, [soon]), branch(3, [soon])], now)).toBe("2:ASL_BELGISI");
    expect(firstUrgentCard([branch(1, [ok])], now)).toBeNull();
    expect(firstUrgentCard([], now)).toBeNull();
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
