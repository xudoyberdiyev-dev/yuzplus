import { describe, expect, it } from "vitest";
import { addressFont, customerFont, kindOf, labelHtml, parseBoxes, printDocument, splitSum, type LabelData } from "./box-labels-model";

const split = { original: 4, sbor: 5, bag: 1 };

describe("box labels (ET)", () => {
  it("raqamlash: original → sbor → xalta", () => {
    expect([1, 4, 5, 9, 10].map((b) => kindOf(split, b))).toEqual(["ORIGINAL", "ORIGINAL", "SBOR", "SBOR", "XALTA"]);
    expect(splitSum(split)).toBe(10);
  });

  it("qutilar raqamlari: roʻyxat va oraliq; xato — null", () => {
    expect(parseBoxes("3, 7", 10)).toEqual([3, 7]);
    expect(parseBoxes("9-10 2 2", 10)).toEqual([2, 9, 10]);
    expect(parseBoxes("11", 10)).toBeNull();
    expect(parseBoxes("a", 10)).toBeNull();
    expect(parseBoxes("", 10)).toBeNull();
  });

  it("uzun nom va manzil — shrift kichrayadi, qisqartirilmaydi", () => {
    expect(customerFont("Dori-Darmon").size).toBe(12);
    expect(customerFont("x".repeat(120)).size).toBeLessThan(12);
    expect(addressFont("x".repeat(80)).size).toBe(9);
    expect(addressFont("x".repeat(200)).size).toBeLessThan(9);
  });

  it("etiketka: «JAMI/N», tur, toʻliq nom va xavfsiz matn; @page 57.5 × 60 mm", () => {
    const d: LabelData = {
      seller: "Namuna Farm MChJ",
      printed: "01.12.2026 15:48",
      contract: "1478",
      invoice: "1478",
      customer: "«Dori-Darmon» MChJ <b>",
      address: "Toshkent shahri, Mirzo Ulugʻbek tumani",
      order: "BY-TSH-001282",
      total: 10,
      box: 5,
      kind: "SBOR",
      split,
      qrSvg: null,
    };
    const html = labelHtml(d);
    expect(html).toContain("10/5");
    expect(html).toContain(">SBOR<");
    expect(html).toContain("&lt;b&gt;");
    expect(html).toContain("Original: <b>4</b> · Sbor: <b>5</b> · Xalta: <b>1</b>");
    const doc = printDocument([d, { ...d, box: 6 }], "BY");
    expect(doc).toContain("@page { size: 57.5mm 60mm; margin: 0; }");
    expect(doc.match(/class="sheet"/g)).toHaveLength(2);
  });
});
