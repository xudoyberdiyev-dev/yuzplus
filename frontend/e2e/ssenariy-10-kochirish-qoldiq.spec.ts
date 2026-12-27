import { expect, test, type Page } from "@playwright/test";
import {
  apply,
  applyRaw,
  as,
  CEO_LOGIN,
  CEO_PASSWORD,
  cents,
  ceo,
  check,
  checkRaw,
  CUSTOMER_HEAD,
  DEBT_HEAD,
  ean13,
  flag,
  GOODS_HEAD,
  MONEY_HEAD,
  plain,
  plan,
  problem,
  PRODUCT_HEAD,
  reconcile,
  setFlag,
  shift,
  SUPPLIER_HEAD,
  today,
  typed,
  xlsx,
  XLSX_MIME,
  type Api,
  type Applied,
  type CellValue,
  type Run,
  type Section,
  type SheetData,
  type Upload,
} from "./kochirish";
import { loginAs } from "./login";
import { RUN_DAY } from "./run-day";

/**
 * Sinovchi xodim — 10-ssenariy: maʼlumot koʻchirish (3.01.2027 dagi yoʻl) — HAQIQIY server bilan (zzz-koch6 — mock).
 * Yangi filial, bitta .xlsx, 7 varaq: 300 mahsulot, 120 mijoz, 30 taʼminotchi, 600 tovar qatori, 150 + 40 qarz qatori, kassa va bank;
 * summa va sanalar odamlar yozadigan har xil koʻrinishda («1 234,56», «1.234,56», «1,234.56», son, Excel sanasi, «09.2029»).
 *
 * Xato fayl → aniq qator xatolari, hech narsa yozilmaydi → toʻgʻri fayl (UI) → «Qoʻllash» ikki marta — bitta qoralama toʻplami →
 * solishtirish → shu fayl yana (ogohlantirish, takror karta yoʻq, qoralama almashadi; ikki parallel — bittasi) → qoralamani bekor
 * qilish → qayta → oʻtkazish (ikki parallel — bittasi) → yana yuklash — rad → oʻtkazilgan tovarni bekor qilish → qayta oʻtkazish →
 * sotuv, mijoz va taʼminotchi toʻlovi → SOLISHTIRISH tiyinigacha: qoldiq = jurnal = fayl, qarz = fayl ± hujjatlar, kassa va bank.
 *
 * Nomlar ataylab «Zz-10 …»: 300 mahsulot boshqa ssenariylarning qidiruv va roʻyxatlarida oldinga chiqmasin. Filial — alohida.
 */
test.describe.configure({ mode: "serial" });

const PASSWORD = "Rol-parol-2026";
const TEMP_PASSWORD = "Vaqtincha-parol-2026";
const BRANCH = { code: "ZZT", name: "Zz-10 Koʻchirish filiali", tin: "310109990" };
const WAREHOUSE = "Zz-10 ombor";
const KASSA = "Zz-10 kassa";
const BANK = "Zz-10 bank";
const KEEPER = { login: "keeper.s10", first: "Baxtiyor", last: "Oʻninchiyev", roleCode: "WAREHOUSE_MANAGER", phone: "918770101" };
const PICKER = { login: "picker.s10", first: "Sardor", last: "Oʻninchiyev", roleCode: "PICKER", phone: "918770102" };
const MARKER = { login: "marker.s10", first: "Zilola", last: "Oʻninchiyeva", roleCode: "MARKER", phone: "918770103" };
const DATE = shift(today(), -1); // boshlangʻich qoldiq sanasi — kecha

// ===== Fayl maʼlumoti (kutilgan raqamlar shundan hisoblanadi) =====
const N_PRODUCTS = 300;
const N_CUSTOMERS = 120;
const N_SUPPLIERS = 30;
const pad = (n: number, w = 3) => String(n).padStart(w, "0");

const products = Array.from({ length: N_PRODUCTS }, (_, k) => ({
  code: String(91_000_001 + k),
  name: `Zz-10 Tabletka ${pad(k + 1)}`,
  barcode: ean13(`478009100${pad(k + 1)}`),
}));
const customers = Array.from({ length: N_CUSTOMERS }, (_, k) => ({ tin: String(310_100_001 + k), name: `Zz-10 Mijoz ${pad(k + 1)}` }));
const suppliers = Array.from({ length: N_SUPPLIERS }, (_, k) => ({
  tin: String(310_102_001 + k),
  name: `Zz-10 Taʼminotchi ${pad(k + 1)}`,
}));

/** Har mahsulotda 2 partiya; muddat oy oxiri — «09.2029» va toʻliq sana bir xil kunni bersin. */
const goods = products.flatMap((p, k) =>
  [0, 1].map((b) => ({
    p,
    batch: `Z10-${pad(k + 1)}-${b + 1}`,
    expiry: b === 0 ? "2029-09-30" : "2030-03-31",
    cost: BigInt(123_456 + k * 7_919 + b * 1_011), // 1 234,56 dan ~24 000 gacha, tiyinli
    qty: b === 0 ? 1_200 + k : 7 + (k % 50),
  })),
);

type Debt = { tin: string; name: string; amount: bigint; due: string | null; ref: string };
/** Har kontragentga bittadan, birinchi `extra` tasiga ikkinchi hujjat; har 10-qator — avans (manfiy). */
function debts(list: { tin: string; name: string }[], extra: number, base: bigint, prefix: string): Debt[] {
  return [...list, ...list.slice(0, extra)].map((c, k) => {
    const advance = k % 10 === 9;
    const v = base + BigInt(k) * 98_765n;
    return { ...c, amount: advance ? -v : v, due: advance ? null : "2027-12-15", ref: `${prefix}-${pad(k + 1)}` };
  });
}
const customerDebts = debts(customers, 30, 150_000_055n, "SU");
const supplierDebts = debts(suppliers, 10, 420_000_033n, "HF");
const CASH0 = 350_000_075n; // 3 500 000,75
const BANK0 = 12_000_000_099n; // 120 000 000,99

const sum = (xs: bigint[]) => xs.reduce((s, x) => s + x, 0n);
const partySum = (list: Debt[], tin: string) => sum(list.filter((d) => d.tin === tin).map((d) => d.amount));
const FILE: Record<Section, { rows: number; qty: number; amount: bigint }> = {
  GOODS: { rows: goods.length, qty: goods.reduce((s, g) => s + g.qty, 0), amount: sum(goods.map((g) => g.cost * BigInt(g.qty))) },
  CUSTOMER_DEBT: { rows: customerDebts.length, qty: 0, amount: sum(customerDebts.map((d) => d.amount)) },
  SUPPLIER_DEBT: { rows: supplierDebts.length, qty: 0, amount: sum(supplierDebts.map((d) => d.amount)) },
  MONEY: { rows: 2, qty: 0, amount: CASH0 + BANK0 },
};
const SECTIONS: Section[] = ["GOODS", "CUSTOMER_DEBT", "SUPPLIER_DEBT", "MONEY"];

// Sotuv va toʻlovlar (koʻchirishdan keyin)
const SOLD = 5;
const PRICE = 299_999n; // 2 999,99
const SALE = PRICE * BigInt(SOLD);
const PAY = 123_456n; // mijozdan «1 234,56»
const PAY_SUPPLIER = 200_001n; // taʼminotchiga 2 000,01 (bankdan)

// ===== Fayl =====

const uz = (iso: string) => iso.split("-").reverse().join(".");
/** Bir kunning har xil yozilishi: «30.09.2029», «09.2029» (oy oxiri), ISO, Excel sanasi, «30/09/2029». */
function dateCell(iso: string, style: number): CellValue {
  return [uz(iso), uz(iso).slice(3), iso, { date: iso }, uz(iso).replaceAll(".", "/")][style % 5];
}

type Goods = (typeof goods)[number];
/** Mahsulot navbat bilan kod, shtrix-kod yoki nom boʻyicha; miqdor — «1 200» matn, oddiy matn yoki son. */
function goodsRow(g: Goods, i: number): CellValue[] {
  const by = i % 3;
  const qty = i % 4 === 0 ? String(g.qty).replace(/\B(?=(\d{3})+$)/, " ") : i % 4 === 1 ? String(g.qty) : g.qty;
  return [
    i % 2 ? BRANCH.name : BRANCH.code,
    WAREHOUSE,
    by === 0 ? g.p.code : "",
    by === 1 ? g.p.barcode : "",
    by === 2 ? g.p.name : "",
    "",
    g.batch,
    "",
    dateCell(g.expiry, i),
    typed(g.cost, i),
    qty,
    i % 5 ? "" : "yoʻq",
  ];
}
const debtRow = (d: Debt, i: number): CellValue[] => [
  BRANCH.code,
  d.tin,
  i % 2 ? d.name : "",
  typed(d.amount, i),
  d.due ? (i % 2 ? uz(d.due) : { date: d.due }) : "",
  d.ref,
];

const productRow = (p: { code: string; name: string; barcode: string }, ikpu = "03004001001000101"): CellValue[] => [
  p.code,
  p.name,
  "Zz-10 modda",
  "Zz-10 zavod",
  "Zz-10 toifa",
  p.barcode,
  ikpu,
  `FRM-${p.code}`,
  "12",
];
const partyRow = (c: { tin: string; name: string }, extra: CellValue[]): CellValue[] => [c.tin, c.name, ...extra];

/** Toʻgʻri faylda ham bor: katalogdagi xato qatorlar oʻtkazib yuboriladi (qolganlari koʻchadi). */
const BAD_PRODUCTS: CellValue[][] = [
  productRow({ code: "91000901", name: "Zz-10 xato: IKPU yoʻq", barcode: ean13("478009100901") }, ""),
  productRow({
    code: "91000902",
    name: "Zz-10 xato: shtrix-kod",
    barcode: "4780091009020" === ean13("478009100902") ? "4780091009021" : "4780091009020",
  }),
  productRow({ code: "91000903", name: "Zz-10 xato: takror shtrix-kod", barcode: products[0].barcode }),
  productRow({ code: "91000904", name: products[1].name, barcode: ean13("478009100904") }),
];
const BAD_CUSTOMERS: CellValue[][] = [
  partyRow({ tin: "31010999", name: "Zz-10 xato: 8 raqamli STIR" }, []),
  partyRow({ tin: customers[0].tin, name: "Zz-10 xato: takror STIR" }, []),
  partyRow({ tin: "310101999", name: "" }, []),
];

function book(withErrors: boolean): { sheets: SheetData[]; errors: { sheet: string; row: number; message: RegExp }[] } {
  const errors: { sheet: string; row: number; message: RegExp }[] = [];
  const sheets: SheetData[] = [
    {
      name: "Mahsulotlar",
      rows: [
        PRODUCT_HEAD,
        ...products.slice(0, 150).map((p) => productRow(p)),
        [],
        ...products.slice(150).map((p) => productRow(p)),
        ...BAD_PRODUCTS,
      ],
    },
    {
      name: "Mijozlar",
      rows: [CUSTOMER_HEAD, ...customers.map((c) => partyRow(c, ["Dorixona", "", "Sinov koʻchasi 1", "+998901234567"])), ...BAD_CUSTOMERS],
    },
    { name: "Taʼminotchilar", rows: [SUPPLIER_HEAD, ...suppliers.map((c) => partyRow(c, ["", "Zavod koʻchasi 2", ""]))] },
    {
      name: "Tovar",
      // Boʻsh qator oʻrtada, «Jami» qatori oxirida — maʼlumot emas
      rows: [GOODS_HEAD, ...goods.slice(0, 300).map(goodsRow), [], ...goods.slice(300).map((g, i) => goodsRow(g, i + 300))],
    },
    { name: "Mijozlar qarzi", rows: [DEBT_HEAD("Mijoz"), ...customerDebts.map(debtRow)] },
    { name: "YB qarzi", rows: [DEBT_HEAD("Yetkazib beruvchi"), ...supplierDebts.map(debtRow)] },
    { name: "Kassa va bank", rows: [MONEY_HEAD, [BRANCH.code, KASSA, "3 500 000,75"], [BRANCH.code, BANK, 120_000_000.99]] },
  ];
  const at = (name: string) => sheets.find((s) => s.name === name)!;
  if (withErrors) {
    const bad = (name: string, row: CellValue[], message: RegExp) => {
      const s = at(name);
      s.rows.push(row);
      errors.push({ sheet: name, row: s.rows.length, message });
    };
    // Tovar: 0-ustun filial, 1 ombor, 2 kod, 6 partiya, 8 muddat, 9 tannarx, 10 soni
    const line = (patch: Record<number, CellValue>) => {
      const r = goodsRow({ ...goods[0], batch: `XATO-${at("Tovar").rows.length}` }, 0);
      for (const [k, v] of Object.entries(patch)) r[Number(k)] = v;
      return r;
    };
    bad("Tovar", line({ 0: "YOQ" }), /Filial topilmadi.*«YOQ»/);
    bad("Tovar", line({ 1: "Yoʻq ombor" }), /Ombor topilmadi: «Yoʻq ombor»/);
    bad("Tovar", line({ 2: "99999999" }), /Mahsulot topilmadi: «99999999»/);
    bad("Tovar", line({ 6: "" }), /Partiya .*kiritilmagan/);
    bad("Tovar", line({ 8: "" }), /Yaroqlilik muddati kiritilmagan/);
    bad("Tovar", line({ 8: "31.02.2029" }), /Sana notoʻgʻri: «31\.02\.2029»/);
    bad("Tovar", line({ 8: "kelasi yil" }), /Sana notoʻgʻri: «kelasi yil»/);
    bad("Tovar", line({ 9: "" }), /Tannarx kiritilmagan/);
    bad("Tovar", line({ 9: "12,5,0" }), /Summa notoʻgʻri: «12,5,0»/);
    bad("Tovar", line({ 9: "-100" }), /Summa notoʻgʻri: «-100»/);
    bad("Tovar", line({ 10: "" }), /Soni kiritilmagan/);
    bad("Tovar", line({ 10: "1,5" }), /butun musbat son.*«1,5»/);
    bad("Tovar", line({ 10: 2.5 }), /butun musbat son.*«2\.5»/);
    bad("Tovar", line({ 10: "0" }), /butun musbat son.*«0»/);
    bad("Tovar", line({ 10: -3 }), /butun musbat son.*«-3»/);
    bad("Mijozlar qarzi", [BRANCH.code, "399999999", "", "1000", "", ""], /Kontragent topilmadi: «399999999»/);
    bad("Mijozlar qarzi", [BRANCH.code, customers[0].tin, "", "ming soʻm", "", ""], /Summa notoʻgʻri: «ming soʻm»/);
    bad("Mijozlar qarzi", [BRANCH.code, customers[0].tin, "", "0,00", "", ""], /Summa kiritilmagan yoki nol/);
    bad("Mijozlar qarzi", [BRANCH.code, customers[0].tin, "", "99999999999999999", "", ""], /Summa notoʻgʻri/);
    bad("Mijozlar qarzi", [BRANCH.code, customers[0].tin, "", "1000", "32.13.2027", ""], /Sana notoʻgʻri: «32\.13\.2027»/);
    bad("Mijozlar qarzi", ["", customers[0].tin, "", "1000", "", ""], /Filial koʻrsatilmagan/);
    bad("YB qarzi", [BRANCH.code, customers[5].tin, "", "1000", "", ""], /yetkazib beruvchi sifatida belgilanmagan/);
    bad("Kassa va bank", [BRANCH.code, "Yoʻq kassa", "1000"], /Hisob topilmadi: «Yoʻq kassa»/);
    bad("Kassa va bank", [BRANCH.code, KASSA, "-1000"], /manfiy boʻlmaydi/);
    bad("Kassa va bank", [BRANCH.code, KASSA, "1000"], /ikki marta bor/);
  }
  at("Tovar").rows.push(["", "", "", "", "Jami", "", "", "", "", "", FILE.GOODS.qty, ""]);
  at("Mijozlar qarzi").rows.push(["", "", "Jami", plain(FILE.CUSTOMER_DEBT.amount), "", ""]);
  return { sheets, errors };
}

const good = book(false);
const GOOD: Upload = { name: "zz10-kochirish.xlsx", bytes: xlsx(good.sheets) };
const GOODS_ONLY: Upload = { name: "zz10-tovar.xlsx", bytes: xlsx(good.sheets.filter((s) => s.name === "Tovar")) };
const PLAN = [plan("PRODUCTS", "Mahsulotlar"), plan("CUSTOMERS", "Mijozlar"), plan("SUPPLIERS", "Taʼminotchilar")];

// ===== Yordamchilar =====

type Ids = { branch: number; warehouse: number; kassa: number; bank: number };
async function ids(a: Api): Promise<Ids> {
  const branch = (await a.get<{ id: number; name: string }[]>("/api/branches")).find((b) => b.name === BRANCH.name)?.id;
  expect(branch, "ssenariy-10 filiali").toBeTruthy();
  const wh = (await a.get<{ id: number; name: string }[]>(`/api/warehouses?branchId=${branch}`)).find((w) => w.name === WAREHOUSE)?.id;
  const accounts = await a.get<{ id: number; name: string }[]>(`/api/money-accounts?branchId=${branch}`);
  const out = {
    branch,
    warehouse: wh,
    kassa: accounts.find((x) => x.name === KASSA)?.id,
    bank: accounts.find((x) => x.name === BANK)?.id,
  };
  for (const [k, v] of Object.entries(out)) expect(v, `tayyorlov: ${k}`).toBeTruthy();
  return out as Ids;
}

type StockRow = { productCode: string; batchNumber: string; qty: number; cost: string | null; expiryDate: string };
async function stock(a: Api, branch: number): Promise<StockRow[]> {
  const out: StockRow[] = [];
  for (let page = 0; ; page++) {
    const r = await a.get<{ items: StockRow[]; total: number }>(`/api/stock?branchId=${branch}&page=${page}&size=200`);
    out.push(...r.items);
    if (r.items.length === 0 || out.length >= r.total) return out.filter((x) => x.qty > 0);
  }
}

type DebtReport = { rows: { counterpartyId: number; tin: string; buckets: { debt: string; advance: string } }[] };
const debtOf = (a: Api, side: "customers" | "suppliers", branch: number) => a.get<DebtReport>(`/api/debts/${side}?branchId=${branch}`);
const net = (r: DebtReport["rows"][number]) => cents(r.buckets.debt) - cents(r.buckets.advance);

async function balance(a: Api, branch: number, account: number): Promise<bigint> {
  return cents(
    (await a.get<{ id: number; balance: string }[]>(`/api/money-accounts?branchId=${branch}`)).find((x) => x.id === account)?.balance,
  );
}

type OpeningRow = { id: number; status: string; warehouseId?: number };
const goodsDocs = async (a: Api, branch: number) =>
  (await a.get<{ items: OpeningRow[] }>(`/api/opening-balances?branchId=${branch}&size=200`)).items;
const financeDocs = (a: Api, branch: number) => a.get<(OpeningRow & { kind: Section })[]>(`/api/opening-finance?branchId=${branch}`);

/** Qoldiq, qarz va pulga hali hech narsa yozilmagan (xato fayl yoki qoralama). */
async function expectNothingPosted(a: Api, i: Ids, what: string) {
  expect(await stock(a, i.branch), `${what}: qoldiq yoʻq`).toHaveLength(0);
  expect((await debtOf(a, "customers", i.branch)).rows, `${what}: mijoz qarzi yoʻq`).toHaveLength(0);
  expect((await debtOf(a, "suppliers", i.branch)).rows, `${what}: taʼminotchi qarzi yoʻq`).toHaveLength(0);
  expect([await balance(a, i.branch, i.kassa), await balance(a, i.branch, i.bank)], `${what}: kassa va bank 0`).toEqual([0n, 0n]);
}

/** Qoldiq = fayl: har partiya dona, tannarx va muddat (tiyinigacha). */
async function expectStockIsFile(a: Api, branch: number, what: string, sold: Map<string, number> = new Map()) {
  const show = (code: string, batch: string, qty: number, cost: bigint, expiry: string) =>
    `${code}|${batch}|${qty}|${plain(cost)}|${expiry}`;
  const expected = goods.map((g) => show(g.p.code, g.batch, g.qty - (sold.get(g.batch) ?? 0), g.cost, g.expiry)).sort();
  const actual = (await stock(a, branch)).map((r) => show(r.productCode, r.batchNumber, r.qty, cents(r.cost), r.expiryDate)).sort();
  expect(actual, `${what}: qoldiq = fayl`).toEqual(expected);
}

async function expectReconciled(a: Api, run: number, sections: Section[], status: string) {
  const r = await reconcile(a, run);
  expect(r.match, `solishtirish: ${JSON.stringify(r.rows)}`).toBe(true);
  expect(r.rows.map((x) => x.section).sort()).toEqual([...sections].sort());
  for (const x of r.rows) {
    const f = FILE[x.section];
    expect([x.sourceRows, x.programRows], `${x.section}: qatorlar`).toEqual([f.rows, f.rows]);
    expect([x.sourceQty, x.programQty], `${x.section}: dona`).toEqual([f.qty, f.qty]);
    expect([cents(x.sourceAmount), cents(x.programAmount)], `${x.section}: summa`).toEqual([f.amount, f.amount]);
    expect(x.documentStatus, `${x.section}: hujjat holati`).toBe(status);
  }
}

/** Fayl jami (ustaning oʻz hisobi) = test hisobi. */
function expectSections(run: Run) {
  const got = run.opening.flatMap((o) => o.sections);
  for (const s of got) {
    expect([s.rows, s.qty, cents(s.amount)], `tekshirish: ${s.section}`).toEqual([
      FILE[s.section].rows,
      FILE[s.section].qty,
      FILE[s.section].amount,
    ]);
  }
  return got.map((s) => s.section).sort();
}

async function openFiles(page: Page, file: Upload) {
  await page.goto("/settings/migration");
  await expect(page.getByRole("heading", { name: "Koʻchish ustasi", level: 1 })).toBeVisible();
  // Tarix jadvalida ham «100+ shabloni» bor (avvalgi koʻchirishlar) — tanlov birinchi
  await page.getByText("100+ shabloni", { exact: true }).first().click();
  await page.getByLabel(/^Koʻchirish sanasi\s*\*?$/).fill(uz(DATE));
  await page.getByRole("button", { name: "Davom etish" }).click();
  await page.getByLabel("Fayl tanlash").setInputFiles({ name: file.name, mimeType: XLSX_MIME, buffer: file.bytes });
  await expect(page.getByText(file.name).first()).toBeVisible({ timeout: 30_000 });
  await expect(page.getByText("7 ta varaq")).toBeVisible();
  await page.getByRole("button", { name: "Tekshirish", exact: true }).click();
}

const st: { first?: Applied; last?: Applied; cancelledGoods?: number } = {};
let flagBefore: boolean | undefined;

test.beforeAll(async () => {
  const c = await ceo();
  flagBefore = await flag(c);
  await setFlag(c, true);
  await c.dispose();
});

test.afterAll(async () => {
  // Yiqilsa ham kalit avvalgi holatiga; bu yerdagi xato asl xatoni koʻmmasin
  if (flagBefore === undefined) return;
  try {
    const c = await ceo();
    try {
      await setFlag(c, flagBefore);
    } finally {
      await c.dispose();
    }
  } catch (e) {
    console.warn("ssenariy-10 afterAll: kalit tiklanmadi —", e);
  }
});

// =====================================================================================================================

test("Tayyorlov (CEO, API): yangi filial, ombor, kassa, bank, ombor mudiri, yigʻuvchi, markirovkachi", async () => {
  const c = await ceo();
  const b = await c.post<{ id: number }>("/api/branches", {
    code: BRANCH.code,
    name: BRANCH.name,
    legalName: "Zz-10 Koʻchirish MChJ",
    tin: BRANCH.tin,
    address: "Sinov koʻchasi 10",
  });
  await c.post("/api/warehouses", { branchId: b.id, name: WAREHOUSE, address: "Sinov koʻchasi 10" });
  await c.post("/api/money-accounts", { branchId: b.id, kind: "CASH", name: KASSA });
  await c.post("/api/money-accounts", {
    branchId: b.id,
    kind: "BANK",
    name: BANK,
    bankName: "E2E bank",
    accountNo: "20208000900000000010",
  });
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
  const i = await ids(c);
  await expectNothingPosted(c, i, "yangi filial");
  // Ombor mudiri ustani ishlata olmaydi (migration.run — Direktor)
  const k = await as(KEEPER.login, PASSWORD);
  expect((await checkRaw(k, [GOODS_ONLY], [], DATE)).status, "ombor mudiri — ruxsat yoʻq").toBe(403);
  await k.dispose();
  await c.dispose();
});

test("Xato fayl: har xato oʻz qatorida va tushunarli; qoʻllash yopiq (UI va API) — hech narsa yozilmaydi", async ({ page }) => {
  test.setTimeout(180_000);
  const bad = book(true);
  const file: Upload = { name: "zz10-xatoli.xlsx", bytes: xlsx(bad.sheets) };
  const c = await ceo();
  const i = await ids(c);
  const run = await check(c, [file], PLAN, DATE);
  expect(run.canApply, "xato bor — qoʻllab boʻlmaydi").toBe(false);
  const got = run.opening.flatMap((o) => o.errors);
  for (const e of bad.errors) {
    const m = got.filter((x) => x.sheet === e.sheet && x.row === e.row);
    expect(m, `${e.sheet}, ${e.row}-qator: bitta xato (${e.message}); bor: ${JSON.stringify(m)}`).toHaveLength(1);
    expect(m[0].message, `${e.sheet}, ${e.row}-qator`).toMatch(e.message);
  }
  expect(got.length, `ortiqcha xato yoʻq: ${JSON.stringify(got.slice(0, 40))}`).toBe(bad.errors.length);
  // Toʻgʻri qatorlar jami — xato qatorlarsiz
  expect(expectSections(run)).toEqual([...SECTIONS].sort());

  const refused = await applyRaw(c, run.id, [file], PLAN, "POST");
  expect([refused.status, problem(refused).code], refused.body.slice(0, 500)).toEqual([400, "openingImport.hasErrors"]);
  // Tekshirilmagan fayl oʻsha koʻchirish bilan qoʻllanmaydi
  const swapped = await applyRaw(c, run.id, [GOOD], PLAN, "DRAFT");
  expect([swapped.status, problem(swapped).code], swapped.body.slice(0, 500)).toEqual([400, "migration.filesChanged"]);

  await loginAs(page, CEO_LOGIN, CEO_PASSWORD);
  await openFiles(page, file);
  await expect(page.getByText("Qoldiq yoki qarzda xato bor")).toBeVisible({ timeout: 90_000 });
  await expect(page.getByRole("button", { name: "Qoʻllash", exact: true })).toBeDisabled();

  const found = await c.get<{ items: { code: string }[] }>(`/api/products?q=${products[0].code}`);
  expect(
    found.items.filter((p) => p.code === products[0].code),
    "mahsulot ham yaratilmadi (bitta tranzaksiya)",
  ).toHaveLength(0);
  expect(await goodsDocs(c, i.branch), "BQ yoʻq").toHaveLength(0);
  expect(await financeDocs(c, i.branch), "BQ (pul) yoʻq").toHaveLength(0);
  await expectNothingPosted(c, i, "xato fayl");
  await c.dispose();
});

test("Toʻgʻri fayl (UI): 300 mahsulot, 600 tovar qatori → «Qoʻllash» ikki marta — bitta qoralama toʻplami → «Hammasi toʻgʻri koʻchdi»", async ({
  page,
}) => {
  test.setTimeout(240_000);
  const c = await ceo();
  const i = await ids(c);
  await loginAs(page, CEO_LOGIN, CEO_PASSWORD);
  await openFiles(page, GOOD);
  await expect(page.getByText("Qoldiq va qarz tayyor")).toBeVisible({ timeout: 90_000 });
  await page.getByText("Qoralama sifatida", { exact: true }).click();
  await page.getByRole("button", { name: "Qoʻllash", exact: true }).click();
  const dialog = page.getByRole("dialog", { name: "Koʻchirishni qoʻllaysizmi?" });
  await dialog.getByRole("button", { name: "Qoʻllash", exact: true }).dblclick();
  await expect(page.getByText("Koʻchirish qoʻllandi — qoralamalar yaratildi").first()).toBeVisible({ timeout: 90_000 });
  await page.getByRole("button", { name: "Solishtirish", exact: true }).click();
  await expect(page.getByText("Hammasi toʻgʻri koʻchdi")).toBeVisible({ timeout: 30_000 });

  const runs = await c.get<{ id: number; status: string; files: string[] }[]>("/api/migration/runs");
  const applied = runs.filter((r) => r.files.includes(GOOD.name) && r.status !== "CHECKED");
  expect(
    applied.map((r) => r.status),
    "ikki marta bosish — bitta qoʻllash",
  ).toEqual(["APPLIED"]);
  await expectReconciled(c, applied[0].id, SECTIONS, "DRAFT");
  expect(
    (await goodsDocs(c, i.branch)).map((d) => d.status),
    "bitta tovar qoralamasi",
  ).toEqual(["DRAFT"]);
  expect((await financeDocs(c, i.branch)).map((d) => `${d.kind} ${d.status}`).sort(), "har pul turiga bitta qoralama").toEqual([
    "CUSTOMER_DEBT DRAFT",
    "MONEY DRAFT",
    "SUPPLIER_DEBT DRAFT",
  ]);
  // Katalog: xato qatorlar oʻtkazib yuborilgan, qolganlari toʻliq
  for (const [q, role, n] of [
    ["Zz-10 Mijoz", "CUSTOMER", N_CUSTOMERS],
    ["Zz-10 Taʼminotchi", "SUPPLIER", N_SUPPLIERS],
  ] as const) {
    const list = await c.get<{ items: { name: string }[] }>(`/api/counterparties?role=${role}&q=Zz-10&size=200`);
    expect(new Set(list.items.map((x) => x.name).filter((x) => x.startsWith(q))).size, `${role} soni`).toBe(n);
  }
  await expectNothingPosted(c, i, "qoralama");
  await c.dispose();
});

test("Shu fayl yana (API): «allaqachon koʻchirilgan» ogohlantirishi; takror karta yoʻq; ikki parallel «Qoʻllash» — bittasi; qoralama almashadi", async () => {
  test.setTimeout(180_000);
  const c = await ceo();
  const i = await ids(c);
  const before = [...(await goodsDocs(c, i.branch)), ...(await financeDocs(c, i.branch))].map((d) => d.id).sort();
  const run = await check(c, [GOOD], PLAN, DATE);
  expect(run.files[0].prior?.status, "avvalgi koʻchirish koʻrsatiladi").toBe("APPLIED");
  expect(run.canApply).toBe(true);
  expect(expectSections(run)).toEqual([...SECTIONS].sort());

  const [x, y] = await Promise.all([applyRaw(c, run.id, [GOOD], PLAN, "DRAFT"), applyRaw(c, run.id, [GOOD], PLAN, "DRAFT")]);
  expect([x.status, y.status].sort(), `bittasi oʻtadi: ${x.body.slice(0, 300)} | ${y.body.slice(0, 300)}`).toEqual([200, 409]);
  // Parallel: qulf band — «qoʻllanmoqda», birinchisi tugagan boʻlsa — «allaqachon qoʻllangan»
  expect(["migration.applyInProgress", "migration.alreadyApplied"]).toContain(problem(x.status === 409 ? x : y).code);
  st.first = JSON.parse(x.status === 200 ? x.body : y.body) as Applied;
  expect(
    st.first.catalog.map((s) => [s.kind, s.rows, s.created]),
    "mavjud kartalar takrorlanmaydi",
  ).toEqual([
    ["PRODUCTS", N_PRODUCTS + BAD_PRODUCTS.length, 0],
    ["CUSTOMERS", N_CUSTOMERS + BAD_CUSTOMERS.length, 0],
    ["SUPPLIERS", N_SUPPLIERS, 0],
  ]);
  const after = [...(await goodsDocs(c, i.branch)), ...(await financeDocs(c, i.branch))].map((d) => d.id).sort();
  expect(after, "yangi hujjat yoʻq — oʻsha qoralamalar").toEqual(before);
  await expectReconciled(c, st.first.runId, SECTIONS, "DRAFT");
  await expectNothingPosted(c, i, "ikkinchi yuklash");
  await c.dispose();
});

test("Qoralamani bekor qilish → oʻtkazib boʻlmaydi → fayl yana → yangi qoralama → oʻtkazish (ikki parallel — bittasi); qoldiq, qarz, pul = fayl", async () => {
  test.setTimeout(240_000);
  const c = await ceo();
  const i = await ids(c);
  const draft = st.first!.documents.find((d) => d.section === "GOODS")!;
  await c.post(`/api/opening-balances/${draft.id}/cancel`, { reason: "Ssenariy-10: qoralama bekor" });
  expect((await c.raw(`/api/opening-balances/${draft.id}/post`)).status, "bekor qilingan qoralama oʻtmaydi").toBe(409);

  const run = await check(c, [GOOD], PLAN, DATE);
  st.last = await apply(c, run.id, [GOOD], PLAN, "DRAFT");
  const fresh = st.last.documents.find((d) => d.section === "GOODS")!;
  expect(fresh.id, "bekor qilingani tirilmaydi — yangi hujjat").not.toBe(draft.id);

  for (const d of st.last.documents) {
    const url = d.section === "GOODS" ? `/api/opening-balances/${d.id}/post` : `/api/opening-finance/${d.id}/post`;
    const [x, y] = await Promise.all([c.raw(url), c.raw(url)]);
    expect([x.status, y.status].sort(), `${d.section}: ikki parallel oʻtkazish — bittasi: ${y.body.slice(0, 200)}`).toEqual([200, 409]);
  }
  await expectStockIsFile(c, i.branch, "oʻtkazilgandan keyin");
  await expectReconciled(c, st.last.runId, SECTIONS, "POSTED");
  await c.dispose();
});

test("Oʻtkazilgandan keyin: shu fayl yana — rad; pul BQ bekor boʻlmaydi; tovar BQ bekor → qoldiq 0 → tovar varagʻi qayta oʻtkaziladi", async () => {
  test.setTimeout(240_000);
  const c = await ceo();
  const i = await ids(c);
  const again = await check(c, [GOOD], PLAN, DATE);
  expect(again.canApply, "ikkinchi marta oʻtkazib boʻlmaydi").toBe(false);
  expect(
    again.opening
      .flatMap((o) => o.errors)
      .map((e) => e.sheet)
      .sort(),
    "toʻrt varaqda ham «allaqachon oʻtkazilgan»",
  ).toEqual(["Kassa va bank", "Mijozlar qarzi", "Tovar", "YB qarzi"]);
  const refused = await applyRaw(c, again.id, [GOOD], PLAN, "POST");
  expect([refused.status, problem(refused).code]).toEqual([400, "openingImport.hasErrors"]);
  await expectStockIsFile(c, i.branch, "rad etilgan takrordan keyin");

  const money = st.last!.documents.find((d) => d.section === "MONEY")!;
  expect((await c.raw(`/api/opening-finance/${money.id}/cancel`, { reason: "Ssenariy-10" })).status, "oʻtkazilgan pul BQ").toBe(409);

  const doc = st.last!.documents.find((d) => d.section === "GOODS")!;
  const reason = { reason: "Ssenariy-10: qayta koʻchirish" };
  const [x, y] = await Promise.all([
    c.raw(`/api/opening-balances/${doc.id}/cancel`, reason),
    c.raw(`/api/opening-balances/${doc.id}/cancel`, reason),
  ]);
  expect([x.status, y.status].sort(), "ikki parallel bekor qilish — bittasi").toEqual([200, 409]);
  expect(await stock(c, i.branch), "bekor qilindi — qoldiq 0").toHaveLength(0);

  const run = await check(c, [GOODS_ONLY], [], DATE);
  expect(run.canApply, JSON.stringify(run.opening.flatMap((o) => o.errors).slice(0, 5))).toBe(true);
  const r = await apply(c, run.id, [GOODS_ONLY], [], "POST");
  expect(r.status).toBe("POSTED");
  await expectReconciled(c, run.id, ["GOODS"], "POSTED");
  await expectStockIsFile(c, i.branch, "qayta oʻtkazilgandan keyin");
  await c.dispose();
});

test("Koʻchgan qoldiqdan sotuv 5 dona, mijoz toʻlovi «1 234,56» (kassa), taʼminotchiga 2 000,01 (bank)", async () => {
  test.setTimeout(180_000);
  const c = await ceo();
  const i = await ids(c);
  const product = (await c.get<{ items: { id: number; code: string }[] }>(`/api/products?q=${products[0].code}`)).items.find(
    (p) => p.code === products[0].code,
  )!.id;
  const party = async (side: "customers" | "suppliers", tin: string) =>
    (await debtOf(c, side, i.branch)).rows.find((r) => r.tin === tin)!.counterpartyId;
  const customer = await party("customers", customers[0].tin);
  const supplier = await party("suppliers", suppliers[0].tin);
  const base = (await c.get<{ id: number; base: boolean }[]>("/api/price-types")).find((t) => t.base)!.id;
  const no = await c.post<{ id: number }>("/api/price-changes", {
    branchId: i.branch,
    effectiveFrom: today(),
    note: "Ssenariy-10",
    lines: [{ productId: product, priceTypeId: base, newPrice: plain(PRICE) }],
  });
  await c.post(`/api/price-changes/${no.id}/submit`, {});

  type Order = { id: number; status: string; total: string; lines: { id: number }[] };
  const draft = await c.post<Order>("/api/orders", {
    warehouseId: i.warehouse,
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
  await k.post(`${url}/assign-picker`, { pickerId: picker!.id, reason: "Ssenariy-10" });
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
  // Kalit yoqiq — topshirish rasm va ism bilan
  const proof = new FormData();
  const png = Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==", "base64");
  proof.append("photos", new File([new Uint8Array(png)], "topshirish.png", { type: "image/png" }));
  proof.append("receiverName", "Zz-10 Xaridor");
  const handed = await c.multipart(`/api/trips/pickup/${draft.id}/handover-proof`, proof);
  expect(handed.status, handed.body.slice(0, 500)).toBe(200);
  expect((await c.get<Order>(url)).status).toBe("DELIVERED");

  const pay = await c.post<{ id: number; amount: string }>("/api/payments/customer", {
    branchId: i.branch,
    customerId: customer,
    accountId: i.kassa,
    amount: "1 234,56",
  });
  expect(cents(pay.amount)).toBe(PAY);
  await c.post(`/api/payments/customer/${pay.id}/post`, {});
  const out = await c.post<{ id: number }>("/api/payments/supplier", {
    branchId: i.branch,
    supplierId: supplier,
    accountId: i.bank,
    amount: plain(PAY_SUPPLIER),
  });
  await c.post(`/api/payments/supplier/${out.id}/send`);
  await c.post(`/api/payments/supplier/${out.id}/approve`, {});
  await c.dispose();
});

test("SOLISHTIRISH (API, tiyinigacha): qoldiq = jurnal = fayl − sotuv; mijoz va taʼminotchi qarzi = fayl ± hujjatlar; kassa va bank", async () => {
  test.setTimeout(180_000);
  const c = await ceo();
  const i = await ids(c);

  // 1) Qoldiq = fayl − sotuv (muddati yaqin partiyadan), har partiya
  await expectStockIsFile(c, i.branch, "yakun", new Map([[goods[0].batch, SOLD]]));

  // 2) Qoldiq = jurnal: sotilgan mahsulot va har 25-mahsulot (bekor qilingan BQ ham jurnalda — jami nolga teng)
  type Card = { total: number; moves: { in: number; out: number }[] };
  for (let k = 0; k < N_PRODUCTS; k += 25) {
    const p = (await c.get<{ items: { id: number; code: string }[] }>(`/api/products?q=${products[k].code}`)).items.find(
      (x) => x.code === products[k].code,
    )!;
    const card = await c.get<Card>(`/api/stock/product-card/${p.id}?branchId=${i.branch}`);
    expect(
      card.moves.reduce((s, m) => s + m.in - m.out, 0),
      `${products[k].name}: jurnal = qoldiq`,
    ).toBe(card.total);
    expect(card.total, `${products[k].name}: qoldiq = fayl`).toBe(goods[2 * k].qty + goods[2 * k + 1].qty - (k === 0 ? SOLD : 0));
  }

  // 3) Qarz: har kontragent = fayl ± keyingi hujjatlar
  for (const [side, list, file, first, change] of [
    ["customers", customers, customerDebts, customers[0].tin, SALE - PAY],
    ["suppliers", suppliers, supplierDebts, suppliers[0].tin, -PAY_SUPPLIER],
  ] as const) {
    const rows = (await debtOf(c, side, i.branch)).rows;
    const expected = list.map((p) => `${p.tin} ${plain(partySum(file, p.tin) + (p.tin === first ? change : 0n))}`).sort();
    expect(rows.map((r) => `${r.tin} ${plain(net(r))}`).sort(), `${side}: qarz = fayl ± hujjatlar`).toEqual(expected);
    // Akt sverka: birinchi kontragent
    const id = rows.find((r) => r.tin === first)!.counterpartyId;
    const act = await c.get<{ opening: string; closing: string; debitTotal: string; creditTotal: string }>(
      `/api/debts/${side}/${id}/act?branchId=${i.branch}&from=${RUN_DAY}&to=${today()}`,
    );
    expect(cents(act.closing), `${side}: akt yakuni`).toBe(partySum(file, first) + change);
    expect(cents(act.opening) + cents(act.debitTotal) - cents(act.creditTotal), `${side}: akt arifmetikasi`).toBe(cents(act.closing));
  }

  // 4) Kassa va bank: davr boshi (kecha) = fayl, tushum − chiqim = toʻlovlar
  type Statement = { opening: string; income: string; expense: string; closing: string };
  for (const [account, open, income, expense] of [
    [i.kassa, CASH0, PAY, 0n],
    [i.bank, BANK0, 0n, PAY_SUPPLIER],
  ] as const) {
    const s = await c.get<Statement>(`/api/money-accounts/${account}/statement?from=${shift(DATE, 1)}&to=${today()}`);
    expect([cents(s.opening), cents(s.income), cents(s.expense), cents(s.closing)], "hisob koʻchirmasi").toEqual([
      open,
      income,
      expense,
      open + income - expense,
    ]);
    expect(await balance(c, i.branch, account), "hisob qoldigʻi = koʻchirma").toBe(open + income - expense);
  }
  await c.dispose();
});
