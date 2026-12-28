import { describe, expect, it } from "vitest";

import { batchKey, bonusKey, effectiveBatchKey, receiptBatchKeys, sameBatch } from "./batch-key";

/** Holatlar serverdagi `BatchNumbersTest`, `BatchKeysTest` va `BatchKeySqlParityIT` dagi bilan bir xil. */
describe("batchKey (server BatchKeys.key)", () => {
  it("koʻzga bir xil raqamlar bitta kalitga tushadi", () => {
    const key = batchKey("AB-123");
    expect(key).toBe("AB-123");
    for (const s of [
      "AB-123\u00A0",
      "\u00A0AB-123",
      "AB\u200B-123",
      "\uFEFFAB-123",
      "AB\u2007-\u202F123",
      "AB -123",
      "\u0410\u0412-123",
      "\u0430\u0432-123",
      "AB\u2013123",
      "AB\u2014123",
      "AB\u2212123",
      "ab-123",
      "\uFF21\uFF22-123",
      "AB\t-123",
      "AB\u3000-123",
    ]) {
      expect(batchKey(s), JSON.stringify(s)).toBe(key);
    }
  });

  it("kirill oʻxshash harflar lotinga", () => {
    expect(batchKey("\u0421\u0415\u041D\u041A\u041C\u041E\u0420\u0422\u0425")).toBe("CEHKMOPTX");
  });

  it("boshidagi nollar va haqiqiy farq saqlanadi; boʻsh", () => {
    expect(batchKey("007")).toBe("007");
    expect(batchKey("AB-0123")).not.toBe(batchKey("AB-123"));
    expect(batchKey("AB-124")).not.toBe(batchKey("AB-123"));
    expect(batchKey(null)).toBe("");
    expect(batchKey(undefined)).toBe("");
    expect(batchKey("\u200B\u00A0")).toBe("");
    expect(batchKey("")).toBe("");
    expect(batchKey("  ")).toBe("");
  });

  it("yunon va boshqa oʻxshashlar", () => {
    expect(batchKey("\u0391\u0392-123")).toBe("AB-123");
    expect(batchKey("\u03B1\u03B2-123")).toBe("AB-123");
    expect(batchKey("A\u00ADB\u2060-\u180E123")).toBe("AB-123");
    expect(batchKey("AB\u2011123")).toBe("AB-123");
    expect(batchKey("AB-\uFF11\uFF12\uFF13")).toBe("AB-123");
    expect(batchKey("\u04AE\u0423\u0408\u0405\u0406\u04C0\u051A\u051C")).toBe("YYJSIIQW");
  });

  it("til (turkcha i) va oddiy bosh harf moslamasi — Java Character.toUpperCase bilan bir xil", () => {
    expect(batchKey("lib-1i")).toBe("LIB-1I");
    expect(batchKey("\u0434\u0436\u0430-i\u0131")).toBe("\u0414\u0416A-II");
    // JS toUpperCase bir nechta belgi beradiganlar (ǰ, ΐ) — Java kabi oʻzgarmaydi; ß — diapazondan tashqarida
    expect(batchKey("\u00DF")).toBe("\u00DF");
    expect(batchKey("\u0149")).toBe("\u02BCN"); // NFKC: ŉ → ʼn
    expect(batchKey("\u01F0")).toBe("\u01F0");
    expect(batchKey("\u0390")).toBe("\u0390");
    expect(batchKey("\u03C2")).toBe("\u03A3");
    expect(batchKey("\u00B5")).toBe("M"); // NFKC: µ → μ → Μ → M
    expect(batchKey("\u2116 12")).toBe("NO12");
  });

  it("NFKC: birlashtiruvchi belgi va tayyor harf bir xil", () => {
    expect(batchKey("e\u0301")).toBe(batchKey("\u00C9"));
    expect(batchKey("e\u0301")).toBe(batchKey("\u00E9"));
    expect(sameBatch("\u0410\u0412 123", "AB123")).toBe(true);
    expect(sameBatch("AB-1", "AB-2")).toBe(false);
  });
});

describe("bonusKey / effectiveBatchKey (server BatchKeys.bonusKey, BatchNumbers.effectiveKey)", () => {
  it("«X» va «X-B» — bitta bonus partiya", () => {
    expect(bonusKey("x-\u0432")).toBe("X-B");
    expect(bonusKey("X")).toBe("X-B");
    expect(bonusKey("X \u2013 b")).toBe("X-B");
    expect(bonusKey("X-B-B")).toBe("X-B-B");
    expect(bonusKey("-B")).toBe("-B");
    expect(bonusKey("")).toBe("-B");
    expect(effectiveBatchKey("X", true)).toBe("X-B");
    expect(effectiveBatchKey("x-\u0432", false)).toBe("X-B");
    expect(effectiveBatchKey("X", false)).toBe("X");
  });
});

describe("receiptBatchKeys (server Receipts.checkBatchOnce)", () => {
  const overlap = (a: string[], b: string[]) => a.some((k) => b.includes(k));

  it("asosiy partiya va bonus soni boʻlsa «-B»", () => {
    expect(receiptBatchKeys(3, " ab-1 ", false, false)).toEqual(["3|AB-1"]);
    expect(receiptBatchKeys(3, "AB-1", true, false)).toEqual(["3|AB-1", "3|AB-1-B"]);
    expect(receiptBatchKeys(3, "AB-1", false, true)).toEqual(["3|AB-1-B"]);
  });

  it("«X» bonus bilan va «X-B» — takror; «X» va «x» — takror; boshqa mahsulot — emas", () => {
    expect(overlap(receiptBatchKeys(1, "X", true, false), receiptBatchKeys(1, "X-B", false, false))).toBe(true);
    expect(overlap(receiptBatchKeys(1, "X", false, false), receiptBatchKeys(1, "\u0445", false, false))).toBe(true);
    expect(overlap(receiptBatchKeys(1, "X", false, false), receiptBatchKeys(1, "X-B", false, false))).toBe(false);
    expect(overlap(receiptBatchKeys(1, "X", false, false), receiptBatchKeys(2, "X", false, false))).toBe(false);
  });
});
