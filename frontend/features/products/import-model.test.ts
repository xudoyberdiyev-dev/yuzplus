import { describe, expect, it } from "vitest";
import {
  PRODUCT_FIELDS,
  autoMap,
  columnLetter,
  dataRows,
  mapFromProfile,
  mappingProblems,
  normHeader,
  profileFromMap,
  records,
  toCsv,
} from "./import-model";

describe("import-model", () => {
  it("sarlavhani lotin/kirill/rus farqsiz normallaydi", () => {
    expect(normHeader("Ishlab chiqaruvchi")).toBe("ishlabchiqaruvchi");
    expect(normHeader("Производитель")).toBe("proizvoditel");
    expect(normHeader("Код товара")).toBe("kodtovara");
    expect(normHeader("Цена")).toBe("cena");
  });

  it("SmartUp sarlavhalarini avtomatik moslaydi, har ustun bitta maydonga", () => {
    const h = [
      "Код товара",
      "Наименование",
      "Название по договору",
      "МНН",
      "Производитель",
      "Группа",
      "ИКПУ",
      "Farm ID",
      "Штрих-код",
      "Примечание",
    ];
    const m = autoMap(PRODUCT_FIELDS, h);
    expect(m).toMatchObject({
      code: 0,
      name: 1,
      contractName: 2,
      classifier: 3,
      maker: 4,
      cat: 5,
      ikpu: 6,
      farmId: 7,
      barcode: 8,
      note: 9,
    });
    expect(mappingProblems(PRODUCT_FIELDS, m)).toEqual({ missing: [], dup: [] });
  });

  it("V1Y-1: klassifikator ustuni boʻlsa «MNN» alohida maydonga tushadi", () => {
    const m = autoMap(PRODUCT_FIELDS, ["Nomi", "МНН", "Klassifikator nomi", "Ishlab chiqaruvchi"]);
    expect(m).toMatchObject({ name: 0, mnn: 1, classifier: 2, maker: 3 });
    // SmartUp: faqat «МНН» — avvalgidek klassifikatorga
    expect(autoMap(PRODUCT_FIELDS, ["Наименование", "МНН"])).toEqual({ name: 0, classifier: 1 });
    expect(autoMap(PRODUCT_FIELDS, ["Xalqaro nomi (MNN)", "Klassifikator"])).toMatchObject({ classifier: 1, mnn: 0 });
  });

  it("majburiy va takror ustunni aniqlaydi", () => {
    const p = mappingProblems(PRODUCT_FIELDS, { name: 0, maker: 0 });
    expect(p.missing).toEqual(["classifier", "cat", "ikpu", "farmId"]);
    expect(p.dup).toEqual(["maker"]);
  });

  it("profil sarlavha nomi boʻyicha qoʻllanadi", () => {
    const h = ["A", "Nom", "Zavod"];
    expect(mapFromProfile({ name: "Nom", maker: "Zavod", code: "Yoʻq" }, h)).toEqual({ name: 1, maker: 2 });
    expect(profileFromMap({ name: 1, maker: 2, code: -1 }, h)).toEqual({ name: "Nom", maker: "Zavod" });
  });

  it("boʻsh qatorlar tashlanadi, raqam — Excel qatori, tuzatishlar ustidan yoziladi", () => {
    const grid = [["Hisobot"], ["Nom", "Kod"], ["A", "1"], ["", ""], ["B", "2"]];
    expect(dataRows(grid, 2).map((r) => r.i)).toEqual([3, 5]);
    expect(records(grid, 2, { name: 0, code: 1 }, { 5: { code: "9" } })).toEqual([
      { row: 3, values: { name: "A", code: "1" } },
      { row: 5, values: { name: "B", code: "9" } },
    ]);
  });

  it("3-qatori boʻsh fayl: keyingi qatorlar raqami siljimaydi", () => {
    const grid = [["Nom", "Kod"], ["A", "1"], [], [" ", "\u00a0"], ["B", "2"], ["C", "3"]];
    expect(dataRows(grid, 1).map((r) => r.i)).toEqual([2, 5, 6]);
    expect(dataRows(grid, 1).find((r) => r.i === 5)?.cells).toEqual(["B", "2"]);
    expect(dataRows([["Nom"]], 1)).toEqual([]);
    expect(dataRows([], 1)).toEqual([]);
  });

  it("CSV va ustun harfi", () => {
    expect(toCsv([["a;b", 'c"d'], ["1"]])).toBe('﻿"a;b";"c""d"\r\n1');
    expect(toCsv([["=1+1", "@x;y", "-5"]])).toBe("﻿'=1+1;\"'@x;y\";'-5");
    expect(toCsv([["a\r=1", "b"]])).toBe('﻿"a\r=1";b');
    expect(toCsv([["abc,=1", "x"]])).toBe('﻿"abc,=1";x');
    expect(columnLetter(0)).toBe("A");
    expect(columnLetter(26)).toBe("AA");
  });
});
