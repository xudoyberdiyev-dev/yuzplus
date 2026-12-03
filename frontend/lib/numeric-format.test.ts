import { describe, expect, it } from "vitest";
import { formatId, formatPhone, idComplete, idDigits, parsePhone, phoneComplete, toE164, formatNational } from "./numeric-format";

describe("V1T-1 identifikatorlar", () => {
  it("STIR «305 123 456», 9 dan ortiq yozilmaydi", () => {
    expect(formatId("tin", "305123456")).toBe("305 123 456");
    expect(formatId("tin", "3051")).toBe("305 1");
    expect(idDigits("tin", "305-123-456-789")).toBe("305123456");
    expect(idComplete("tin", "30512345")).toBe(false);
    expect(idComplete("tin", "")).toBe(true);
  });
  it("JShShIR 14, STIR yoki JShShIR", () => {
    expect(formatId("pinfl", "31205900001234")).toBe("3120 5900 0012 34");
    expect(idDigits("pinfl", "312059000012345678")).toBe("31205900001234");
    expect(formatId("tinOrPinfl", "305123456")).toBe("305 123 456");
    expect(formatId("tinOrPinfl", "3120590000")).toBe("3120 5900 00");
    expect(idComplete("tinOrPinfl", "3051234567")).toBe(false);
    expect(idComplete("tinOrPinfl", "31205900001234")).toBe(true);
  });
  it("MFO 5, bank hisob raqami 20 guruhlab", () => {
    expect(formatId("mfo", "00873")).toBe("00873");
    expect(idDigits("mfo", "008731")).toBe("00873");
    expect(formatId("bankAccount", "20208000905123456001")).toBe("20208 000 9 05123456 001");
    expect(idDigits("bankAccount", "2020 8000 9051 2345 6001 99")).toBe("20208000905123456001");
    expect(idComplete("bankAccount", "2020800090512345600")).toBe(false);
    expect(idComplete("treasuryAccount", "20208000905123456001")).toBe(true);
  });
  it("eski notoʻgʻri qiymat ham formatlanadi", () => {
    expect(formatId("tin", "305-123-456")).toBe("305 123 456");
    expect(formatId("tin", null)).toBe("");
  });
});

describe("V1T-1 telefon", () => {
  it("E.164 +998", () => {
    expect(parsePhone("+998901234567")).toEqual({ code: "998", national: "901234567" });
    expect(formatPhone("+998901234567")).toBe("+998 90 123 45 67");
    expect(toE164("998", "90 123 45 67")).toBe("+998901234567");
    expect(toE164("998", "")).toBe("");
    expect(formatNational("998", "9012")).toBe("90 12");
  });
  it("eski qiymatlar: 9 raqam, 998…, boʻsh joy/qavs bilan", () => {
    expect(formatPhone("901234567")).toBe("+998 90 123 45 67");
    expect(formatPhone("998 (71) 200-00-00")).toBe("+998 71 200 00 00");
    expect(formatPhone("+998 71 200 00 00")).toBe("+998 71 200 00 00");
    expect(formatPhone("")).toBe("");
    expect(formatPhone("ichki")).toBe("ichki");
  });
  it("chet el kodlari", () => {
    expect(parsePhone("+79161234567")).toEqual({ code: "7", national: "9161234567" });
    expect(formatPhone("+79161234567")).toBe("+7 916 123 45 67");
    expect(parsePhone("+905321234567")).toEqual({ code: "90", national: "5321234567" });
    expect(parsePhone("+4930123456")).toEqual({ code: "49", national: "30123456" });
  });
  it("toʻliqligi: +998 aynan 9, boshqa kod ≥ 6", () => {
    expect(phoneComplete("+99890123456")).toBe(false);
    expect(phoneComplete("+998901234567")).toBe(true);
    expect(phoneComplete("+7916123")).toBe(true);
    expect(phoneComplete("+7916")).toBe(false);
    expect(phoneComplete("")).toBe(true);
  });
});
