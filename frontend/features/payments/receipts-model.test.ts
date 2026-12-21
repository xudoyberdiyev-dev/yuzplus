import { describe, expect, it } from "vitest";
import { RECEIPT_ACCEPT, RECEIPT_MAX_BYTES, receiptProblem } from "./receipts-model";

describe("receiptProblem (V2-M4-8)", () => {
  it("rasm va PDF ni qabul qiladi", () => {
    expect(receiptProblem({ type: "image/png", size: 1000 })).toBeNull();
    expect(receiptProblem({ type: "image/jpeg", size: RECEIPT_MAX_BYTES })).toBeNull();
    expect(receiptProblem({ type: "application/pdf", size: 10 })).toBeNull();
    expect(RECEIPT_ACCEPT).toContain("image/webp");
  });
  it("boshqa tur va katta/boʻsh faylni rad etadi", () => {
    expect(receiptProblem({ type: "text/plain", size: 10 })).toBe("type");
    expect(receiptProblem({ type: "image/gif", size: 10 })).toBe("type");
    expect(receiptProblem({ type: "image/png", size: RECEIPT_MAX_BYTES + 1 })).toBe("size");
    expect(receiptProblem({ type: "image/png", size: 0 })).toBe("size");
  });
});
