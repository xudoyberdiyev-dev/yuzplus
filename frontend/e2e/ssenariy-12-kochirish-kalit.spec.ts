import { expect, test, type Page } from "@playwright/test";
import {
  applyRaw,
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
  plain,
  plan,
  problem,
  PRODUCT_HEAD,
  reconcile,
  setFlag,
  shift,
  SUPPLIER_HEAD,
  today,
  xlsx,
  XLSX_MIME,
  type Api,
  type CellValue,
  type Raw,
  type Section,
  type SheetData,
  type Upload,
} from "./kochirish";
import { loginAs } from "./login";

/**
 * Sinovchi xodim — 12-ssenariy: Koʻchish ustasi (`/settings/migration`) va «Yangi imkoniyatlar» kaliti — HAQIQIY server bilan.
 * 10/10b dan farqi: bu yerda kalitning oʻzi sinaladi (10/10b kalitni boshida yoqib qoʻyadi) va kichik fayl «Hammasini oʻtkazish»
 * rejimida UI orqali qoʻllanadi.
 *
 * Zanjir: kalit oʻchiq → usta koʻrinmaydi (havolalar yoʻq, sahifa «yoqilmagan»), usta API si 403 «feature.off», eski BQ importi ishlaydi →
 * kalit yoqiladi → ataylab xato fayl (kasr va chegaradan katta miqdor, 0, ulkan summa, qator summasi sigʻmaydi, «0» va boʻsh qarz,
 * boʻsh va faqat boʻsh joyli qator) — aniq qator xatolari, hech narsa yozilmaydi → toʻgʻri fayl (tovar + mijoz + taʼminotchi qarzi,
 * summalar vergul/nuqta/boʻsh joy/«soʻm» bilan) UI’da tekshiriladi, tasdiq oynasi ochiq turganda kalit OʻCHIRILADI — «Qoʻllash» rad,
 * hech narsa yozilmaydi → kalit yana yoqiladi → UI’da «Hammasini oʻtkazish», «Qoʻllash» ikki marta bosiladi — bitta oʻtkazish →
 * ikkinchi marta qoʻllash (shu run va yarim qolgan eski run) — rad, raqamlar oʻzgarmaydi → SOLISHTIRISH tiyinigacha: qoldiq = jurnal = fayl,
 * mijoz va taʼminotchi qarzi = fayl (akt sverka ham), ombor qiymati va qarz hisobotlari shu raqamlarga teng → kalit yana oʻchiriladi:
 * maʼlumot joyida, eski koʻrinish (qarz sahifasi, eski API) ishlaydi, usta yana yopiq.
 *
 * Kalit kompaniya boʻyicha — oxirida (yiqilsa ham, afterAll) avvalgi holatiga qaytariladi.
 */
test.describe.configure({ mode: "serial" });

const BRANCH = { code: "ZZK", name: "Zz-12 Kalit filiali", tin: "310109993" };
const WAREHOUSE = "Zz-12 ombor";
const DATE = shift(today(), -1);
const OFF_TEXT = /kompaniyada hali yoqilmagan|Koʻchish ustasi yoqilmagan/;

// ===== Fayl maʼlumoti (kutilgan raqamlar shundan) =====

const products = [1, 2, 3].map((k) => ({
  code: String(91_200_000 + k),
  name: `Zz-12 Sirop ${k}`,
  barcode: ean13(`47800912000${k}`),
}));
const customers = [1, 2, 3].map((k) => ({ tin: String(310_120_000 + k), name: `Zz-12 Mijoz ${k}` }));
const suppliers = [1, 2].map((k) => ({ tin: String(310_121_000 + k), name: `Zz-12 Taʼminotchi ${k}` }));

/** Har qator: fayldagi yozilishi (`costCell`, `qtyCell`) va kutilgan qiymat (`cost` tiyinda, `qty`). */
const goods = [
  {
    p: products[0],
    batch: "Z12-1-1",
    expiry: "2029-09-30",
    expiryCell: "30.09.2029" as CellValue,
    costCell: "1 234,56" as CellValue,
    cost: 123_456n,
    qtyCell: "1 200" as CellValue,
    qty: 1_200,
  },
  {
    p: products[0],
    batch: "Z12-1-2",
    expiry: "2030-03-31",
    expiryCell: { date: "2030-03-31" } as CellValue,
    costCell: "1.234,57" as CellValue,
    cost: 123_457n,
    qtyCell: 7 as CellValue,
    qty: 7,
  },
  {
    p: products[1],
    batch: "Z12-2-1",
    expiry: "2029-09-30",
    expiryCell: "09.2029" as CellValue,
    costCell: "1,234.58" as CellValue,
    cost: 123_458n,
    qtyCell: 35 as CellValue,
    qty: 35,
  },
  {
    p: products[1],
    batch: "Z12-2-2",
    expiry: "2030-03-31",
    expiryCell: "2030-03-31" as CellValue,
    costCell: "12\u00a0500,50 soʻm" as CellValue,
    cost: 1_250_050n,
    qtyCell: "  40  " as CellValue,
    qty: 40,
  },
  {
    p: products[2],
    batch: "Z12-3-1",
    expiry: "2029-09-30",
    expiryCell: "30/09/2029" as CellValue,
    costCell: 999.99 as CellValue,
    cost: 99_999n,
    qtyCell: "1 000" as CellValue,
    qty: 1_000,
  },
];

type Debt = { tin: string; cell: CellValue; amount: bigint; due: CellValue; ref: string };
const customerDebts: Debt[] = [
  { tin: customers[0].tin, cell: "2 000 000,05", amount: 200_000_005n, due: "15.12.2027", ref: "Z12-SU-1" },
  { tin: customers[0].tin, cell: "1.000,50", amount: 100_050n, due: { date: "2027-12-15" }, ref: "Z12-SU-2" },
  { tin: customers[1].tin, cell: 1_500_000.3, amount: 150_000_030n, due: "15.12.2027", ref: "Z12-SU-3" },
  { tin: customers[2].tin, cell: " 750 000 ", amount: 75_000_000n, due: "15.12.2027", ref: "Z12-SU-4" },
];
const supplierDebts: Debt[] = [
  { tin: suppliers[0].tin, cell: "3 000 000,33", amount: 300_000_033n, due: "15.12.2027", ref: "Z12-HF-1" },
  { tin: suppliers[0].tin, cell: "4,000.04", amount: 400_004n, due: "15.12.2027", ref: "Z12-HF-2" },
  { tin: suppliers[1].tin, cell: "(250 000,00)", amount: -25_000_000n, due: "", ref: "Z12-HF-3" }, // avans
];

const sum = (xs: bigint[]) => xs.reduce((s, x) => s + x, 0n);
const partySum = (list: Debt[], tin: string) => sum(list.filter((d) => d.tin === tin).map((d) => d.amount));
const FILE: Record<Exclude<Section, "MONEY">, { rows: number; qty: number; amount: bigint }> = {
  GOODS: { rows: goods.length, qty: goods.reduce((s, g) => s + g.qty, 0), amount: sum(goods.map((g) => g.cost * BigInt(g.qty))) },
  CUSTOMER_DEBT: { rows: customerDebts.length, qty: 0, amount: sum(customerDebts.map((d) => d.amount)) },
  SUPPLIER_DEBT: { rows: supplierDebts.length, qty: 0, amount: sum(supplierDebts.map((d) => d.amount)) },
};

const productRow = (p: (typeof products)[number]): CellValue[] => [
  p.code,
  p.name,
  "Zz-12 modda",
  "Zz-12 zavod",
  "Zz-12 toifa",
  p.barcode,
  "03004001001000103",
  `FRM-${p.code}`,
  "12",
];
const goodsRow = (g: (typeof goods)[number], i: number): CellValue[] => [
  i % 2 ? BRANCH.name : BRANCH.code,
  WAREHOUSE,
  i % 2 ? "" : g.p.code,
  i % 2 ? g.p.barcode : "",
  "",
  "",
  g.batch,
  "",
  g.expiryCell,
  g.costCell,
  g.qtyCell,
  "",
];
const debtRow = (d: Debt): CellValue[] => [BRANCH.code, d.tin, "", d.cell, d.due, d.ref];

function sheets(): SheetData[] {
  return [
    { name: "Mahsulotlar", rows: [PRODUCT_HEAD, productRow(products[0]), [], productRow(products[1]), productRow(products[2])] },
    {
      name: "Mijozlar",
      rows: [CUSTOMER_HEAD, ...customers.map((c) => [c.tin, c.name, "Dorixona", "", "Sinov koʻchasi 12", "+998901234512"])],
    },
    { name: "Taʼminotchilar", rows: [SUPPLIER_HEAD, ...suppliers.map((c) => [c.tin, c.name, "", "Zavod koʻchasi 12", ""])] },
    // Boʻsh qator oʻrtada — maʼlumot emas
    { name: "Tovar", rows: [GOODS_HEAD, ...goods.slice(0, 2).map(goodsRow), [], ...goods.slice(2).map((g, i) => goodsRow(g, i + 2))] },
    {
      name: "Mijozlar qarzi",
      rows: [DEBT_HEAD("Mijoz"), ...customerDebts.slice(0, 2).map(debtRow), [], ...customerDebts.slice(2).map(debtRow)],
    },
    { name: "YB qarzi", rows: [DEBT_HEAD("Yetkazib beruvchi"), ...supplierDebts.map(debtRow)] },
  ];
}

const GOOD: Upload = { name: "zz12-kalit.xlsx", bytes: xlsx(sheets()) };
const PLAN = [plan("PRODUCTS", "Mahsulotlar"), plan("CUSTOMERS", "Mijozlar"), plan("SUPPLIERS", "Taʼminotchilar")];

/** Ataylab xato fayl: toʻgʻri qatorlar + xato qatorlar (qaysi qatorda qanday xato kutiladi). */
function badBook() {
  const all = sheets();
  const at = (name: string) => all.find((s) => s.name === name)!;
  const errors: { sheet: string; row: number; message: RegExp; what: string }[] = [];
  const bad = (sheet: string, row: CellValue[], message: RegExp, what: string) => {
    at(sheet).rows.push(row);
    errors.push({ sheet, row: at(sheet).rows.length, message, what });
  };
  const line = (cost: CellValue, qty: CellValue) => {
    const r = goodsRow({ ...goods[0], batch: `Z12-XATO-${at("Tovar").rows.length}` }, 0);
    r[9] = cost;
    r[10] = qty;
    return r;
  };
  const QTY = /Soni — butun musbat son/;
  const AMOUNT = /Summa notoʻgʻri/;
  bad("Tovar", line("1000", "1.5"), QTY, "kasr miqdor «1.5»");
  bad("Tovar", line("1000", "1 200,5"), QTY, "kasr miqdor «1 200,5»");
  bad("Tovar", line("1000", 0.25), QTY, "kasr miqdor (Excel soni 0,25)");
  bad("Tovar", line("1000", 0), QTY, "miqdor 0 (Excel soni)");
  bad("Tovar", line("1000", "10 000 001"), QTY, "miqdor 10 mln dan katta");
  bad("Tovar", line("99 999 999 999 999 999", 1), AMOUNT, "tannarx bazaga sigʻmaydi");
  bad("Tovar", line("9 000 000 000 000", 10_000), AMOUNT, "qator summasi (tannarx × soni) bazaga sigʻmaydi");
  bad("Mijozlar qarzi", [BRANCH.code, customers[0].tin, "", 0, "", "Z12-0"], /Summa kiritilmagan yoki nol/, "qarz 0 (Excel soni)");
  bad("Mijozlar qarzi", [BRANCH.code, customers[0].tin, "", "   ", "", "Z12-BOSH"], /Summa kiritilmagan yoki nol/, "qarz faqat boʻsh joy");
  bad("Mijozlar qarzi", [BRANCH.code, customers[1].tin, "", 1e20, "", "Z12-ULKAN"], AMOUNT, "qarz 1e20 (Excel soni)");
  bad("YB qarzi", [BRANCH.code, suppliers[0].tin, "", "1234,56,78", "", "Z12-VERGUL"], AMOUNT, "ikki vergulli summa");
  // Faqat boʻsh joyli qator (koʻzga boʻsh) — xato emas, oʻtkazib yuborilishi kerak
  const blankAt = { sheet: "Tovar", row: at("Tovar").rows.length + 1 };
  at("Tovar").rows.push([" ", " ", "", "", "", "", " ", "", "", " ", " ", ""]);
  return { upload: { name: "zz12-xato.xlsx", bytes: xlsx(all) } as Upload, errors, blankAt };
}

// ===== Yordamchilar =====

const money = (c: bigint) => {
  const a = c < 0n ? -c : c;
  return `${c < 0n ? "-" : ""}${(a / 100n).toString().replace(/\B(?=(\d{3})+(?!\d))/g, "\u00a0")},${(a % 100n).toString().padStart(2, "0")}`;
};

type Ids = { branch: number; warehouse: number };
async function ids(a: Api): Promise<Ids> {
  const branch = (await a.get<{ id: number; name: string }[]>("/api/branches")).find((b) => b.name === BRANCH.name)?.id;
  expect(branch, "ssenariy-12 filiali").toBeTruthy();
  const wh = (await a.get<{ id: number; name: string }[]>(`/api/warehouses?branchId=${branch}`)).find((w) => w.name === WAREHOUSE)?.id;
  expect(wh, "ssenariy-12 ombori").toBeTruthy();
  return { branch: branch!, warehouse: wh! };
}

type StockRow = { productCode: string; batchNumber: string; qty: number; cost: string | null; expiryDate: string };
async function stock(a: Api, branch: number): Promise<StockRow[]> {
  const r = await a.get<{ items: StockRow[]; total: number }>(`/api/stock?branchId=${branch}&page=0&size=200`);
  return r.items.filter((x) => x.qty > 0);
}

type DebtReport = { rows: { counterpartyId: number; tin: string; name: string; buckets: { debt: string; advance: string } }[] };
const debtOf = (a: Api, side: "customers" | "suppliers", branch: number) => a.get<DebtReport>(`/api/debts/${side}?branchId=${branch}`);
const net = (r: DebtReport["rows"][number]) => cents(r.buckets.debt) - cents(r.buckets.advance);

async function findProducts(a: Api) {
  const found = await a.get<{ items: { id: number; code: string }[] }>(`/api/products?q=Zz-12&size=50`);
  return found.items.filter((x) => products.some((p) => p.code === x.code));
}

/** Hali hech narsa yozilmagan: mahsulot, qoldiq, qarz, BQ hujjatlari yoʻq. */
async function expectNothingWritten(a: Api, i: Ids, what: string) {
  expect(await findProducts(a), `${what}: mahsulot yaratilmagan`).toEqual([]);
  expect(await stock(a, i.branch), `${what}: qoldiq yoʻq`).toEqual([]);
  expect((await debtOf(a, "customers", i.branch)).rows, `${what}: mijoz qarzi yoʻq`).toEqual([]);
  expect((await debtOf(a, "suppliers", i.branch)).rows, `${what}: taʼminotchi qarzi yoʻq`).toEqual([]);
  expect((await a.get<{ items: unknown[] }>(`/api/opening-balances?branchId=${i.branch}&size=50`)).items, `${what}: tovar BQ yoʻq`).toEqual(
    [],
  );
  expect(await a.get<unknown[]>(`/api/opening-finance?branchId=${i.branch}`), `${what}: qarz BQ yoʻq`).toEqual([]);
}

type RunRow = { id: number; status: string; files: string[] };
const runsOf = async (a: Api, file: string) => (await a.get<RunRow[]>("/api/migration/runs")).filter((r) => r.files.includes(file));

/** Pul va qoldiqning toʻliq surati (kalit almashtirishdan oldin va keyin bir xil boʻlishi kerak). */
async function snapshot(a: Api, i: Ids): Promise<Record<string, string>> {
  const out: Record<string, string> = {};
  out.stock = (await stock(a, i.branch))
    .map((r) => `${r.productCode}|${r.batchNumber}|${r.qty}|${plain(cents(r.cost))}|${r.expiryDate}`)
    .sort()
    .join(";");
  for (const side of ["customers", "suppliers"] as const) {
    out[side] = (await debtOf(a, side, i.branch)).rows
      .map((r) => `${r.tin} ${plain(net(r))}`)
      .sort()
      .join(";");
  }
  const fin = await a.get<{ kind: string; status: string; total: string; lines: number }[]>(`/api/opening-finance?branchId=${i.branch}`);
  out.finance = fin
    .map((d) => `${d.kind} ${d.status} ${d.lines} ${plain(cents(d.total))}`)
    .sort()
    .join(";");
  const health = await a.get<{ value: string }>(`/api/reports/director/stock-health?branchId=${i.branch}`);
  out.stockValue = plain(cents(health.value));
  const coll = await a.get<{ debt: string }>(`/api/reports/director/debt-collection?branchId=${i.branch}`);
  out.debtReport = plain(cents(coll.debt));
  return out;
}

async function openFiles(page: Page, file: Upload) {
  await page.goto("/settings/migration");
  await expect(page.getByRole("heading", { name: "Koʻchish ustasi", level: 1 })).toBeVisible();
  await page.getByText("100+ shabloni", { exact: true }).first().click();
  await page.getByLabel(/^Koʻchirish sanasi\s*\*?$/).fill(DATE.split("-").reverse().join("."));
  await page.getByRole("button", { name: "Davom etish" }).click();
  await page.getByLabel("Fayl tanlash").setInputFiles({ name: file.name, mimeType: XLSX_MIME, buffer: file.bytes });
  await expect(page.getByText(file.name).first()).toBeVisible({ timeout: 30_000 });
  await expect(page.getByText("6 ta varaq")).toBeVisible();
  await page.getByRole("button", { name: "Tekshirish", exact: true }).click();
  await expect(page.getByText("Qoldiq va qarz tayyor")).toBeVisible({ timeout: 60_000 });
  await page.getByText("Hammasini oʻtkazish", { exact: true }).click();
  await page.getByRole("button", { name: "Qoʻllash", exact: true }).click();
  return page.getByRole("dialog", { name: "Koʻchirishni qoʻllaysizmi?" });
}

const offProblem = (r: Raw, what: string) => {
  expect([r.status, problem(r).code], `${what}: kalit oʻchiq — 403 feature.off (${r.body.slice(0, 200)})`).toEqual([403, "feature.off"]);
  expect(problem(r).detail ?? "", `${what}: aniq xabar`).toMatch(/Yangi imkoniyatlar/);
};

const st: { flagBefore?: boolean; staleRun?: number; postedRun?: number; snap?: Record<string, string> } = {};

test.beforeAll(async () => {
  const c = await ceo();
  st.flagBefore = await flag(c);
  await c.dispose();
});

test.afterAll(async () => {
  if (st.flagBefore === undefined) return;
  try {
    const c = await ceo();
    try {
      await setFlag(c, st.flagBefore);
    } finally {
      await c.dispose();
    }
  } catch (e) {
    console.warn("ssenariy-12 afterAll: kalit tiklanmadi —", e);
  }
});

// =====================================================================================================================

test("Tayyorlov (CEO, API): kalit oʻchiq; yangi filial va ombor", async () => {
  const c = await ceo();
  await setFlag(c, false);
  const branches = await c.get<{ id: number; name: string }[]>("/api/branches");
  let b = branches.find((x) => x.name === BRANCH.name);
  if (!b) {
    b = await c.post<{ id: number; name: string }>("/api/branches", {
      code: BRANCH.code,
      name: BRANCH.name,
      legalName: "Zz-12 Kalit MChJ",
      tin: BRANCH.tin,
      address: "Sinov koʻchasi 12",
    });
    await c.post("/api/warehouses", { branchId: b.id, name: WAREHOUSE, address: "Sinov koʻchasi 12" });
  }
  await expectNothingWritten(c, await ids(c), "boshida");
  await c.dispose();
});

test("Kalit oʻchiq: usta API si — 403 «feature.off» (tekshirish, qoʻllash, shablon, tarix, solishtirish); eski BQ importi ishlaydi; UI — usta koʻrinmaydi", async ({
  page,
}) => {
  const c = await ceo();
  const i = await ids(c);
  offProblem(await checkRaw(c, [GOOD], PLAN, DATE), "tekshirish");
  offProblem(await applyRaw(c, 1, [GOOD], PLAN, "POST"), "qoʻllash");
  for (const url of ["/api/migration/template", "/api/migration/runs", "/api/migration/runs/1/reconcile"]) {
    offProblem(await c.rawGet(url), url);
  }
  // Eski yoʻl (BQ importi) kalitga bogʻliq emas
  expect((await c.rawGet("/api/opening-import/template")).status, "eski BQ shabloni").toBe(200);
  await expectNothingWritten(c, i, "kalit oʻchiq");
  await c.dispose();

  await loginAs(page, CEO_LOGIN, CEO_PASSWORD);
  await page.goto("/settings/launch");
  await expect(page.getByRole("heading", { name: "Ishga tushirish", level: 1 })).toBeVisible();
  await expect(page.locator('a[href="/settings/migration"]'), "«Ishga tushirish»: ustaga havola yoʻq").toHaveCount(0);
  await page.goto("/settings/migration");
  await expect(page.getByText("Koʻchish ustasi yoqilmagan")).toBeVisible();
  await expect(page.getByText("100+ shabloni", { exact: true }), "manba tanlovi koʻrinmaydi").toHaveCount(0);
});

test("Kalit yoqildi; ataylab xato fayl (API): har xato oʻz qatorida, boʻsh qatorlar xato emas; qoʻllash — rad, hech narsa yozilmaydi", async () => {
  const c = await ceo();
  await setFlag(c, true);
  const i = await ids(c);
  const { upload, errors, blankAt } = badBook();
  const run = await check(c, [upload], PLAN, DATE);
  expect(run.canApply, "xato fayl — qoʻllab boʻlmaydi").toBe(false);
  const got = run.opening.flatMap((o) => o.errors);
  for (const e of errors) {
    const at = got.filter((x) => x.sheet === e.sheet && x.row === e.row);
    expect(at.map((x) => x.message).join(" | "), `${e.sheet} ${e.row}-qator (${e.what})`).toMatch(e.message);
  }
  // Toʻgʻri qatorlarda xato yoʻq: xatolar faqat ataylab qoʻyilgan qatorlarda
  const expected = new Set(errors.map((e) => `${e.sheet}:${e.row}`));
  expect(
    got.filter((x) => !expected.has(`${x.sheet}:${x.row}`)).map((x) => `${x.sheet}:${x.row} ${x.message}`),
    "kutilmagan xatolar (boʻsh qator, faqat boʻsh joyli qator, toʻgʻri summalar)",
  ).toEqual([]);
  expect
    .soft(
      got.filter((x) => x.sheet === blankAt.sheet && x.row === blankAt.row),
      "faqat boʻsh joyli qator — xato emas",
    )
    .toEqual([]);

  const r = await applyRaw(c, run.id, [upload], PLAN, "POST");
  expect(r.status, `xato fayl qoʻllanmaydi (500 emas): ${r.body.slice(0, 300)}`).toBeGreaterThanOrEqual(400);
  expect(r.status, `xato fayl: server xatosi emas: ${r.body.slice(0, 300)}`).toBeLessThan(500);
  await expectNothingWritten(c, i, "xato fayl");
  await c.dispose();
});

test("Yarim yoʻlda oʻchirish (UI): tasdiq oynasi ochiq turganda kalit oʻchiriladi — «Qoʻllash» aniq xabar bilan rad, hech narsa yozilmaydi", async ({
  page,
}) => {
  test.setTimeout(180_000);
  const c = await ceo();
  const i = await ids(c);
  await setFlag(c, true);
  await loginAs(page, CEO_LOGIN, CEO_PASSWORD);
  const dialog = await openFiles(page, GOOD);
  await expect(dialog).toBeVisible();

  await setFlag(c, false); // Direktor boshqa joyda kalitni oʻchirdi
  await dialog.getByRole("button", { name: "Qoʻllash", exact: true }).click();
  await expect(page.getByText(OFF_TEXT).first(), "kalit oʻchgani aniq aytiladi").toBeVisible({ timeout: 30_000 });
  await expect(page.getByText("Koʻchirish qoʻllandi va oʻtkazildi"), "qoʻllanmadi").toHaveCount(0);
  await expectNothingWritten(c, i, "kalit yarim yoʻlda oʻchdi");

  await setFlag(c, true);
  const runs = await runsOf(c, GOOD.name);
  expect(
    runs.map((r) => r.status),
    "tekshirilgan, lekin qoʻllanmagan run",
  ).toEqual(["CHECKED"]);
  st.staleRun = runs[0].id;
  await expectNothingWritten(c, i, "kalit qayta yoqildi");
  await c.dispose();
});

test("Qoʻllash (UI): «Hammasini oʻtkazish», «Qoʻllash» ikki marta bosiladi — bitta oʻtkazish; solishtirish «Hammasi toʻgʻri koʻchdi»", async ({
  page,
}) => {
  test.setTimeout(180_000);
  const c = await ceo();
  await setFlag(c, true);
  await loginAs(page, CEO_LOGIN, CEO_PASSWORD);
  const dialog = await openFiles(page, GOOD);
  await dialog.getByRole("button", { name: "Qoʻllash", exact: true }).dblclick();
  await expect(page.getByText("Koʻchirish qoʻllandi va oʻtkazildi").first()).toBeVisible({ timeout: 90_000 });
  await page.getByRole("button", { name: "Solishtirish", exact: true }).click();
  await expect(page.getByText("Hammasi toʻgʻri koʻchdi")).toBeVisible({ timeout: 30_000 });

  const runs = (await runsOf(c, GOOD.name)).filter((r) => r.id !== st.staleRun);
  expect(
    runs.map((r) => r.status),
    "ikki marta bosish — bitta oʻtkazilgan run",
  ).toEqual(["POSTED"]);
  st.postedRun = runs[0].id;
  const i = await ids(c);
  expect(
    (await c.get<{ items: { status: string }[] }>(`/api/opening-balances?branchId=${i.branch}&size=50`)).items.map((d) => d.status),
  ).toEqual(["POSTED"]);
  expect(
    (await c.get<{ kind: string; status: string }[]>(`/api/opening-finance?branchId=${i.branch}`))
      .map((d) => `${d.kind} ${d.status}`)
      .sort(),
    "har qarz turiga bitta oʻtkazilgan BQ",
  ).toEqual(["CUSTOMER_DEBT POSTED", "SUPPLIER_DEBT POSTED"]);
  await c.dispose();
});

test("SOLISHTIRISH (API, tiyinigacha): qoldiq = jurnal = fayl; qarz = fayl (akt sverka ham); ombor qiymati va qarz hisobotlari teng", async () => {
  const c = await ceo();
  const i = await ids(c);

  // 1) Qoldiq = fayl: har partiya dona, tannarx va muddat
  const show = (code: string, batch: string, qty: number, cost: bigint, expiry: string) =>
    `${code}|${batch}|${qty}|${plain(cost)}|${expiry}`;
  expect(
    (await stock(c, i.branch)).map((r) => show(r.productCode, r.batchNumber, r.qty, cents(r.cost), r.expiryDate)).sort(),
    "qoldiq = fayl",
  ).toEqual(goods.map((g) => show(g.p.code, g.batch, g.qty, g.cost, g.expiry)).sort());

  // 2) Qoldiq = jurnal (har mahsulot kartasi)
  const found = await findProducts(c);
  expect(found.map((p) => p.code).sort(), "3 mahsulot yaratildi").toEqual(products.map((p) => p.code).sort());
  for (const p of found) {
    const card = await c.get<{ total: number; moves: { in: number; out: number }[] }>(
      `/api/stock/product-card/${p.id}?branchId=${i.branch}`,
    );
    const fileQty = goods.filter((g) => g.p.code === p.code).reduce((s, g) => s + g.qty, 0);
    expect(
      card.moves.reduce((s, m) => s + m.in - m.out, 0),
      `${p.code}: jurnal = qoldiq`,
    ).toBe(card.total);
    expect(card.total, `${p.code}: qoldiq = fayl`).toBe(fileQty);
  }

  // 3) Ustaning oʻz solishtirishi = test hisobi
  const rec = await reconcile(c, st.postedRun!);
  expect(rec.match, `solishtirish: ${JSON.stringify(rec.rows)}`).toBe(true);
  expect(
    rec.rows
      .map(
        (x) =>
          `${x.section} ${x.sourceRows}/${x.programRows} ${x.sourceQty}/${x.programQty} ${plain(cents(x.sourceAmount))}/${plain(cents(x.programAmount))} ${x.documentStatus}`,
      )
      .sort(),
  ).toEqual(
    (Object.entries(FILE) as [string, (typeof FILE)["GOODS"]][])
      .map(([s, f]) => `${s} ${f.rows}/${f.rows} ${f.qty}/${f.qty} ${plain(f.amount)}/${plain(f.amount)} POSTED`)
      .sort(),
  );

  // 4) Qarz: har kontragent = fayl; akt sverka yakuni va arifmetikasi
  for (const [side, list, file] of [
    ["customers", customers, customerDebts],
    ["suppliers", suppliers, supplierDebts],
  ] as const) {
    const rows = (await debtOf(c, side, i.branch)).rows;
    expect(rows.map((r) => `${r.tin} ${plain(net(r))}`).sort(), `${side}: qarz = fayl`).toEqual(
      list.map((p) => `${p.tin} ${plain(partySum(file, p.tin))}`).sort(),
    );
    for (const p of list) {
      const id = rows.find((r) => r.tin === p.tin)!.counterpartyId;
      const act = await c.get<{ opening: string; closing: string; debitTotal: string; creditTotal: string }>(
        `/api/debts/${side}/${id}/act?branchId=${i.branch}&from=${shift(DATE, -1)}&to=${today()}`,
      );
      expect(cents(act.closing), `${side} ${p.tin}: akt yakuni = fayl`).toBe(partySum(file, p.tin));
      expect(cents(act.opening) + cents(act.debitTotal) - cents(act.creditTotal), `${side} ${p.tin}: akt arifmetikasi`).toBe(
        cents(act.closing),
      );
    }
  }

  // 5) Hisobotlar: ombor qiymati (tannarxda) = fayl; mijozlar qarzi hisoboti = fayl; BQ hujjatlari jami = fayl
  const snap = await snapshot(c, i);
  expect(snap.stockValue, "Direktor: ombor qiymati = fayl (tannarx × soni)").toBe(plain(FILE.GOODS.amount));
  expect(snap.debtReport, "Direktor: qarz va undirish = mijozlar qarzi").toBe(plain(FILE.CUSTOMER_DEBT.amount));
  expect(snap.finance, "BQ (qarz) hujjatlari").toBe(
    [
      `CUSTOMER_DEBT POSTED ${customerDebts.length} ${plain(FILE.CUSTOMER_DEBT.amount)}`,
      `SUPPLIER_DEBT POSTED ${supplierDebts.length} ${plain(FILE.SUPPLIER_DEBT.amount)}`,
    ].join(";"),
  );
  st.snap = snap;
  await c.dispose();
});

test("Ikkinchi marta qoʻllash (API): oʻtkazilgan run yana — 409; yarim qolgan eski run — rad; raqamlar oʻzgarmaydi", async () => {
  const c = await ceo();
  const i = await ids(c);
  const again = await applyRaw(c, st.postedRun!, [GOOD], PLAN, "POST");
  expect([again.status, problem(again).code], `shu run yana: ${again.body.slice(0, 300)}`).toEqual([409, "migration.alreadyApplied"]);

  // Kalit oʻchganda qolib ketgan CHECKED run — fayl allaqachon oʻtkazilgan, ikkinchi nusxa yozilmasligi kerak
  const stale = await applyRaw(c, st.staleRun!, [GOOD], PLAN, "POST");
  expect(stale.status, `eski run: qayta qoʻllanmaydi: ${stale.body.slice(0, 300)}`).toBeGreaterThanOrEqual(400);
  expect(stale.status, `eski run: server xatosi emas: ${stale.body.slice(0, 300)}`).toBeLessThan(500);
  const staleDraft = await applyRaw(c, st.staleRun!, [GOOD], PLAN, "DRAFT");
  expect(staleDraft.status, `eski run (qoralama): qayta qoʻllanmaydi: ${staleDraft.body.slice(0, 300)}`).toBeGreaterThanOrEqual(400);
  expect(staleDraft.status).toBeLessThan(500);

  expect(await snapshot(c, i), "ikkinchi qoʻllashdan keyin — oʻzgarmadi").toEqual(st.snap);
  expect((await findProducts(c)).length, "takror mahsulot kartasi yoʻq").toBe(products.length);
  const list = await c.get<{ items: { name: string }[] }>(`/api/counterparties?q=Zz-12&size=50`);
  expect(list.items.map((x) => x.name).sort(), "takror kontragent yoʻq").toEqual([...customers, ...suppliers].map((x) => x.name).sort());
  await c.dispose();
});

test("Kalit yana oʻchirildi: maʼlumot joyida, hisobotlar oʻzgarmagan, eski koʻrinish ishlaydi; usta yana yopiq", async ({ page }) => {
  const c = await ceo();
  const i = await ids(c);
  await setFlag(c, false);
  expect(await snapshot(c, i), "kalit oʻchgach — qoldiq, qarz, hisobotlar avvalgidek").toEqual(st.snap);
  offProblem(await c.rawGet(`/api/migration/runs/${st.postedRun}/reconcile`), "solishtirish");
  offProblem(await checkRaw(c, [GOOD], PLAN, DATE), "tekshirish");
  await c.dispose();

  await loginAs(page, CEO_LOGIN, CEO_PASSWORD);
  await page.goto("/debts/customers");
  const debt0 = partySum(customerDebts, customers[0].tin);
  await expect(page.getByRole("row").filter({ hasText: customers[0].name }).first(), "eski qarz sahifasi").toContainText(money(debt0));
  await page.goto("/settings/migration");
  await expect(page.getByText("Koʻchish ustasi yoqilmagan")).toBeVisible();
});
