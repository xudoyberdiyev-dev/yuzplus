import { describe, expect, it } from "vitest";
import { guessSheet } from "./sheet-kind";

describe("guessSheet — KOʻCH varaq turi", () => {
  it("SmartUp qoldiq hisoboti (sarlavha 3-qatorda) — tovar qoldigʻi", () => {
    const rows = [
      ["Остатки товаров на 31.12.2026"],
      [""],
      ["Склад", "Код", "Наименование", "Серия", "Срок годности", "Себестоимость", "Количество"],
      ["Асосий", "A1", "Парацетамол", "S1", "30.09.2028", "1200", "10"],
    ];
    expect(guessSheet("Лист1", rows)).toEqual({ kind: "GOODS", header: 3, confidence: "high" });
  });

  it("ikki qatorli sarlavha — pastki qator sarlavha hisoblanadi", () => {
    const rows = [
      ["Склад", "Номенклатура", "", ""],
      ["", "", "Серия", "Остаток на конец периода"],
      ["Asosiy", "Ibuprofen", "K1", "5"],
    ];
    const g = guessSheet("ТМЦ", rows);
    expect(g.kind).toBe("GOODS");
    expect(g.header).toBe(2);
  });

  it("mahsulot katalogi (MXIK, ishlab chiqaruvchi, toifa)", () => {
    const rows = [["Kod", "Mahsulot nomi", "Ishlab chiqaruvchi", "Kategoriya", "MXIK", "Shtrix-kod"]];
    expect(guessSheet("Mahsulotlar", rows)).toMatchObject({ kind: "PRODUCTS", header: 1, confidence: "high" });
  });

  it("mijozlar va taʼminotchilar roʻyxati — varaq nomidan farqlanadi", () => {
    const header = [["ИНН", "Наименование", "Адрес", "Телефон"]];
    expect(guessSheet("Клиенты", header)).toMatchObject({ kind: "CUSTOMERS", confidence: "high" });
    expect(guessSheet("Поставщики", header)).toMatchObject({ kind: "SUPPLIERS", confidence: "high" });
    expect(guessSheet("Лист1", header)).toMatchObject({ kind: "CUSTOMERS", confidence: "low" });
  });

  it("oborot-saldo vedomosti: 62 — mijozlar qarzi, 60 — taʼminotchilar qarzi", () => {
    const osv = (acc: string) => [[`Оборотно-сальдовая ведомость по счету ${acc}`], ["Контрагент", "ИНН", "Дебет", "Кредит"]];
    expect(guessSheet("Лист1", osv("62"))).toEqual({ kind: "CUSTOMER_DEBT", header: 2, confidence: "high" });
    expect(guessSheet("Лист2", osv("60"))).toEqual({ kind: "SUPPLIER_DEBT", header: 2, confidence: "high" });
  });

  it("kassa va bank", () => {
    expect(guessSheet("Kassa", [["Filial", "Kassa", "Summa"]])).toMatchObject({ kind: "MONEY" });
  });

  it("tanilmagan varaq", () => {
    expect(guessSheet("Izoh", [["Bu fayl 2026-yil uchun"], ["Tayyorladi: buxgalteriya"]]).kind).toBe("UNKNOWN");
    expect(guessSheet("Boʻsh", []).kind).toBe("UNKNOWN");
  });
});
