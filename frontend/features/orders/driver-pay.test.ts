import { describe, expect, it } from "vitest";
import { debtApproval, defaultPay, paymentTotals, planPayment, toTiyin, type PayInput } from "./driver-pay";

const due = toTiyin("1000.50");
const base: PayInput = { mode: "full", method: "cash", cash: "", online: "", onlineMethod: null };

describe("planPayment (HD2)", () => {
  it("toʻliq naqd / online — aniq summa", () => {
    expect(planPayment(due, base).body).toEqual({ cash: "1000.50", online: null, onlineMethod: null });
    expect(planPayment(due, { ...base, method: "online" }).error).toBe("needMethod");
    expect(planPayment(due, { ...base, method: "online", onlineMethod: "CLICK" }).body).toEqual({
      cash: null,
      online: "1000.50",
      onlineMethod: "CLICK",
    });
  });

  it("aralash toʻliq — online = qolgani", () => {
    const p = planPayment(due, { ...base, method: "mixed", cash: "600.00", onlineMethod: "CARD" });
    expect(p.body).toEqual({ cash: "600.00", online: "400.50", onlineMethod: "CARD" });
    expect(planPayment(due, { ...base, method: "mixed", cash: "2000.00", onlineMethod: "CARD" }).error).toBe("over");
    expect(planPayment(due, { ...base, method: "mixed", onlineMethod: "CARD" }).error).toBe("mixedBoth");
  });

  it("qisman — qolgani qarzga; nol, ortiqcha va toʻliq summa xato", () => {
    const p = planPayment(due, { ...base, mode: "partial", cash: "300.00" });
    expect(p.error).toBeNull();
    expect(p.debt).toBe(toTiyin("700.50"));
    expect(planPayment(due, { ...base, mode: "partial" }).error).toBe("zero");
    expect(planPayment(due, { ...base, mode: "partial", cash: "1500.00" }).error).toBe("over");
    expect(planPayment(toTiyin("1000.00"), { ...base, mode: "partial", cash: "1000.00" }).error).toBe("notPartial");
  });

  it("toʻliq qarzga — hech narsa yuborilmaydi; naqd buyurtmada ruxsat", () => {
    expect(planPayment(due, { ...base, mode: "debt" }).body).toEqual({ cash: null, online: null, onlineMethod: null });
    expect(defaultPay("TRANSFER").mode).toBe("debt");
    expect(debtApproval("CASH", "debt", undefined)).toBe("ask");
    expect(debtApproval("CASH", "debt", "PENDING")).toBe("pending");
    expect(debtApproval("CASH", "debt", "APPROVED")).toBe("approved");
    expect(debtApproval("TRANSFER", "debt", null)).toBe("none");
  });
});

describe("paymentTotals (HD6)", () => {
  it("naqd / online / qarzga", () => {
    const r = paymentTotals([
      { outcome: "DELIVERED", total: "1000.00", cashCollected: "600.00", online: { amount: "400.00", status: "PENDING" } },
      { outcome: "DELIVERED", total: "2000.00", online: { amount: "300.00", status: "REJECTED" } },
      { outcome: "PARTIAL", total: "1000.00", returnTotal: "200.00", cashCollected: "300.00" },
      { outcome: "UNDELIVERED", total: "500.00" },
    ]);
    expect(r).toEqual({ cash: 90_000n, onlinePending: 40_000n, onlineConfirmed: 0n, debt: 250_000n });
  });
});
