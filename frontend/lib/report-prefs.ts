/**
 * V1Y-5 K6: hisobotlar «Sevimlilar» va saqlangan filtrlar (serverda, foydalanuvchi boʻyicha — /api/reports/prefs).
 * Filtr = hisobot URL soʻrov parametrlari; hisobot kaliti — `/reports/` dan keyingi yoʻl («sales», «director/profit-loss»).
 */

export const MAX_FILTERS_PER_REPORT = 20;
export const MAX_FILTER_NAME = 60;
/** Server bilan bir xil: parametrlar JSON koʻrinishida 4 KB gacha. */
export const MAX_FILTER_BYTES = 4096;

const KEY = /^[a-z][a-z0-9-]{0,39}(\/[a-z][a-z0-9-]{0,39})?$/;
const PARAM = /^[A-Za-z][A-Za-z0-9_.-]{0,39}$/;

export interface SavedFilterLike {
  id: number;
  reportKey: string;
  name: string;
  params: Record<string, string>;
}

/** «/reports/sales?period=week» → «sales»; hisobotdan tashqari yoki notoʻgʻri — null. */
export function reportKeyFromHref(href: string): string | null {
  const path = href.split(/[?#]/)[0] ?? "";
  if (!path.startsWith("/reports/")) return null;
  const key = path.slice("/reports/".length).replace(/\/+$/, "");
  return KEY.test(key) ? key : null;
}

/** URL soʻrov parametrlari (boʻsh qiymatlar va notoʻgʻri kalitlar tashlanadi). */
export function paramsFromHref(href: string): Record<string, string> {
  const q = href.includes("?") ? href.slice(href.indexOf("?") + 1).split("#")[0] : "";
  const out: Record<string, string> = {};
  new URLSearchParams(q).forEach((v, k) => {
    if (v !== "" && PARAM.test(k)) out[k] = v;
  });
  return out;
}

export function hrefFromFilter(f: Pick<SavedFilterLike, "reportKey" | "params">): string {
  const q = new URLSearchParams(f.params).toString();
  return `/reports/${f.reportKey}${q ? `?${q}` : ""}`;
}

export type FilterCheck = { ok: true; name: string } | { ok: false; error: "empty" | "tooLong" | "limit" | "tooLarge" };

/** Mijozdagi oldindan tekshiruv (server ham tekshiradi): nom, hisobotga 20 ta, 4 KB. Bir xil nom — yangilanadi. */
export function checkFilter(existing: SavedFilterLike[], reportKey: string, rawName: string, params: Record<string, string>): FilterCheck {
  const name = rawName.trim().replace(/\s+/g, " ");
  if (!name) return { ok: false, error: "empty" };
  if (name.length > MAX_FILTER_NAME) return { ok: false, error: "tooLong" };
  if (new TextEncoder().encode(JSON.stringify(params)).length > MAX_FILTER_BYTES) return { ok: false, error: "tooLarge" };
  const lower = name.toLocaleLowerCase("uz");
  const others = existing.filter((f) => f.reportKey === reportKey && f.name.toLocaleLowerCase("uz") !== lower);
  if (others.length >= MAX_FILTERS_PER_REPORT) return { ok: false, error: "limit" };
  return { ok: true, name };
}

/** Sevimlilar tartibida (qoʻshilgan tartib) koʻrinadigan yozuvlar. */
export function favoriteEntries<T extends { key: string }>(entries: T[], favorites: readonly string[]): T[] {
  const byKey = new Map(entries.map((e) => [e.key, e]));
  return favorites.flatMap((k) => byKey.get(k) ?? []);
}
