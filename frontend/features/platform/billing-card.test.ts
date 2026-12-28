import { describe, expect, it } from "vitest";
import uz from "@/messages/uz-Latn/platform.json";
import ru from "@/messages/ru/platform.json";
import {
  addIsoDays,
  addIsoMonths,
  balanceView,
  billingExportHref,
  paymentsTotal,
  periodEndOf,
  suggestInvoice,
  tariffLabel,
  validateInvoice,
  dueAfterPeriod,
} from "./billing";
import { fileNameFrom } from "@/lib/files";

describe("SA3-4 kartadagi billing yordamchilari", () => {
  it("balans: musbat — qarz, manfiy — avans, nol — yopiq", () => {
    expect(balanceView({ balance: "1200000.00" })).toEqual({ kind: "debt", amount: "1200000.00" });
    expect(balanceView({ balance: "-300000.50" })).toEqual({ kind: "advance", amount: "300000.50" });
    expect(balanceView({ balance: "0.00" })).toEqual({ kind: "zero", amount: "0.00" });
  });

  it("toʻlovlar jami — qaytarilgani ayirilgan, float yoʻq", () => {
    expect(
      paymentsTotal([
        { amount: "0.10", refunded: "0.00" },
        { amount: "0.20", refunded: "0.00" },
        { amount: "1500000.00", refunded: "300000.00" },
      ]),
    ).toEqual({ count: 3, sum: "1200000.30" });
  });

  it("sana arifmetikasi: oy oxiri, kabisa yili", () => {
    expect(addIsoDays("2026-12-31", 1)).toBe("2027-01-01");
    expect(addIsoMonths("2027-01-31", 1)).toBe("2027-02-28");
    expect(addIsoMonths("2028-01-31", 1)).toBe("2028-02-29");
    expect(periodEndOf("2026-11-13")).toBe("2026-12-12");
  });

  it("taklif: avto-faktura davri → oxirgi davrdan keyingi kun → bugun; oʻtgan muddat — bugun", () => {
    const inv = [
      { status: "PAID" as const, periodEnd: "2026-11-12" },
      { status: "CANCELLED" as const, periodEnd: "2027-03-12" },
    ];
    expect(suggestInvoice(inv, { periodStart: "2026-12-13" }, "2026-12-08")).toEqual({ periodStart: "2026-12-13", dueDate: "2026-12-13" });
    expect(suggestInvoice(inv, undefined, "2026-12-08")).toEqual({ periodStart: "2026-11-13", dueDate: "2026-12-08" });
    expect(suggestInvoice([], undefined, "2026-12-23")).toEqual({ periodStart: "2026-12-23", dueDate: "2026-12-23" });
    // davr butunlay oʻtgan — muddat davr oxiridan oshmaydi
    expect(suggestInvoice([], { periodStart: "2026-10-01" }, "2026-12-23").dueDate).toBe("2026-10-31");
  });

  it("validatsiya: boʻsh, notoʻgʻri, muddat chegarasi", () => {
    expect(validateInvoice(undefined, undefined)).toEqual({ periodStart: "blErrDateRequired", dueDate: "blErrDateRequired" });
    expect(validateInvoice(null, null)).toEqual({ periodStart: "blDateInvalid", dueDate: "blDateInvalid" });
    expect(validateInvoice("2026-12-13", "2026-11-11")).toEqual({ dueDate: "blErrDueRange" });
    expect(validateInvoice("2026-12-13", "2026-11-12")).toEqual({});
    expect(validateInvoice("2026-12-13", "2027-01-12")).toEqual({});
    // yuqori chegara bloklamaydi (server tekshiradi) — faqat maslahat
    expect(validateInvoice("2026-12-13", "2027-01-13")).toEqual({});
    expect(dueAfterPeriod("2026-12-13", "2027-01-13")).toBe(true);
    expect(dueAfterPeriod("2026-12-13", "2027-01-12")).toBe(false);
  });

  it("tarif nomi, fayl nomi, eksport havolasi", () => {
    expect(tariffLabel("BUSINESS", [{ code: "BUSINESS", name: "Biznes" }])).toBe("Biznes");
    expect(tariffLabel("CORPORATE", undefined)).toBe("CORPORATE");
    expect(fileNameFrom('attachment; filename="tolovlar-2026-12.xlsx"', "x.xlsx")).toBe("tolovlar-2026-12.xlsx");
    expect(fileNameFrom("attachment; filename*=UTF-8''to%CA%BBlovlar.xlsx", "x.xlsx")).toBe("toʻlovlar.xlsx");
    expect(fileNameFrom(null, "x.xlsx")).toBe("x.xlsx");
    expect(billingExportHref({ from: "2026-12-01", to: "2026-12-31" })).toBe("/api/platform/billing/export?from=2026-12-01&to=2026-12-31");
  });

  it("yangi kalitlar ikki tilda, oʻrinbosarlar mos", () => {
    const keys = Object.keys(uz).filter((k) => k.startsWith("blAuto") || k.startsWith("blInvCreate") || k.startsWith("blCard"));
    expect(keys.length).toBeGreaterThan(8);
    const ph = (s: string) => [...s.matchAll(/\{(\w+)\}/g)].map((m) => m[1]).sort();
    for (const k of [...keys, "tabBilling", "statusPaymentAwaited", "blPaidTotal", "blExportFailed", "blErrDueRange", "blPeriodHint"]) {
      const a = (uz as Record<string, string>)[k];
      const b = (ru as Record<string, string>)[k];
      expect(a, k).toBeTruthy();
      expect(b, k).toBeTruthy();
      expect(ph(b), k).toEqual(ph(a));
    }
  });
});
