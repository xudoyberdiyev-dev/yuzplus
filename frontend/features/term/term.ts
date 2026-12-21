import type { Locale } from "@/i18n/config";

/**
 * KS3: kompaniya atamasi — «Dori» (farmatsevtika, standart) / «Tovar» / «Mahsulot».
 * Lugʻat farmatsevtika uchun yozilgan; boshqa sohada matnlardagi «dori» soʻzi (qoʻshimchalari bilan) shu atamaga almashadi.
 * «Dorixona» (mijoz turi) va kompaniya nomlari misollari («Shifo Dori») oʻzgarmaydi.
 */
export type Term = "dori" | "tovar" | "mahsulot";

const UZ_LATN: Record<Exclude<Term, "dori">, string> = { tovar: "tovar", mahsulot: "mahsulot" };
const UZ_CYRL: Record<Exclude<Term, "dori">, string> = { tovar: "товар", mahsulot: "маҳсулот" };
const RU: Record<Exclude<Term, "dori">, string> = { tovar: "товар", mahsulot: "продукт" };

/**
 * Atama: server bergan (`/api/auth/me` → `term`, super admin oʻrnatadi yoki farmatsevtika moduli boʻyicha avtomatik);
 * eski server — modullardan (farmatsevtika moduli oʻchiq — «Tovar»); hech narsa nomaʼlum — «Dori» (oʻzgarishsiz).
 */
export function termFor(me: { term?: string; modules?: string[] } | undefined): Term {
  if (me?.term === "dori" || me?.term === "tovar" || me?.term === "mahsulot") return me.term;
  return me?.modules === undefined || me.modules.includes("mod_pharma") ? "dori" : "tovar";
}

function cased(sample: string, word: string): string {
  return sample[0] === sample[0].toUpperCase() ? word[0].toUpperCase() + word.slice(1) : word;
}

/** Bitta matnda almashtirish. */
export function replaceTerm(text: string, locale: Locale, term: Term): string {
  if (term === "dori") return text;
  if (locale === "ru") {
    // «препарат…» va «лекарств…» (koʻplik qaratqich) — erkak jinsdagi soʻz bilan, qoʻshimcha saqlanadi; «лекарственная форма» — oʻzgarmaydi
    return text
      .replace(/(?<!\p{L})([Пп])репарат/gu, (_m, p: string) => cased(p, RU[term]))
      .replace(/(?<!\p{L})([Лл])екарств(?!\p{L})/gu, (_m, p: string) => cased(p, `${RU[term]}ов`));
  }
  const stem = locale === "uz-Cyrl" ? UZ_CYRL[term] : UZ_LATN[term];
  // «Shifo Dori» — misol kompaniya nomi, oʻzgarmaydi
  const re = locale === "uz-Cyrl" ? /(?<![\p{L}ʻʼ])(?<!Шифо )([Дд])ори(?!хона)/gu : /(?<![\p{L}ʻʼ])(?<!Shifo )([Dd])ori(?!xona)/gu;
  return text.replace(re, (_m, p: string) => cased(p, stem));
}

type Tree = string | { [k: string]: Tree };

/** Butun lugʻat (ichma-ich obyekt) boʻyicha. */
export function applyTerm<T>(messages: T, locale: Locale, term: Term): T {
  if (term === "dori") return messages;
  const walk = (node: Tree): Tree =>
    typeof node === "string" ? replaceTerm(node, locale, term) : Object.fromEntries(Object.entries(node).map(([k, v]) => [k, walk(v)]));
  return walk(messages as Tree) as T;
}
