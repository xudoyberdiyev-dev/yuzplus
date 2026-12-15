/**
 * V1Y-2 K4: «Muddat nazorati» — har partiya qatoridagi amallar menyusi. Yangi biznes qoidasi YOʻQ: har amal mavjud hujjat
 * oqimining «yangi hujjat» sahifasini shu partiya bilan oldindan toʻldirib ochadi (query-parametrlar); hujjatni foydalanuvchi
 * oʻzi saqlaydi / oʻtkazadi, qoldiq va pul — faqat mavjud oʻtkazish kodida. Ruxsatlar server bilan bir xil kalitlar:
 * QY — `qy.create`, narx — `prices.create` (tannarxdan past narx — mavjud Direktor tasdigʻi), ZK — `transfer.zk`,
 * HC — `hc.create` (tasdiq — mavjud HC oqimi, Q12-4).
 */

export type ExpiryActionKey = "qy" | "price" | "quarantine" | "writeOff";

/** Amal uchun kerakli qator maydonlari (`StockRow` dan). */
export interface ExpiryActionRow {
  batchId: number;
  productName: string;
  qty: number;
  reserved: number;
  daysLeft: number;
  warehouseId: number;
  zoneId: number;
  zoneType: string;
  receiptId?: number;
  receiptNumber?: string;
  supplier?: string;
}

export interface ExpiryActionPerms {
  qy: boolean;
  price: boolean;
  zk: boolean;
  hc: boolean;
}

export const EXPIRY_ACTION_PERMS = { qy: "qy.create", price: "prices.create", zk: "transfer.zk", hc: "hc.create" } as const;

/** Boʻsh (zahiradan tashqari) miqdor — hujjat qatoriga taklif qilinadigan miqdor; manfiy boʻlmaydi. */
export const freeQty = (r: Pick<ExpiryActionRow, "qty" | "reserved">) => Math.max(r.qty - r.reserved, 0);

function qs(entries: [string, string | number | undefined | null][]): string {
  const p = new URLSearchParams();
  for (const [k, v] of entries) if (v !== undefined && v !== null && v !== "") p.set(k, String(v));
  return p.toString();
}

/** Qator uchun koʻrinadigan amallar (ruxsat va partiya holatiga qarab) — tartib: QY, narx, karantin, HC. */
export function expiryActions(r: ExpiryActionRow, perms: ExpiryActionPerms): { key: ExpiryActionKey; href: string }[] {
  const free = freeQty(r);
  const qty = free > 0 ? free : undefined;
  const out: { key: ExpiryActionKey; href: string }[] = [];
  // QY faqat kirimdan kelgan partiyaga (taʼminotchi = shu kirimdagi taʼminotchi)
  if (perms.qy && r.receiptId)
    out.push({
      key: "qy",
      href: `/supplier-returns/new?${qs([
        ["receipt", r.receiptId],
        ["receiptNo", r.receiptNumber],
        ["supplierName", r.supplier],
        ["zone", r.zoneId],
        ["batch", r.batchId],
        ["qty", qty],
        ["reason", "EXPIRING"],
      ])}`,
    });
  // Muddati oʻtgan partiyani sotib boʻlmaydi — chegirma faqat hali yaroqlilarga
  if (perms.price && r.daysLeft >= 0) out.push({ key: "price", href: `/prices/set?${qs([["q", r.productName]])}` });
  if (perms.zk && r.zoneType !== "QUARANTINE")
    out.push({
      key: "quarantine",
      href: `/zone-transfers/new?${qs([
        ["wh", r.warehouseId],
        ["from", r.zoneId],
        ["toType", "QUARANTINE"],
        ["batch", r.batchId],
        ["qty", qty],
      ])}`,
    });
  if (perms.hc)
    out.push({
      key: "writeOff",
      href: `/write-offs/new?${qs([
        ["wh", r.warehouseId],
        ["zone", r.zoneId],
        ["batch", r.batchId],
        ["qty", qty],
        ["reason", r.daysLeft < 0 ? "EXPIRED" : undefined],
      ])}`,
    });
  return out;
}

const posInt = (v: string | null): number | null => {
  const n = Number(v);
  return v !== null && Number.isInteger(n) && n > 0 ? n : null;
};

/** Oldindan toʻldirilgan partiya qatori (`batch` + `qty`): ikkalasi musbat butun son boʻlsa. */
export function presetLine(p: URLSearchParams): Record<number, string> {
  const batch = posInt(p.get("batch"));
  const qty = posInt(p.get("qty"));
  return batch && qty ? { [batch]: String(qty) } : {};
}

/** QY: `?receipt=&receiptNo=&supplier=&supplierName=&zone=&batch=&qty=&reason=` (taʼminotchi id ixtiyoriy). */
export function parseQyPreset(p: URLSearchParams) {
  const receiptId = posInt(p.get("receipt"));
  if (!receiptId) return undefined;
  return {
    receiptId,
    receiptNo: p.get("receiptNo") ?? "",
    supplierId: posInt(p.get("supplier")),
    supplierName: p.get("supplierName") ?? "",
    zoneId: posInt(p.get("zone")),
    lines: presetLine(p),
    reason: p.get("reason"),
  };
}

/** ZK: `?wh=&from=&toType=&batch=&qty=`. */
export function parseZkPreset(p: URLSearchParams) {
  const warehouseId = posInt(p.get("wh"));
  if (!warehouseId) return null;
  return { warehouseId, fromId: posInt(p.get("from")), toType: p.get("toType"), lines: presetLine(p) };
}

/** HC: `?wh=&zone=&batch=&qty=&reason=`. */
export function parseHcPreset(p: URLSearchParams) {
  const warehouseId = posInt(p.get("wh"));
  if (!warehouseId) return null;
  return { warehouseId, zoneId: posInt(p.get("zone")), lines: presetLine(p), reason: p.get("reason") };
}
