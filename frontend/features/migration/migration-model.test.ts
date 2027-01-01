import { describe, expect, it } from "vitest";
import { records } from "@/features/products/import-model";
import { addMoney, checkIssues, emptySection, issueRows, mergeSection } from "./migration-model";

describe("migration-model", () => {
  it("pul satrlari tiyingacha aniq qoʻshiladi (float yoʻq)", () => {
    expect(addMoney(null, "0.10")).toBe("0.10");
    expect(addMoney("0.10", "0.20")).toBe("0.30");
    expect(addMoney("1602114300.00", "582446000.40")).toBe("2184560300.40");
    expect(addMoney("100.00", "-250.5")).toBe("-150.50");
    expect(addMoney("5.00", null)).toBe("5.00");
    expect(addMoney(null, undefined)).toBeNull();
  });

  it("bir xil boʻlim ikki fayldan birlashtiriladi", () => {
    const a = { ...emptySection("GOODS"), rows: 3, qty: 10, amount: "12.50" };
    const b = { ...emptySection("GOODS"), rows: 2, qty: 5, amount: "7.50", error: 1 };
    expect(mergeSection(a, b)).toEqual({ ...emptySection("GOODS"), rows: 5, qty: 15, amount: "20.00", error: 1 });
  });

  it("xatolar CSV qatorlari", () => {
    const rows = issueRows([{ file: "a.xlsx", sheet: "Tovar", row: null, tone: "WARN", message: "Muddati oʻtgan" }], (t) => t);
    expect(rows).toEqual([["a.xlsx", "Tovar", "", "WARN", "Muddati oʻtgan"]]);
  });

  it("tekshiruv xatosi — Excel qatori: sarlavha 2-qatorda va boʻsh qator bor, sarlavha ikki marta qoʻshilmaydi", () => {
    const grid = [["Mahsulotlar"], ["Nomi", "IKPU"], ["A", "03004001001000002"], [], ["B", "123"]];
    const sent = records(grid, 2, { name: 0, ikpu: 1 }, {});
    expect(sent.map((r) => r.row)).toEqual([3, 5]);
    // Server soʻrovdagi raqamni qaytaradi; xato «B» qatorida (Excel 5-qator)
    const checked = sent.map((r) => ({ row: r.row, messages: r.values.ikpu === "123" ? [{ tone: "ERROR" as const, key: "pIkpu" }] : [] }));
    expect(checkIssues("f.xlsx", "Tovar", checked, (m) => m.key)).toEqual([
      { file: "f.xlsx", sheet: "Tovar", row: 5, tone: "ERROR", message: "pIkpu" },
    ]);
  });
});
