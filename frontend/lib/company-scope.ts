/**
 * SA0-3 (7a-6): kompaniyaga bogʻliq brauzer xotirasi — qoralamalar, soʻnggi sahifalar, tanlangan filial, saqlangan
 * koʻrinish va hisobotlar (ichida id lar bor). Kompaniya almashganda tozalanadi: boshqa kompaniyaning qoralamasi yoki
 * filial id si yangisida hech qachon ochilmaydi. Mavzu, til, yon panel, «loginni eslab qolish» — umumiy, tegilmaydi.
 */
export const COMPANY_SCOPE_KEY = "yuzplus.company";

export const COMPANY_SCOPED_PREFIXES = [
  "yuzplus-order-backup",
  "yuzplus-order-open",
  "yuzplus-receipt-backup",
  "yuzplus-branch",
  "yuzplus-saved-reports",
  "yuzplus-orders-views",
  "yuzplus-prices-views",
  "yuzplus-kt-",
  "yuzplus.recent",
  "yuzplus.avgSales.order.",
  "yuzplus.fefoInvoice.",
  "yuzplus.home.fold.",
];

type KeyStore = Pick<Storage, "getItem" | "setItem" | "removeItem" | "key" | "length">;

/** Joriy kompaniyani belgilaydi; oldingisidan farq qilsa — kompaniyaga bogʻliq kalitlar oʻchiriladi. @returns tozalandimi */
export function syncCompanyScope(companyId: number | null | undefined, stores: KeyStore[]): boolean {
  if (companyId == null || stores.length === 0) return false;
  const [main] = stores;
  const prev = main!.getItem(COMPANY_SCOPE_KEY);
  const next = String(companyId);
  if (prev === next) return false;
  main!.setItem(COMPANY_SCOPE_KEY, next);
  // Birinchi marta (SA0 dan oldingi brauzer) — 1-kompaniya maʼlumoti joyida qoladi
  if (prev === null && next === "1") return false;
  for (const s of stores) {
    const doomed: string[] = [];
    for (let i = 0; i < s.length; i++) {
      const k = s.key(i);
      if (k && COMPANY_SCOPED_PREFIXES.some((p) => k.startsWith(p))) doomed.push(k);
    }
    doomed.forEach((k) => s.removeItem(k));
  }
  return true;
}

/** Brauzerda: localStorage + sessionStorage (yopiq rejimda xato bermaydi). */
export function syncBrowserCompanyScope(companyId: number | null | undefined): boolean {
  try {
    return syncCompanyScope(companyId, [window.localStorage, window.sessionStorage]);
  } catch {
    return false;
  }
}
