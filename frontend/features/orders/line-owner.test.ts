import { describe, expect, it } from "vitest";
import { modeTone, ownerCounts } from "./line-owner";

describe("O26 qator kodlari egasi", () => {
  it("qatorlar soni tomonlar boʻyicha", () => {
    expect(ownerCounts([{ owner: "CUSTOMER" }, { owner: "RESERVE" }, { owner: "RESERVE" }])).toEqual({ customer: 1, reserve: 2 });
    expect(ownerCounts([])).toEqual({ customer: 0, reserve: 0 });
  });

  it("holat rangi", () => {
    expect(modeTone("NONE")).toBe("neutral");
    expect(modeTone("PARTIAL")).toBe("warning");
    expect(modeTone("FULL")).toBe("info");
  });
});
