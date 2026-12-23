import { describe, expect, it } from "vitest";
import uz from "@/messages/uz-Latn/platform.json";
import ru from "@/messages/ru/platform.json";
import { DEBTOR_STAGE, INVOICE_STATUS, PAYMENT_METHOD, companyNames, monthRange, paymentInvoices, shiftMonth } from "./billing";

describe("SA3-3 billing yordamchilari", () => {
  it("oy oraligʻi (kabisa yili ham)", () => {
    expect(monthRange("2026-12-23")).toEqual({ from: "2026-12-01", to: "2026-12-31" });
    expect(monthRange("2028-02-10")).toEqual({ from: "2028-02-01", to: "2028-02-29" });
    expect(shiftMonth("2026-12-01", 1)).toEqual({ from: "2027-01-01", to: "2027-01-31" });
    expect(shiftMonth("2027-01-01", -1)).toEqual({ from: "2026-12-01", to: "2026-12-31" });
  });

  it("kompaniya nomi va toʻlov hisob-fakturalari", () => {
    const name = companyNames({ companies: [{ id: 5, name: "Shifo" }] });
    expect(name(5)).toBe("Shifo");
    expect(name(9)).toBe("#9");
    expect(
      paymentInvoices({
        allocations: [
          { invoiceId: 1, invoiceNumber: "HF-2026-0001", amount: "100.00" },
          { invoiceId: 1, invoiceNumber: "HF-2026-0001", amount: "-100.00" },
          { invoiceId: 2, invoiceNumber: "HF-2026-0002", amount: "50.00" },
        ],
      }),
    ).toEqual(["HF-2026-0001", "HF-2026-0002"]);
  });

  it("har holat, bosqich va usul uchun ikkala tilda matn bor", () => {
    const keys = [
      ...Object.values(INVOICE_STATUS).map((s) => s.label),
      ...Object.values(DEBTOR_STAGE).map((s) => s.label),
      ...Object.values(PAYMENT_METHOD),
    ];
    for (const k of keys) {
      expect((uz as Record<string, string>)[k], k).toBeTruthy();
      expect((ru as Record<string, string>)[k], k).toBeTruthy();
    }
    expect(DEBTOR_STAGE.SUSPEND_DUE.tone).toBe("danger");
    expect(DEBTOR_STAGE.WARNING.icon).toBeTruthy();
  });
});
