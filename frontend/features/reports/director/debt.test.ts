import { describe, expect, it } from "vitest";
import { addMoney, docCount, hasAmount, pctOf, widthOf } from "./debt";

describe("DH2 qarz yordamchilari", () => {
  it("ulush foizi butun, HALF_UP", () => {
    expect(pctOf("78000000.00", "126000000.00")).toBe(62);
    expect(pctOf("48000000.00", "126000000.00")).toBe(38);
    expect(pctOf("1.00", "0.00")).toBe(0);
    expect(pctOf("-5.00", "10.00")).toBe(0);
  });

  it("chiziq kengligi 0–1", () => {
    expect(widthOf("250000.00", "1000000.00")).toBe(0.25);
    expect(widthOf("0.00", "1000000.00")).toBe(0);
  });

  it("summa bor-yoʻqligi va hujjatlar soni", () => {
    expect(hasAmount("0.00")).toBe(false);
    expect(hasAmount("0.01")).toBe(true);
    expect(docCount([{ docs: 6 }, { docs: 3 }])).toBe(9);
    expect(addMoney("1.50", "2.75")).toBe("4.25");
    expect(addMoney("0.00", "0.05")).toBe("0.05");
    expect(addMoney("78000000.00", "48000000.00")).toBe("126000000.00");
  });
});
