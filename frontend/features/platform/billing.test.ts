import { describe, expect, it } from "vitest";
import uz from "@/messages/uz-Latn/platform.json";
import ru from "@/messages/ru/platform.json";
import {
  DEBTOR_STAGE,
  EMPTY_BILLING_FILTER,
  INVOICE_STATUS,
  PAYMENT_METHOD,
  billingExportHref,
  companyNames,
  filterDebtors,
  filterInvoices,
  filterPayments,
  fromCents,
  invoicePayments,
  monthRange,
  openInvoices,
  paymentInvoices,
  refundable,
  shiftMonth,
  toCents,
  validatePayment,
  validateRefund,
  wholeMonth,
  type BillingInvoice,
  type BillingPayment,
  type PaymentForm,
} from "./billing";

describe("SA3-3 billing yordamchilari", () => {
  it("oy oraligʻi (kabisa yili ham)", () => {
    expect(monthRange("2026-12-23")).toEqual({ from: "2026-12-01", to: "2026-12-31" });
    expect(monthRange("2028-02-10")).toEqual({ from: "2028-02-01", to: "2028-02-29" });
    expect(shiftMonth("2026-12-01", 1)).toEqual({ from: "2027-01-01", to: "2027-01-31" });
    expect(shiftMonth("2027-01-01", -1)).toEqual({ from: "2026-12-01", to: "2026-12-31" });
  });

  it("toʻliq oy: ixtiyoriy davr — oy emas", () => {
    expect(wholeMonth({ from: "2028-02-01", to: "2028-02-29" })).toEqual({ year: 2028, month: 2 });
    expect(wholeMonth({ from: "2026-12-01", to: "2026-12-30" })).toBeNull();
    expect(wholeMonth({ from: "2026-12-02", to: "2026-12-31" })).toBeNull();
    expect(wholeMonth({ from: "2026-11-01", to: "2026-12-31" })).toBeNull();
  });

  it("chip filtrlari: boʻsh — hammasi; usul, holat, bosqich, kompaniya", () => {
    const pays = [
      { method: "BANK" as const, companyId: 1 },
      { method: "CASH" as const, companyId: 2 },
    ];
    const invs = [
      { status: "PAID" as const, companyId: 1 },
      { status: "OVERDUE" as const, companyId: 2 },
    ];
    const f = EMPTY_BILLING_FILTER;
    expect(filterPayments(pays, f)).toEqual(pays);
    expect(filterPayments(pays, { ...f, methods: ["CASH"] })).toEqual([pays[1]]);
    expect(filterPayments(pays, { ...f, methods: ["CASH"], company: { id: 1, name: "A" } })).toEqual([]);
    expect(filterInvoices(invs, { ...f, invoiceStatuses: ["PAID"], methods: ["CASH"] })).toEqual([invs[0]]);
    expect(filterInvoices(invs, { ...f, company: { id: 2, name: "B" } })).toEqual([invs[1]]);
    expect(filterDebtors([{ stage: "WARNING" as const }], { ...f, stages: ["SUSPENDED"] })).toEqual([]);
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

const FORM: PaymentForm = {
  companyId: 7,
  amount: "1200000.00",
  method: "BANK",
  paidOn: "23.12.2026",
  reference: "",
  note: "",
  invoiceId: null,
};

describe("SA3-3 (2-qism) toʻlov oynasi validatsiyasi va pul", () => {
  it("toʻgʻri forma — xato yoʻq", () => {
    expect(validatePayment(FORM, "2026-12-23", "2026-12-23")).toEqual({});
  });

  it("kompaniya, summa, usul, sana majburiy; sana kelajakda emas; Click/Payme/Uzum — hali qoʻlda emas", () => {
    expect(validatePayment({ ...FORM, companyId: null, amount: "", method: null, paidOn: "" }, undefined, "2026-12-23")).toEqual({
      companyId: "blErrCompany",
      amount: "blErrAmount",
      method: "blErrMethod",
      paidOn: "blErrDateRequired",
    });
    expect(validatePayment({ ...FORM, amount: "0.00" }, "2026-12-23", "2026-12-23").amount).toBe("blErrAmount");
    expect(validatePayment({ ...FORM, amount: "-5.00" }, "2026-12-23", "2026-12-23").amount).toBe("blErrAmount");
    expect(validatePayment(FORM, null, "2026-12-23").paidOn).toBe("blDateInvalid");
    expect(validatePayment(FORM, "2026-12-24", "2026-12-23").paidOn).toBe("blErrDateFuture");
    expect(validatePayment({ ...FORM, method: "PAYME" }, "2026-12-23", "2026-12-23").method).toBe("blErrMethod");
  });

  it("qaytarish: summa > 0, qaytarish mumkin boʻlganidan oshmaydi, sabab majburiy", () => {
    expect(validateRefund("300000.00", "ortiqcha", "300000.00")).toEqual({});
    expect(validateRefund("300000.01", "ortiqcha", "300000.00")).toEqual({ amount: "blErrRefundMax" });
    expect(validateRefund("", "  ", "300000.00")).toEqual({ amount: "blErrAmount", reason: "reasonRequired" });
  });

  it("tiyinda hisob (float yoʻq) va qaytarish mumkin boʻlgan qism", () => {
    expect(toCents("1200000.50")).toBe(120000050n);
    expect(fromCents(toCents("0.10") + toCents("0.20"))).toBe("0.30");
    expect(fromCents(-5n)).toBe("-0.05");
    expect(refundable({ amount: "1500000.00", refunded: "300000.00" })).toBe("1200000.00");
    expect(refundable({ amount: "100.00", refunded: "100.00" })).toBe("0.00");
  });

  it("ochiq hisob-fakturalar — eng eskisi birinchi; taqsimot teskari yozuv bilan; eksport havolasi", () => {
    const inv = (id: number, dueDate: string, status: BillingInvoice["status"]) => ({ id, dueDate, status }) as BillingInvoice;
    expect(
      openInvoices([
        inv(1, "2026-12-10", "PAID"),
        inv(2, "2026-12-20", "ISSUED"),
        inv(3, "2026-11-10", "OVERDUE"),
        inv(4, "2026-11-01", "CANCELLED"),
      ]).map((i) => i.id),
    ).toEqual([3, 2]);
    const pay = {
      id: 9,
      paidOn: "2026-12-05",
      method: "BANK",
      reference: "PP-1",
      allocations: [
        { invoiceId: 3, invoiceNumber: "HF-2026-0003", amount: "500.00" },
        { invoiceId: 2, invoiceNumber: "HF-2026-0002", amount: "100.00" },
        { invoiceId: 3, invoiceNumber: "HF-2026-0003", amount: "-500.00" },
      ],
    } as BillingPayment;
    expect(invoicePayments(3, [pay]).map((r) => r.amount)).toEqual(["500.00", "-500.00"]);
    expect(billingExportHref({ from: "2026-12-01", to: "2026-12-31" })).toBe("/api/platform/billing/export?from=2026-12-01&to=2026-12-31");
    expect(billingExportHref(null)).toBe("/api/platform/billing/export");
  });
});
