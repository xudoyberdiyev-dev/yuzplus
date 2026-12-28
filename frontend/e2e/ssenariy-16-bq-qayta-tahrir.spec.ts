import { expect, test, type Browser, type Page } from "@playwright/test";
import { as, BASE, CEO_LOGIN, CEO_PASSWORD, cents, ceo, ean13, flag, plain, problem, shift, today, type Api } from "./kochirish";
import { loginAs } from "./login";
import { RUN_DAY } from "./run-day";

/**
 * Sinovchi xodim — 16-ssenariy: «Boshlangʻich qoldiq va qarz — xodimlar qayta tahrirlaydi». Bitta hujjatga bir necha xodim qaytadi:
 *
 * Ombor mudiri tovar BQ qoralamasini yaratadi (UI; tannarxni bilmaydi — «0», keyin uni KOʻRMAYDI) → Direktor qatorlarni tannarx bilan
 * qayta kiritadi (UI; avval notoʻgʻri «1 234,5,6»), shu payt Ombor mudirining ESKI sahifasi ochiq turibdi → Ombor mudiri eski sahifada
 * «Qoralamani saqlash» (tannarx 0 boʻlib qolmasligi kerak) → yangi ochib yana saqlaydi → Direktor «Oʻtkazish» ni ikki marta bosadi
 * (bitta hujjat, bitta harakat), orqaga → shu partiya boshqa yozilishda («ab123», kirill «АВ 123», «AB 123» U+00A0) ikkinchi BQ bilan —
 * rad; ortiqcha qoralama UI da bekor qilinadi → YB qarzi BQ (UI: notoʻgʻri summa → saqlash → qayta ochib tahrir → «Oʻtkazish» ikki
 * marta) «Yetkazib beruvchilar qarzi» sahifasida → mijoz qarzi va bank BQ (API) → sotuv, mijoz toʻlovi, YB toʻlovi → sotilgan BQ ni
 * bekor qilish (UI) — rad → SOLISHTIRISH tiyinigacha: qoldiq = jurnal; mijoz/YB qarzi = hujjatlar − toʻlovlar = akt = hisobot;
 * kassa/bank; savdo hisoboti va yalpi foyda — test ichida qatorlardan mustaqil hisoblangan.
 *
 * Faqat `first-run` kerak (CEO, «Paracetamol E2E») — CI da «boshqa» guruhida (playwright.config.ts). Nomlar «Zz-16 …», filiali alohida.
 */
// «serial» emas: bitta test yiqilsa ham keyingilari ishlaydi (holat har testda API dan olinadi), tartib — fayldagidek (workers: 1)

const PASSWORD = "Rol-parol-2026";
const TEMP_PASSWORD = "Vaqtincha-parol-2026";
const BRANCH = { code: "ZZV", name: "Zz-16 Tahrir filiali", tin: "310169990" };
const WH = "Zz-16 ombor A";
const KASSA = "Zz-16 kassa";
const BANK = "Zz-16 bank";
const KEEPER = { login: "keeper.s16", first: "Bobur", last: "Oʻnoltiyev", roleCode: "WAREHOUSE_MANAGER", phone: "918770161" };
const PICKER = { login: "picker.s16", first: "Sanjar", last: "Oʻnoltiyev", roleCode: "PICKER", phone: "918770162" };
const MARKER = { login: "marker.s16", first: "Zarina", last: "Oʻnoltiyeva", roleCode: "MARKER", phone: "918770163" };

const PRODUCT = { name: "Zz-16 Sirop 001", barcode: ean13("478016000001") };
const customer = { tin: "310160001", name: "Zz-16 Dorixona 1" };
const supplier = { tin: "310160011", name: "Zz-16 Taʼminotchi" };

// ===== Kutilgan raqamlar (tiyin / dona) =====
/** L1 — muddati yaqin (FEFO: sotuv shundan). Partiya raqami boʻsh joyli — keyin «ab123» va h.k. bilan solishtiriladi. */
const L1 = { batch: "AB 123", expiry: "2029-06-30", qty: 1_200, qtyTyped: "1 200", cost: 123_456n, costTyped: "1 234,56" };
const L2 = { batch: "Z16-2", expiry: "2030-03-31", qty: 40, qtyTyped: "40", cost: 811_137n, costTyped: "8.111,37" };
const BAD_COST = "1 234,5,6";
/** Shu partiya (L1) boshqa yozilishda: kichik harf va boʻsh joysiz, kirill «А», «В», uzilmaydigan boʻsh joy. */
const TWIN_UI = "ab123";
const TWINS_API = ["\u0410\u0412 123", "AB\u00a0123"];
const PRICE = 345_678n; // 3 456,78
const SOLD = 7;
const SALE = PRICE * BigInt(SOLD); // 24 197,46
const DEBT0 = 10_000_050n; // mijoz qarzi BQ: 100 000,50
const SUP_BAD = "4 500 000,7,5";
const SUP_FIRST = { typed: "4 500 000,75", amount: 450_000_075n }; // birinchi saqlash
const SUP0 = 460_000_070n; // qayta tahrirdan keyin: «4.600.000,70»
const SUP_TYPED = "4.600.000,70";
const BANK0 = 5_000_000_000n; // bank BQ: 50 000 000,00
const PAY = 11_000_025n; // mijoz toʻlovi «110 000,25» — BQ qarzini (100 000,50) yopadi, qolgani (9 999,75) sotuvga; qarz qoladi 14 197,71
const SUP_PAY = 100_000_000n; // YB ga 1 000 000,00 (bankdan)
const CUST_END = DEBT0 + SALE - PAY;
const SUP_END = SUP0 - SUP_PAY;

const PNG = Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==", "base64");
const uz = (iso: string) => iso.split("-").reverse().join(".");

/** 6172835n → «61 728,35» (U+00A0) — ekrandagi koʻrinish. */
function money(c: bigint): string {
  const a = c < 0n ? -c : c;
  const int = (a / 100n).toString().replace(/\B(?=(\d{3})+(?!\d))/g, "\u00a0");
  return `${c < 0n ? "-" : ""}${int},${(a % 100n).toString().padStart(2, "0")}`;
}

// ===== UI yordamchilari =====
function field(page: Page, label: string) {
  const escaped = label.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  return page.getByLabel(new RegExp(`^${escaped}\\s*\\*?$`));
}
async function choose(page: Page, label: string, option: RegExp) {
  await page.getByRole("combobox", { name: label, exact: true }).click();
  await page.getByRole("option", { name: option }).first().click();
}
async function searchPick(page: Page, label: string, q: string, option: RegExp) {
  await page.getByRole("combobox", { name: label, exact: true }).click();
  await page.getByPlaceholder("Qidirish").fill(q);
  await page.getByRole("option", { name: option }).first().click();
}
const toast = (page: Page, text: string | RegExp) => page.getByRole("status").getByText(text).first();

/** Hujjat sahifasi: qatorlar va ombor yuklangan boʻlishi kerak (aks holda saqlash «Omborni tanlang.» deydi). */
async function openGoods(page: Page, id: number, lines: number) {
  await page.goto(`/opening/goods/${id}`);
  await expect(page.getByText(`Qatorlar · ${lines}`)).toBeVisible({ timeout: 20_000 });
  await expect(page.getByRole("combobox", { name: "Ombor", exact: true })).toContainText(WH, { timeout: 20_000 });
}
type UiLine = { batch: string; expiry: string; qtyTyped: string; costTyped: string };
/** Qoʻshish shaklidan bitta qator (mahsulot har safar tanlanadi — shakl qator qoʻshilgach tozalanadi). */
async function addLine(page: Page, l: UiLine, n: number) {
  await searchPick(page, "Mahsulot", "Zz-16", new RegExp(PRODUCT.name));
  await field(page, "Partiya").fill(l.batch);
  await field(page, "Yaroqlilik").fill(uz(l.expiry));
  await field(page, "Soni").fill(l.qtyTyped);
  await field(page, "Tannarx (1 dona)").fill(l.costTyped);
  await page.getByRole("button", { name: "Qator qoʻshish" }).click();
  await expect(page.getByText(`Qatorlar · ${n}`)).toBeVisible();
}

/** «Boshlangʻich qoldiq» matritsasidan shu filialning katagi: 2 — YB qarzi. */
async function openCell(page: Page, column: 1 | 2 | 3, title: string) {
  await page.goto("/opening");
  const short = BRANCH.name.replace(/ filiali$/, "");
  const row = page.getByRole("row").filter({ has: page.getByRole("rowheader", { name: new RegExp(`^${short} \\d`) }) });
  await expect(row).toHaveCount(1, { timeout: 20_000 });
  await row.getByRole("cell").nth(column).getByRole("button").first().click();
  const dialog = page.getByRole("dialog");
  await expect(dialog).toContainText(title);
  return dialog;
}

/** Ikkinchi xodimning alohida brauzer oynasi (cookie alohida). */
async function secondWindow(browser: Browser) {
  const ctx = await browser.newContext({
    baseURL: BASE,
    locale: "uz-UZ",
    timezoneId: "Asia/Tashkent",
    viewport: { width: 1440, height: 900 },
  });
  return { ctx, page: await ctx.newPage() };
}

// ===== API yordamchilari =====
type Ids = { branch: number; wh: number; zone: number; kassa: number; bank: number; product: number; customer: number; supplier: number };
type Warehouse = { id: number; name: string; zones: { id: number; type: string }[] };
async function ids(a: Api): Promise<Ids> {
  const branch = (await a.get<{ id: number; name: string }[]>("/api/branches")).find((b) => b.name === BRANCH.name)?.id;
  expect(branch, "ssenariy-16 filiali").toBeTruthy();
  const wh = (await a.get<Warehouse[]>(`/api/warehouses?branchId=${branch}`)).find((w) => w.name === WH)!;
  const acc = await a.get<{ id: number; name: string }[]>(`/api/money-accounts?branchId=${branch}`);
  const cps = async (role: string) =>
    (await a.get<{ items: { id: number; tin: string }[] }>(`/api/counterparties?role=${role}&q=Zz-16&size=50`)).items;
  const p = (await a.get<{ items: { id: number; name: string }[] }>(`/api/products?q=${encodeURIComponent(PRODUCT.name)}`)).items;
  return {
    branch: branch!,
    wh: wh.id,
    zone: wh.zones.find((z) => z.type === "MAIN")!.id,
    kassa: acc.find((x) => x.name === KASSA)!.id,
    bank: acc.find((x) => x.name === BANK)!.id,
    product: p.find((x) => x.name === PRODUCT.name)!.id,
    customer: (await cps("CUSTOMER")).find((x) => x.tin === customer.tin)!.id,
    supplier: (await cps("SUPPLIER")).find((x) => x.tin === supplier.tin)!.id,
  };
}

type Opening = {
  id: number;
  number: string;
  status: string;
  note: string | null;
  totalQty: number;
  totalCost: string | null;
  lines: { id: number; batchNumber: string; expiryDate: string; cost: string | null; qty: number }[];
};
const goodsDoc = (a: Api, id: number) => a.get<Opening>(`/api/opening-balances/${id}`);
type GoodsItem = { id: number; number: string; warehouseId: number; status: string };
const goodsList = async (a: Api, i: Ids) =>
  (await a.get<{ items: GoodsItem[] }>(`/api/opening-balances?branchId=${i.branch}&size=50`)).items.filter((d) => d.warehouseId === i.wh);
/** Bekor qilinmagan yagona tovar BQ (asosiy hujjat). */
async function mainGoods(a: Api, i: Ids): Promise<GoodsItem> {
  const live = (await goodsList(a, i)).filter((d) => d.status !== "CANCELLED");
  expect(
    live.map((d) => `${d.number} ${d.status}`),
    "omborda bekor qilinmagan tovar BQ — bitta",
  ).toHaveLength(1);
  return live[0];
}
const costs = (d: Opening) => d.lines.map((l) => `${l.batchNumber} ${l.qty} ${l.cost === null ? "yashirin" : plain(cents(l.cost))}`);
const WANT_COSTS = [L1, L2].map((l) => `${l.batch} ${l.qty} ${plain(l.cost)}`);
const WANT_TOTAL = L1.cost * BigInt(L1.qty) + L2.cost * BigInt(L2.qty);

type StockRow = { batchId: number; zoneId: number; zoneType: string; batchNumber: string; qty: number; reserved: number; costSum: string };
const stock = async (a: Api, i: Ids) =>
  (await a.get<{ items: StockRow[] }>(`/api/stock?branchId=${i.branch}&size=200`)).items.filter((r) => r.qty !== 0);
const stockMap = (rows: StockRow[]) => rows.map((r) => `${r.batchNumber} ${r.zoneType} ${r.qty}`).sort();
const STOCK0 = [`${L1.batch} MAIN ${L1.qty}`, `${L2.batch} MAIN ${L2.qty}`];

type Fin = { id: number; number: string; kind: string; status: string; total: string };
const finDocs = async (a: Api, i: Ids, kind: string) =>
  (await a.get<Fin[]>(`/api/opening-finance?branchId=${i.branch}`)).filter((d) => d.kind === kind);
type Buckets = { debt: string; advance: string; overdue: string };
type DebtReport = { rows: { counterpartyId: number; buckets: Buckets }[]; totals: Buckets };
const debts = (a: Api, side: "customers" | "suppliers", i: Ids) => a.get<DebtReport>(`/api/debts/${side}?branchId=${i.branch}`);
async function debtOf(a: Api, side: "customers" | "suppliers", i: Ids, id: number) {
  const b = (await debts(a, side, i)).rows.find((r) => r.counterpartyId === id)?.buckets;
  return cents(b?.debt) - cents(b?.advance);
}
const balance = async (a: Api, i: Ids, account: number) =>
  cents(
    (await a.get<{ id: number; balance: string }[]>(`/api/money-accounts?branchId=${i.branch}`)).find((x) => x.id === account)?.balance,
  );
const supplierInvoices = async (a: Api, i: Ids) =>
  (
    await a.get<{ rows: { supplierId: number; number: string; sum: string; left: string }[] }>(
      `/api/debts/suppliers/invoices?branchId=${i.branch}`,
    )
  ).rows.filter((r) => r.supplierId === i.supplier);

// =====================================================================================================================

test("Tayyorlov (CEO, API): filial, ombor, kassa, bank, ombor xodimlari, mahsulot, mijoz, YB, narx", async () => {
  test.setTimeout(180_000);
  const c = await ceo();
  const branch = (
    await c.post<{ id: number }>("/api/branches", {
      code: BRANCH.code,
      name: BRANCH.name,
      legalName: "Zz-16 Tahrir MChJ",
      tin: BRANCH.tin,
      address: "Sinov koʻchasi 16",
    })
  ).id;
  await c.post("/api/warehouses", { branchId: branch, name: WH, address: "Sinov koʻchasi 16" });
  await c.post("/api/money-accounts", { branchId: branch, kind: "CASH", name: KASSA });
  await c.post("/api/money-accounts", {
    branchId: branch,
    kind: "BANK",
    name: BANK,
    bankName: "E2E bank",
    accountNo: "20208000900000000016",
  });
  for (const { first, last, ...e } of [KEEPER, PICKER, MARKER]) {
    await c.post("/api/employees", {
      ...e,
      branchId: branch,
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
  await c.post("/api/products", {
    name: PRODUCT.name,
    manufacturerId: t.manufacturer?.id ?? null,
    unitId: t.unit.id,
    barcodes: [PRODUCT.barcode],
    controlled: false,
    marked: false,
    prescription: false,
    vatRate: "12",
  });
  await c.post("/api/counterparties", { ...customer, customer: true, supplier: false, kind: "PHARMACY" });
  await c.post("/api/counterparties", { ...supplier, customer: false, supplier: true });
  const i = await ids(c);
  const base = (await c.get<{ id: number; base: boolean }[]>("/api/price-types")).find((x) => x.base)!.id;
  const no = await c.post<{ id: number }>("/api/price-changes", {
    branchId: i.branch,
    effectiveFrom: today(),
    note: "Ssenariy-16",
    lines: [{ productId: i.product, priceTypeId: base, newPrice: plain(PRICE) }],
  });
  await c.post(`/api/price-changes/${no.id}/submit`, {});
  expect(await stock(c, i), "yangi filial — qoldiq yoʻq").toHaveLength(0);
  await c.dispose();
});

test("Ombor mudiri (UI): BQ qoralamasi — tannarxni bilmaydi («0»), soni «1 200»; saqlangach tannarx unga koʻrinmaydi, «Oʻtkazish» yoʻq", async ({
  page,
}) => {
  const c = await ceo();
  const i = await ids(c);
  await loginAs(page, KEEPER.login, PASSWORD);
  await page.goto("/opening/goods/new");
  await choose(page, "Ombor", new RegExp(WH));
  await expect(field(page, "Qoldiq sanasi"), "standart sana — bugun").toHaveValue(uz(today()));
  await field(page, "Izoh").fill("Ssenariy-16: ombor mudiri");
  await choose(page, "Zona", /Asosiy saqlash/);
  for (const [n, l] of [L1, L2].entries()) await addLine(page, { ...l, costTyped: "0" }, n + 1);
  await page.getByRole("button", { name: "Qoralamani saqlash" }).click();
  await expect(page).toHaveURL(/\/opening\/goods\/\d+$/, { timeout: 20_000 });
  const id = Number(page.url().split("/").pop());
  // Orqaga va oldinga — ikkinchi hujjat paydo boʻlmaydi
  await page.goBack();
  await page.goForward();
  await expect(page.getByText("Qatorlar · 2")).toBeVisible({ timeout: 20_000 });
  await expect(page.getByRole("columnheader", { name: "Tannarx", exact: true }), "Ombor mudiri tannarx ustunini koʻrmaydi").toHaveCount(0);
  await expect(page.getByRole("button", { name: "Oʻtkazish", exact: true }), "Ombor mudiri oʻtkaza olmaydi").toHaveCount(0);
  expect((await mainGoods(c, i)).id, "bitta qoralama").toBe(id);

  const k = await as(KEEPER.login, PASSWORD);
  const mine = await goodsDoc(k, id);
  await k.dispose();
  expect([mine.totalCost, ...mine.lines.map((l) => l.cost)], "API: Ombor mudiriga tannarx yuborilmaydi").toEqual([null, null, null]);
  const d = await goodsDoc(c, id);
  expect([d.status, ...costs(d)], "CEO: qoralama, tannarx hali 0").toEqual(["DRAFT", ...[L1, L2].map((l) => `${l.batch} ${l.qty} 0.00`)]);
  expect(stockMap(await stock(c, i)), "qoralama qoldiqqa taʼsir qilmaydi").toHaveLength(0);
  await c.dispose();
});

test("Direktor (UI) tannarxni kiritadi («1 234,5,6» — rad), shu payt Ombor mudirining ESKI sahifasi saqlaydi — tannarx 0 boʻlib qolmasligi kerak", async ({
  page,
  browser,
}) => {
  test.setTimeout(180_000);
  const c = await ceo();
  const i = await ids(c);
  const id = (await mainGoods(c, i)).id;
  // Ombor mudiri hujjatni ochib qoʻygan (oldingi holat: tannarx 0, unga yashirin)
  const keeper = await secondWindow(browser);
  try {
    await loginAs(keeper.page, KEEPER.login, PASSWORD);
    await openGoods(keeper.page, id, 2);

    // Direktor: qatorlarni olib tashlab, tannarx bilan qayta kiritadi
    await loginAs(page, CEO_LOGIN, CEO_PASSWORD);
    await openGoods(page, id, 2);
    await expect(page.getByRole("columnheader", { name: "Tannarx", exact: true }), "Direktor tannarxni koʻradi").toHaveCount(1);
    for (const n of [1, 0]) {
      await page.getByRole("button", { name: "Qatorni olib tashlash", exact: true }).first().click();
      await expect(page.getByText(`Qatorlar · ${n}`)).toBeVisible();
    }
    await choose(page, "Zona", /Asosiy saqlash/);
    await addLine(page, { ...L1, costTyped: BAD_COST }, 0); // qator qoʻshilmaydi — «Qatorlar · 0»
    await expect(page.getByText("Tannarxni kiriting. Masalan: 12.500,00.")).toBeVisible();
    await expect(page.getByText("Qatorlar · 0"), "notoʻgʻri tannarx — qator qoʻshilmadi").toBeVisible();
    await field(page, "Tannarx (1 dona)").fill(L1.costTyped);
    await page.getByRole("button", { name: "Qator qoʻshish" }).click();
    await expect(page.getByText("Qatorlar · 1")).toBeVisible();
    await addLine(page, L2, 2);
    await page.getByRole("button", { name: "Qoralamani saqlash" }).click();
    await expect(toast(page, "Qoralama saqlandi")).toBeVisible({ timeout: 20_000 });
    const byDirector = await goodsDoc(c, id);
    expect([byDirector.status, ...costs(byDirector)], "Direktor saqlagan").toEqual(["DRAFT", ...WANT_COSTS]);

    // Ombor mudiri ESKI sahifada (qatorlar eski, tannarx yashirin) «Qoralamani saqlash»
    await keeper.page.getByRole("button", { name: "Qoralamani saqlash" }).click();
    await expect(toast(keeper.page, "Qoralama saqlandi")).toBeVisible({ timeout: 20_000 });
  } finally {
    await keeper.ctx.close();
  }
  const after = await goodsDoc(c, id);
  expect(costs(after), "eski sahifadan saqlangandan keyin ham Direktor kiritgan tannarx (0 emas)").toEqual(WANT_COSTS);
  expect(cents(after.totalCost), "jami tannarx").toBe(WANT_TOTAL);
  await c.dispose();
});

test("Ombor mudiri (UI) qoralamani qayta ochib izohni oʻzgartiradi va saqlaydi — tannarx oʻsha, hujjat bitta", async ({ page }) => {
  const c = await ceo();
  const i = await ids(c);
  const id = (await mainGoods(c, i)).id;
  await loginAs(page, KEEPER.login, PASSWORD);
  await openGoods(page, id, 2);
  await field(page, "Izoh").fill("Ssenariy-16: ombor mudiri tekshirdi");
  await page.getByRole("button", { name: "Qoralamani saqlash" }).dblclick();
  await expect(toast(page, "Qoralama saqlandi")).toBeVisible({ timeout: 20_000 });
  await page.waitForLoadState("networkidle");
  const d = await goodsDoc(c, id);
  expect([d.status, d.note, ...costs(d)]).toEqual(["DRAFT", "Ssenariy-16: ombor mudiri tekshirdi", ...WANT_COSTS]);
  expect((await mainGoods(c, i)).id, "ikki marta bosish — yangi hujjat yoʻq").toBe(id);
  await c.dispose();
});

test("Direktor (UI): «Oʻtkazish» ikki marta → bitta hujjat, qoldiq bir marta (jurnalda BQ = 1 240); orqaga — qayta oʻtkazish yoʻq", async ({
  page,
}) => {
  const c = await ceo();
  const i = await ids(c);
  const id = (await mainGoods(c, i)).id;
  await loginAs(page, CEO_LOGIN, CEO_PASSWORD);
  await openGoods(page, id, 2);
  await page.getByRole("button", { name: "Oʻtkazish", exact: true }).dblclick();
  await expect(toast(page, "Qoldiq omborga kirdi")).toBeVisible({ timeout: 30_000 });
  await page.goto("/opening");
  await page.goBack();
  await expect(page.getByText("Qoldiq omborga kirgan")).toBeVisible({ timeout: 20_000 });
  await expect(page.getByRole("button", { name: "Oʻtkazish", exact: true })).toHaveCount(0);

  const d = await goodsDoc(c, id);
  expect([d.status, ...costs(d)]).toEqual(["POSTED", ...WANT_COSTS]);
  expect(stockMap(await stock(c, i)), "qoldiq = BQ (bir marta)").toEqual(STOCK0);
  type Card = { total: number; moves: { docType: string; in: number; out: number }[] };
  const card = await c.get<Card>(`/api/stock/product-card/${i.product}?branchId=${i.branch}`);
  expect(
    card.moves.filter((m) => m.docType === "BQ").reduce((s, m) => s + m.in - m.out, 0),
    `jurnal BQ: ${JSON.stringify(card.moves)}`,
  ).toBe(L1.qty + L2.qty);
  expect(card.total).toBe(L1.qty + L2.qty);
  await c.dispose();
});

test("Shu partiya boshqa yozilishda: «ab123» (UI), kirill «АВ 123» va «AB 123» U+00A0 (API) — ikkinchi BQ oʻtkazilmaydi; qoralama UI da bekor", async ({
  page,
}) => {
  test.setTimeout(150_000);
  const c = await ceo();
  const i = await ids(c);
  const main = await mainGoods(c, i);
  await loginAs(page, CEO_LOGIN, CEO_PASSWORD);
  await page.goto("/opening/goods/new");
  await choose(page, "Ombor", new RegExp(WH));
  await field(page, "Izoh").fill("Ssenariy-16: takror partiya");
  await choose(page, "Zona", /Asosiy saqlash/);
  await addLine(page, { batch: TWIN_UI, expiry: L1.expiry, qtyTyped: "5", costTyped: "1234,56" }, 1);
  await page.getByRole("button", { name: "Qoralamani saqlash" }).click();
  await expect(page).toHaveURL(/\/opening\/goods\/\d+$/, { timeout: 20_000 });
  const twin = Number(page.url().split("/").pop());
  await openGoods(page, twin, 1);
  await page.getByRole("button", { name: "Oʻtkazish", exact: true }).click();
  await expect(
    page.getByText(new RegExp(`«${TWIN_UI}» partiyasi bu omborda ${main.number} hujjati bilan allaqachon oʻtkazilgan`)).first(),
    "tushunarli rad: qaysi hujjat bilan",
  ).toBeVisible({ timeout: 20_000 });
  expect((await goodsDoc(c, twin)).status, "«ab123» — qoralama boʻlib qoldi").toBe("DRAFT");

  // API: kirill va U+00A0 — xuddi shunday rad
  for (const batch of TWINS_API) {
    const d = await c.post<{ id: number }>("/api/opening-balances", {
      branchId: i.branch,
      warehouseId: i.wh,
      cutoffDate: today(),
      note: "Ssenariy-16: takror partiya (API)",
      lines: [
        {
          productId: i.product,
          zoneId: i.zone,
          batchNumber: batch,
          producedOn: null,
          expiryDate: L1.expiry,
          cost: plain(L1.cost),
          bonus: false,
          qty: 5,
        },
      ],
    });
    const r = await c.raw(`/api/opening-balances/${d.id}/post`);
    expect([r.status, problem(r).code], `«${batch}»: ${r.body.slice(0, 300)}`).toEqual([409, "opening.batchAlreadyPosted"]);
    await c.post(`/api/opening-balances/${d.id}/cancel`, { reason: "Ssenariy-16: takror partiya" });
  }

  // Ortiqcha qoralamani UI da bekor qilish: sababsiz — rad, sabab bilan — bekor
  await openGoods(page, twin, 1);
  await page.getByRole("button", { name: "Boshqa amallar" }).click();
  await page.getByRole("menuitem", { name: "Hujjatni bekor qilish" }).click();
  const dlg = page.getByRole("dialog");
  await dlg.getByRole("button", { name: "Hujjatni bekor qilish" }).click();
  await expect(dlg.getByText("Sabab kiritilmagan.", { exact: false })).toBeVisible();
  await dlg.getByLabel(/^Sabab/).fill("Takror partiya — AB 123 allaqachon kiritilgan");
  await dlg.getByRole("button", { name: "Hujjatni bekor qilish" }).dblclick();
  await expect(toast(page, "Bekor qilindi")).toBeVisible({ timeout: 20_000 });
  expect((await goodsDoc(c, twin)).status).toBe("CANCELLED");

  expect((await mainGoods(c, i)).id, "asosiy BQ — oʻsha, yagona").toBe(main.id);
  expect(stockMap(await stock(c, i)), "qoldiq oʻzgarmadi").toEqual(STOCK0);
  await c.dispose();
});

test("YB qarzi BQ (UI): «4 500 000,7,5» — rad → saqlash → qayta ochib «4.600.000,70» → «Oʻtkazish» ikki marta; «Yetkazib beruvchilar qarzi» da", async ({
  page,
}) => {
  test.setTimeout(150_000);
  const c = await ceo();
  const i = await ids(c);
  await loginAs(page, CEO_LOGIN, CEO_PASSWORD);
  let dialog = await openCell(page, 2, "Yetkazib beruvchilar qarzi");
  await searchPick(page, "1. Kontragent", supplier.name, new RegExp(supplier.name));
  const sum = () => dialog.getByLabel(/^Summa/).first();
  await sum().fill(SUP_BAD);
  await dialog.getByRole("button", { name: "Saqlash", exact: true }).click();
  await expect(dialog.getByText("1-qatorda summa notoʻgʻri. Masalan: 1250000,50")).toBeVisible();
  expect(await finDocs(c, i, "SUPPLIER_DEBT"), "notoʻgʻri summa — hujjat yoʻq").toHaveLength(0);
  await sum().fill(SUP_FIRST.typed);
  await dialog.getByRole("button", { name: "Saqlash", exact: true }).click();
  await expect(toast(page, "Saqlandi")).toBeVisible({ timeout: 20_000 });
  const first = await finDocs(c, i, "SUPPLIER_DEBT");
  expect(first.map((d) => [d.status, cents(d.total)])).toEqual([["DRAFT", SUP_FIRST.amount]]);

  // Qayta ochish (boshqa kuni / boshqa xodim) — shu qoralama ochiladi, summa tahrirlanadi
  dialog = await openCell(page, 2, "Yetkazib beruvchilar qarzi");
  await expect(sum(), "saqlangan summa koʻrinadi").not.toHaveValue("");
  await sum().fill(SUP_TYPED);
  await dialog.getByRole("button", { name: "Saqlash", exact: true }).click();
  await expect(toast(page, "Saqlandi")).toBeVisible({ timeout: 20_000 });
  expect(
    (await finDocs(c, i, "SUPPLIER_DEBT")).map((d) => [d.id, d.status, cents(d.total)]),
    "oʻsha qoralama, yangi summa",
  ).toEqual([[first[0].id, "DRAFT", SUP0]]);
  await dialog.getByRole("button", { name: "Oʻtkazish", exact: true }).dblclick();
  await expect(toast(page, /Oʻtkazildi — Yetkazib beruvchilar qarzi/)).toBeVisible({ timeout: 20_000 });
  const posted = await finDocs(c, i, "SUPPLIER_DEBT");
  expect(
    posted.map((d) => [d.status, cents(d.total)]),
    "bitta oʻtkazilgan",
  ).toEqual([["POSTED", SUP0]]);
  expect(await debtOf(c, "suppliers", i, i.supplier), "YB qarzi = BQ").toBe(SUP0);

  // «Yetkazib beruvchilar qarzi» sahifasi: BQ hujjati roʻyxatda, qoldigʻi = BQ
  const inv = await supplierInvoices(c, i);
  expect(
    inv.map((r) => [r.number, cents(r.left)]),
    "API: roʻyxatda BQ",
  ).toEqual([[posted[0].number, SUP0]]);
  await page.goto("/debts/suppliers");
  const row = page.getByRole("row").filter({ hasText: supplier.name });
  await expect(row.first()).toContainText(posted[0].number, { timeout: 20_000 });
  await expect(row.first()).toContainText(money(SUP0));
  await c.dispose();
});

test("Mijoz qarzi va bank BQ (API) → sotuv 7 dona → mijoz toʻlovi «110 000,25» (rad: 0, «abc», manfiy; ikki parallel) → YB ga toʻlov", async () => {
  test.setTimeout(180_000);
  const c = await ceo();
  const i = await ids(c);
  const fin = async (kind: string, line: Record<string, unknown>) => {
    const d = await c.post<Fin>("/api/opening-finance", {
      kind,
      branchId: i.branch,
      cutoffDate: today(),
      note: "Ssenariy-16",
      lines: [line],
    });
    await c.post(`/api/opening-finance/${d.id}/post`);
  };
  await fin("CUSTOMER_DEBT", { counterpartyId: i.customer, amount: plain(DEBT0), dueDate: shift(today(), 30), docRef: "SU-1601" });
  await fin("MONEY", { accountId: i.bank, amount: plain(BANK0) });
  expect(await debtOf(c, "customers", i, i.customer)).toBe(DEBT0);
  expect(await balance(c, i, i.bank)).toBe(BANK0);

  type Order = { id: number; status: string; total: string; lines: { id: number }[] };
  const draft = await c.post<Order>("/api/orders", {
    warehouseId: i.wh,
    customerId: i.customer,
    deliveryType: "PICKUP",
    paymentType: "TRANSFER",
    lines: [{ productId: i.product, qty: SOLD }],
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
  await k.post(`${url}/assign-picker`, { pickerId: picker!.id, reason: "Ssenariy-16" });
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
    proof.append("photos", new File([new Uint8Array(PNG)], "topshirish.png", { type: "image/png" }));
    proof.append("receiverName", "Zz-16 Xaridor");
    const handed = await c.multipart(`/api/trips/pickup/${draft.id}/handover-proof`, proof);
    expect(handed.status, handed.body.slice(0, 500)).toBe(200);
  } else {
    await c.post(`/api/trips/pickup/${draft.id}/handover`);
  }
  expect((await c.get<Order>(url)).status).toBe("DELIVERED");
  expect(await debtOf(c, "customers", i, i.customer), "qarz = BQ + sotuv").toBe(DEBT0 + SALE);

  const pay = (amount: string) => ({ branchId: i.branch, customerId: i.customer, accountId: i.kassa, amount });
  for (const bad of ["0", "0,00", "abc", "-110 000,25", "99999999999999999999"]) {
    const r = await c.raw("/api/payments/customer", pay(bad));
    expect(r.status, `toʻlov «${bad}»: ${r.body.slice(0, 200)}`).toBe(400);
  }
  const p = await c.post<{ id: number; amount: string }>("/api/payments/customer", pay("110 000,25"));
  expect(cents(p.amount), "«110 000,25» = 110000.25").toBe(PAY);
  const [x, y] = await Promise.all([c.raw(`/api/payments/customer/${p.id}/post`, {}), c.raw(`/api/payments/customer/${p.id}/post`, {})]);
  expect([x.status, y.status], "kamida bittasi oʻtdi").toContain(200);
  expect(Math.max(x.status, y.status), "ikkinchisi — 500 emas").toBeLessThan(500);
  expect(await balance(c, i, i.kassa), "kassa = toʻlov (bir marta)").toBe(PAY);

  const out = await c.post<{ id: number }>("/api/payments/supplier", {
    branchId: i.branch,
    supplierId: i.supplier,
    accountId: i.bank,
    amount: plain(SUP_PAY),
  });
  await c.post(`/api/payments/supplier/${out.id}/send`);
  await c.post(`/api/payments/supplier/${out.id}/approve`, {});
  expect(await debtOf(c, "suppliers", i, i.supplier), "YB qarzi = BQ − toʻlov").toBe(SUP_END);
  await c.dispose();
});

test("Sotilgan partiyali tovar BQ ni bekor qilish (UI): sabab bilan ham — rad (tushunarli xabar), qoldiq oʻzgarmaydi", async ({ page }) => {
  const c = await ceo();
  const i = await ids(c);
  const main = await mainGoods(c, i);
  await loginAs(page, CEO_LOGIN, CEO_PASSWORD);
  await page.goto(`/opening/goods/${main.id}`);
  await expect(page.getByText("Qoldiq omborga kirgan")).toBeVisible({ timeout: 20_000 });
  await page.getByRole("button", { name: "Boshqa amallar" }).click();
  await page.getByRole("menuitem", { name: "Hujjatni bekor qilish" }).click();
  const dlg = page.getByRole("dialog");
  await dlg.getByLabel(/^Sabab/).fill("Ssenariy-16: sotilgandan keyin");
  await dlg.getByRole("button", { name: "Hujjatni bekor qilish" }).dblclick();
  await expect(dlg.getByText(/bekor qilib boʻlmaydi/)).toBeVisible({ timeout: 20_000 });
  const r = await c.raw(`/api/opening-balances/${main.id}/cancel`, { reason: "Ssenariy-16: API" });
  expect([r.status, problem(r).code]).toEqual([409, "opening.batchUsed"]);
  expect((await goodsDoc(c, main.id)).status).toBe("POSTED");
  expect(stockMap(await stock(c, i))).toEqual([`${L1.batch} MAIN ${L1.qty - SOLD}`, `${L2.batch} MAIN ${L2.qty}`]);
  await c.dispose();
});

test("SOLISHTIRISH (tiyinigacha): qoldiq = jurnal; mijoz/YB qarzi = hujjatlar − toʻlovlar = akt = hisobot; kassa/bank; savdo va yalpi foyda", async ({
  page,
}) => {
  test.setTimeout(150_000);
  const c = await ceo();
  const i = await ids(c);
  const from = shift(RUN_DAY, -1);
  const period = `from=${from}&to=${today()}`;

  // 1) Qoldiq = jurnal (har partiya va zona), hujjat turlari boʻyicha
  const rows = await stock(c, i);
  expect(stockMap(rows)).toEqual([`${L1.batch} MAIN ${L1.qty - SOLD}`, `${L2.batch} MAIN ${L2.qty}`]);
  for (const r of rows) {
    const b = await c.get<{ qty: number; moves: { qty: number }[] }>(`/api/stock/batch?batchId=${r.batchId}&zoneId=${r.zoneId}`);
    expect(
      b.moves.reduce((s, m) => s + m.qty, 0),
      `${r.batchNumber}: jurnal yigʻindisi = qoldiq`,
    ).toBe(r.qty);
    expect(r.reserved, `${r.batchNumber}: zahira qolmagan`).toBe(0);
  }
  type Card = { total: number; moves: { docType: string; in: number; out: number }[] };
  const card = await c.get<Card>(`/api/stock/product-card/${i.product}?branchId=${i.branch}`);
  const by = (t: string) => card.moves.filter((m) => m.docType === t).reduce((s, m) => s + m.in - m.out, 0);
  expect({ BQ: by("BQ"), SV: by("SV") }, `jurnal: ${JSON.stringify(card.moves.map((m) => [m.docType, m.in, m.out]))}`).toEqual({
    BQ: L1.qty + L2.qty,
    SV: -SOLD,
  });
  expect(
    card.moves.reduce((s, m) => s + m.in - m.out, 0),
    "jurnal = kartochka",
  ).toBe(card.total);
  expect(card.total).toBe(L1.qty + L2.qty - SOLD);
  const value = L1.cost * BigInt(L1.qty - SOLD) + L2.cost * BigInt(L2.qty);
  expect(
    rows.reduce((s, r) => s + cents(r.costSum), 0n),
    "partiyalar tannarxi (Direktor kiritgan, 0 emas)",
  ).toBe(value);
  expect(cents((await c.get<{ value: string }>(`/api/stock/summary?branchId=${i.branch}`)).value), "«Qoldiqlar» jami").toBe(value);

  // 2) Qarz: akt sverka (hujjat turlari), qarzlar hisoboti, ochiq hujjatlar
  type Act = {
    opening: string;
    closing: string;
    debitTotal: string;
    creditTotal: string;
    lines: { docType: string; debit: string; credit: string }[];
  };
  const act = (side: string, id: number) => c.get<Act>(`/api/debts/${side}/${id}/act?branchId=${i.branch}&${period}`);
  const net = (a: Act, t: string) => a.lines.filter((l) => l.docType === t).reduce((s, l) => s + cents(l.debit) - cents(l.credit), 0n);
  const ca = await act("customers", i.customer);
  expect(cents(ca.opening), "mijoz akti: ochilish").toBe(0n);
  expect({ BQ: net(ca, "BQ"), SV: net(ca, "SV"), MT: net(ca, "MT") }, `mijoz akti: ${JSON.stringify(ca.lines)}`).toEqual({
    BQ: DEBT0,
    SV: SALE,
    MT: -PAY,
  });
  expect([cents(ca.closing), cents(ca.opening) + cents(ca.debitTotal) - cents(ca.creditTotal)], "mijoz akti: yakun va arifmetika").toEqual([
    CUST_END,
    CUST_END,
  ]);
  expect(await debtOf(c, "customers", i, i.customer), "mijoz = qarzlar hisoboti").toBe(CUST_END);
  type Doc = { docNumber: string; open: string };
  const docs = await c.get<Doc[]>(`/api/debts/customers/${i.customer}/docs?branchId=${i.branch}`);
  expect(
    docs.reduce((s, d) => s + cents(d.open), 0n),
    "ochiq hujjatlar yigʻindisi = qarz",
  ).toBe(CUST_END);

  const sa = await act("suppliers", i.supplier);
  expect(cents(sa.opening), "YB akti: ochilish").toBe(0n);
  expect(net(sa, "BQ"), "YB akti: BQ (qayta tahrirdan keyingi summa)").toBe(SUP0);
  expect([cents(sa.closing), cents(sa.opening) + cents(sa.debitTotal) - cents(sa.creditTotal)], "YB akti: yakun va arifmetika").toEqual([
    SUP_END,
    SUP_END,
  ]);
  expect(await debtOf(c, "suppliers", i, i.supplier), "YB = qarzlar hisoboti").toBe(SUP_END);
  expect(
    (await supplierInvoices(c, i)).reduce((s, r) => s + cents(r.left), 0n),
    "«Yetkazib beruvchilar qarzi» roʻyxati = hisobot",
  ).toBe(SUP_END);

  // 3) Kassa va bank: koʻchirma va qoldiq
  type Statement = { opening: string; income: string; expense: string; closing: string };
  for (const [id, income, expense, end] of [
    [i.kassa, PAY, 0n, PAY],
    [i.bank, BANK0, SUP_PAY, BANK0 - SUP_PAY],
  ] as const) {
    const s = await c.get<Statement>(`/api/money-accounts/${id}/statement?${period}`);
    expect([cents(s.opening), cents(s.income), cents(s.expense), cents(s.closing)], `koʻchirma ${id}`).toEqual([0n, income, expense, end]);
    expect(await balance(c, i, id), `hisob ${id} = koʻchirma`).toBe(end);
  }

  // 4) Savdo hisoboti: yalpi foyda MUSTAQIL — sotuv qatori (bitta partiya AB 123): QQS = summa × 12 / 112 HALF_UP;
  //    tannarx — Direktor kiritgani (QQS toʻlovchi filialda QQSsiz); foyda = savdo − QQS − tannarx
  const vatPayer = (await c.get<{ id: number; vatPayer: boolean }[]>("/api/branches")).find((b) => b.id === i.branch)!.vatPayer;
  const exVat = (v: bigint) => (vatPayer ? (v * 100n * 2n + 112n) / (112n * 2n) : v);
  const VAT = (SALE * 12n * 2n + 112n) / (112n * 2n);
  const COGS = exVat(L1.cost * BigInt(SOLD));
  const PROFIT = SALE - VAT - COGS;
  type Sales = { sales: string; returns: string; net: string; vat: string; cost: string; profit: string };
  const sales = (await c.get<{ total: Sales }>(`/api/reports/sales?branchId=${i.branch}&${period}&groupBy=CUSTOMER`)).total;
  expect([sales.sales, sales.returns, sales.net, sales.vat, sales.cost, sales.profit].map(cents), "savdo hisoboti").toEqual([
    SALE,
    0n,
    SALE,
    VAT,
    COGS,
    PROFIT,
  ]);
  type Product = { qtySold: number; net: string; cost: string; profit: string };
  const prod = (await c.get<{ total: Product }>(`/api/reports/product-sales?branchId=${i.branch}&${period}`)).total;
  expect([prod.qtySold, cents(prod.net), cents(prod.cost), cents(prod.profit)], "mahsulotlar savdosi").toEqual([SOLD, SALE, COGS, PROFIT]);

  // 5) UI: qarz sahifalari shu raqamlarni koʻrsatadi
  await loginAs(page, CEO_LOGIN, CEO_PASSWORD);
  await page.goto("/debts/customers");
  await expect(page.getByRole("row").filter({ hasText: customer.name }).first()).toContainText(money(CUST_END), { timeout: 20_000 });
  await page.goto("/debts/suppliers");
  await expect(page.getByRole("row").filter({ hasText: supplier.name }).first()).toContainText(money(SUP_END), { timeout: 20_000 });
  await c.dispose();
});
