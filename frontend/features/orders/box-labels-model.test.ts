import { describe, expect, it } from "vitest";
import {
  boxFont,
  contractFont,
  customerFont,
  kindOf,
  labelHtml,
  parseBoxes,
  printDocument,
  splitSum,
  type LabelData,
} from "./box-labels-model";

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

  it("ET2: shrift tanlash — mijoz nomi, shartnoma raqami, quti raqami", () => {
    expect(customerFont("«Dori-Darmon» MChJ, 12-son dorixona")).toEqual({ size: 20, line: 21 });
    expect(customerFont("x".repeat(60)).size).toBeLessThan(20);
    expect(customerFont("x".repeat(120)).size).toBeLessThan(customerFont("x".repeat(60)).size);
    expect(contractFont("1478")).toBe(30);
    expect(contractFont("12345678")).toBe(30);
    expect(contractFont("TSH-2026/08")).toBe(24);
    expect(contractFont("TSH-2026/0815")).toBe(19);
    expect(contractFont("14/2026-DM-00873")).toBe(19);
    expect(contractFont("x".repeat(24))).toBeLessThan(19);
    expect(boxFont("10/1")).toBe(54);
    expect(boxFont("10/10")).toBe(46);
    expect(boxFont("120/100")).toBeLessThan(46);
  });

  it("etiketka: «JAMI/N», tur, toʻliq nom va xavfsiz matn; @page 57.5 × 60 mm", () => {
    const d: LabelData = {
      seller: "Namuna Farm MChJ",
      printed: "01.12.2026 15:48",
      contract: "1478",
      customer: "«Dori-Darmon» MChJ <b>",
      order: "BY-TSH-001282",
      total: 10,
      box: 5,
      kind: "SBOR",
      split,
    };
    const html = labelHtml(d);
    expect(html).toContain("10/5");
    expect(html).toContain(">SBOR<");
    expect(html).toContain("&lt;b&gt;");
    expect(html).toContain("Original: <b>4</b> · Sbor: <b>5</b> · Xalta: <b>1</b>");
    // ET2: shartnoma — yozuv tepada, raqam alohida qatorda; QR, manzil, faktura yoʻq
    expect(html).toMatch(/SHARTNOMA №<\/div><div data-field="contract"[^>]*font-size:30px[^>]*white-space:nowrap[^>]*>1478</);
    expect(html).toMatch(/data-field="box"[^>]*font-size:54px/);
    expect(html).toMatch(/data-field="kind"[^>]*background:#000;color:#fff/);
    expect(html).not.toMatch(/<svg|Faktura|Toshkent/);
    expect(labelHtml({ ...d, contract: null })).toContain(">—<");
    const doc = printDocument([d, { ...d, box: 6 }], "BY");
    expect(doc).toContain("@page { size: 57.5mm 60mm; margin: 0; }");
    expect(doc.match(/class="sheet"/g)).toHaveLength(2);
  });
});
