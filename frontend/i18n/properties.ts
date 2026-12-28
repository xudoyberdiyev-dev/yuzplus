import { toCyrillic } from "./translit.ts";

const HEADER = "# AVTOMATIK YASALGAN — qoʻlda oʻzgartirmang. Manba: messages.properties (uz-Latn), `cd frontend && pnpm i18n:cyrl`.\n";

/**
 * Qoʻlda tuzatish (kalit → kirill qiymati). Excel fayl ustunlari sarlavhasi doim lotincha («Nomi», «Birlik») —
 * kirill xabarida ham foydalanuvchi faylda koʻradigan nom qoladi.
 */
export const OVERRIDES: Record<string, string> = {
  "product.import.nameRequired": "Номи киритилмаган. «Nomi» устунини тўлдиринг.",
  "import.badHeader": "Сарлавҳада «Nomi» ва «Birlik» устунлари топилмади. Шаблонни юклаб олиб, шу устунлар билан тўлдиринг.",
};

/** `.properties` qiymatlarini kirillga oʻgiradi; kalitlar, boʻsh qatorlar saqlanadi, izohlar tashlanadi. */
export function propertiesToCyrillic(source: string): string {
  const lines = source.split("\n").flatMap((line) => {
    if (line.trimStart().startsWith("#")) return [];
    const eq = line.indexOf("=");
    if (eq < 0) return [line];
    const override = OVERRIDES[line.slice(0, eq).trim()];
    return [line.slice(0, eq + 1) + (override ?? toCyrillic(line.slice(eq + 1)))];
  });
  return HEADER + lines.join("\n").replace(/^\n+/, "");
}
