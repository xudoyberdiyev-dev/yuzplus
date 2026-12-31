import { describe, expect, it } from "vitest";
import { EDIT_KEYS, expiryFlag, gridKeys, lineCents, lineSum, nextCell, qtyText } from "./receipt-lines";

describe("kirim qatorlar jadvali", () => {
  it("ustunlar rejimga va narx huquqiga qarab", () => {
    expect(gridKeys("edit", false, true)).toEqual(["product", "batch", "mfg", "exp", "zone", "qty", "bonusQty", "price", "sum"]);
    expect(gridKeys("read", true, true)).toContain("fact");
    expect(gridKeys("read", true, false)).not.toContain("price");
    expect(gridKeys("read", true, false)).not.toContain("sum");
  });

  it("qator summasi tiyingacha aniq", () => {
    expect(lineSum("12500,50", "3")).toBe("37501.50");
    expect(lineSum("0.01", "7")).toBe("0.07");
    expect(lineSum("", "3")).toBeNull();
    expect(lineSum("100", "1,5")).toBeNull();
  });

  it("KS5: kasr miqdor — narx × miqdor / 10^aniqlik, HALF_UP (server bilan bir xil)", () => {
    expect(lineSum("10000,55", "1,25", 3)).toBe("12500.69");
    expect(lineSum("10000.55", "1,213", 3)).toBe("12130.67");
    expect(lineSum("0.01", "0,499", 3)).toBe("0.00");
    expect(lineSum("0.01", "0,5", 3)).toBe("0.01");
    expect(lineSum("100", "1,2505", 3)).toBeNull();
    expect(lineCents("1000", "3", 0)).toBe(300000n);
    expect(qtyText(1250, 3)).toBe("1,250");
    expect(qtyText(1234500, 3)).toBe("1234,500");
    expect(qtyText(12, 0)).toBe("12");
  });

  it("yaroqlilik belgisi", () => {
    expect(expiryFlag("01.11.2026", "2026-11-08", 90)).toEqual({ kind: "expired" });
    expect(expiryFlag("18.11.2026", "2026-11-08", 90)).toEqual({ kind: "soon", days: 10 });
    expect(expiryFlag("01.11.2028", "2026-11-08", 90)).toBeNull();
    expect(expiryFlag("xato", "2026-11-08", 90)).toBeNull();
  });

  it("Enter/Tab keyingi katakka oʻtadi", () => {
    expect(nextCell(EDIT_KEYS, 2, 0, "batch", 1)).toEqual({ row: 0, key: "mfg" });
    expect(nextCell(EDIT_KEYS, 2, 0, "price", 1)).toEqual({ row: 1, key: "batch" });
    expect(nextCell(EDIT_KEYS, 2, 1, "price", 1)).toBeNull();
    expect(nextCell(EDIT_KEYS, 2, 1, "batch", -1)).toEqual({ row: 0, key: "price" });
  });
});

describe("KS4 muddatsiz partiya", () => {
  it("«Partiya va muddat» moduli oʻchiq — yaroqlilik ustuni yoʻq", () => {
    expect(gridKeys("edit", false, true, false)).not.toContain("exp");
    expect(gridKeys("read", true, false, false)).toEqual(["product", "batch", "mfg", "zone", "qty", "fact", "diff", "bonusQty"]);
    expect(gridKeys("edit", false, true)).toContain("exp");
  });
});
