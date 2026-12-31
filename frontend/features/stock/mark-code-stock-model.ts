/** MK1 «Qoldiq ↔ kodlar»: sahifa qachon ochiq va jami hisob (sof funksiyalar — testlanadi). */

export const MARK_CODE_STOCK_PERM = "stock.view";

/** Sahifa va menyu bandi: «Yangi imkoniyatlar» kaliti + «Markirovka» moduli + qoldiqni koʻrish ruxsati. */
export function markCodeStockShown(opts: { newFeatures: boolean; markingModule: boolean; canView: boolean }): boolean {
  return opts.newFeatures && opts.markingModule && opts.canView;
}

type Row = { stockQty: number; codesInStock: number; codesMarked: number; withoutCodes: number };

/** Sahifadagi qatorlar jami: qoldiq, omborda kod, markirovkada, kodsiz. */
export function markCodeStockTotals(rows: Row[]): Row {
  return rows.reduce(
    (a, r) => ({
      stockQty: a.stockQty + r.stockQty,
      codesInStock: a.codesInStock + r.codesInStock,
      codesMarked: a.codesMarked + r.codesMarked,
      withoutCodes: a.withoutCodes + r.withoutCodes,
    }),
    { stockQty: 0, codesInStock: 0, codesMarked: 0, withoutCodes: 0 },
  );
}

/** Kodlar qoldiqdan koʻp (masalan, tovar chiqib ketgan, kod qaytmagan) — ogohlantirish belgisi. */
export function codesExceedStock(r: Row): boolean {
  return r.codesInStock + r.codesMarked > r.stockQty;
}

/** MK2 kodlar qoldigʻi eksporti: joriy filial va qidiruv (boʻsh qiymatlar yuborilmaydi). */
export function markCodeBalanceQuery(f: { branchId: number | null; q: string }) {
  return { branchId: f.branchId ?? undefined, q: f.q.trim() || undefined };
}

/** Fayl nomi: «kodlar-qoldigi-2026-12-25.xlsx» (Toshkent sanasi). */
export function markCodeBalanceFileName(now: Date = new Date()): string {
  const day = new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Tashkent" }).format(now);
  return `kodlar-qoldigi-${day}.xlsx`;
}
