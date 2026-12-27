import { expect, test } from "@playwright/test";
import {
  apply,
  applyRaw,
  ceo,
  check,
  checkRaw,
  ean13,
  flag,
  GOODS_HEAD,
  plan,
  PRODUCT_HEAD,
  reconcile,
  setFlag,
  shift,
  today,
  xlsx,
  type Api,
  type CellValue,
  type Upload,
} from "./kochirish";

/**
 * Sinovchi xodim — 10b: koʻchirish yoʻlida topilgan xatolar (har biri alohida; biri yiqilsa qolganlari ishlayveradi).
 * Har test oʻz omborini yaratadi; 10-ssenariyga bogʻliq emas (faqat first-run kerak).
 */
const BRANCH = "Zz-10 Xatolar filiali";
const DATE = shift(today(), -1);
let flagBefore: boolean | undefined;

test.beforeAll(async () => {
  const c = await ceo();
  flagBefore = await flag(c);
  await setFlag(c, true);
  // Yiqilgan testdan keyin worker qayta ishga tushadi — filial bir marta yaratiladi
  const branches = await c.get<{ name: string }[]>("/api/branches");
  if (!branches.some((b) => b.name === BRANCH)) {
    await c.post("/api/branches", { code: "ZZX", name: BRANCH, legalName: "Zz-10 Xatolar MChJ", tin: "310109991", address: "Sinov 11" });
  }
  await c.dispose();
});

test.afterAll(async () => {
  if (flagBefore === undefined) return;
  try {
    const c = await ceo();
    try {
      await setFlag(c, flagBefore);
    } finally {
      await c.dispose();
    }
  } catch (e) {
    console.warn("ssenariy-10b afterAll: kalit tiklanmadi —", e);
  }
});

async function warehouse(a: Api, name: string): Promise<string> {
  const b = (await a.get<{ id: number; name: string }[]>("/api/branches")).find((x) => x.name === BRANCH)!;
  await a.post("/api/warehouses", { branchId: b.id, name, address: "Sinov 11" });
  return name;
}

const product = (code: CellValue, name: string, barcode: CellValue, vat: CellValue = "12"): CellValue[] => [
  code,
  name,
  "Zz-10 modda",
  "Zz-10 zavod",
  "Zz-10 toifa",
  barcode,
  "03004001001000102",
  `FRM-${name}`,
  vat,
];
type Line = { code?: CellValue; barcode?: CellValue; name?: string; batch: string; cost: string; qty: CellValue; bonus?: string };
const goods = (wh: string, l: Line): CellValue[] => [
  BRANCH,
  wh,
  l.code ?? "",
  l.barcode ?? "",
  l.name ?? "",
  "",
  l.batch,
  "",
  "30.09.2029",
  l.cost,
  l.qty,
  l.bonus ?? "",
];
const book = (name: string, products: CellValue[][], lines: CellValue[][]): Upload => ({
  name,
  bytes: xlsx([
    ...(products.length ? [{ name: "Mahsulotlar", rows: [PRODUCT_HEAD, ...products] }] : []),
    ...(lines.length ? [{ name: "Tovar", rows: [GOODS_HEAD, ...lines] }] : []),
  ]),
});
const PRODUCTS = [plan("PRODUCTS", "Mahsulotlar")];

test("Shtrix-kod Excel’da SON boʻlsa (oddiy holat) — mahsulot va qoldiq koʻchadi, «4.78E+12» boʻlib qolmaydi", async () => {
  const c = await ceo();
  const wh = await warehouse(c, "Zz-10b son shtrix-kod");
  const barcode = Number(ean13("478009110001"));
  const f = book("son.xlsx", [product("", "Zz-10b Sonli kod", barcode)], [goods(wh, { barcode, batch: "SON-1", cost: "1000", qty: 10 })]);
  const run = await check(c, [f], PRODUCTS, DATE);
  expect(
    run.opening.flatMap((o) => o.errors),
    "tekshirish xatosiz",
  ).toEqual([]);
  const r = await apply(c, run.id, [f], PRODUCTS, "DRAFT");
  expect(r.catalog[0].created, "mahsulot yaratildi").toBe(1);
  await c.dispose();
});

test("Uzilmaydigan boʻsh joyli raqam (U+00A0 — 100+ oʻzi shunday koʻrsatadi, ruscha Excel ham): tannarx va soni oʻqiladi", async () => {
  const c = await ceo();
  const wh = await warehouse(c, "Zz-10b boʻsh joy");
  const barcode = ean13("478009110009");
  const f = book(
    "bosh-joy.xlsx",
    [product("", "Zz-10b Boʻsh joy", barcode)],
    [goods(wh, { barcode, batch: "NB-1", cost: "12\u00a0500,50", qty: "1\u00a0200" })],
  );
  const run = await check(c, [f], PRODUCTS, DATE);
  expect(
    run.opening.flatMap((o) => o.errors),
    "«12 500,50» — toʻgʻri summa",
  ).toEqual([]);
  expect(run.opening[0].sections[0].amount, "1 200 × 12 500,50").toBe("15000600.00");
  await c.dispose();
});

test("SmartUp kodi (8 xonali emas): «tekshirish toza» boʻlsa, qoʻllash ham oʻtadi", async () => {
  const c = await ceo();
  const wh = await warehouse(c, "Zz-10b SmartUp kodi");
  const f = book(
    "smartup-kod.xlsx",
    [product("1045", "Zz-10b SmartUp kodli", ean13("478009110002"))],
    [goods(wh, { code: "1045", batch: "SU-1", cost: "1000", qty: 10 })],
  );
  const run = await check(c, [f], PRODUCTS, DATE);
  if (run.canApply) {
    const r = await applyRaw(c, run.id, [f], PRODUCTS, "DRAFT");
    expect(r.status, `tekshirish «tayyor» dedi, qoʻllash esa rad etdi: ${r.body.slice(0, 500)}`).toBe(200);
  } else {
    expect(run.opening.flatMap((o) => o.errors).length, "tekshirishda aniq qator xatosi").toBeGreaterThan(0);
  }
  await c.dispose();
});

test("Bitta ombor ikki faylga boʻlingan: ikkinchi fayl birinchisini jimgina oʻchirmaydi", async () => {
  const c = await ceo();
  const wh = await warehouse(c, "Zz-10b ikki fayl");
  const barcode = ean13("478009110003");
  const a = book("1-qism.xlsx", [product("", "Zz-10b Ikki fayl", barcode)], [goods(wh, { barcode, batch: "F-1", cost: "1000", qty: 10 })]);
  const b = book("2-qism.xlsx", [], [goods(wh, { barcode, batch: "F-2", cost: "2000", qty: 20 })]);
  const run = await check(c, [a, b], PRODUCTS, DATE);
  if (run.canApply) {
    const r = await applyRaw(c, run.id, [a, b], PRODUCTS, "DRAFT");
    if (r.status === 200) {
      const rec = await reconcile(c, run.id);
      expect(
        rec.rows.reduce((s, x) => s + x.programQty, 0),
        `ikkala fayldagi 10 + 20 dona saqlanadi: ${JSON.stringify(rec.rows)}`,
      ).toBe(30);
    } else {
      expect(r.status, "rad etilsa — tushunarli xato").toBeLessThan(500);
    }
  }
  await c.dispose();
});

test("Bekor qilingan BQ: solishtirish «Hammasi toʻgʻri koʻchdi» demaydi", async () => {
  const c = await ceo();
  const wh = await warehouse(c, "Zz-10b bekor");
  const barcode = ean13("478009110004");
  const f = book("bekor.xlsx", [product("", "Zz-10b Bekor", barcode)], [goods(wh, { barcode, batch: "B-1", cost: "1000", qty: 10 })]);
  const run = await check(c, [f], PRODUCTS, DATE);
  const r = await apply(c, run.id, [f], PRODUCTS, "POST");
  expect((await reconcile(c, run.id)).match, "oʻtkazilgan — mos").toBe(true);
  await c.post(`/api/opening-balances/${r.documents[0].id}/cancel`, { reason: "Ssenariy-10b" });
  const rec = await reconcile(c, run.id);
  expect(rec.match, `qoldiq 0, lekin solishtirish «mos» dedi: ${JSON.stringify(rec.rows)}`).toBe(false);
  await c.dispose();
});

test("Bonus tovarda tannarx ham yozilgan: fayl jami va dastur jami bir xil", async () => {
  const c = await ceo();
  const wh = await warehouse(c, "Zz-10b bonus");
  const barcode = ean13("478009110005");
  const f = book(
    "bonus.xlsx",
    [product("", "Zz-10b Bonus", barcode)],
    [
      goods(wh, { barcode, batch: "BN-1", cost: "1000,50", qty: 10 }),
      goods(wh, { barcode, batch: "BN-1", cost: "1000,50", qty: 2, bonus: "ha" }),
    ],
  );
  const run = await check(c, [f], PRODUCTS, DATE);
  await apply(c, run.id, [f], PRODUCTS, "DRAFT");
  const rec = await reconcile(c, run.id);
  expect(rec.match, `toʻgʻri fayl — farq boʻlmasligi kerak: ${JSON.stringify(rec.rows)}`).toBe(true);
  await c.dispose();
});

test("Qarz varagʻi: STIR yozilgan, lekin bazada yoʻq — nomi oʻxshash BOSHQA mijozga yozilmaydi", async () => {
  const c = await ceo();
  const name = "Zz-10b Bir xil nom";
  await c.post("/api/counterparties", { tin: "310103001", name, customer: true, supplier: false, kind: "PHARMACY" });
  const f: Upload = {
    name: "stir.xlsx",
    bytes: xlsx([
      {
        name: "Mijozlar qarzi",
        rows: [
          ["Filial", "STIR", "Mijoz", "Summa"],
          [BRANCH, "310103002", name, "5000000"],
        ],
      },
    ]),
  };
  const run = await check(c, [f], [], DATE);
  expect(
    run.opening.flatMap((o) => o.errors).map((e) => e.row),
    "STIR topilmadi — 2-qatorda xato",
  ).toEqual([2]);
  await c.dispose();
});

test("Shablonda faqat «Mahsulotlar» toʻldirilgan (Tovar varagʻi boʻsh) — mahsulotlar koʻchadi", async () => {
  const c = await ceo();
  const f: Upload = {
    name: "faqat-mahsulot.xlsx",
    bytes: xlsx([
      { name: "Mahsulotlar", rows: [PRODUCT_HEAD, product("", "Zz-10b Faqat katalog", ean13("478009110008"))] },
      { name: "Tovar", rows: [GOODS_HEAD] },
    ]),
  };
  const r = await checkRaw(c, [f], PRODUCTS, DATE);
  expect(r.status, `boʻsh «Tovar» varagʻi katalogni toʻsmasligi kerak: ${r.body.slice(0, 500)}`).toBe(201);
  await c.dispose();
});

test("QQS katagi Excel foizi (12%) — 12 deb oʻqiladi, 0,12 emas", async () => {
  const c = await ceo();
  const f = book("qqs.xlsx", [product("", "Zz-10b QQS", ean13("478009110006"), { pct: 12 })], []);
  const fd = new FormData();
  fd.append("file", new File([new Uint8Array(f.bytes)], f.name));
  const r = await c.multipart("/api/products/import/read", fd);
  expect(r.status, r.body.slice(0, 300)).toBe(200);
  const read = JSON.parse(r.body) as { sheets: { rows: string[][] }[] };
  expect(["12", "12%"], "QQS ustuni").toContain(read.sheets[0].rows[1][8]);
  await c.dispose();
});

test("Bitta omborda 20 001 qator (chegara ichidagi fayl): 500 emas — oʻtadi yoki tushunarli xato", async () => {
  test.setTimeout(180_000);
  const c = await ceo();
  const wh = await warehouse(c, "Zz-10b katta fayl");
  const code = "91000999";
  const lines = Array.from({ length: 20_001 }, (_, k) => goods(wh, { code, batch: `K-${k}`, cost: "1000", qty: 1 }));
  // Mahsulot bazada boʻlishi kerak (tekshiruv faqat mavjud mahsulotlar qatorlarini sanaydi)
  const seed = book("urug.xlsx", [product(code, "Zz-10b Katta fayl", ean13("478009110007"))], []);
  const s = await check(c, [seed], PRODUCTS, DATE);
  await apply(c, s.id, [seed], PRODUCTS, "DRAFT");
  const r = await checkRaw(c, [book("katta.xlsx", [], lines)], [], DATE);
  expect(r.status, r.body.slice(0, 500)).toBeLessThan(500);
  await c.dispose();
});
