import { describe, expect, it } from "vitest";
import {
  FEFO_DISCOUNT_PCT,
  expiryActions,
  freeQty,
  parseDiscountPreset,
  parseHcPreset,
  parseQyPreset,
  parseZkPreset,
  type ExpiryActionRow,
} from "./expiry-actions";

const row: ExpiryActionRow = {
  batchId: 7,
  productName: "Paracetamol 500",
  qty: 120,
  reserved: 20,
  daysLeft: 12,
  warehouseId: 3,
  zoneId: 11,
  zoneType: "MAIN",
  receiptId: 55,
  receiptNumber: "KR-TSH-000055",
  supplier: "Pharm & Co",
};
const all = { qy: true, price: true, zk: true, hc: true };
const params = (href: string) => new URLSearchParams(href.split("?")[1]);

describe("Muddat nazorati — partiya amallari (K4)", () => {
  it("barcha ruxsat bilan — toʻrt amal, tartib bilan", () => {
    expect(expiryActions(row, all).map((a) => a.key)).toEqual(["qy", "price", "quarantine", "writeOff"]);
  });

  it("har amal faqat oʻz ruxsati bilan", () => {
    expect(expiryActions(row, { qy: false, price: false, zk: false, hc: false })).toEqual([]);
    expect(expiryActions(row, { qy: false, price: false, zk: false, hc: true }).map((a) => a.key)).toEqual(["writeOff"]);
    expect(expiryActions(row, { qy: true, price: false, zk: false, hc: false }).map((a) => a.key)).toEqual(["qy"]);
  });

  it("QY — faqat kirimdan kelgan partiya; karantin — karantindagi partiyaga yoʻq; narx — muddati oʻtganga yoʻq", () => {
    expect(expiryActions({ ...row, receiptId: undefined }, all).map((a) => a.key)).not.toContain("qy");
    expect(expiryActions({ ...row, zoneType: "QUARANTINE" }, all).map((a) => a.key)).not.toContain("quarantine");
    expect(expiryActions({ ...row, daysLeft: -3 }, all).map((a) => a.key)).not.toContain("price");
  });

  it("QY havolasi → QY sahifasi preset (kirim, taʼminotchi, zona, partiya, miqdor = boʻsh qoldiq, sabab)", () => {
    const qy = expiryActions(row, all).find((a) => a.key === "qy")!;
    expect(qy.href.startsWith("/supplier-returns/new?")).toBe(true);
    expect(parseQyPreset(params(qy.href))).toEqual({
      receiptId: 55,
      receiptNo: "KR-TSH-000055",
      supplierId: null,
      supplierName: "Pharm & Co",
      zoneId: 11,
      lines: { 7: "100" },
      reason: "EXPIRING",
    });
  });

  it("ZK (karantinga) va HC havolalari", () => {
    const acts = expiryActions({ ...row, daysLeft: -1 }, all);
    const zk = acts.find((a) => a.key === "quarantine")!;
    expect(zk.href.startsWith("/zone-transfers/new?")).toBe(true);
    expect(parseZkPreset(params(zk.href))).toEqual({ warehouseId: 3, fromId: 11, toType: "QUARANTINE", lines: { 7: "100" } });
    const hc = acts.find((a) => a.key === "writeOff")!;
    expect(hc.href.startsWith("/write-offs/new?")).toBe(true);
    expect(parseHcPreset(params(hc.href))).toEqual({ warehouseId: 3, zoneId: 11, lines: { 7: "100" }, reason: "EXPIRED" });
    // hali muddati oʻtmagan — sababni foydalanuvchi tanlaydi
    expect(parseHcPreset(params(expiryActions(row, all).find((a) => a.key === "writeOff")!.href))?.reason).toBeNull();
  });

  it("narx — «Narx oʻrnatish» sahifasi mahsulot qidiruvi bilan", () => {
    const price = expiryActions(row, all).find((a) => a.key === "price")!;
    expect(price.href).toBe("/prices/set?q=Paracetamol+500");
  });

  it("hammasi band boʻlsa — miqdor oldindan kiritilmaydi; notoʻgʻri parametrlar eʼtiborsiz", () => {
    expect(freeQty({ qty: 5, reserved: 9 })).toBe(0);
    const hc = expiryActions({ ...row, reserved: 120 }, all).find((a) => a.key === "writeOff")!;
    expect(parseHcPreset(params(hc.href))?.lines).toEqual({});
    expect(parseQyPreset(new URLSearchParams("receipt=abc"))).toBeUndefined();
    expect(parseZkPreset(new URLSearchParams("wh=-1"))).toBeNull();
    expect(parseHcPreset(new URLSearchParams("wh=2&batch=1.5&qty=3"))?.lines).toEqual({});
  });
});

describe("TK-2 «Chegirmaga qoʻyish» — partiya chegirmasi", () => {
  it("kalit yoqilganda — «Kirim boʻyicha» rejimi, kirim, partiya va 15%", () => {
    const price = expiryActions(row, all, { batchDiscount: true }).find((a) => a.key === "price")!;
    const p = params(price.href);
    expect(p.get("mode")).toBe("receipt");
    expect(parseDiscountPreset(p)).toEqual({ receiptId: 55, receiptNo: "KR-TSH-000055", batchId: 7, pct: FEFO_DISCOUNT_PCT });
  });

  it("kalit oʻchiq yoki kirimsiz partiya — eski havola (mahsulot nomi bilan)", () => {
    expect(expiryActions(row, all).find((a) => a.key === "price")!.href).toBe("/prices/set?q=Paracetamol+500");
    const noReceipt = expiryActions({ ...row, receiptId: undefined }, all, { batchDiscount: true }).find((a) => a.key === "price")!;
    expect(parseDiscountPreset(params(noReceipt.href))).toBeNull();
  });

  it("notoʻgʻri parametrlar — preset yoʻq", () => {
    expect(parseDiscountPreset(new URLSearchParams("receipt=5&batch=7&discount=95"))).toBeNull();
    expect(parseDiscountPreset(new URLSearchParams("receipt=5&batch=7&discount=1.5"))).toBeNull();
    expect(parseDiscountPreset(new URLSearchParams("receipt=5&discount=10"))).toBeNull();
    expect(parseDiscountPreset(new URLSearchParams("receipt=5&batch=7&discount=10"))).toEqual({
      receiptId: 5,
      receiptNo: null,
      batchId: 7,
      pct: 10,
    });
  });
});
