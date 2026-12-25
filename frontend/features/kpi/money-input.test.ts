import { describe, expect, it } from "vitest";
import { moneyInput } from "./money-input";

describe("moneyInput", () => {
  it("minglar va kasr ajratgichni normallashtiradi", () => {
    expect(moneyInput("100.000.000")).toBe("100000000");
    expect(moneyInput("100000000,50")).toBe("100000000.50");
    expect(moneyInput("1 250 000")).toBe("1250000");
    expect(moneyInput("0")).toBeNull();
    expect(moneyInput("abc")).toBeNull();
  });

  it("butun qismi 16 xonadan uzun summani rad etadi", () => {
    expect(moneyInput("9999999999999999,99")).toBe("9999999999999999.99");
    expect(moneyInput("10000000000000000")).toBeNull();
    expect(moneyInput("99999999999999999999.99")).toBeNull();
    expect(moneyInput("10.000.000.000.000.000")).toBeNull();
  });
});
