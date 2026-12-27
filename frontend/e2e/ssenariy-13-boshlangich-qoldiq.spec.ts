import { expect, test, type Page } from "@playwright/test";
import {
  as,
  CEO_LOGIN,
  CEO_PASSWORD,
  cents,
  ceo,
  ean13,
  flag,
  plain,
  problem,
  shift,
  today,
  typed,
  xlsx,
  XLSX_MIME,
  type Api,
  type CellValue,
  type Raw,
  type SheetData,
} from "./kochirish";
import { loginAs } from "./login";

/**
 * Sinovchi xodim — 13-ssenariy: «Boshlangʻich qoldiq» sahifasi (3.01.2027 dan maʼlumot kiritish) — koʻchirish ustasidan (10, 10b, 12)
 * ALOHIDA yoʻl: tovar BQ hujjati + hujjat ichida «Excelʼdan yuklash» (`/api/opening-balances/{id}/import`), mijozlar qarzi — bitta fayl
 * (`/api/opening-import`) va qoʻlda (`/api/opening-finance`). HAQIQIY server bilan.
 *
 * Qoralama (UI) → xato fayl (har xato oʻz qatorida, hech narsa oʻzgarmaydi) → toʻgʻri fayl (UI, «yuklash» ikki marta) → takror va
 * parallel yuklash (qatorlar almashadi, ikki baravar boʻlmaydi) → tuzatilgan fayl → oʻtkazish (UI, ikki marta bosish) → oʻtkazilganga
 * yuklash rad → oʻtkazilganni bekor qilish (ikki parallel — bittasi) → yangi hujjat → qarz fayli (xato → toʻgʻri → takror → bekor → qayta
 * → oʻtkazish) → qoʻlda ikkinchi qarz BQ rad → sotuv 5 dona, toʻlov «1 234,56» → SOLISHTIRISH tiyinigacha: qoldiq = jurnal = fayl − sotuv;
 * qarz = BQ + sotuv − toʻlov; akt sverka va qarzlar hisoboti shu raqam; kassa = toʻlov.
 *
 * Nomlar «Zz-13 …», filial alohida — boshqa ssenariylarga taʼsir qilmaydi.
 */
test.describe.configure({ mode: "serial" });

const PASSWORD = "Rol-parol-2026";
const TEMP_PASSWORD = "Vaqtincha-parol-2026";
const BRANCH = { code: "ZZQ", name: "Zz-13 BQ filiali", tin: "310139990" };
const WH_A = "Zz-13 ombor A";
const WH_B = "Zz-13 ombor B";
const KASSA = "Zz-13 kassa";
const KEEPER = { login: "keeper.s13", first: "Bobur", last: "Oʻnuchev", roleCode: "WAREHOUSE_MANAGER", phone: "918770131" };
const PICKER = { login: "picker.s13", first: "Sanjar", last: "Oʻnuchev", roleCode: "PICKER", phone: "918770132" };
const MARKER = { login: "marker.s13", first: "Zarina", last: "Oʻnucheva", roleCode: "MARKER", phone: "918770133" };
const DATE = shift(today(), -1); // qoldiq sanasi — kecha
const uz = (iso: string) => iso.split("-").reverse().join(".");
const pad = (n: number, w = 3) => String(n).padStart(w, "0");

// ===== Maʼlumot (kutilgan raqamlar shundan) =====
const N_PRODUCTS = 20;
const products = Array.from({ length: N_PRODUCTS }, (_, k) => ({
  name: `Zz-13 Sirop ${pad(k + 1)}`,
  barcode: ean13(`478013000${pad(k + 1)}`),
}));
const customers = [
  { tin: "310130001", name: "Zz-13 Dorixona 1" },
  { tin: "310130002", name: "Zz-13 Dorixona 2" },
  { tin: "310130003", name: "Zz-13 Dorixona 3" },
];

type Line = { p: number; batch: string; expiry: string; cost: bigint; qty: number; bonus: boolean };
/** Har mahsulotda 2 partiya + 1-mahsulotda bonus partiya (tannarx 0, muddati eng oxirgi). */
const LINES: Line[] = [
  ...products.flatMap((_, k) =>
    [0, 1].map((b) => ({
      p: k,
      batch: `Z13-${pad(k + 1)}-${b + 1}`,
      expiry: b === 0 ? "2029-09-30" : "2030-03-31",
      cost: BigInt(123_456 + k * 10_007 + b * 501), // 1 234,56 dan, tiyinli
      qty: b === 0 ? 1_200 + k * 3 : 7 + k,
      bonus: false,
    })),
  ),
  { p: 0, batch: "Z13-001-B", expiry: "2031-12-31", cost: 0n, qty: 12, bonus: true },
];
/** Tuzatilgan fayl: 3-qatorda soni va 5-qatorda tannarx boshqa (odam xatoni topib, faylni qayta yuklaydi). */
const FIXED: Line[] = LINES.map((l, i) => (i === 2 ? { ...l, qty: l.qty + 5 } : i === 4 ? { ...l, cost: l.cost + 1n } : l));
const SALE_P = 1; // sotiladigan mahsulot (bonus partiyasi yoʻq) — FEFO: muddati yaqin 1-partiya
const SOLD = 5;
const PRICE = 345_678n; // 3 456,78
const SALE = PRICE * BigInt(SOLD);
const PAY = 123_456n; // «1 234,56»

// Qarz fayli: bir mijozda ikki qator, avans (manfiy), har xil yozuv
const DEBT_ROWS: { c: number; amount: bigint; cell: CellValue; due: string; ref: string }[] = [
  { c: 0, amount: 125_000_050n, cell: "1 250 000,50", due: "31.01.2027", ref: "SU-1301" },
  { c: 0, amount: 9_999_999n, cell: 99_999.99, due: "", ref: "SU-1302" },
  { c: 1, amount: -30_000_025n, cell: "-300 000,25", due: "", ref: "" },
  { c: 2, amount: 123_456_789n, cell: "1.234.567,89", due: "28.02.2027", ref: "SU-1303" },
  { c: 2, amount: 100_001n, cell: "1,000.01", due: "", ref: "SU-1304" },
];
const DEBT_OF = (c: number) => DEBT_ROWS.filter((d) => d.c === c).reduce((s, d) => s + d.amount, 0n);
const DEBT_TOTAL = DEBT_ROWS.reduce((s, d) => s + d.amount, 0n);

// ===== Excel =====
const HEAD = ["Mahsulot kodi", "Mahsulot nomi", "Zona", "Partiya", "Ishlab chiqarilgan", "Yaroqlilik", "Tannarx", "Soni", "Bonus"];
const codes: string[] = []; // tayyorlovda toʻladi (8 raqamli 100+ kodi)

/** Mahsulot navbat bilan kod yoki shtrix-kod; sana, summa va miqdor odamlar yozadigan har xil koʻrinishda. */
function goodsRow(l: Line, i: number): CellValue[] {
  if (codes.length < N_PRODUCTS) throw new Error("mahsulot kodlari hali olinmagan — avval ids()");
  const dates: CellValue[] = [uz(l.expiry), uz(l.expiry).slice(3), l.expiry, { date: l.expiry }, uz(l.expiry).replaceAll(".", "/")];
  // typed: 0 «1 234,56», 1 «1234.56», 2 «1.234,56», 4 — son. 3 («1,234.56») — bu yoʻlda rad etiladi (pastda alohida)
  const cost = l.bonus ? "" : typed(l.cost, [0, 1, 2, 4][i % 4]);
  const qty = i % 3 === 0 ? String(l.qty).replace(/\B(?=(\d{3})+$)/, " ") : i % 3 === 1 ? String(l.qty) : l.qty;
  return [
    i % 2 ? products[l.p].barcode : codes[l.p],
    products[l.p].name,
    i % 5 === 0 ? "asosiy saqlash" : "",
    l.batch,
    i % 7 === 0 ? "01.01.2026" : "",
    dates[i % 5],
    cost,
    qty,
    l.bonus ? "ha" : i % 2 ? "yoʻq" : "",
  ];
}
/** Oʻrtada boʻsh qator (maʼlumot emas). */
const goodsSheet = (lines: Line[], extra: CellValue[][] = []): SheetData => ({
  name: "Boshlangʻich qoldiq",
  rows: [HEAD, ...lines.slice(0, 20).map(goodsRow), [], ...lines.slice(20).map((l, i) => goodsRow(l, i + 20)), ...extra],
});
type Upload = { name: string; bytes: Buffer };
const file = (name: string, sheets: SheetData[]): Upload => ({ name, bytes: xlsx(sheets) });

/** Xato qatorlar: har birida bitta kamchilik; kutilgan xabar. */
function badRows(): { row: CellValue[]; message: RegExp }[] {
  const base = (patch: Record<number, CellValue>, n: number): CellValue[] => {
    const r = goodsRow({ ...LINES[0], batch: `XATO-${n}` }, 1);
    for (const [k, v] of Object.entries(patch)) r[Number(k)] = v;
    return r;
  };
  const list: [Record<number, CellValue>, RegExp][] = [
    [{ 0: "" }, /Mahsulot kodi kiritilmagan/],
    [{ 0: "99999999" }, /Mahsulot topilmadi: «99999999»/],
    [{ 2: "Yoʻq zona" }, /Zona topilmadi: «Yoʻq zona»/],
    [{ 3: "" }, /Partiya raqami kiritilmagan/],
    [{ 3: "P".repeat(61) }, /60 belgidan uzun/],
    [{ 4: "kecha" }, /Ishlab chiqarilgan sanasi notoʻgʻri: «kecha»/],
    [{ 5: "31.02.2029" }, /Yaroqlilik sanasi notoʻgʻri: «31\.02\.2029»/],
    [{ 6: "" }, /Tannarx kiritilmagan/],
    [{ 6: "12,5,0" }, /Tannarx notoʻgʻri: «12,5,0»/],
    [{ 6: "-100" }, /Tannarx notoʻgʻri: «-100»/],
    [{ 6: "99999999999999999" }, /Tannarx notoʻgʻri: «99999999999999999»/],
    [{ 6: "1 234,567" }, /Tannarx notoʻgʻri: «1 234,567»/],
    [{ 7: "0" }, /butun musbat son.*«0»/],
    [{ 7: "1,5" }, /butun musbat son.*«1,5»/],
    [{ 7: 2.5 }, /butun musbat son.*«2\.5»/],
    [{ 7: -3 }, /butun musbat son.*«-3»/],
    [{ 7: "10000001" }, /butun musbat son.*«10000001»/],
    [{ 7: "" }, /butun musbat son/],
  ];
  return list.map(([patch, message], n) => ({ row: base(patch, n), message }));
}

// ===== API yordamchilari =====
type Ids = { branch: number; whA: number; whB: number; kassa: number; customers: number[]; products: number[] };
async function ids(a: Api): Promise<Ids> {
  const branch = (await a.get<{ id: number; name: string }[]>("/api/branches")).find((b) => b.name === BRANCH.name)?.id;
  expect(branch, "ssenariy-13 filiali").toBeTruthy();
  const whs = await a.get<{ id: number; name: string }[]>(`/api/warehouses?branchId=${branch}`);
  const accounts = await a.get<{ id: number; name: string }[]>(`/api/money-accounts?branchId=${branch}`);
  const cps = (await a.get<{ items: { id: number; tin: string }[] }>("/api/counterparties?role=CUSTOMER&q=Zz-13&size=50")).items;
  const prods: number[] = [];
  for (const p of products) {
    const found = (await a.get<{ items: { id: number; name: string }[] }>(`/api/products?q=${encodeURIComponent(p.name)}`)).items;
    prods.push(found.find((x) => x.name === p.name)!.id);
  }
  const out = {
    branch: branch!,
    whA: whs.find((w) => w.name === WH_A)!.id,
    whB: whs.find((w) => w.name === WH_B)!.id,
    kassa: accounts.find((x) => x.name === KASSA)!.id,
    customers: customers.map((c) => cps.find((x) => x.tin === c.tin)!.id),
    products: prods,
  };
  if (codes.length === 0) for (const id of prods) codes.push((await a.get<{ code: string }>(`/api/products/${id}`)).code);
  return out;
}

type ImportResult = { applied: boolean; rows: number; errors: { row: number; message: string }[] };
function uploadForm(u: Upload): FormData {
  const fd = new FormData();
  fd.append("file", new File([new Uint8Array(u.bytes)], u.name, { type: XLSX_MIME }));
  return fd;
}
const importRaw = (a: Api, doc: number, u: Upload, apply: boolean) =>
  a.multipart(`/api/opening-balances/${doc}/import?apply=${apply}`, uploadForm(u));
async function importDoc(a: Api, doc: number, u: Upload, apply: boolean): Promise<ImportResult> {
  const r = await importRaw(a, doc, u, apply);
  expect(r.status, `import ${u.name}: ${r.body.slice(0, 600)}`).toBe(200);
  return JSON.parse(r.body) as ImportResult;
}

type DocLine = { productId: number; batchNumber: string; expiryDate: string; cost: string | null; bonus: boolean; qty: number };
type Doc = {
  id: number;
  number: string;
  status: string;
  source: string;
  fileName: string | null;
  totalQty: number;
  totalCost: string | null;
  lines: DocLine[];
};
const doc = (a: Api, id: number) => a.get<Doc>(`/api/opening-balances/${id}`);
const newDoc = (a: Api, i: Ids, wh: number, note: string) =>
  a.post<Doc>("/api/opening-balances", { branchId: i.branch, warehouseId: wh, cutoffDate: DATE, note, lines: [] });

const show = (product: number, batch: string, expiry: string, cost: bigint, qty: number, bonus: boolean) =>
  `${product}|${batch}|${expiry}|${plain(cost)}|${qty}|${bonus}`;
const expectedLines = (i: Ids, lines: Line[]) => lines.map((l) => show(i.products[l.p], l.batch, l.expiry, l.cost, l.qty, l.bonus)).sort();
function expectDocIs(d: Doc, i: Ids, lines: Line[], what: string) {
  expect(
    d.lines.map((l) => show(l.productId, l.batchNumber, l.expiryDate, cents(l.cost), l.qty, l.bonus)).sort(),
    `${what}: qatorlar = fayl`,
  ).toEqual(expectedLines(i, lines));
  expect(d.totalQty, `${what}: jami dona`).toBe(lines.reduce((s, l) => s + l.qty, 0));
  expect(cents(d.totalCost), `${what}: jami tannarx`).toBe(lines.reduce((s, l) => s + l.cost * BigInt(l.qty), 0n));
}

type StockRow = { productId: number; batchNumber: string; qty: number; cost: string | null; expiryDate: string; bonus: boolean };
async function stock(a: Api, i: Ids, wh: number): Promise<StockRow[]> {
  const out: StockRow[] = [];
  for (let page = 0; ; page++) {
    const r = await a.get<{ items: StockRow[]; total: number }>(`/api/stock?branchId=${i.branch}&warehouseId=${wh}&page=${page}&size=200`);
    out.push(...r.items);
    if (r.items.length === 0 || out.length >= r.total) return out.filter((x) => x.qty > 0);
  }
}
async function expectStockIs(a: Api, i: Ids, lines: Line[], what: string) {
  const actual = (await stock(a, i, i.whA))
    .map((r) => show(r.productId, r.batchNumber, r.expiryDate, cents(r.cost), r.qty, r.bonus))
    .sort();
  expect(actual, `${what}: qoldiq = fayl`).toEqual(expectedLines(i, lines));
}

type DebtReport = { rows: { counterpartyId: number; tin: string; buckets: { debt: string; advance: string } }[] };
const debts = (a: Api, i: Ids) => a.get<DebtReport>(`/api/debts/customers?branchId=${i.branch}`);
const net = (r: DebtReport["rows"][number]) => cents(r.buckets.debt) - cents(r.buckets.advance);
type Fin = { id: number; number: string; kind: string; status: string; total: string };
const finDocs = async (a: Api, i: Ids) =>
  (await a.get<Fin[]>(`/api/opening-finance?branchId=${i.branch}`)).filter((d) => d.kind === "CUSTOMER_DEBT");

// Bitta fayl (SmartUp yoʻli) — faqat «Mijozlar qarzi» varagʻi
const DEBT_HEAD = ["Filial", "STIR", "Mijoz", "Summa", "Toʻlov muddati", "Asos №"];
const debtSheet = (extra: CellValue[][] = []): SheetData => ({
  name: "Mijozlar qarzi",
  rows: [
    DEBT_HEAD,
    ...DEBT_ROWS.map((d, k) => [BRANCH.code, customers[d.c].tin, k % 2 ? customers[d.c].name : "", d.cell, d.due, d.ref]),
    ...extra,
  ],
});
type Issue = { sheet: string; row: number | null; message: string };
type Preview = {
  sections: { section: string; rows: number; amount: string | null }[];
  groups: { existing: string }[];
  errors: Issue[];
  canApply: boolean;
};
type FileResult = { documents: { section: string; id: number; number: string; posted: boolean }[]; posted: boolean };
const previewRaw = (a: Api, u: Upload) => a.multipart(`/api/opening-import/preview?cutoffDate=${DATE}`, uploadForm(u));
async function preview(a: Api, u: Upload): Promise<Preview> {
  const r = await previewRaw(a, u);
  expect(r.status, r.body.slice(0, 600)).toBe(200);
  return JSON.parse(r.body) as Preview;
}
const applyRaw = (a: Api, u: Upload) => a.multipart(`/api/opening-import/apply?cutoffDate=${DATE}&post=false`, uploadForm(u));
async function applyFile(a: Api, u: Upload): Promise<FileResult> {
  const r = await applyRaw(a, u);
  expect(r.status, r.body.slice(0, 600)).toBe(200);
  return JSON.parse(r.body) as FileResult;
}

const statuses = (x: Raw, y: Raw) => [x.status, y.status].sort();

// ===== UI yordamchilari =====
/**
 * Omborlar roʻyxati hujjatdan keyin yuklanadi: undan oldin «Oʻtkazish» bosilsa — «Omborni tanlang.» (ombor ekranda koʻrinib turgan
 * boʻlsa ham). Shuning uchun tanlovda ombor nomi chiqishi kutiladi.
 */
async function warehouseShown(page: Page) {
  await expect(page.getByRole("combobox", { name: "Ombor", exact: true })).toContainText(/Zz-13 ombor [AB]/, { timeout: 20_000 });
}
async function openImport(page: Page) {
  await page.getByRole("button", { name: "Excelʼdan yuklash" }).click();
  const dialog = page.getByRole("dialog", { name: "Qoldiqni Excelʼdan yuklash" });
  await expect(dialog).toBeVisible();
  return dialog;
}
async function chooseFile(page: Page, u: Upload) {
  const dialog = page.getByRole("dialog", { name: "Qoldiqni Excelʼdan yuklash" });
  await dialog.locator('input[type="file"]').setInputFiles({ name: u.name, mimeType: XLSX_MIME, buffer: u.bytes });
  await expect(dialog.getByText(u.name)).toBeVisible();
  await dialog.getByRole("button", { name: "Faylni tekshirish" }).click();
  return dialog;
}

/** Fayllar test ichida yasaladi: mahsulot kodlari tayyorlovdan keyin maʼlum (modul yuklanganda emas). */
const good = () => file("zz13-qoldiq.xlsx", [goodsSheet(LINES)]);
const st: { draft?: number; posted?: number; second?: number; debtDraft?: number; debt?: Fin } = {};

// =====================================================================================================================

test("Tayyorlov (CEO, API): filial, 2 ombor, kassa, 20 mahsulot, 3 mijoz, ombor xodimlari", async () => {
  test.setTimeout(180_000);
  const c = await ceo();
  const b = await c.post<{ id: number }>("/api/branches", {
    code: BRANCH.code,
    name: BRANCH.name,
    legalName: "Zz-13 BQ MChJ",
    tin: BRANCH.tin,
    address: "Sinov koʻchasi 13",
  });
  for (const name of [WH_A, WH_B]) await c.post("/api/warehouses", { branchId: b.id, name, address: "Sinov koʻchasi 13" });
  await c.post("/api/money-accounts", { branchId: b.id, kind: "CASH", name: KASSA });
  for (const { first, last, ...e } of [KEEPER, PICKER, MARKER]) {
    await c.post("/api/employees", {
      ...e,
      branchId: b.id,
      firstName: first,
      lastName: last,
      fullName: `${first} ${last}`,
      temporaryPassword: TEMP_PASSWORD,
    });
    const u = await as(e.login, TEMP_PASSWORD);
    await u.post("/api/auth/password", { currentPassword: TEMP_PASSWORD, newPassword: PASSWORD });
    await u.dispose();
  }
  const tpl = (await c.get<{ items: { id: number }[] }>(`/api/products?q=${encodeURIComponent("Paracetamol E2E")}`)).items[0];
  expect(tpl, "first-run mahsuloti").toBeTruthy();
  const t = await c.get<{ manufacturer?: { id: number } | null; unit: { id: number } }>(`/api/products/${tpl!.id}`);
  for (const p of products) {
    await c.post("/api/products", {
      name: p.name,
      manufacturerId: t.manufacturer?.id ?? null,
      unitId: t.unit.id,
      barcodes: [p.barcode],
      controlled: false,
      marked: false,
      prescription: false,
      vatRate: "12",
    });
  }
  for (const cu of customers) await c.post("/api/counterparties", { ...cu, customer: true, supplier: false, kind: "PHARMACY" });
  const i = await ids(c);
  expect(codes, "8 raqamli kodlar").toHaveLength(N_PRODUCTS);
  for (const code of codes) expect(code).toMatch(/^\d{8}$/);
  expect(await stock(c, i, i.whA), "yangi ombor — qoldiq yoʻq").toHaveLength(0);
  expect((await debts(c, i)).rows, "yangi filial — qarz yoʻq").toHaveLength(0);
  await c.dispose();
});

test("Qoralama (UI) → xato fayl: har xato oʻz qatorida, «yuklash» yopiq; API: hech narsa yozilmaydi; sarlavha, boʻsh va buzuq fayl", async ({
  page,
}) => {
  test.setTimeout(180_000);
  const c = await ceo();
  const i = await ids(c);
  await loginAs(page, CEO_LOGIN, CEO_PASSWORD);
  await page.goto("/opening/goods/new");
  await page.getByRole("combobox", { name: "Ombor", exact: true }).click();
  await page.getByRole("option", { name: new RegExp(WH_A) }).click();
  await page.getByLabel(/^Qoldiq sanasi\s*\*?$/).fill(uz(DATE));
  await page.getByLabel(/^Izoh$/).fill("Ssenariy-13: SmartUp, kecha");
  await page.getByRole("button", { name: "Qoralamani saqlash" }).click();
  await expect(page).toHaveURL(/\/opening\/goods\/\d+$/, { timeout: 20_000 });
  st.draft = Number(page.url().split("/").pop());
  const d0 = await doc(c, st.draft);
  expect([d0.status, d0.lines.length], "boʻsh qoralama").toEqual(["DRAFT", 0]);

  // Xato fayl: toʻgʻri qatorlar + 18 ta xato qator
  const bad = badRows();
  const sheet = goodsSheet(
    LINES,
    bad.map((b) => b.row),
  );
  const BAD = file("zz13-xatoli.xlsx", [sheet]);
  const firstBad = sheet.rows.length - bad.length + 1; // Excel qator raqami (sarlavha — 1)
  await openImport(page);
  const dialog = await chooseFile(page, BAD);
  await expect(dialog.getByText(`${bad.length} ta qatorda xato — hech narsa oʻzgarmadi`)).toBeVisible({ timeout: 30_000 });
  await expect(dialog.getByText(`${firstBad + 1}-qator`, { exact: true })).toBeVisible();
  await expect(dialog.getByText(/Mahsulot topilmadi: «99999999»/)).toBeVisible();
  await expect(dialog.getByRole("button", { name: /ta qatorni yuklash/ })).toHaveCount(0);
  await dialog.getByRole("button", { name: "Yopish" }).first().click();

  // API: apply=true ham — hech narsa oʻzgarmaydi; har xato oʻz qatorida, bitta
  const r = await importDoc(c, st.draft, BAD, true);
  expect(r.applied, "xato bor — qoʻllanmadi").toBe(false);
  for (const [k, b] of bad.entries()) {
    const m = r.errors.filter((e) => e.row === firstBad + k);
    expect(m, `${firstBad + k}-qator: ${b.message}; bor: ${JSON.stringify(m)}`).toHaveLength(1);
    expect(m[0].message).toMatch(b.message);
  }
  expect(r.errors.length, `ortiqcha xato yoʻq: ${JSON.stringify(r.errors.slice(0, 30))}`).toBe(bad.length);
  expect((await doc(c, st.draft)).lines, "qoralama oʻzgarmadi").toHaveLength(0);

  // Qatorlararo: bir xil (mahsulot, partiya, zona) ikki marta — ikkinchisi xato
  const dup = goodsSheet(LINES, [goodsRow(LINES[3], 3)]);
  const rd = await importDoc(c, st.draft, file("zz13-takror-qator.xlsx", [dup]), true);
  expect(rd.applied).toBe(false);
  expect(
    rd.errors.map((e) => e.row),
    JSON.stringify(rd.errors),
  ).toEqual([dup.rows.length]);
  expect(rd.errors[0].message).toMatch(/ikki marta kiritilgan/);
  // «1,234.56» (vergul — minglar, nuqta — tiyin) bu yoʻlda: rad etilsa — aniq xabar; qabul qilinsa — faqat 1 234,56
  const us = goodsSheet([{ ...LINES[0], cost: 123_456n }]);
  us.rows[1][6] = "1,234.56";
  const ru = await importDoc(c, st.draft, file("zz13-us.xlsx", [us]), false);
  if (ru.errors.length) expect(ru.errors[0].message).toMatch(/Tannarx notoʻgʻri: «1,234\.56»/);
  // Sarlavha boshqa, faqat sarlavha, Excel emas — tushunarli 400, qoralama oʻzgarmaydi
  for (const [u, code] of [
    [
      file("zz13-sarlavha.xlsx", [
        {
          name: "A",
          rows: [
            ["Kod", "Nomi", "Soni"],
            ["1", "x", "1"],
          ],
        },
      ]),
      "opening.importBadHeader",
    ],
    [file("zz13-bosh.xlsx", [{ name: "A", rows: [HEAD] }]), "import.empty"],
    [{ name: "zz13.xlsx", bytes: Buffer.from("bu Excel emas") }, "import.unreadable"],
  ] as const) {
    const x = await importRaw(c, st.draft, u, true);
    expect([x.status, problem(x).code], `${u.name}: ${x.body.slice(0, 300)}`).toEqual([400, code]);
  }
  expect((await doc(c, st.draft)).lines, "qoralama hali boʻsh").toHaveLength(0);
  expect(await stock(c, i, i.whA), "qoldiq yoʻq").toHaveLength(0);
  await c.dispose();
});

test("Toʻgʻri fayl (UI): tekshirish → «41 ta qatorni yuklash» ikki marta → qatorlar = fayl; qoldiq hali 0", async ({ page }) => {
  test.setTimeout(120_000);
  const c = await ceo();
  const i = await ids(c);
  await loginAs(page, CEO_LOGIN, CEO_PASSWORD);
  await page.goto(`/opening/goods/${st.draft}`);
  await openImport(page);
  const dialog = await chooseFile(page, good());
  await expect(dialog.getByText(`Fayl toʻgʻri: ${LINES.length} ta qator yuklashga tayyor`)).toBeVisible({ timeout: 30_000 });
  await dialog.getByRole("button", { name: `${LINES.length} ta qatorni yuklash` }).dblclick();
  await expect(page.getByRole("status").getByText("Qatorlar yuklandi").first()).toBeVisible({ timeout: 30_000 });
  await expect(page.getByText(`Qatorlar · ${LINES.length}`)).toBeVisible();
  const d = await doc(c, st.draft!);
  expect([d.status, d.source, d.fileName]).toEqual(["DRAFT", "IMPORT", good().name]);
  expectDocIs(d, i, LINES, "yuklangandan keyin");
  expect(await stock(c, i, i.whA), "qoralama qoldiqqa taʼsir qilmaydi").toHaveLength(0);
  await c.dispose();
});

test("Takror yuklash (API): shu fayl yana va ikki parallel — qatorlar almashadi (ikki baravar emas); tuzatilgan fayl → oʻtkazish (UI, ikki marta)", async ({
  page,
}) => {
  test.setTimeout(150_000);
  const c = await ceo();
  const i = await ids(c);
  const id = st.draft!;
  expect((await importDoc(c, id, good(), true)).applied).toBe(true);
  expectDocIs(await doc(c, id), i, LINES, "shu fayl yana");
  const [x, y] = await Promise.all([importRaw(c, id, good(), true), importRaw(c, id, good(), true)]);
  expect(statuses(x, y), `${x.body.slice(0, 200)} | ${y.body.slice(0, 200)}`).toEqual([200, 200]);
  expectDocIs(await doc(c, id), i, LINES, "ikki parallel yuklash");

  const FIX = file("zz13-qoldiq-tuzatilgan.xlsx", [goodsSheet(FIXED)]);
  expect((await importDoc(c, id, FIX, true)).applied).toBe(true);
  expectDocIs(await doc(c, id), i, FIXED, "tuzatilgan fayl");

  await loginAs(page, CEO_LOGIN, CEO_PASSWORD);
  await page.goto(`/opening/goods/${id}`);
  await expect(page.getByText(`Qatorlar · ${FIXED.length}`)).toBeVisible({ timeout: 20_000 });
  await warehouseShown(page);
  await page.getByRole("button", { name: "Oʻtkazish", exact: true }).dblclick();
  await expect(page.getByRole("status").getByText("Qoldiq omborga kirdi").first()).toBeVisible({ timeout: 30_000 });
  const d = await doc(c, id);
  expect(d.status).toBe("POSTED");
  expectDocIs(d, i, FIXED, "UI orqali oʻtkazilgan");
  await expectStockIs(c, i, FIXED, "oʻtkazilgandan keyin (bir marta)");

  // Oʻtkazilganga: yuklash ham, oʻtkazish ham rad; qoldiq oʻzgarmaydi
  const late = await importRaw(c, id, good(), true);
  expect([late.status, problem(late).code]).toEqual([409, "opening.notDraft"]);
  const again = await c.raw(`/api/opening-balances/${id}/post`);
  expect(again.status, "ikkinchi oʻtkazish").toBe(409);
  await expectStockIs(c, i, FIXED, "rad etilganlardan keyin");
  st.posted = id;
  await c.dispose();
});

test("Bekor qilish: qoralama → oʻtkazib boʻlmaydi; oʻtkazilgan → ikki parallel bekor (bittasi) → qoldiq 0 → yangi hujjat → oʻtkazish", async () => {
  test.setTimeout(150_000);
  const c = await ceo();
  const i = await ids(c);
  const FIX = file("zz13-qoldiq-tuzatilgan.xlsx", [goodsSheet(FIXED)]);

  // Qoralamani bekor qilish (sababsiz — rad)
  const draft = await newDoc(c, i, i.whA, "Ssenariy-13: bekor qilinadigan qoralama");
  expect((await importDoc(c, draft.id, FIX, true)).applied).toBe(true);
  const noReason = await c.raw(`/api/opening-balances/${draft.id}/cancel`, { reason: "  " });
  expect(noReason.status, "sababsiz bekor qilish").toBe(400);
  await c.post(`/api/opening-balances/${draft.id}/cancel`, { reason: "Ssenariy-13: notoʻgʻri ombor" });
  expect((await c.raw(`/api/opening-balances/${draft.id}/post`)).status, "bekor qilingan qoralama oʻtmaydi").toBe(409);
  expect((await importRaw(c, draft.id, FIX, true)).status, "bekor qilinganga yuklab boʻlmaydi").toBe(409);
  await expectStockIs(c, i, FIXED, "qoralama bekor qilindi — qoldiq oʻsha");

  // Oʻtkazilganni bekor qilish: ikki parallel — bittasi; qoldiq 0; ikkinchi marta — 409
  const reason = { reason: "Ssenariy-13: qayta kiritish" };
  const [x, y] = await Promise.all([
    c.raw(`/api/opening-balances/${st.posted}/cancel`, reason),
    c.raw(`/api/opening-balances/${st.posted}/cancel`, reason),
  ]);
  expect(statuses(x, y), "ikki parallel bekor qilish — bittasi").toEqual([200, 409]);
  expect(await stock(c, i, i.whA), "bekor qilindi — qoldiq 0").toHaveLength(0);

  // Yangi hujjat: tuzatilgan fayl → ikki parallel oʻtkazish — bittasi
  const fresh = await newDoc(c, i, i.whA, "Ssenariy-13: qayta");
  expect(fresh.number, "raqam BQ-ZZQ-…").toMatch(/^BQ-ZZQ-\d{6}$/);
  expect((await importDoc(c, fresh.id, FIX, true)).applied).toBe(true);
  const url = `/api/opening-balances/${fresh.id}/post`;
  const [p, q] = await Promise.all([c.raw(url), c.raw(url)]);
  expect(statuses(p, q), `ikki parallel oʻtkazish — bittasi: ${q.body.slice(0, 200)}`).toEqual([200, 409]);
  await expectStockIs(c, i, FIXED, "qayta oʻtkazilgan");
  const list = (await c.get<{ items: { id: number; status: string }[] }>(`/api/opening-balances?branchId=${i.branch}&size=50`)).items;
  expect(list.map((d) => `${d.id} ${d.status}`).sort(), "hujjatlar holati").toEqual(
    [`${st.draft} CANCELLED`, `${draft.id} CANCELLED`, `${fresh.id} POSTED`].sort(),
  );
  st.posted = fresh.id;
  await c.dispose();
});

test("Mijozlar qarzi — bitta fayl: xato → toʻgʻri (vergul, nuqta, boʻsh joy, son) → takror (shu qoralama) → bekor → qayta → oʻtkazish", async () => {
  test.setTimeout(150_000);
  const c = await ceo();
  const i = await ids(c);
  const BAD = file("zz13-qarz-xatoli.xlsx", [
    debtSheet([
      [BRANCH.code, "399999999", "", "1000", "", ""],
      [BRANCH.code, customers[0].tin, "", "ming soʻm", "", ""],
      [BRANCH.code, customers[0].tin, "", "0,00", "", ""],
      [BRANCH.code, customers[0].tin, "", "99999999999999999", "", ""],
    ]),
  ]);
  const pb = await preview(c, BAD);
  expect(pb.canApply, "xato bor").toBe(false);
  pb.errors.sort((a, b) => (a.row ?? 0) - (b.row ?? 0));
  const first = DEBT_ROWS.length + 2;
  expect(
    pb.errors.map((e) => `${e.sheet} ${e.row}`),
    JSON.stringify(pb.errors),
  ).toEqual([0, 1, 2, 3].map((k) => `Mijozlar qarzi ${first + k}`));
  for (const [k, m] of [
    /Kontragent topilmadi: «399999999»/,
    /Summa notoʻgʻri: «ming soʻm»/,
    /Summa kiritilmagan yoki nol/,
    /Summa notoʻgʻri/,
  ].entries())
    expect(pb.errors[k].message).toMatch(m);
  const refused = await applyRaw(c, BAD);
  expect([refused.status, problem(refused).code]).toEqual([400, "openingImport.hasErrors"]);
  expect(await finDocs(c, i), "xato fayl — hujjat yoʻq").toHaveLength(0);

  const GOOD_DEBT = file("zz13-qarz.xlsx", [debtSheet()]);
  const pg = await preview(c, GOOD_DEBT);
  expect(pg.canApply, JSON.stringify(pg.errors)).toBe(true);
  const sec = pg.sections.find((s) => s.section === "CUSTOMER_DEBT")!;
  expect([sec.rows, cents(sec.amount)], "fayl jami (har xil yozuv — bir xil son)").toEqual([DEBT_ROWS.length, DEBT_TOTAL]);

  const a1 = await applyFile(c, GOOD_DEBT);
  const d1 = a1.documents.find((d) => d.section === "CUSTOMER_DEBT")!;
  expect(d1.posted).toBe(false);
  // Takror: qoralama almashtiriladi — yangi hujjat yoʻq, jami ikki baravar emas
  expect((await preview(c, GOOD_DEBT)).groups.map((g) => g.existing)).toEqual(["DRAFT"]);
  const a2 = await applyFile(c, GOOD_DEBT);
  expect(a2.documents.find((d) => d.section === "CUSTOMER_DEBT")!.id, "oʻsha qoralama").toBe(d1.id);
  let list = await finDocs(c, i);
  expect(list.map((d) => `${d.id} ${d.status} ${plain(cents(d.total))}`)).toEqual([`${d1.id} DRAFT ${plain(DEBT_TOTAL)}`]);
  expect((await debts(c, i)).rows, "qoralama — qarz yoʻq").toHaveLength(0);

  // Bekor → fayl yana → yangi qoralama
  await c.post(`/api/opening-finance/${d1.id}/cancel`, { reason: "Ssenariy-13: qayta" });
  expect((await c.raw(`/api/opening-finance/${d1.id}/post`)).status, "bekor qilingan oʻtmaydi").toBe(409);
  const d2 = (await applyFile(c, GOOD_DEBT)).documents.find((d) => d.section === "CUSTOMER_DEBT")!;
  expect(d2.id, "bekor qilingani tirilmaydi").not.toBe(d1.id);
  const url = `/api/opening-finance/${d2.id}/post`;
  const [x, y] = await Promise.all([c.raw(url), c.raw(url)]);
  expect(statuses(x, y), "ikki parallel oʻtkazish — bittasi").toEqual([200, 409]);
  list = await finDocs(c, i);
  st.debt = list.find((d) => d.id === d2.id)!;
  expect(st.debt.status).toBe("POSTED");

  // Oʻtkazilgandan keyin shu fayl — rad
  const after = await preview(c, GOOD_DEBT);
  expect([after.canApply, after.groups.map((g) => g.existing)]).toEqual([false, ["POSTED"]]);
  // Qarz = fayl (har mijoz, tiyinigacha)
  const rows = (await debts(c, i)).rows;
  expect(rows.map((r) => `${r.tin} ${plain(net(r))}`).sort()).toEqual(customers.map((cu, k) => `${cu.tin} ${plain(DEBT_OF(k))}`).sort());
  await c.dispose();
});

test("Qoʻlda qarz BQ (API): «1 250 000,50», 0, juda katta son — rad; toʻgʻri qoralama → oʻtkazish rad (filialda allaqachon bor) → bekor", async () => {
  const c = await ceo();
  const i = await ids(c);
  const body = (amount: string) => ({
    kind: "CUSTOMER_DEBT",
    branchId: i.branch,
    cutoffDate: DATE,
    note: "Ssenariy-13: qoʻlda",
    lines: [{ counterpartyId: i.customers[0], amount, dueDate: null, docRef: "QOL-1" }],
  });
  for (const [amount, status, code] of [
    ["1 250 000,50", 400, undefined],
    ["1.250.000,50", 400, undefined],
    ["0", 400, "opening.fin.zero"],
    ["0.00", 400, "opening.fin.zero"],
    ["99999999999999999", 400, undefined],
  ] as const) {
    const r = await c.raw("/api/opening-finance", body(amount));
    expect(r.status, `«${amount}»: ${r.body.slice(0, 300)}`).toBe(status);
    if (code) expect(problem(r).code, `«${amount}»`).toBe(code);
  }
  const ok = await c.post<Fin>("/api/opening-finance", body("100.00"));
  const r = await c.raw(`/api/opening-finance/${ok.id}/post`);
  expect([r.status, problem(r).code], "filial × tur uchun ikkinchi BQ").toEqual([409, "opening.fin.alreadyPosted"]);
  await c.post(`/api/opening-finance/${ok.id}/cancel`, { reason: "Ssenariy-13: ortiqcha" });
  const rows = (await debts(c, i)).rows;
  expect(plain(net(rows.find((x) => x.counterpartyId === i.customers[0])!)), "qarz oʻzgarmadi").toBe(plain(DEBT_OF(0)));
  await c.dispose();
});

test("BQ qoldigʻidan sotuv: 5 dona (olib ketish), mijoz toʻlovi «1 234,56» (ikki parallel oʻtkazish)", async () => {
  test.setTimeout(180_000);
  const c = await ceo();
  const i = await ids(c);
  const product = i.products[SALE_P];
  const customer = i.customers[0];
  const base = (await c.get<{ id: number; base: boolean }[]>("/api/price-types")).find((t) => t.base)!.id;
  const no = await c.post<{ id: number }>("/api/price-changes", {
    branchId: i.branch,
    effectiveFrom: today(),
    note: "Ssenariy-13",
    lines: [{ productId: product, priceTypeId: base, newPrice: plain(PRICE) }],
  });
  await c.post(`/api/price-changes/${no.id}/submit`, {});

  type Order = { id: number; status: string; total: string; lines: { id: number }[] };
  const draft = await c.post<Order>("/api/orders", {
    warehouseId: i.whA,
    customerId: customer,
    deliveryType: "PICKUP",
    paymentType: "TRANSFER",
    lines: [{ productId: product, qty: SOLD }],
  });
  expect(cents(draft.total)).toBe(SALE);
  const sent = await c.post<Order>(`/api/orders/${draft.id}/submit`, {});
  const queued = sent.status === "PENDING_APPROVAL" ? await c.post<Order>(`/api/orders/${draft.id}/approve`, {}) : sent;
  expect(queued.status).toBe("QUEUED");

  const url = `/api/orders/${draft.id}`;
  const k = await as(KEEPER.login, PASSWORD);
  await k.post(`${url}/time`, { pickMinutes: 15, markMinutes: 10 });
  const picker = (await k.get<{ id: number; name: string }[]>(`/api/orders/pickers?branchId=${i.branch}`)).find((p) =>
    p.name.includes(PICKER.first),
  );
  expect(picker, "yigʻuvchi roʻyxatda").toBeTruthy();
  await k.post(`${url}/assign-picker`, { pickerId: picker!.id, reason: "Ssenariy-13" });
  const pk = await as(PICKER.login, PASSWORD);
  const picking = await pk.post<Order>(`${url}/pick/start`);
  await pk.post(`${url}/pick/finish`, { lines: picking.lines.map((l) => ({ lineId: l.id })) });
  await pk.dispose();
  const after = await k.get<Order>(url);
  if (after.status === "MARKING") {
    const mk = await as(MARKER.login, PASSWORD);
    const work = await mk.post<{ unmarkedLines: { lineId: number }[] }>(`/api/marking/orders/${draft.id}/start`);
    await mk.post(`/api/marking/orders/${draft.id}/confirm`, { lineIds: work.unmarkedLines.map((l) => l.lineId) });
    await mk.post(`/api/marking/orders/${draft.id}/finish`, { verified: false });
    await mk.dispose();
  }
  await k.post(`${url}/check`, { checkedLines: after.lines.map((l) => l.id), places: 1 });
  await k.dispose();
  await c.post("/api/trips/pickup", { orderId: draft.id });
  if (await flag(c)) {
    const proof = new FormData();
    const png = Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==", "base64");
    proof.append("photos", new File([new Uint8Array(png)], "topshirish.png", { type: "image/png" }));
    proof.append("receiverName", "Zz-13 Xaridor");
    const handed = await c.multipart(`/api/trips/pickup/${draft.id}/handover-proof`, proof);
    expect(handed.status, handed.body.slice(0, 500)).toBe(200);
  } else {
    await c.post(`/api/trips/pickup/${draft.id}/handover`);
  }
  expect((await c.get<Order>(url)).status).toBe("DELIVERED");

  const pay = await c.post<{ id: number; amount: string }>("/api/payments/customer", {
    branchId: i.branch,
    customerId: customer,
    accountId: i.kassa,
    amount: "1 234,56",
  });
  expect(cents(pay.amount)).toBe(PAY);
  const [x, y] = await Promise.all([c.raw(`/api/payments/customer/${pay.id}/post`), c.raw(`/api/payments/customer/${pay.id}/post`)]);
  expect([x.status, y.status], "kamida bittasi oʻtdi").toContain(200);
  await c.dispose();
});

test("SOLISHTIRISH (API, tiyinigacha): qoldiq = jurnal = fayl − sotuv; BQ bekor boʻlmaydi; qarz = BQ + sotuv − toʻlov = akt sverka; kassa", async () => {
  test.setTimeout(150_000);
  const c = await ceo();
  const i = await ids(c);

  // 1) Qoldiq = tuzatilgan fayl − sotuv (FEFO: muddati yaqin 1-partiya)
  const sold = FIXED.map((l) => (l.p === SALE_P && l.batch.endsWith("-1") ? { ...l, qty: l.qty - SOLD } : l));
  await expectStockIs(c, i, sold, "yakun");

  // 2) Qoldiq = jurnal: har mahsulot (bekor qilingan BQ ham jurnalda — kirim va chiqim, jami 0)
  type Card = { total: number; moves: { in: number; out: number }[] };
  for (const [k, id] of i.products.entries()) {
    const card = await c.get<Card>(`/api/stock/product-card/${id}?branchId=${i.branch}`);
    const want = sold.filter((l) => l.p === k).reduce((s, l) => s + l.qty, 0);
    expect(
      card.moves.reduce((s, m) => s + m.in - m.out, 0),
      `${products[k].name}: jurnal = qoldiq`,
    ).toBe(card.total);
    expect(card.total, `${products[k].name}: qoldiq = fayl − sotuv`).toBe(want);
  }
  const cost = (await stock(c, i, i.whA)).reduce((s, r) => s + cents(r.cost) * BigInt(r.qty), 0n);
  expect(cost, "ombor tannarxi = fayl − sotilgan tannarx").toBe(sold.reduce((s, l) => s + l.cost * BigInt(l.qty), 0n));

  // 3) Sotilgan partiyali BQ bekor qilinmaydi
  const used = await c.raw(`/api/opening-balances/${st.posted}/cancel`, { reason: "Ssenariy-13: sotilgandan keyin" });
  expect([used.status, problem(used).code]).toEqual([409, "opening.batchUsed"]);

  // 4) Qarz: har mijoz = BQ (+ sotuv − toʻlov birinchisida); qarzlar hisoboti va akt sverka
  const change = (k: number) => (k === 0 ? SALE - PAY : 0n);
  const rows = (await debts(c, i)).rows;
  expect(rows.map((r) => `${r.tin} ${plain(net(r))}`).sort(), "qarzlar hisoboti").toEqual(
    customers.map((cu, k) => `${cu.tin} ${plain(DEBT_OF(k) + change(k))}`).sort(),
  );
  type Act = {
    opening: string;
    closing: string;
    debitTotal: string;
    creditTotal: string;
    lines: { docNumber: string; debit: string; credit: string }[];
  };
  for (const [k, id] of i.customers.entries()) {
    const act = await c.get<Act>(`/api/debts/customers/${id}/act?branchId=${i.branch}&from=${shift(DATE, -30)}&to=${today()}`);
    const want = DEBT_OF(k) + change(k);
    expect(cents(act.opening), `${customers[k].name}: akt boshi (BQ dan oldin hech narsa)`).toBe(0n);
    expect(cents(act.closing), `${customers[k].name}: akt yakuni = hisobot`).toBe(want);
    expect(cents(act.opening) + cents(act.debitTotal) - cents(act.creditTotal), `${customers[k].name}: akt arifmetikasi`).toBe(
      cents(act.closing),
    );
    const bq = act.lines.filter((l) => l.docNumber === st.debt!.number);
    expect(
      bq.reduce((s, l) => s + cents(l.debit) - cents(l.credit), 0n),
      `${customers[k].name}: aktda BQ ${st.debt!.number}`,
    ).toBe(DEBT_OF(k));
  }

  // 5) Kassa: faqat toʻlov (ikki parallel oʻtkazish — bir marta)
  const bal = cents(
    (await c.get<{ id: number; balance: string }[]>(`/api/money-accounts?branchId=${i.branch}`)).find((x) => x.id === i.kassa)?.balance,
  );
  expect(bal, "kassa = «1 234,56» bir marta").toBe(PAY);
  type Statement = { opening: string; income: string; expense: string; closing: string };
  const s = await c.get<Statement>(`/api/money-accounts/${i.kassa}/statement?from=${today()}&to=${today()}`);
  expect([cents(s.opening), cents(s.income), cents(s.expense), cents(s.closing)], "kassa koʻchirmasi").toEqual([0n, PAY, 0n, PAY]);
  await c.dispose();
});

// ===== Topilgan xatolarni tekshirish (B ombor — A ombor solishtirishiga taʼsir qilmaydi) =====

/**
 * MAHSULOT XATOSI (qoldiq): BQ sahifasida tuzatilgan faylni shu nom bilan (qator soni oʻzgarmagan) qayta yuklab «Oʻtkazish» bosilsa,
 * serverdagi yangi qatorlar oʻrniga muharrirdagi ESKI qatorlar saqlanib oʻtkaziladi (CI 52163009046: 1201 oʻrniga 1200 dona).
 * Sabab: `opening-drawer.tsx` Editor kaliti `${id}-${status}-${lines.length}-${fileName}` — import yangi raqamlarni olib kelsa ham
 * kalit oʻzgarmaydi, `lines` holati eski qoladi; `postNow` → `saveDraft` (PUT eski qatorlar bilan) → post.
 * Takrorlash: qoralama → «Excelʼdan yuklash» a.xlsx (3 qator, 1200 dona) → a.xlsx (3 qator, 1201 dona) → «Oʻtkazish» → hujjat va qoldiq 1200.
 */
test.fixme("Tekshiruv: tuzatilgan faylni SHU NOM bilan qayta yuklab, UI da «Oʻtkazish» — fayldagi raqamlar oʻtishi kerak", async ({
  page,
}) => {
  test.setTimeout(120_000);
  const c = await ceo();
  const i = await ids(c);
  const small = LINES.slice(0, 3);
  const fixed = small.map((l, k) => (k === 0 ? { ...l, qty: l.qty + 1 } : l)); // qator soni va fayl nomi bir xil
  const d = await newDoc(c, i, i.whB, "Ssenariy-13: shu nom bilan qayta yuklash");
  await loginAs(page, CEO_LOGIN, CEO_PASSWORD);
  await page.goto(`/opening/goods/${d.id}`);
  for (const [lines, n] of [
    [small, 1],
    [fixed, 2],
  ] as const) {
    await openImport(page);
    const dialog = await chooseFile(page, file("zz13-b.xlsx", [goodsSheet([...lines])]));
    await dialog.getByRole("button", { name: `${lines.length} ta qatorni yuklash` }).click();
    await expect(page.getByRole("status").getByText("Qatorlar yuklandi").first()).toBeVisible({ timeout: 30_000 });
    await expect(dialog).toBeHidden();
    expectDocIs(await doc(c, d.id), i, [...lines], `${n}-yuklash (server)`);
  }
  await warehouseShown(page);
  await page.getByRole("button", { name: "Oʻtkazish", exact: true }).click();
  await expect(page.getByRole("status").getByText("Qoldiq omborga kirdi").first()).toBeVisible({ timeout: 30_000 });
  const posted = await doc(c, d.id);
  try {
    expectDocIs(posted, i, fixed, "UI dan oʻtkazilgan = oxirgi yuklangan fayl");
  } finally {
    await c.raw(`/api/opening-balances/${d.id}/cancel`, { reason: "Ssenariy-13: tekshiruv tozalash" });
    await c.dispose();
  }
});

/**
 * MAHSULOT XATOSI (qoldiq, ikki baravar): bir omborga ikkinchi tovar BQ hujjati shu fayl bilan oʻtkaziladi — qoldiq 2 baravar
 * (CI 52165188896: 2410 oʻrniga 4820). Pul BQ da filial × tur uchun ikkinchisi rad (`opening.fin.alreadyPosted`), «SmartUp dan
 * koʻchirish» va ustada oʻtkazilgan ombor — xato; faqat hujjat yoʻlida (`OpeningBalances.post`) tekshiruv yoʻq.
 * Takrorlash: B ombor → BQ-1 (a.xlsx) oʻtkazish → BQ-2 (shu a.xlsx) oʻtkazish → 200, qoldiq ikki baravar, partiyalar takror.
 */
test.fixme("Tekshiruv: bir omborga ikkinchi tovar BQ (shu fayl) — oʻtkazilmasligi kerak (qoldiq ikki baravar boʻlmasin)", async () => {
  const c = await ceo();
  const i = await ids(c);
  const u = file("zz13-b-takror.xlsx", [goodsSheet(LINES.slice(0, 3))]);
  const one = await newDoc(c, i, i.whB, "Ssenariy-13: birinchi");
  await importDoc(c, one.id, u, true);
  await c.post(`/api/opening-balances/${one.id}/post`);
  const two = await newDoc(c, i, i.whB, "Ssenariy-13: takror");
  await importDoc(c, two.id, u, true);
  const r = await c.raw(`/api/opening-balances/${two.id}/post`);
  const qty = (await stock(c, i, i.whB)).reduce((s, x) => s + x.qty, 0);
  for (const id of [two.id, one.id]) await c.raw(`/api/opening-balances/${id}/cancel`, { reason: "Ssenariy-13: tekshiruv tozalash" });
  await c.dispose();
  expect(qty, "B ombor qoldigʻi = bitta fayl").toBe(LINES.slice(0, 3).reduce((s, l) => s + l.qty, 0));
  expect(r.status, `ikkinchi BQ oʻtkazildi: ${r.body.slice(0, 200)}`).toBe(409);
});

/**
 * MAHSULOT XATOSI (kichik): hujjat ichidagi Excel importi «Soni» da U+00A0 (100+ oʻzi minglarni shunday yozadi — T8-2) ni rad etadi:
 * `OpeningExcel.qty` faqat oddiy boʻsh joyni olib tashlaydi (`Tannarx` — ikkalasini ham). CI 52165188896: «Soni — butun musbat son: «1 200»».
 * Ustada va «SmartUp dan koʻchirish»da shu qiymat qabul qilinadi.
 */
test.fixme("Tekshiruv: «Soni» uzilmaydigan boʻsh joy bilan («1 200», U+00A0) qabul qilinishi kerak", async () => {
  const c = await ceo();
  const i = await ids(c);
  const d = await newDoc(c, i, i.whB, "Ssenariy-13: NBSP");
  const sheet = goodsSheet([{ ...LINES[0], qty: 1_200 }]);
  sheet.rows[1][7] = "1\u00a0200";
  sheet.rows[1][6] = "1\u00a0234,56";
  const r = await importDoc(c, d.id, file("zz13-nbsp.xlsx", [sheet]), false);
  await c.raw(`/api/opening-balances/${d.id}/cancel`, { reason: "Ssenariy-13: tekshiruv tozalash" });
  await c.dispose();
  expect(r.errors, "NBSP li son va summa").toEqual([]);
});
