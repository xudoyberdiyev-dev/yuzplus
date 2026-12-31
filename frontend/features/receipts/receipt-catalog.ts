import { parseMoneyInput, parseUzDate } from "@/features/counterparties/api";
import { receiptBatchKeys } from "@/lib/batch-key";
import { parseQuantity } from "@/lib/format";

/** Katalog qatoriga kiritilgan qiymatlar (hammasi matn, KK.OO.YYYY / «15.000,50» koʻrinishida). */
export interface CatalogInput {
  batch: string;
  produced: string;
  expiry: string;
  qty: string;
  bonus: string;
  price: string;
}

export const EMPTY_INPUT: CatalogInput = { batch: "", produced: "", expiry: "", qty: "", bonus: "", price: "" };

export interface CatalogProduct {
  productId: number;
  code: string;
  name: string;
  lastPrice?: string | null;
}

/** Kirim qoralamasiga qoʻshiladigan qator (receipt-drawer DraftLine bilan bir xil maydonlar). */
export interface CatalogPick {
  productId: number;
  productCode: string;
  productName: string;
  batchNumber: string;
  producedOn: string;
  expiryDate: string;
  zoneId: number;
  qty: string;
  bonusQty: string;
  price: string;
}

/** Katalog qatoridagi xato — `receipts.catalog.errors.<kalit>` (tarjima komponentda). */
export type CatalogError = "batch" | "expiry" | "produced" | "qty" | "bonus" | "price" | "duplicate" | "zone";

/** Bonus soni kiritilgan va noldan katta (server: `bonusQty > 0`) — takror kaliti uchun («0», «0,00» — yoʻq). */
export function hasBonusQty(s: string): boolean {
  return /[1-9]/.test(s);
}

/** BG1 B3: bir mahsulotga bir nechta partiya — kiritish kaliti: 0-partiya `"<id>"`, keyingilari `"<id>:<n>"`. */
export function slotKey(productId: number, slot: number): string {
  return slot === 0 ? String(productId) : `${productId}:${slot}`;
}

/** Mahsulotning kiritish kalitlari (partiya tartibida). */
export function productSlots(productId: number, inputs: Record<string, CatalogInput>): string[] {
  const id = String(productId);
  return Object.keys(inputs)
    .filter((k) => k === id || k.startsWith(`${id}:`))
    .sort((a, b) => Number(a.split(":")[1] ?? 0) - Number(b.split(":")[1] ?? 0));
}

/**
 * Katalogdagi toʻldirilgan qatorlarni tekshiradi: biror maydoni toʻldirilgan qator toʻliq boʻlishi shart (partiya, yaroqlilik,
 * soni). Narx boʻsh boʻlsa — shu YB dan oxirgi narx (bor boʻlsa). Bir xil mahsulot + partiya qoralamada yoki shu katalogda
 * ikki marta boʻlsa — xato. Xatolar kiritish kaliti boʻyicha (`slotKey`).
 */
export function collectPicks(
  rows: CatalogProduct[],
  inputs: Record<string, CatalogInput>,
  opts: {
    zoneId: number | null;
    pricesVisible: boolean;
    /** Qoralamadagi qatorlar kalitlari (`receiptBatchKeys`). */
    existing: Set<string>;
    scaleOf?: (productId: number) => number;
    /** Bonus balansdan kirim — qator faqat «-B» partiya yaratadi. */
    fromBonus?: boolean;
  },
): { picks: CatalogPick[]; errors: Record<string, CatalogError> } {
  const picks: CatalogPick[] = [];
  const errors: Record<string, CatalogError> = {};
  const seen = new Set(opts.existing);
  for (const r of rows) {
    for (const key of productSlots(r.productId, inputs)) {
      const v = inputs[key];
      if (!v || Object.values(v).every((x) => !x.trim())) continue;
      const fail = (m: CatalogError) => (errors[key] = m);
      // Takror — server kaliti bilan (BatchKeys: koʻzga bir xil raqamlar, bonus «-B» partiyasi)
      const dup = receiptBatchKeys(r.productId, v.batch, hasBonusQty(v.bonus), opts.fromBonus ?? false);
      const scale = opts.scaleOf?.(r.productId) ?? 0; // KS5: kasr birlik — «1,25»
      if (!v.batch.trim()) fail("batch");
      else if (!parseUzDate(v.expiry)) fail("expiry");
      else if (v.produced.trim() && !parseUzDate(v.produced)) fail("produced");
      else if ((parseQuantity(v.qty, scale) ?? 0) < 1) fail("qty");
      else if (v.bonus.trim() && parseQuantity(v.bonus, scale) === null) fail("bonus");
      else if (opts.pricesVisible && v.price.trim() && !parseMoneyInput(v.price)) fail("price");
      else if (dup.some((k) => seen.has(k))) fail("duplicate");
      else if (opts.zoneId === null) fail("zone");
      if (errors[key] || opts.zoneId === null) continue;
      dup.forEach((k) => seen.add(k));
      const price = opts.pricesVisible ? (parseMoneyInput(v.price) ?? r.lastPrice ?? "") : "";
      picks.push({
        productId: r.productId,
        productCode: r.code,
        productName: r.name,
        batchNumber: v.batch.trim(),
        producedOn: v.produced.trim(),
        expiryDate: v.expiry.trim(),
        zoneId: opts.zoneId,
        qty: v.qty.trim(),
        bonusQty: v.bonus.trim(),
        price,
      });
    }
  }
  return { picks, errors };
}
