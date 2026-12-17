import { describe, expect, it } from "vitest";
import { MESSAGES } from "@/i18n/messages";
import { INDUSTRIES, isValidTin, normalizeCode } from "./api";

describe("platform", () => {
  it("kod — faqat raqamlar, koʻpi bilan 6 ta (joylashtirilgan matndan ham)", () => {
    expect(normalizeCode("482 917")).toBe("482917");
    expect(normalizeCode("12-34-56-78")).toBe("123456");
    expect(normalizeCode("abc")).toBe("");
  });

  it("STIR — boʻsh yoki 9 ta raqam", () => {
    expect(isValidTin("")).toBe(true);
    expect(isValidTin("305482917")).toBe(true);
    expect(isValidTin("30548291")).toBe(false);
    expect(isValidTin("30548291a")).toBe(false);
  });

  it("har soha uch tilda nomlangan", () => {
    for (const locale of ["uz-Latn", "uz-Cyrl", "ru"] as const) {
      const platform = MESSAGES[locale].platform as Record<string, string>;
      for (const i of INDUSTRIES) expect(platform[`industry${i}`], `${locale} ${i}`).toBeTruthy();
    }
  });
});
