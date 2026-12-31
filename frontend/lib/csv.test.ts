import { describe, expect, it } from "vitest";
import { csvSafe, formulaLike } from "./csv";

describe("csv katak himoyasi", () => {
  it("formula kabi boshlanishni aniqlaydi (boshidagi boʻshliqdan keyin ham)", () => {
    for (const v of ["=1+1", "+7", "-5", "@SUM(A1)", "\t=1", "\rx", "  =A1", "\u00a0@x", "\ufeff=1", "\ufeff -2"])
      expect(formulaLike(v)).toBe(true);
    for (const v of ["", "abc", "1-2", "Ali", " a=b", "BY-TSH-000005", "\ufeffAli"]) expect(formulaLike(v)).toBe(false);
  });

  it("xavfli katak oldiga «'» qoʻshadi, boshqasini oʻzgartirmaydi", () => {
    expect(csvSafe("=HYPERLINK(1)")).toBe("'=HYPERLINK(1)");
    expect(csvSafe(" -2")).toBe("' -2");
    expect(csvSafe("oddiy")).toBe("oddiy");
    expect(csvSafe("")).toBe("");
  });
});
