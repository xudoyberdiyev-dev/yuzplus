import { readFileSync } from "node:fs";
import { join } from "node:path";
import { expect, test } from "@playwright/test";
import {
  ceo,
  cents,
  DEBT_HEAD,
  ean13,
  GOODS_HEAD,
  plain,
  problem,
  shift,
  today,
  xlsx,
  XLSX_MIME,
  type Api,
  type CellValue,
  type Raw,
  type Upload,
} from "./kochirish";

/**
 * Sinovchi xodim — 23-ssenariy: «3-yanvar: iflos Excel bilan boshlangʻich maʼlumot». Mijoz eski dasturdan chiqargan, qoʻlda
 * tuzatilgan fayllarni ketma-ket yuklaydi: mahsulotlar (import ustasi) → mijozlar (import ustasi) → tovar qoldigʻi va mijozlar
 * qarzi bitta faylda («SmartUp dan koʻchirish» — `/api/opening-import`). HAQIQIY server bilan, API orqali (UI yoʻli — 10/12/13/15).
 *
 * Fayllarda ataylab: summada nuqta/vergul/boʻsh joy, Excel soni, boʻsh va faqat boʻsh joyli qatorlar, takror mahsulot kodi, takror
 * nom, takror shtrix-kod, takror STIR, 0 va juda katta son, manfiy/kasr miqdor, notoʻgʻri sana, notoʻgʻri STIR/IKPU/QQS.
 * Kutilgan: xato qator aniq xabar bilan (Excel qatori raqami va notoʻgʻri qiymat) rad etiladi, yaxshi qatorlar kiradi (katalog
 * importida — qisman; qoldiq/qarz faylida — xato bor boʻlsa hech narsa yozilmaydi); bir faylni ikki marta yuklash ikki baravar
 * qilmaydi; qoralama toʻxtatilib, boshqa seansda tuzatilgan fayl bilan davom ettiriladi — oʻsha qoralama almashadi.
 * Oxirida SOLISHTIRISH (tiyinigacha): qoldiq = jurnal = fayl; mijoz qarzi = BQ hujjati = qarzlar hisoboti = akt sverka.
 *
 * Faqat `first-run` kerak (CEO) — CI da «boshqa» guruhida (playwright.config.ts). Nomlar «Zz-23 …», filiali alohida.
 */
test.describe.configure({ mode: "serial" });

const BRANCH = { code: "ZZI", name: "Zz-23 Iflos filiali", tin: "310239990" };
const WH = "Zz-23 ombor";
const DATE = shift(today(), -1); // qoldiq sanasi — kecha
const CODE_DUP = "87230001"; // faylda ikki mahsulotda bir xil kod
/** `YYYY-MM-DD` → Excel’dagi kabi `DD.MM.YYYY`. */
const dmy = (iso: string): string => iso.split("-").reverse().join(".");
/** Toʻlov muddatlari — bugungi Toshkent sanasidan (qattiq sana vaqt oʻtib oʻtmishda qolmasin). */
const DUE_1 = dmy(shift(today(), 30));
const DUE_2 = dmy(shift(today(), 58));

// ===== Tarjimalar (xabar kaliti → foydalanuvchi koʻradigan matn) =====
const LOCALES = ["uz-Latn", "uz-Cyrl", "ru"] as const;
type Dict = Record<string, string>;
function wizardTexts(ns: "products" | "counterparties", locale: string): Dict {
  const all = JSON.parse(readFileSync(join(__dirname, "..", "messages", locale, `${ns}.json`), "utf8")) as {
    wizard: { m: Dict };
  };
  return all.wizard.m;
}
type Msg = { tone: "ERROR" | "WARN"; key: string; params: Record<string, string> };
function render(dict: Dict, m: Msg): string {
  const t = dict[m.key];
  expect(t, `tarjima kaliti: ${m.key}`).toBeTruthy();
  return t.replace(/\{(\w+)\}/g, (_, k: string) => m.params[k] ?? `{${k}}`);
}

// ===== Mahsulotlar fayli =====
const P = [
  { name: "Zz-23 Sirop iflos 100 ml", barcode: ean13("478023000001") },
  { name: "Zz-23 Tabletka iflos №20", barcode: ean13("478023000002") },
  { name: "Zz-23 Malham iflos 30 g", barcode: ean13("478023000003") },
];
const P_HEAD = ["Kod", "Nomi", "Klassifikator", "Ishlab chiqaruvchi", "Kategoriya", "Shtrix-kod", "IKPU", "Farm ID", "QQS"];
const P_FIELDS = ["code", "name", "classifier", "maker", "cat", "barcode", "ikpu", "farmId", "vat"];
const IKPU = "03004001001000102";
const prow = (code: CellValue, name: string, barcode: CellValue, extra: Partial<Record<"ikpu" | "vat", CellValue>> = {}): CellValue[] => [
  code,
  name,
  "Zz-23 modda",
  "Zz-23 zavod",
  "Zz-23 toifa",
  barcode,
  extra.ikpu ?? IKPU,
  `FRM-${name.slice(-12)}`,
  extra.vat ?? "12",
];
/** Excel qatori (1 — sarlavha) → kutilgan natija. */
type Expect = { status: "OK|WARN" | "ERROR" | "WARN"; key?: string; params?: Record<string, string>; p?: number };
const PRODUCT_ROWS: [CellValue[], Expect][] = [
  [prow(CODE_DUP, P[0].name, P[0].barcode), { status: "OK|WARN", p: 0 }], // 2
  [[], { status: "OK|WARN" }], // 3 — boʻsh qator (maʼlumot emas)
  [prow("", P[1].name, Number(P[1].barcode)), { status: "OK|WARN", p: 1 }], // 4 — shtrix-kod Excel SONI
  [prow(` ${CODE_DUP} `, P[2].name, P[2].barcode), { status: "WARN", key: "pCodeAuto", params: { c: CODE_DUP }, p: 2 }], // 5 — takror kod
  [["   ", "", "  ", "", "", "", "", "", ""], { status: "OK|WARN" }], // 6 — faqat boʻsh joy
  [prow("", P[0].name, ean13("478023000011")), { status: "ERROR", key: "pNameDupFile", params: { r: "2" } }], // 7 — takror nom
  [prow("", "", ean13("478023000012")), { status: "ERROR", key: "pReq", params: { f: "name" } }], // 8
  [prow("", "Zz-23 QQS xato", ean13("478023000013"), { vat: "oʻn ikki" }), { status: "ERROR", key: "pVatBad", params: { t: "oʻn ikki" } }], // 9
  [prow("", "Zz-23 Shtrix takror", P[1].barcode), { status: "ERROR", key: "pBcDupFile", params: { r: "4" } }], // 10
  [prow("", "Zz-23 IKPU xato", ean13("478023000014"), { ikpu: "123" }), { status: "ERROR", key: "pIkpuBad" }], // 11
  [prow("", "Zz-23 Shtrix xato", "4780230000000"), { status: "ERROR", key: "pBcBad" }], // 12 — nazorat raqami notoʻgʻri
];
const productFile: Upload = {
  name: "zz23-mahsulotlar.xlsx",
  bytes: xlsx([{ name: "Mahsulotlar", rows: [P_HEAD, ...PRODUCT_ROWS.map(([r]) => r)] }]),
};

// ===== Mijozlar fayli =====
const C = [
  { tin: "310230001", name: "Zz-23 Dorixona 1" },
  { tin: "310230002", name: "Zz-23 Dorixona 2" },
];
const C_HEAD = ["STIR", "Nomi", "Manzil", "Telefon", "Limit"];
const C_FIELDS = ["stir", "cname", "address", "phone", "limit"];
const LIMIT = 125_000_050n; // «1 250 000,50»
const CUSTOMER_ROWS: [CellValue[], Expect][] = [
  [[C[0].tin, C[0].name, "Sinov 23", "+998 90 123 23 01", "1 250 000,50"], { status: "OK|WARN", p: 0 }], // 2
  [[], { status: "OK|WARN" }], // 3
  [["310 230 002", C[1].name, "Sinov 23", "", ""], { status: "OK|WARN", p: 1 }], // 4 — STIR boʻsh joy bilan
  [[C[1].tin, "Zz-23 Dorixona 2 (takror)", "", "", ""], { status: "ERROR", key: "cTinDupFile", params: { r: "4" } }], // 5
  [["31023", "Zz-23 STIR qisqa", "", "", ""], { status: "ERROR", key: "cTinBad", params: { t: "31023" } }], // 6
  [["310230009", "", "", "", ""], { status: "ERROR", key: "cReq", params: { f: "cname" } }], // 7
  [["310230008", "Zz-23 Limit manfiy", "", "", "-5"], { status: "ERROR", key: "cMoneyBad", params: { f: "limit", t: "-5" } }], // 8
];
const customerFile: Upload = {
  name: "zz23-mijozlar.xlsx",
  bytes: xlsx([{ name: "Mijozlar", rows: [C_HEAD, ...CUSTOMER_ROWS.map(([r]) => r)] }]),
};

// ===== Tovar qoldigʻi va qarz (bitta fayl) =====
type G = { p: number; batch: string; expiry: string; cost: bigint; qty: number };
/** Tovar: kutilgan qiymatlar va fayldagi (iflos) yozuvi. */
const GOODS: { g: G; by: "code" | "barcode"; expiry: CellValue; cost: CellValue; qty: CellValue }[] = [
  {
    g: { p: 0, batch: "Z23-1", expiry: "2029-09-30", cost: 123_456n, qty: 1_200 },
    by: "code",
    expiry: "30.09.2029",
    cost: "1 234,56",
    qty: "1 200",
  },
  {
    g: { p: 1, batch: "Z23-2", expiry: "2030-03-31", cost: 123_457n, qty: 45 },
    by: "barcode",
    expiry: { date: "2030-03-31" },
    cost: "1.234,57",
    qty: 45,
  },
  { g: { p: 2, batch: "Z23-3", expiry: "2030-03-31", cost: 250_050n, qty: 7 }, by: "code", expiry: "03.2030", cost: 2500.5, qty: "7" },
  {
    g: { p: 0, batch: "Z23-4", expiry: "2029-12-31", cost: 99_999_999n, qty: 3 },
    by: "barcode",
    expiry: "2029-12-31",
    cost: "999 999,99",
    qty: " 3 ",
  },
];
type D = { c: number; amount: bigint; cell: CellValue; due: string; ref: string };
const DEBTS: D[] = [
  { c: 0, amount: 15_000_050n, cell: "150 000,50", due: DUE_1, ref: "SU-2301" },
  { c: 0, amount: 100_001n, cell: "1.000,01", due: "", ref: "SU-2302" },
  { c: 1, amount: 4_999_999n, cell: 49_999.99, due: DUE_2, ref: "SU-2303" },
  { c: 1, amount: -30_000_025n, cell: "-300 000,25", due: "", ref: "" }, // avans
];
const codes: string[] = []; // import natijasidan (createdCode)

function goodsRow(x: (typeof GOODS)[number], patch: Record<number, CellValue> = {}): CellValue[] {
  const r: CellValue[] = [
    BRANCH.code,
    WH,
    x.by === "code" ? codes[x.g.p] : "",
    x.by === "barcode" ? Number(P[x.g.p].barcode) : "",
    "",
    "",
    x.g.batch,
    "",
    x.expiry,
    x.cost,
    x.qty,
    "yoʻq",
  ];
  for (const [k, v] of Object.entries(patch)) r[Number(k)] = v;
  return r;
}
const debtRow = (d: D, patch: Record<number, CellValue> = {}): CellValue[] => {
  const r: CellValue[] = [BRANCH.code, C[d.c].tin, C[d.c].name, d.cell, d.due, d.ref];
  for (const [k, v] of Object.entries(patch)) r[Number(k)] = v;
  return r;
};
/** Xato qatorlar (har birida bitta kamchilik) va kutilgan xabar. Ustunlar: 2 — kod, 8 — yaroqlilik, 9 — tannarx, 10 — soni. */
const BAD_GOODS: [Record<number, CellValue>, RegExp][] = [
  [{ 10: "-5" }, /Soni — butun musbat son boʻlishi kerak: «-5»/],
  [{ 10: "1,5" }, /Soni — butun musbat son boʻlishi kerak: «1,5»/],
  [{ 10: 2.5 }, /Soni — butun musbat son boʻlishi kerak: «2\.5»/],
  [{ 10: "0" }, /Soni — butun musbat son boʻlishi kerak: «0»/],
  [{ 10: "10000001" }, /Soni — butun musbat son boʻlishi kerak: «10000001»/],
  [{ 9: "12,5,0" }, /Summa notoʻgʻri: «12,5,0»/],
  [{ 9: "99999999999999999" }, /Summa notoʻgʻri: «99999999999999999»/],
  [{ 8: "31.02.2029" }, /Sana notoʻgʻri: «31\.02\.2029»/],
  [{ 2: "99999999" }, /Mahsulot topilmadi: «99999999»/],
];
const BAD_DEBTS: [Record<number, CellValue>, RegExp][] = [
  [{ 3: "0" }, /Summa kiritilmagan yoki nol/],
  [{ 3: "ming soʻm" }, /Summa notoʻgʻri: «ming soʻm»/],
  [{ 3: "99999999999999999" }, /Summa notoʻgʻri: «99999999999999999»/],
  [{ 4: "31.02.2027" }, /Sana notoʻgʻri: «31\.02\.2027»/],
  [{ 1: "310239999", 2: "" }, /Kontragent topilmadi: «310239999»/],
];
/** Faylning varaqlari: tovar va qarz; oʻrtada boʻsh va boʻsh joyli qatorlar; `bad` — xato qatorlar oxirida. */
function openingFile(name: string, goods: typeof GOODS, debts: D[], bad = false): Upload {
  const gRows: CellValue[][] = [GOODS_HEAD, goodsRow(goods[0]), [], ...goods.slice(1).map((x) => goodsRow(x)), ["  ", " "]];
  const dRows: CellValue[][] = [DEBT_HEAD("Mijoz"), debtRow(debts[0]), [], ...debts.slice(1).map((d) => debtRow(d))];
  if (bad) {
    gRows.push(...BAD_GOODS.map(([patch], k) => goodsRow({ ...GOODS[0], g: { ...GOODS[0].g, batch: `XATO-${k}` } }, patch)));
    dRows.push(...BAD_DEBTS.map(([patch]) => debtRow(DEBTS[0], patch)));
  }
  return {
    name,
    bytes: xlsx([
      { name: "Tovar", rows: gRows },
      { name: "Mijozlar qarzi", rows: dRows },
    ]),
  };
}
/** 1-kun: mijoz hali faylning bir qismini tuzatgan (oxirgi tovar va avans qatori yoʻq) — qoralama sifatida saqlaydi. */
const PART_GOODS = GOODS.slice(0, 3);
const PART_DEBTS = DEBTS.slice(0, 3);

// ===== API yordamchilari =====
type Ids = { branch: number; wh: number; products: number[]; customers: number[] };
async function ids(a: Api): Promise<Ids> {
  const branch = (await a.get<{ id: number; name: string }[]>("/api/branches")).find((b) => b.name === BRANCH.name)?.id;
  expect(branch, "ssenariy-23 filiali").toBeTruthy();
  const w = (await a.get<{ id: number; name: string }[]>(`/api/warehouses?branchId=${branch}`)).find((x) => x.name === WH);
  expect(w, `ombor «${WH}»`).toBeTruthy();
  const wh = w!.id;
  const products: number[] = [];
  for (const p of P) {
    const found = (await a.get<{ items: { id: number; name: string }[] }>(`/api/products?q=${encodeURIComponent(p.name)}`)).items;
    products.push(found.find((x) => x.name === p.name)?.id ?? 0);
  }
  const cps = (await a.get<{ items: { id: number; tin: string }[] }>("/api/counterparties?role=CUSTOMER&q=Zz-23&size=50")).items;
  return { branch: branch!, wh, products, customers: C.map((c) => cps.find((x) => x.tin === c.tin)?.id ?? 0) };
}

type ImportFile = { sheets: { name: string; rows: string[][] }[] };
function fileForm(u: Upload): FormData {
  const fd = new FormData();
  fd.append("file", new File([new Uint8Array(u.bytes)], u.name, { type: XLSX_MIME }));
  return fd;
}
async function readGrid(a: Api, url: string, u: Upload): Promise<string[][]> {
  const r = await a.multipart(url, fileForm(u));
  expect(r.status, `${url}: ${r.body.slice(0, 400)}`).toBe(200);
  return (JSON.parse(r.body) as ImportFile).sheets[0].rows;
}
/** Usta sahifasi kabi: sarlavhadan keyingi maʼlumotli qatorlar (boʻsh va faqat boʻsh joyli qator — tashlanadi); `row` — Excel qatori. */
function wizardRows(grid: string[][], fields: string[]) {
  return grid
    .map((cells, k) => ({ row: k + 1, cells }))
    .slice(1)
    .filter(({ cells }) => cells.some((c) => String(c ?? "").trim() !== ""))
    .map(({ row, cells }) => ({ row, values: Object.fromEntries(fields.map((f, i) => [f, String(cells[i] ?? "")])) }));
}
type RowCheck = { row: number; status: "OK" | "WARN" | "ERROR"; messages: Msg[] };
type ProductCheck = {
  applied: boolean;
  ok: number;
  warn: number;
  error: number;
  created: number;
  rows: (RowCheck & { createdCode: string | null })[];
};
type CustomerCheck = { applied: boolean; created: number; updated: number; rows: (RowCheck & { createdId: number | null })[] };

function expectRows(rows: RowCheck[], plan: [CellValue[], Expect][], ns: "products" | "counterparties", what: string) {
  const dicts = LOCALES.map((l) => wizardTexts(ns, l));
  const byRow = new Map(rows.map((r) => [r.row, r]));
  for (const [k, [cells, e]] of plan.entries()) {
    const row = k + 2;
    const blank = cells.every((c) => String(c).trim() === "");
    if (blank) {
      expect(byRow.has(row), `${what}: ${row}-qator boʻsh — tekshiruvga yuborilmaydi`).toBe(false);
      continue;
    }
    const got = byRow.get(row);
    expect(got, `${what}: ${row}-qator natijasi`).toBeTruthy();
    const shown = got!.messages.map((m) => `${m.tone} ${render(dicts[0], m)}`).join(" | ");
    if (e.status === "OK|WARN") {
      expect(got!.status, `${what}: ${row}-qator yaxshi — ${shown}`).not.toBe("ERROR");
    } else {
      expect(got!.status, `${what}: ${row}-qator — ${shown}`).toBe(e.status);
    }
    if (e.key) {
      const m = got!.messages.find((x) => x.key === e.key);
      expect(m, `${what}: ${row}-qator «${e.key}» — ${shown}`).toBeTruthy();
      expect(m!.params, `${what}: ${row}-qator «${e.key}» oʻrinbosarlari`).toMatchObject(e.params ?? {});
      // Aniq xabar: uch tilda matn bor va oʻrinbosarlar toʻldirilgan
      for (const d of dicts) expect(render(d, m!), `${what}: ${row}-qator matni`).not.toMatch(/\{\w+\}/);
    }
  }
  const planned = new Set(plan.map((_, k) => k + 2));
  expect(
    rows.filter((r) => !planned.has(r.row)).map((r) => r.row),
    `${what}: fayldan tashqari qator yoʻq`,
  ).toEqual([]);
}

type Issue = { sheet: string; row: number | null; message: string };
type Preview = {
  sections: { section: string; rows: number; qty: number; amount: string | null }[];
  groups: { section: string; existing: string }[];
  errors: Issue[];
  warnings: Issue[];
  canApply: boolean;
};
type FileResult = { documents: { section: string; id: number; number: string; rows: number; posted: boolean }[]; posted: boolean };
const previewRaw = (a: Api, u: Upload) => a.multipart(`/api/opening-import/preview?cutoffDate=${DATE}`, fileForm(u));
async function preview(a: Api, u: Upload): Promise<Preview> {
  const r = await previewRaw(a, u);
  expect(r.status, r.body.slice(0, 600)).toBe(200);
  return JSON.parse(r.body) as Preview;
}
const applyRaw = (a: Api, u: Upload) => a.multipart(`/api/opening-import/apply?cutoffDate=${DATE}&post=false`, fileForm(u));
async function applyFile(a: Api, u: Upload): Promise<FileResult> {
  const r = await applyRaw(a, u);
  expect(r.status, r.body.slice(0, 600)).toBe(200);
  return JSON.parse(r.body) as FileResult;
}

type DocLine = { productId: number; batchNumber: string; expiryDate: string; cost: string | null; qty: number };
type GoodsDoc = { id: number; status: string; totalQty: number; totalCost: string | null; lines: DocLine[] };
const goodsDocs = async (a: Api, i: Ids) =>
  (await a.get<{ items: { id: number; status: string }[] }>(`/api/opening-balances?branchId=${i.branch}&size=50`)).items;
type Fin = { id: number; number: string; kind: string; status: string; total: string };
const finDocs = async (a: Api, i: Ids) =>
  (await a.get<Fin[]>(`/api/opening-finance?branchId=${i.branch}`)).filter((d) => d.kind === "CUSTOMER_DEBT");

const show = (product: number, batch: string, expiry: string, cost: bigint, qty: number) =>
  `${product}|${batch}|${expiry}|${plain(cost)}|${qty}`;
const expected = (i: Ids, goods: typeof GOODS) => goods.map(({ g }) => show(i.products[g.p], g.batch, g.expiry, g.cost, g.qty)).sort();
const sumQty = (goods: typeof GOODS) => goods.reduce((s, x) => s + x.g.qty, 0);
const sumCost = (goods: typeof GOODS) => goods.reduce((s, x) => s + x.g.cost * BigInt(x.g.qty), 0n);
const sumDebt = (debts: D[]) => debts.reduce((s, d) => s + d.amount, 0n);
const debtOf = (c: number) => sumDebt(DEBTS.filter((d) => d.c === c));

async function expectGoodsDoc(a: Api, i: Ids, id: number, goods: typeof GOODS, what: string) {
  const d = await a.get<GoodsDoc>(`/api/opening-balances/${id}`);
  expect(
    d.lines.map((l) => show(l.productId, l.batchNumber, l.expiryDate, cents(l.cost), l.qty)).sort(),
    `${what}: qatorlar = fayl`,
  ).toEqual(expected(i, goods));
  expect([d.totalQty, cents(d.totalCost)], `${what}: jami dona va tannarx`).toEqual([sumQty(goods), sumCost(goods)]);
  return d;
}

type StockRow = { productId: number; batchNumber: string; qty: number; cost: string | null; expiryDate: string };
async function stock(a: Api, i: Ids): Promise<StockRow[]> {
  const r = await a.get<{ items: StockRow[] }>(`/api/stock?branchId=${i.branch}&warehouseId=${i.wh}&page=0&size=200`);
  return r.items.filter((x) => x.qty > 0);
}
type DebtReport = { rows: { counterpartyId: number; tin: string; buckets: { debt: string; advance: string } }[] };
const debts = (a: Api, i: Ids) => a.get<DebtReport>(`/api/debts/customers?branchId=${i.branch}`);
const net = (r: DebtReport["rows"][number]) => cents(r.buckets.debt) - cents(r.buckets.advance);
const statuses = (x: Raw, y: Raw) => [x.status, y.status].sort();

async function expectNothingOpened(a: Api, i: Ids, what: string) {
  expect(await goodsDocs(a, i), `${what}: tovar BQ hujjati yoʻq`).toHaveLength(0);
  expect(await finDocs(a, i), `${what}: qarz BQ hujjati yoʻq`).toHaveLength(0);
  expect(await stock(a, i), `${what}: qoldiq yoʻq`).toHaveLength(0);
  expect((await debts(a, i)).rows, `${what}: qarz yoʻq`).toHaveLength(0);
}

const st: { goods?: number; debt?: number } = {};

// ===== Testlar =====

test("Tayyorlov (CEO, API): yangi filial va ombor; Zz-23 mahsulot va mijozlari hali yoʻq", async () => {
  const c = await ceo();
  const b = await c.post<{ id: number }>("/api/branches", {
    code: BRANCH.code,
    name: BRANCH.name,
    legalName: "Zz-23 Iflos MChJ",
    tin: BRANCH.tin,
    address: "Sinov koʻchasi 23",
  });
  await c.post("/api/warehouses", { branchId: b.id, name: WH, address: "Sinov koʻchasi 23" });
  const i = await ids(c);
  expect(i.products, "mahsulotlar hali yoʻq").toEqual([0, 0, 0]);
  expect(i.customers, "mijozlar hali yoʻq").toEqual([0, 0]);
  await expectNothingOpened(c, i, "yangi filial");
  await c.dispose();
});

test("Mahsulotlar (import ustasi): iflos fayl — xato qatorlar aniq xabar bilan rad, 3 ta yaxshi qator kiradi; takror yuklash — yangi karta yoʻq", async () => {
  test.setTimeout(150_000);
  const c = await ceo();
  const grid = await readGrid(c, "/api/products/import/read", productFile);
  // Shtrix-kod Excel SONI boʻlsa ham — «4.78E+12» emas, aynan raqamlar
  expect(String(grid[3]?.[5] ?? "").replace(/\.0+$/, ""), "4-qator shtrix-kodi (Excel soni)").toBe(P[1].barcode);
  const rows = wizardRows(grid, P_FIELDS);
  expect(
    rows.map((r) => r.row),
    "boʻsh va boʻsh joyli qatorlar tashlandi",
  ).toEqual([2, 4, 5, 7, 8, 9, 10, 11, 12]);

  // 1) Tekshirish — hech narsa yozilmaydi
  const dry = await c.post<ProductCheck>("/api/products/import/check?apply=false", { rows });
  expect(dry.applied).toBe(false);
  expectRows(dry.rows, PRODUCT_ROWS, "products", "tekshirish");
  expect(dry.error, "xato qatorlar soni").toBe(6);
  expect((await ids(c)).products, "tekshirish — karta yaratilmadi").toEqual([0, 0, 0]);

  // 2) Yaratish — yaxshi qatorlar kiradi, xatolilari oʻtkazib yuboriladi
  const done = await c.post<ProductCheck>("/api/products/import/check?apply=true", { rows });
  expect(done.applied).toBe(true);
  expectRows(done.rows, PRODUCT_ROWS, "products", "yaratish");
  expect(done.created, "faqat 3 ta yaxshi qator").toBe(3);
  for (const [k, [cells, e]] of PRODUCT_ROWS.entries()) {
    const r = done.rows.find((x) => x.row === k + 2);
    if (cells.every((x) => String(x).trim() === "")) {
      expect(r, `${k + 2}-qator boʻsh — javobda yoʻq`).toBeUndefined();
      continue;
    }
    expect(r, `${k + 2}-qator javobda bor`).toBeTruthy();
    if (e.p === undefined) {
      expect(r!.createdCode, `${k + 2}-qator — yaratilmagan`).toBeNull();
      continue;
    }
    expect(r?.createdCode, `${k + 2}-qator — yaratilgan kod`).toMatch(/^\d{8}$/);
    codes[e.p] = r!.createdCode!;
  }
  expect(new Set(codes).size, "takror kodli qator boshqa (avtomatik) kod oldi").toBe(3);
  const i = await ids(c);
  expect(
    i.products.every((id) => id > 0),
    "3 ta karta katalogda",
  ).toBe(true);
  for (const [k, id] of i.products.entries()) {
    const p = await c.get<{ code: string; name: string; barcodes: (string | { barcode: string })[] }>(`/api/products/${id}`);
    const bcs = p.barcodes.map((x) => (typeof x === "string" ? x : x.barcode));
    expect([p.code, p.name, bcs], `${P[k].name}: kod, nom, shtrix-kod`).toEqual([codes[k], P[k].name, [P[k].barcode]]);
  }
  for (const bad of ["Zz-23 QQS xato", "Zz-23 Shtrix takror", "Zz-23 IKPU xato", "Zz-23 Shtrix xato"]) {
    const found = (await c.get<{ items: { name: string }[] }>(`/api/products?q=${encodeURIComponent(bad)}`)).items;
    expect(
      found.filter((x) => x.name === bad),
      `«${bad}» — xato qator yaratilmadi`,
    ).toHaveLength(0);
  }

  // 3) Shu faylni yana yuklash — ikki baravar emas: yaxshi qatorlar endi «katalogda bor» / «shtrix-kod boshqa mahsulotda»
  const again = await c.post<ProductCheck>("/api/products/import/check?apply=true", {
    rows: wizardRows(await readGrid(c, "/api/products/import/read", productFile), P_FIELDS),
  });
  expect(again.created, "takror yuklash — yangi karta yoʻq").toBe(0);
  for (const row of [2, 4, 5]) {
    const r = again.rows.find((x) => x.row === row)!;
    expect(r.status, `takror: ${row}-qator`).toBe("ERROR");
    expect(
      r.messages.map((m) => m.key),
      `takror: ${row}-qator sababi`,
    ).toEqual(expect.arrayContaining([expect.stringMatching(/^(pNameDup|pBcDup)$/)]));
  }
  for (const p of P) {
    const found = (await c.get<{ items: { name: string }[] }>(`/api/products?q=${encodeURIComponent(p.name)}`)).items;
    expect(
      found.filter((x) => x.name === p.name),
      `${p.name}: bitta karta`,
    ).toHaveLength(1);
  }
  await c.dispose();
});

test("Mijozlar (import ustasi): takror/qisqa STIR, nomsiz, manfiy limit — rad; 2 ta yaxshi qator kiradi, limit tiyinigacha; takror — yangi karta yoʻq", async () => {
  test.setTimeout(120_000);
  const c = await ceo();
  const i0 = await ids(c);
  const rows = wizardRows(await readGrid(c, "/api/counterparties/import/read", customerFile), C_FIELDS);
  expect(rows.map((r) => r.row)).toEqual([2, 4, 5, 6, 7, 8]);
  const body = { role: "CUSTOMER", branchId: i0.branch, rows };

  const dry = await c.post<CustomerCheck>("/api/counterparties/import/check?apply=false", body);
  expectRows(dry.rows, CUSTOMER_ROWS, "counterparties", "tekshirish");
  expect((await ids(c)).customers, "tekshirish — karta yaratilmadi").toEqual([0, 0]);

  const done = await c.post<CustomerCheck>("/api/counterparties/import/check?apply=true", body);
  expectRows(done.rows, CUSTOMER_ROWS, "counterparties", "yaratish");
  expect(done.created, "faqat 2 ta yaxshi qator").toBe(2);
  const i = await ids(c);
  expect(
    i.customers.every((id) => id > 0),
    "2 ta mijoz",
  ).toBe(true);
  const c1 = await c.get<{ tin: string; name: string; terms: { branchId: number; creditLimit: string | null }[] }>(
    `/api/counterparties/${i.customers[0]}`,
  );
  expect([c1.tin, c1.name], "1-mijoz").toEqual([C[0].tin, C[0].name]);
  expect(cents(c1.terms.find((t) => t.branchId === i.branch)?.creditLimit), "limit «1 250 000,50» — tiyinigacha").toBe(LIMIT);
  const c2 = await c.get<{ tin: string }>(`/api/counterparties/${i.customers[1]}`);
  expect(c2.tin, "STIR boʻsh joysiz saqlandi").toBe(C[1].tin);
  for (const tin of ["310230008", "310230009"]) {
    const found = (await c.get<{ items: { tin: string }[] }>(`/api/counterparties?role=CUSTOMER&q=${tin}&size=10`)).items;
    expect(
      found.filter((x) => x.tin === tin),
      `${tin} — xato qator yaratilmadi`,
    ).toHaveLength(0);
  }

  const again = await c.post<CustomerCheck>("/api/counterparties/import/check?apply=true", body);
  expect([again.created, again.updated], "takror yuklash — yangi karta ham, oʻzgarish ham yoʻq").toEqual([0, 0]);
  for (const row of [2, 4]) {
    const r = again.rows.find((x) => x.row === row)!;
    expect([r.status, r.messages.map((m) => m.key)], `takror: ${row}-qator`).toEqual(["ERROR", expect.arrayContaining(["cTinTaken"])]);
  }
  const all = (await c.get<{ items: { tin: string }[] }>("/api/counterparties?role=CUSTOMER&q=Zz-23&size=50")).items;
  expect(all.map((x) => x.tin).sort(), "Zz-23 mijozlari — ikkita").toEqual(C.map((x) => x.tin).sort());
  await c.dispose();
});

/** Bitta mijozli fayl (limit — `cell`) → tekshirish (xato emas) → yaratish → filial shartidagi limit tiyinigacha `LIMIT`. */
async function importOneLimit(tin: string, name: string, cell: string) {
  const c = await ceo();
  const i0 = await ids(c);
  const file: Upload = {
    name: `zz23-mijoz-${tin}.xlsx`,
    bytes: xlsx([{ name: "Mijozlar", rows: [C_HEAD, [tin, name, "Sinov 23", "", cell]] }]),
  };
  const rows = wizardRows(await readGrid(c, "/api/counterparties/import/read", file), C_FIELDS);
  expect(rows.map((r) => r.row)).toEqual([2]);
  const body = { role: "CUSTOMER", branchId: i0.branch, rows };
  const dry = await c.post<CustomerCheck>("/api/counterparties/import/check?apply=false", body);
  const r = dry.rows.find((x) => x.row === 2);
  expect(r, "2-qator javobda bor").toBeTruthy();
  expect(r!.status, `limit «${cell}» — xato emas: ${r!.messages.map((m) => m.key).join(", ")}`).not.toBe("ERROR");
  const done = await c.post<CustomerCheck>("/api/counterparties/import/check?apply=true", body);
  expect(done.created, "1 ta mijoz").toBe(1);
  const id = done.rows.find((x) => x.row === 2)?.createdId;
  expect(id, "yaratilgan mijoz").toBeTruthy();
  const cp = await c.get<{ tin: string; terms: { branchId: number; creditLimit: string | null }[] }>(`/api/counterparties/${id}`);
  expect(cp.tin, "STIR").toBe(tin);
  expect(cents(cp.terms.find((t) => t.branchId === i0.branch)?.creditLimit), `limit «${cell}» — tiyinigacha`).toBe(LIMIT);
  await c.dispose();
}

/**
 * Excel/LibreOffice minglarni uzilmaydigan boʻsh joy (U+00A0) bilan yozadi — ekranda oddiy boʻsh joyli «1 250 000,50» bilan bir xil.
 * Server (CounterpartyImport) U+00A0 ni ham olib tashlaydi — limit tiyinigacha saqlanishi kerak. Nom «Zq-23 …» — «Zz-23» roʻyxatini
 * (ikkita mijoz) buzmaydi.
 */
test("Mijozlar (import ustasi): limit «1 250 000,50» uzilmaydigan boʻsh joy (U+00A0) bilan — qabul qilinadi, tiyinigacha", async () => {
  await importOneLimit("310230023", "Zq-23 Dorixona NBSP", "1\u00a0250\u00a0000,50");
});

/** Nuqtali minglar «1.250.000,50» (vergul — kasr; ish/a-import-qator): limit tiyinigacha 1 250 000,50. */
test("Mijozlar (import ustasi): limit «1.250.000,50» nuqtali minglar bilan — qabul qilinadi, tiyinigacha", async () => {
  await importOneLimit("310230024", "Zq-23 Dorixona nuqtali", "1.250.000,50");
});

/**
 * Bir faylda turli yozuvdagi limitlar: «1,250» — minglar (= 1 250, nuqtali minglar qoidasi bilan zid emas), «1,25» — kasr,
 * «1 250 000.50» — nuqta kasr, «1,250.50» — vergul minglar + nuqta kasr, chegara 9 999 999 999 999 999,99 — qabul;
 * 10^16 («10 000 000 000 000 000») va juda katta son — rad, karta yaratilmaydi. `want` — tiyinda (null — rad).
 */
const LIMITS: { tin: string; name: string; cell: string; want: bigint | null }[] = [
  { tin: "310230031", name: "Zq-23 Limit vergul minglar", cell: "1,250", want: 125_000n },
  { tin: "310230032", name: "Zq-23 Limit vergul kasr", cell: "1,25", want: 125n },
  { tin: "310230033", name: "Zq-23 Limit nuqta kasr", cell: "1 250 000.50", want: LIMIT },
  { tin: "310230034", name: "Zq-23 Limit aralash", cell: "1,250.50", want: 125_050n },
  {
    tin: "310230035",
    name: "Zq-23 Limit chegara",
    cell: "9\u00a0999\u00a0999\u00a0999\u00a0999\u00a0999,99",
    want: 999_999_999_999_999_999n,
  },
  { tin: "310230036", name: "Zq-23 Limit 10^16", cell: "10 000 000 000 000 000", want: null },
  { tin: "310230037", name: "Zq-23 Limit ulkan", cell: "99999999999999999999", want: null },
];
test("Mijozlar (import ustasi): limit yozuvlari — «1,250» = 1 250, «1,25» = 1,25, chegara qabul, 10^16 va ulkan — rad; tiyinigacha", async () => {
  test.setTimeout(120_000);
  const c = await ceo();
  const i0 = await ids(c);
  const file: Upload = {
    name: "zz23-mijoz-limitlar.xlsx",
    bytes: xlsx([{ name: "Mijozlar", rows: [C_HEAD, ...LIMITS.map((l) => [l.tin, l.name, "Sinov 23", "", l.cell])] }]),
  };
  const rows = wizardRows(await readGrid(c, "/api/counterparties/import/read", file), C_FIELDS);
  expect(rows.map((r) => r.row)).toEqual(LIMITS.map((_, k) => k + 2));
  const body = { role: "CUSTOMER", branchId: i0.branch, rows };
  const check = (res: CustomerCheck, what: string) => {
    for (const [k, l] of LIMITS.entries()) {
      const r = res.rows.find((x) => x.row === k + 2);
      expect(r, `${what}: ${k + 2}-qator`).toBeTruthy();
      const keys = r!.messages.map((m) => m.key);
      if (l.want === null) {
        expect([r!.status, keys], `${what}: limit «${l.cell}» — rad`).toEqual(["ERROR", expect.arrayContaining(["cMoneyBad"])]);
      } else {
        expect(r!.status, `${what}: limit «${l.cell}» — xato emas: ${keys.join(", ")}`).not.toBe("ERROR");
      }
    }
  };
  check(await c.post<CustomerCheck>("/api/counterparties/import/check?apply=false", body), "tekshirish");
  const done = await c.post<CustomerCheck>("/api/counterparties/import/check?apply=true", body);
  check(done, "yaratish");
  expect(done.created, "faqat qabul qilingan limitlar").toBe(LIMITS.filter((l) => l.want !== null).length);
  for (const [k, l] of LIMITS.entries()) {
    const id = done.rows.find((x) => x.row === k + 2)?.createdId ?? null;
    if (l.want === null) {
      expect(id, `limit «${l.cell}» — karta yaratilmadi`).toBeNull();
      const found = (await c.get<{ items: { tin: string }[] }>(`/api/counterparties?role=CUSTOMER&q=${l.tin}&size=10`)).items;
      expect(
        found.filter((x) => x.tin === l.tin),
        `${l.tin} — rad etilgan qator bazada yoʻq`,
      ).toHaveLength(0);
      continue;
    }
    expect(id, `limit «${l.cell}» — yaratilgan mijoz`).toBeTruthy();
    const cp = await c.get<{ tin: string; terms: { branchId: number; creditLimit: string | null }[] }>(`/api/counterparties/${id}`);
    expect(cents(cp.terms.find((t) => t.branchId === i0.branch)?.creditLimit), `limit «${l.cell}» — tiyinigacha`).toBe(l.want);
  }
  await c.dispose();
});

test("Qoldiq va qarz fayli — iflos: har xato oʻz qatorida (qiymati bilan), boʻsh qatorlar xato emas; yaratish rad — hech narsa yozilmaydi", async () => {
  test.setTimeout(120_000);
  const c = await ceo();
  const i = await ids(c);
  expect(codes.length, "mahsulot kodlari (oldingi test)").toBe(3);
  const dirty = openingFile("zz23-qoldiq.xlsx", GOODS, DEBTS, true);
  const pv = await preview(c, dirty);
  expect(pv.canApply, "xato bor — yaratib boʻlmaydi").toBe(false);
  // Tovar: 1 — sarlavha, 2 — yaxshi, 3 — boʻsh, 4..6 — yaxshi, 7 — boʻsh joyli, 8.. — xato
  const goodsErrAt = BAD_GOODS.map((_, k) => 8 + k);
  // Qarz: 1 — sarlavha, 2 — yaxshi, 3 — boʻsh, 4..6 — yaxshi, 7.. — xato
  const debtErrAt = BAD_DEBTS.map((_, k) => 7 + k);
  const at = (sheet: string, row: number) =>
    pv.errors
      .filter((e) => e.sheet === sheet && e.row === row)
      .map((e) => e.message)
      .join(" | ");
  for (const [k, [, re]] of BAD_GOODS.entries()) expect(at("Tovar", goodsErrAt[k]), `Tovar ${goodsErrAt[k]}-qator`).toMatch(re);
  for (const [k, [, re]] of BAD_DEBTS.entries()) expect(at("Mijozlar qarzi", debtErrAt[k]), `Qarz ${debtErrAt[k]}-qator`).toMatch(re);
  const want = new Set([...goodsErrAt.map((r) => `Tovar:${r}`), ...debtErrAt.map((r) => `Mijozlar qarzi:${r}`)]);
  expect(
    pv.errors.filter((e) => !want.has(`${e.sheet}:${e.row}`)).map((e) => `${e.sheet}:${e.row} ${e.message}`),
    "kutilmagan xatolar (yaxshi, boʻsh va boʻsh joyli qatorlar)",
  ).toEqual([]);

  const refused = await applyRaw(c, dirty);
  expect([refused.status, problem(refused).code], refused.body.slice(0, 300)).toEqual([400, "openingImport.hasErrors"]);
  expect(problem(refused).detail ?? "", "xabarda xatolar soni va birinchisi").toMatch(
    new RegExp(`Faylda ${BAD_GOODS.length + BAD_DEBTS.length} ta xato bor, birinchisi — `),
  );
  await expectNothingOpened(c, i, "xato fayl");
  await c.dispose();
});

/**
 * Excel/LibreOffice eksporti: minglar U+00A0 yoki U+202F (tor uzilmaydigan boʻsh joy), manfiy — «−» (U+2212). Ekranda oddiy fayl
 * bilan bir xil — jamilari ham tiyinigacha bir xil boʻlishi kerak. Faqat koʻrib chiqish (ikki marta) — hech narsa yozilmaydi.
 */
test("Qoldiq va qarz fayli — U+00A0/U+202F minglar va «−» bilan: xato yoʻq, jamilar = oddiy fayl, tiyinigacha; ikki marta koʻrish — oʻzgarmaydi", async () => {
  test.setTimeout(120_000);
  const c = await ceo();
  const i = await ids(c);
  const nb = (v: CellValue, sp: string): CellValue => (typeof v === "string" ? v.replace(/ /g, sp).replace(/^-/, "\u2212") : v);
  const goods = GOODS.map((x, k) => ({ ...x, cost: nb(x.cost, k % 2 ? "\u202f" : "\u00a0"), qty: nb(x.qty, k % 2 ? "\u00a0" : "\u202f") }));
  const dbs = DEBTS.map((d, k) => ({ ...d, cell: nb(d.cell, k % 2 ? "\u202f" : "\u00a0") }));
  const file = openingFile("zz23-qoldiq-nbsp.xlsx", goods, dbs);
  for (const n of [1, 2]) {
    const pv = await preview(c, file);
    expect([pv.canApply, pv.errors.map((e) => `${e.sheet}:${e.row} ${e.message}`)], `${n}-koʻrish: xato yoʻq`).toEqual([true, []]);
    const g = pv.sections.find((s) => s.section === "GOODS")!;
    const d = pv.sections.find((s) => s.section === "CUSTOMER_DEBT")!;
    expect([g.rows, g.qty, cents(g.amount)], `${n}-koʻrish: tovar jami = oddiy fayl`).toEqual([
      GOODS.length,
      sumQty(GOODS),
      sumCost(GOODS),
    ]);
    expect([d.rows, cents(d.amount)], `${n}-koʻrish: qarz jami = oddiy fayl (avans «−» bilan)`).toEqual([DEBTS.length, sumDebt(DEBTS)]);
  }
  await expectNothingOpened(c, i, "koʻrib chiqish");
  await c.dispose();
});

test("Qoralama: 1-kun — faylning bir qismi (qoralama, qoldiq va qarz hali 0); ikki marta yuklash — oʻsha qoralama, ikki baravar emas", async () => {
  test.setTimeout(120_000);
  const c = await ceo();
  const i = await ids(c);
  const part = openingFile("zz23-qoldiq.xlsx", PART_GOODS, PART_DEBTS);
  const pv = await preview(c, part);
  expect(pv.canApply, JSON.stringify(pv.errors).slice(0, 600)).toBe(true);
  const goodsSec = pv.sections.find((s) => s.section === "GOODS")!;
  const debtSec = pv.sections.find((s) => s.section === "CUSTOMER_DEBT")!;
  expect([goodsSec.rows, goodsSec.qty, cents(goodsSec.amount)], "tovar: fayl jami (iflos yozuv — aniq son)").toEqual([
    PART_GOODS.length,
    sumQty(PART_GOODS),
    sumCost(PART_GOODS),
  ]);
  expect([debtSec.rows, cents(debtSec.amount)], "qarz: fayl jami").toEqual([PART_DEBTS.length, sumDebt(PART_DEBTS)]);

  const a1 = await applyFile(c, part);
  const g1 = a1.documents.find((d) => d.section === "GOODS")!;
  const d1 = a1.documents.find((d) => d.section === "CUSTOMER_DEBT")!;
  expect([a1.posted, g1.posted, d1.posted], "qoralama").toEqual([false, false, false]);
  // Xuddi shu fayl yana (mijoz «saqlandimi?» deb yana bosdi)
  expect((await preview(c, part)).groups.map((g) => `${g.section} ${g.existing}`).sort()).toEqual(["CUSTOMER_DEBT DRAFT", "GOODS DRAFT"]);
  const a2 = await applyFile(c, part);
  expect(a2.documents.map((d) => `${d.section} ${d.id}`).sort(), "oʻsha qoralamalar").toEqual([`CUSTOMER_DEBT ${d1.id}`, `GOODS ${g1.id}`]);
  await expectGoodsDoc(c, i, g1.id, PART_GOODS, "qoralama (2 marta yuklangan)");
  expect((await goodsDocs(c, i)).map((d) => `${d.id} ${d.status}`)).toEqual([`${g1.id} DRAFT`]);
  expect((await finDocs(c, i)).map((d) => `${d.id} ${d.status} ${plain(cents(d.total))}`)).toEqual([
    `${d1.id} DRAFT ${plain(sumDebt(PART_DEBTS))}`,
  ]);
  expect(await stock(c, i), "qoralama — qoldiq yoʻq").toHaveLength(0);
  expect((await debts(c, i)).rows, "qoralama — qarz yoʻq").toHaveLength(0);
  st.goods = g1.id;
  st.debt = d1.id;
  await c.dispose();
});

test("Davom (ertasi, yangi seans): qoralama joyida → toʻliq fayl → oʻsha qoralama almashadi → oʻtkazish (ikki parallel — bittasi); yana yuklash — rad", async () => {
  test.setTimeout(150_000);
  expect(st.goods && st.debt, "oldingi test qoralamasi").toBeTruthy();
  const c = await ceo(); // boshqa seans — avvalgisi yopilgan
  const i = await ids(c);
  await expectGoodsDoc(c, i, st.goods!, PART_GOODS, "qoralama saqlangan");
  const full = openingFile("zz23-qoldiq.xlsx", GOODS, DEBTS);
  const pv = await preview(c, full);
  expect(pv.canApply, JSON.stringify(pv.errors).slice(0, 600)).toBe(true);
  expect(pv.groups.map((g) => `${g.section} ${g.existing}`).sort(), "mavjud qoralama koʻrsatiladi").toEqual([
    "CUSTOMER_DEBT DRAFT",
    "GOODS DRAFT",
  ]);
  const a = await applyFile(c, full);
  expect(a.documents.map((d) => `${d.section} ${d.id}`).sort(), "oʻsha qoralamalar").toEqual([
    `CUSTOMER_DEBT ${st.debt}`,
    `GOODS ${st.goods}`,
  ]);
  await expectGoodsDoc(c, i, st.goods!, GOODS, "qoralama = toʻliq fayl (qoʻshilmagan)");
  expect((await finDocs(c, i)).map((d) => `${d.id} ${d.status} ${plain(cents(d.total))}`)).toEqual([
    `${st.debt} DRAFT ${plain(sumDebt(DEBTS))}`,
  ]);

  // Oʻtkazish: har hujjat ikki parallel soʻrov — bittasi oʻtadi
  for (const url of [`/api/opening-balances/${st.goods}/post`, `/api/opening-finance/${st.debt}/post`]) {
    const [x, y] = await Promise.all([c.raw(url), c.raw(url)]);
    const [ok, second] = statuses(x, y);
    expect(ok, `${url}: ikki parallel — bittasi oʻtadi (${x.body.slice(0, 200)} / ${y.body.slice(0, 200)})`).toBe(200);
    expect(second, `${url}: ikkinchisi — tushunarli rad (500 emas)`).toBeGreaterThanOrEqual(400);
    expect(second, `${url}: ikkinchisi — server xatosi emas`).toBeLessThan(500);
  }
  expect((await goodsDocs(c, i)).map((d) => `${d.id} ${d.status}`)).toEqual([`${st.goods} POSTED`]);
  expect((await finDocs(c, i)).map((d) => `${d.id} ${d.status}`)).toEqual([`${st.debt} POSTED`]);

  // Oʻtkazilgandan keyin shu fayl yana — rad, qoldiq va qarz oʻzgarmaydi
  const after = await preview(c, full);
  expect([after.canApply, after.groups.map((g) => g.existing)], "oʻtkazilgan — qayta yaratib boʻlmaydi").toEqual([
    false,
    ["POSTED", "POSTED"],
  ]);
  const refused = await applyRaw(c, full);
  expect(refused.status, `oʻtkazilgandan keyin takror: ${refused.body.slice(0, 300)}`).toBeGreaterThanOrEqual(400);
  expect(refused.status, "server xatosi emas").toBeLessThan(500);
  expect((await goodsDocs(c, i)).length, "yangi tovar BQ yoʻq").toBe(1);
  expect((await finDocs(c, i)).length, "yangi qarz BQ yoʻq").toBe(1);
  await c.dispose();
});

test("SOLISHTIRISH (API, tiyinigacha): qoldiq = jurnal = fayl; mijoz qarzi = BQ hujjati = qarzlar hisoboti = akt sverka", async () => {
  test.setTimeout(120_000);
  const c = await ceo();
  const i = await ids(c);

  // 1) Qoldiq = fayl (har partiya: tannarx, muddat, dona)
  const rows = await stock(c, i);
  expect(rows.map((r) => show(r.productId, r.batchNumber, r.expiryDate, cents(r.cost), r.qty)).sort(), "qoldiq = fayl").toEqual(
    expected(i, GOODS),
  );
  expect(
    rows.reduce((s, r) => s + cents(r.cost) * BigInt(r.qty), 0n),
    "ombor tannarxi = fayl",
  ).toBe(sumCost(GOODS));

  // 2) Qoldiq = jurnal (har mahsulot)
  type Card = { total: number; moves: { in: number; out: number }[] };
  for (const [k, id] of i.products.entries()) {
    const card = await c.get<Card>(`/api/stock/product-card/${id}?branchId=${i.branch}`);
    const want = GOODS.filter((x) => x.g.p === k).reduce((s, x) => s + x.g.qty, 0);
    expect(
      card.moves.reduce((s, m) => s + m.in - m.out, 0),
      `${P[k].name}: jurnal = qoldiq`,
    ).toBe(card.total);
    expect(card.total, `${P[k].name}: qoldiq = fayl`).toBe(want);
  }

  // 3) Qarz: BQ hujjati jami, qarzlar hisoboti va akt sverka — har mijoz
  const fin = (await finDocs(c, i))[0];
  expect([fin.status, cents(fin.total)], "qarz BQ hujjati").toEqual(["POSTED", sumDebt(DEBTS)]);
  const rep = (await debts(c, i)).rows;
  expect(rep.map((r) => `${r.tin} ${plain(net(r))}`).sort(), "qarzlar hisoboti").toEqual(
    C.map((cu, k) => `${cu.tin} ${plain(debtOf(k))}`).sort(),
  );
  type Act = { opening: string; closing: string; debitTotal: string; creditTotal: string };
  for (const [k, id] of i.customers.entries()) {
    const act = await c.get<Act>(`/api/debts/customers/${id}/act?branchId=${i.branch}&from=${shift(DATE, -30)}&to=${today()}`);
    expect(cents(act.opening), `${C[k].name}: akt boshi`).toBe(0n);
    expect(cents(act.closing), `${C[k].name}: akt yakuni = BQ`).toBe(debtOf(k));
    expect(cents(act.opening) + cents(act.debitTotal) - cents(act.creditTotal), `${C[k].name}: akt arifmetikasi`).toBe(cents(act.closing));
  }
  await c.dispose();
});
