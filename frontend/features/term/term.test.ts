import { describe, expect, it } from "vitest";
import { MESSAGES } from "@/i18n/messages";
import { applyTerm, replaceTerm, termFor } from "./term";

describe("KS3 kompaniya atamasi", () => {
  it("atama: serverdan; boʻlmasa modullardan (farmatsevtika yoqiq yoki nomaʼlum — «dori», aks holda «tovar»)", () => {
    expect(termFor(undefined)).toBe("dori");
    expect(termFor({ modules: ["mod_pharma", "mod_marking"] })).toBe("dori");
    expect(termFor({ modules: ["mod_marking"] })).toBe("tovar");
    expect(termFor({ term: "mahsulot", modules: ["mod_pharma"] })).toBe("mahsulot");
    expect(termFor({ term: "nomalum", modules: [] })).toBe("tovar");
  });

  it("uz-Latn: qoʻshimchalar va bosh harf saqlanadi; dorixona va misol nomi oʻzgarmaydi", () => {
    expect(replaceTerm("Dori topilmadi", "uz-Latn", "tovar")).toBe("Tovar topilmadi");
    expect(replaceTerm("Barcha dorilar · bitta dorini · dorining", "uz-Latn", "mahsulot")).toBe(
      "Barcha mahsulotlar · bitta mahsulotni · mahsulotning",
    );
    expect(replaceTerm("Dorixona va dorixonasi", "uz-Latn", "tovar")).toBe("Dorixona va dorixonasi");
    expect(replaceTerm("masalan, Shifo Dori", "uz-Latn", "tovar")).toBe("masalan, Shifo Dori");
    expect(replaceTerm("Doriga", "uz-Latn", "dori")).toBe("Doriga");
  });

  it("uz-Cyrl va ru", () => {
    expect(replaceTerm("Дорилар ва дорихона", "uz-Cyrl", "tovar")).toBe("Товарлар ва дорихона");
    expect(replaceTerm("Препараты: 5 препаратов, без лекарств", "ru", "tovar")).toBe("Товары: 5 товаров, без товаров");
    expect(replaceTerm("Лекарственная форма", "ru", "mahsulot")).toBe("Лекарственная форма");
    expect(replaceTerm("Препарат", "ru", "mahsulot")).toBe("Продукт");
  });

  it("butun lugʻat: tuzilma va kalitlar oʻzgarmaydi, «dori» qolmaydi (dorixona va misoldan tashqari)", () => {
    for (const [locale, word] of [
      ["uz-Latn", /(?<![\p{L}ʻʼ])(?<!Shifo )[Dd]ori(?!xona)/u],
      ["uz-Cyrl", /(?<![\p{L}ʻʼ])(?<!Шифо )[Дд]ори(?!хона)/u],
    ] as const) {
      const out = applyTerm(MESSAGES[locale], locale, "tovar");
      expect(Object.keys(out)).toEqual(Object.keys(MESSAGES[locale]));
      const values = (n: unknown): string[] => (typeof n === "string" ? [n] : Object.values(n as object).flatMap(values));
      expect(values(out).filter((v) => word.test(v))).toEqual([]);
    }
    expect(applyTerm(MESSAGES["uz-Latn"], "uz-Latn", "dori")).toBe(MESSAGES["uz-Latn"]);
  });
});
