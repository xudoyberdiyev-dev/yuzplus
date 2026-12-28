import { expect, test, type Locator, type Page } from "@playwright/test";
import {
  as,
  CEO_LOGIN,
  CEO_PASSWORD,
  cents,
  ceo,
  DEBT_HEAD,
  ean13,
  flag,
  plain,
  problem,
  shift,
  today,
  xlsx,
  XLSX_MIME,
  type Api,
} from "./kochirish";
import { loginAs } from "./login";
import { RUN_DAY } from "./run-day";

/**
 * Sinovchi xodim — 15-ssenariy: «3-yanvar kuni» — xodimlar birinchi ish kunida qiladigan TOʻLIQ yoʻl, bitta filialda, bitta kunda.
 * Alohida qismlar boshqa ssenariylarda (1 — savdo zanjiri, 10/13 — tovar BQ, 14 — qarz BQ, 3/9 — kassa); bu yerda ularning ULANISHI:
 * kesish sanasi = BUGUN, shu kunning oʻzida BQ qoldigʻidan savdo, BQ qarziga toʻlov, BQ kassasini yopish.
 *
 * Maʼlumotnoma (API) → tovar BQ (Ombor mudiri kiritadi, Direktor oʻtkazadi; 2 partiya) → mijoz qarzi, YB qarzi, kassa/bank BQ (UI) →
 * takror yuklash rad → buyurtma (Operator, UI; ikkala partiyadan) → yigʻish → reys → yetkazildi → qisman toʻlov (Kassir, UI: eski BQ
 * qarzi yopiladi, qolgani sotuvga) → kassa chiqimi → yangi kirim (shu dori, boshqa partiya, UI) → mijoz qaytarishi (2 partiyadan, UI) →
 * kassa kunini yopish (UI) → SOLISHTIRISH tiyinigacha.
 *
 * Ataylab: «Oʻtkazish»/«Navbatga oʻtkazish»/«Tasdiqlash»/«Kunni yopish» ikki marta, brauzerda orqaga qaytish, BQ oʻtkazilgandan keyin
 * takror yuklash, summa nuqta/vergul/boʻsh joy bilan. «Yangi imkoniyatlar» kaliti OʻCHIQ (standart).
 *
 * Faqat `first-run` kerak (CEO, «Paracetamol E2E») — CI da «boshqa» guruhida (playwright.config.ts). Nomlar «Zz-15 …», filiali alohida.
 */
// «serial» emas: bitta test yiqilsa ham keyingilari ishlaydi (holat har testda API dan olinadi), tartib — fayldagidek (workers: 1)

const PASSWORD = "Rol-parol-2026";
const TEMP_PASSWORD = "Vaqtincha-parol-2026";
const BRANCH = { code: "ZZU", name: "Zz-15 Yanvar filiali", tin: "310159990" };
const WH = "Zz-15 ombor A";
const WH_B = "Zz-15 ombor B"; // faqat oxirgi tekshiruv uchun (qoralama, qoldiqsiz)
const KASSA = "Zz-15 kassa";
const BANK = "Zz-15 bank";
const PLATE = "01 S 515 SA";
const KEEPER = { login: "keeper.s15", first: "Bobur", last: "Yanvarov", roleCode: "WAREHOUSE_MANAGER", phone: "918770151" };
const PICKER = { login: "picker.s15", first: "Sanjar", last: "Yanvarov", roleCode: "PICKER", phone: "918770152" };
const MARKER = { login: "marker.s15", first: "Zarina", last: "Yanvarova", roleCode: "MARKER", phone: "918770153" };
const OPERATOR = { login: "operator.s15", first: "Olim", last: "Yanvarov", roleCode: "OPERATOR", phone: "918770154" };
const DRIVER = { login: "driver.s15", first: "Dilmurod", last: "Yanvarov", roleCode: "DRIVER", phone: "918770155" };
const CASHIER = { login: "cashier.s15", first: "Kamola", last: "Yanvarova", roleCode: "CASHIER", phone: "918770156" };

const PRODUCT = { name: "Zz-15 Sirop 100 ml", barcode: ean13("478015000001") };
const customers = [
  { tin: "310150001", name: "Zz-15 Dorixona 1" },
  { tin: "310150002", name: "Zz-15 Dorixona 2" },
];
const supplier = { tin: "310150011", name: "Zz-15 Taʼminotchi" };

// ===== Kutilgan raqamlar (tiyin / dona) =====
/** Tovar BQ: A — muddati yaqin (FEFO birinchi), B — keyingi. Tannarx va son har xil yozuvda. */
const A = { batch: "Z15-A", expiry: "2029-06-30", qty: 12, qtyTyped: "12", cost: 800_015n, costTyped: "8.000,15" };
const B = { batch: "Z15-B", expiry: "2030-03-31", qty: 1_040, qtyTyped: "1 040", cost: 811_137n, costTyped: "8111.37" };
/** Yangi kirim — shu dorining boshqa partiyasi. */
const C = { batch: "Z15-C", expiry: "2030-12-31", qty: 25, cost: 765_433n, costTyped: "7 654,33" };
const PRICE = 1_234_567n; // 12 345,67
const SOLD = 17; // 12 (A) + 5 (B)
const SOLD_B = SOLD - A.qty;
const RET_A = 1;
const RET_B = 2;
const SALE = PRICE * BigInt(SOLD); // 209 876,39
const RET = PRICE * BigInt(RET_A + RET_B); // 37 037,01
const DEBT_LINES = [
  { c: 0, amount: 15_000_050n, typed: "150 000,50", due: null as string | null, ref: "SU-1501" },
  { c: 0, amount: 4_999_999n, typed: "49.999,99", due: shift(today(), 5), ref: "SU-1502" }, // sotuv muddatidan (10 kun) oldin
  { c: 1, amount: -30_000_025n, typed: "-300 000,25", due: null as string | null, ref: "" }, // avans
];
const DEBT0 = DEBT_LINES.filter((l) => l.c === 0).reduce((s, l) => s + l.amount, 0n); // 200 000,49
const DEBT1 = -30_000_025n;
const SUP0 = 450_000_075n; // YB ga qarzimiz BQ: 4 500 000,75
const CASH0 = 125_000_050n; // kassa BQ: 1 250 000,50
const BANK0 = 500_000_010n; // bank BQ: 5 000 000,10
const PAY = 25_000_025n; // 250 000,25 — BQ qarzini (200 000,49) yopadi, qolgani sotuvga
const PAY_SALE = PAY - DEBT0; // 49 999,76
const EXPENSE = 4_500_070n; // kassa chiqimi 45 000,70
const RECEIPT = C.cost * BigInt(C.qty); // 191 358,25
const DEBT_END = DEBT0 + SALE - PAY - RET; // 122 839,62
const SUP_END = SUP0 + RECEIPT;
const CASH_END = CASH0 + PAY - EXPENSE; // 1 455 000,05

const PNG = Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==", "base64");
const uz = (iso: string) => iso.split("-").reverse().join(".");

/** 6172835n → «61 728,35» (U+00A0) — ekrandagi koʻrinish. */
function money(c: bigint): string {
  const a = c < 0n ? -c : c;
  const int = (a / 100n).toString().replace(/\B(?=(\d{3})+(?!\d))/g, "\u00a0");
  return `${c < 0n ? "-" : ""}${int},${(a % 100n).toString().padStart(2, "0")}`;
}

// ===== UI yordamchilari =====
function field(page: Page | Locator, label: string) {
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

/** «Boshlangʻich qoldiq» matritsasidan shu filialning katagi: 1 — mijozlar qarzi, 2 — YB qarzi, 3 — kassa va bank. */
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

/** Qoralama saqlanadi, «Oʻtkazish» ikki marta bosiladi — hujjat bitta va bir marta oʻtkaziladi. */
async function saveAndPost(page: Page, a: Api, branch: number, kind: string, title: string, total: bigint) {
  const dialog = page.getByRole("dialog");
  await dialog.getByRole("button", { name: "Saqlash", exact: true }).click();
  await expect(page.getByRole("status").getByText("Saqlandi").first()).toBeVisible({ timeout: 20_000 });
  await dialog.getByRole("button", { name: "Oʻtkazish", exact: true }).dblclick();
  await expect(
    page
      .getByRole("status")
      .getByText(new RegExp(`Oʻtkazildi — ${title}`))
      .first(),
  ).toBeVisible({ timeout: 20_000 });
  const docs = (await finDocs(a, branch)).filter((d) => d.kind === kind);
  expect(
    docs.map((d) => [d.status, cents(d.total)]),
    `${title}: bitta oʻtkazilgan hujjat`,
  ).toEqual([["POSTED", total]]);
}

// ===== API yordamchilari =====
type Ids = {
  branch: number;
  wh: number;
  whB: number;
  zone: number;
  zoneB: number;
  kassa: number;
  bank: number;
  product: number;
  customers: number[];
  supplier: number;
};
type Warehouse = { id: number; name: string; zones: { id: number; type: string }[] };
async function ids(a: Api): Promise<Ids> {
  const branch = (await a.get<{ id: number; name: string }[]>("/api/branches")).find((b) => b.name === BRANCH.name)?.id;
  expect(branch, "ssenariy-15 filiali").toBeTruthy();
  const whs = await a.get<Warehouse[]>(`/api/warehouses?branchId=${branch}`);
  const wh = whs.find((w) => w.name === WH)!;
  const whB = whs.find((w) => w.name === WH_B)!;
  const acc = await a.get<{ id: number; name: string }[]>(`/api/money-accounts?branchId=${branch}`);
  const cps = async (role: string) =>
    (await a.get<{ items: { id: number; tin: string }[] }>(`/api/counterparties?role=${role}&q=Zz-15&size=50`)).items;
  const cs = await cps("CUSTOMER");
  const p = (await a.get<{ items: { id: number; name: string }[] }>(`/api/products?q=${encodeURIComponent(PRODUCT.name)}`)).items;
  return {
    branch: branch!,
    wh: wh.id,
    whB: whB.id,
    zone: wh.zones.find((z) => z.type === "MAIN")!.id,
    zoneB: whB.zones.find((z) => z.type === "MAIN")!.id,
    kassa: acc.find((x) => x.name === KASSA)!.id,
    bank: acc.find((x) => x.name === BANK)!.id,
    product: p.find((x) => x.name === PRODUCT.name)!.id,
    customers: customers.map((c) => cs.find((x) => x.tin === c.tin)!.id),
    supplier: (await cps("SUPPLIER")).find((x) => x.tin === supplier.tin)!.id,
  };
}

type Fin = { id: number; number: string; kind: string; status: string; total: string };
const finDocs = (a: Api, branch: number) => a.get<Fin[]>(`/api/opening-finance?branchId=${branch}`);
type Opening = {
  id: number;
  number: string;
  status: string;
  cutoffDate: string;
  totalQty: number;
  totalCost: string | null;
  lines: { batchNumber: string; expiryDate: string; cost: string | null; qty: number }[];
};
const goodsDoc = (a: Api, id: number) => a.get<Opening>(`/api/opening-balances/${id}`);
type StockRow = {
  batchId: number;
  zoneId: number;
  zoneType: string;
  batchNumber: string;
  expiryDate: string;
  qty: number;
  reserved: number;
  cost: string;
  costSum: string;
};
/** Filial qoldigʻi: «partiya zona turi soni», 0 qatorlarsiz. */
async function stock(a: Api, i: Ids): Promise<StockRow[]> {
  return (await a.get<{ items: StockRow[] }>(`/api/stock?branchId=${i.branch}&size=200`)).items.filter((r) => r.qty !== 0);
}
const stockMap = (rows: StockRow[]) => rows.map((r) => `${r.batchNumber} ${r.zoneType} ${r.qty}`).sort();

type Buckets = { debt: string; advance: string; overdue: string };
type DebtReport = { rows: { counterpartyId: number; tin: string; buckets: Buckets }[]; totals: Buckets };
const debts = (a: Api, side: "customers" | "suppliers", i: Ids) => a.get<DebtReport>(`/api/debts/${side}?branchId=${i.branch}`);
/** Hisobotdagi sof qarz (qatori yoʻq — 0). */
async function debtOf(a: Api, side: "customers" | "suppliers", i: Ids, id: number) {
  const b = (await debts(a, side, i)).rows.find((r) => r.counterpartyId === id)?.buckets;
  return cents(b?.debt) - cents(b?.advance);
}
const balance = async (a: Api, i: Ids, account: number) =>
  cents(
    (await a.get<{ id: number; balance: string }[]>(`/api/money-accounts?branchId=${i.branch}`)).find((x) => x.id === account)?.balance,
  );

type Order = {
  id: number;
  number: string;
  status: string;
  total: string;
  lines: { id: number }[];
  documents?: { saleNumber: string | null };
};
const orders = async (a: Api, i: Ids) =>
  (
    await a.get<{ items: { id: number; number: string; status: string }[] }>(
      `/api/orders?branchId=${i.branch}&customerId=${i.customers[0]}`,
    )
  ).items;
type Payment = { id: number; number: string; amount: string; status: string };
const payments = (a: Api, i: Ids) => a.get<Payment[]>(`/api/payments/customer?branchId=${i.branch}&customerId=${i.customers[0]}`);

/** A ombordagi yagona tovar BQ hujjati (bekor qilinganlarsiz). */
async function goodsId(a: Api, i: Ids): Promise<number> {
  const list = (
    await a.get<{ items: { id: number; warehouseId: number; status: string }[] }>(`/api/opening-balances?branchId=${i.branch}`)
  ).items.filter((d) => d.warehouseId === i.wh && d.status !== "CANCELLED");
  expect(list, "A omborda bitta tovar BQ").toHaveLength(1);
  return list[0].id;
}
/** 1-mijozning yagona buyurtmasi. */
async function orderId(a: Api, i: Ids): Promise<number> {
  const list = await orders(a, i);
  expect(list, "bitta buyurtma").toHaveLength(1);
  return list[0].id;
}
async function saleNumber(a: Api, i: Ids): Promise<string> {
  const n = (await a.get<Order>(`/api/orders/${await orderId(a, i)}`)).documents?.saleNumber;
  expect(n, "sotuv hujjati").toMatch(/^SV-/);
  return n!;
}

// =====================================================================================================================

test("Tayyorlov (CEO, API): filial, ombor, kassa, bank, xodimlar, mashina, mahsulot, 2 mijoz, YB, narx; kalit oʻchiq", async () => {
  test.setTimeout(180_000);
  const c = await ceo();
  expect(await flag(c), "«Yangi imkoniyatlar» — oʻchiq (standart)").toBe(false);
  const branch = (
    await c.post<{ id: number }>("/api/branches", {
      code: BRANCH.code,
      name: BRANCH.name,
      legalName: "Zz-15 Yanvar MChJ",
      tin: BRANCH.tin,
      address: "Sinov koʻchasi 15",
    })
  ).id;
  for (const name of [WH, WH_B]) await c.post("/api/warehouses", { branchId: branch, name, address: "Sinov koʻchasi 15" });
  const kassa = await c.post<{ id: number }>("/api/money-accounts", { branchId: branch, kind: "CASH", name: KASSA });
  await c.post("/api/money-accounts", {
    branchId: branch,
    kind: "BANK",
    name: BANK,
    bankName: "E2E bank",
    accountNo: "20208000900000000015",
  });
  const emp: Record<string, number> = {};
  for (const { first, last, ...e } of [KEEPER, PICKER, MARKER, OPERATOR, DRIVER, CASHIER]) {
    const r = await c.post<{ id: number }>("/api/employees", {
      ...e,
      branchId: branch,
      firstName: first,
      lastName: last,
      fullName: `${first} ${last}`,
      temporaryPassword: TEMP_PASSWORD,
      ...(e.roleCode === "CASHIER" ? { cashAccountIds: [kassa.id] } : {}),
    });
    emp[e.login] = r.id;
    const u = await as(e.login, TEMP_PASSWORD);
    await u.post("/api/auth/password", { currentPassword: TEMP_PASSWORD, newPassword: PASSWORD });
    await u.dispose();
  }
  await c.post(`/api/money-accounts/${kassa.id}/cashier`, { cashierId: emp[CASHIER.login] }, "put");
  await c.post("/api/vehicles", { branchId: branch, plateNumber: PLATE, model: "Labo", hasRefrigerator: false });
  const zone = await c.post<{ id: number }>("/api/sales-zones", { branchId: branch, name: "Zz-15 zona" });
  await c.post(`/api/sales-zones/${zone.id}/owner`, { employeeId: emp[OPERATOR.login] });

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
  for (const cu of customers) await c.post("/api/counterparties", { ...cu, customer: true, supplier: false, kind: "PHARMACY" });
  await c.post("/api/counterparties", { ...supplier, customer: false, supplier: true });
  const i = await ids(c);
  for (const id of i.customers)
    await c.post(
      `/api/counterparties/${id}/terms/${i.branch}`,
      { creditLimit: "10000000.00", paymentDays: 10, salesZoneId: zone.id },
      "put",
    );
  const base = (await c.get<{ id: number; base: boolean }[]>("/api/price-types")).find((x) => x.base)!.id;
  const no = await c.post<{ id: number }>("/api/price-changes", {
    branchId: i.branch,
    effectiveFrom: today(),
    note: "Ssenariy-15",
    lines: [{ productId: i.product, priceTypeId: base, newPrice: plain(PRICE) }],
  });
  await c.post(`/api/price-changes/${no.id}/submit`, {});
  expect(await stock(c, i), "yangi filial — qoldiq yoʻq").toHaveLength(0);
  await c.dispose();
});

test("Tovar BQ: Ombor mudiri 2 partiya kiritadi (UI, sana — bugun, «8.000,15», «8111.37», «1 040») → Direktor «Oʻtkazish» ikki marta, orqaga", async ({
  page,
}) => {
  const c = await ceo();
  const i = await ids(c);
  await loginAs(page, KEEPER.login, PASSWORD);
  await page.goto("/opening/goods/new");
  await choose(page, "Ombor", new RegExp(WH));
  await expect(field(page, "Qoldiq sanasi"), "standart sana — bugun").toHaveValue(uz(today()));
  await choose(page, "Zona", /Asosiy saqlash/);
  for (const [n, l] of [A, B].entries()) {
    await searchPick(page, "Mahsulot", "Zz-15", new RegExp(PRODUCT.name));
    await field(page, "Partiya").fill(l.batch);
    await field(page, "Yaroqlilik").fill(uz(l.expiry));
    await field(page, "Soni").fill(l.qtyTyped);
    await field(page, "Tannarx (1 dona)").fill(l.costTyped);
    await page.getByRole("button", { name: "Qator qoʻshish" }).click();
    await expect(page.getByText(`Qatorlar · ${n + 1}`)).toBeVisible();
  }
  await page.getByRole("button", { name: "Qoralamani saqlash" }).click(); // ikki marta — pastda alohida (topilgan xato)
  await expect(page).toHaveURL(/\/opening\/goods\/\d+$/, { timeout: 20_000 });
  const goods = Number(page.url().split("/").pop());
  await expect(page.getByRole("button", { name: "Oʻtkazish", exact: true }), "Ombor mudiri oʻtkaza olmaydi").toHaveCount(0);
  expect(await goodsId(c, i), "bitta qoralama").toBe(goods);

  await loginAs(page, CEO_LOGIN, CEO_PASSWORD);
  await page.goto(`/opening/goods/${goods}`);
  await expect(page.getByText("Qatorlar · 2")).toBeVisible({ timeout: 20_000 });
  await expect(page.getByRole("combobox", { name: "Ombor", exact: true })).toContainText(WH, { timeout: 20_000 });
  await expect(page.getByRole("row", { name: new RegExp(A.batch) })).toContainText(money(A.cost));
  await expect(page.getByRole("row", { name: new RegExp(B.batch) })).toContainText(money(B.cost));
  await page.getByRole("button", { name: "Oʻtkazish", exact: true }).dblclick();
  await expect(page.getByRole("status").getByText("Qoldiq omborga kirdi").first()).toBeVisible({ timeout: 30_000 });
  // Orqaga va yana oldinga — hujjat oʻtkazilgan, qayta oʻtkazish tugmasi yoʻq
  await page.goto("/opening");
  await page.goBack();
  await expect(page.getByText("Qoldiq omborga kirgan")).toBeVisible({ timeout: 20_000 });
  await expect(page.getByRole("button", { name: "Oʻtkazish", exact: true })).toHaveCount(0);

  const d = await goodsDoc(c, goods);
  expect([d.status, d.cutoffDate]).toEqual(["POSTED", today()]);
  expect(d.lines.map((l) => [l.batchNumber, l.expiryDate, cents(l.cost), l.qty])).toEqual(
    [A, B].map((l) => [l.batch, l.expiry, l.cost, l.qty]),
  );
  expect(stockMap(await stock(c, i)), "qoldiq = BQ (bir marta)").toEqual([`${A.batch} MAIN ${A.qty}`, `${B.batch} MAIN ${B.qty}`]);
  await c.dispose();
});

test("Qarz va pul BQ (CEO, UI; sana — bugun): mijozlar, YB, kassa va bank — har biri ikki marta «Oʻtkazish» → bir marta", async ({
  page,
}) => {
  test.setTimeout(180_000);
  const c = await ceo();
  const i = await ids(c);
  await loginAs(page, CEO_LOGIN, CEO_PASSWORD);

  // Mijozlar qarzi
  let dialog = await openCell(page, 1, "Mijozlar qarzi");
  await expect(dialog.getByLabel(/^Kesish sanasi/), "standart sana — bugun").toHaveValue(uz(today()));
  for (const [n, l] of DEBT_LINES.entries()) {
    await searchPick(page, `${n + 1}. Kontragent`, customers[l.c].name, new RegExp(customers[l.c].name));
    await dialog
      .getByLabel(/^Summa/)
      .nth(n)
      .fill(l.typed);
    if (l.due)
      await dialog
        .getByLabel(/^Toʻlov muddati/)
        .nth(n)
        .fill(uz(l.due));
    if (l.ref)
      await dialog
        .getByLabel(/^Asos hujjat №/)
        .nth(n)
        .fill(l.ref);
  }
  await saveAndPost(page, c, i.branch, "CUSTOMER_DEBT", "Mijozlar qarzi", DEBT0 + DEBT1);

  // YB qarzi: «4 500 000.75»
  dialog = await openCell(page, 2, "Yetkazib beruvchilar qarzi");
  await searchPick(page, "1. Kontragent", supplier.name, new RegExp(supplier.name));
  await dialog
    .getByLabel(/^Summa/)
    .first()
    .fill("4 500 000.75");
  await saveAndPost(page, c, i.branch, "SUPPLIER_DEBT", "Yetkazib beruvchilar qarzi", SUP0);

  // Kassa «1.250.000,50» va bank «5000000,1»
  dialog = await openCell(page, 3, "Kassa va bank");
  for (const [n, [name, typed]] of (
    [
      [KASSA, "1.250.000,50"],
      [BANK, "5000000,1"],
    ] as const
  ).entries()) {
    await choose(page, `${n + 1}. Hisob`, new RegExp(name));
    await dialog
      .getByLabel(/^Summa/)
      .nth(n)
      .fill(typed);
  }
  await saveAndPost(page, c, i.branch, "MONEY", "Kassa va bank", CASH0 + BANK0);

  expect(await debtOf(c, "customers", i, i.customers[0]), "1-mijoz qarzi = BQ").toBe(DEBT0);
  expect(await debtOf(c, "customers", i, i.customers[1]), "2-mijoz avansi = BQ").toBe(DEBT1);
  expect(await debtOf(c, "suppliers", i, i.supplier), "YB qarzi = BQ").toBe(SUP0);
  expect([await balance(c, i, i.kassa), await balance(c, i, i.bank)], "kassa va bank = BQ").toEqual([CASH0, BANK0]);
  await c.dispose();
});

test("Takror yuklash: oʻtkazilgan BQ ga Excel, shu qarz fayli va ikkinchi qarz/kassa BQ — rad, raqamlar oʻzgarmaydi", async () => {
  const c = await ceo();
  const i = await ids(c);
  const goods = await goodsId(c, i);
  const upload = (name: string, bytes: Buffer) => {
    const fd = new FormData();
    fd.append("file", new File([new Uint8Array(bytes)], name, { type: XLSX_MIME }));
    return fd;
  };
  // Tovar: hujjat oʻtkazilgan — fayl yuklanmaydi, qayta oʻtkazilmaydi
  const file = xlsx([{ name: "Boshlangʻich qoldiq", rows: [["Mahsulot kodi"], [PRODUCT.barcode]] }]);
  const late = await c.multipart(`/api/opening-balances/${goods}/import?apply=true`, upload("zz15-qoldiq.xlsx", file));
  expect(late.status, late.body.slice(0, 300)).toBeGreaterThanOrEqual(400);
  expect(late.status, late.body.slice(0, 300)).toBeLessThan(500);
  const again = await c.raw(`/api/opening-balances/${goods}/post`);
  expect([again.status, problem(again).code]).toEqual([409, "opening.notDraft"]);
  // Mijozlar qarzi — fayl bilan yana
  const debtFile = xlsx([
    {
      name: "Mijozlar qarzi",
      rows: [DEBT_HEAD("Mijoz"), ...DEBT_LINES.map((l) => [BRANCH.code, customers[l.c].tin, "", l.typed, "", l.ref])],
    },
  ]);
  const preview = await c.multipart(`/api/opening-import/preview?cutoffDate=${today()}`, upload("zz15-qarz.xlsx", debtFile));
  expect(preview.status, preview.body.slice(0, 500)).toBe(200);
  expect((JSON.parse(preview.body) as { canApply: boolean }).canApply, "oʻtkazilgan qarz ustiga — yuklab boʻlmaydi").toBe(false);
  const applied = await c.multipart(`/api/opening-import/apply?cutoffDate=${today()}&post=true`, upload("zz15-qarz.xlsx", debtFile));
  expect(applied.status, applied.body.slice(0, 300)).toBeGreaterThanOrEqual(400);
  expect(applied.status, applied.body.slice(0, 300)).toBeLessThan(500);
  // Qoʻlda ikkinchi hujjat — qoralama boʻladi, oʻtkazilmaydi
  for (const [kind, line] of [
    ["CUSTOMER_DEBT", { counterpartyId: i.customers[0], amount: plain(DEBT0) }],
    ["SUPPLIER_DEBT", { counterpartyId: i.supplier, amount: plain(SUP0) }],
    ["MONEY", { accountId: i.kassa, amount: plain(CASH0) }],
  ] as const) {
    const d = await c.post<Fin>("/api/opening-finance", { kind, branchId: i.branch, cutoffDate: today(), lines: [line] });
    const r = await c.raw(`/api/opening-finance/${d.id}/post`);
    expect([r.status, problem(r).code], `${kind}: ikkinchi BQ`).toEqual([409, "opening.fin.alreadyPosted"]);
    await c.post(`/api/opening-finance/${d.id}/cancel`, { reason: "Ssenariy-15: takror" });
  }
  expect(stockMap(await stock(c, i))).toEqual([`${A.batch} MAIN ${A.qty}`, `${B.batch} MAIN ${B.qty}`]);
  expect(await debtOf(c, "customers", i, i.customers[0])).toBe(DEBT0);
  expect(await debtOf(c, "suppliers", i, i.supplier)).toBe(SUP0);
  expect(await balance(c, i, i.kassa)).toBe(CASH0);
  await c.dispose();
});

test("Buyurtma (Operator, UI): BQ qoldigʻidan 17 dona = 209 876,39 — «Navbatga oʻtkazish» ikki marta, orqaga → bitta; zahira 12 + 5", async ({
  page,
}) => {
  const c = await ceo();
  const i = await ids(c);
  await loginAs(page, OPERATOR.login, PASSWORD);
  await page.goto("/orders");
  await page.getByRole("button", { name: "Yangi buyurtma" }).first().click();
  await searchPick(page, "Mijoz", customers[0].name, new RegExp(customers[0].name));
  await choose(page, "Joʻnatiladigan ombor", new RegExp(WH));
  await choose(page, "Toʻlov turi", /^Perechisleniye/);
  await searchPick(page, "Mahsulot", "Zz-15", new RegExp(PRODUCT.name));
  await field(page, "Miqdor").first().fill(String(SOLD));
  await page.getByRole("button", { name: "Qator qoʻshish" }).click();
  await page.getByRole("button", { name: "Qoralamani saqlash" }).click();
  await expect(page.getByText("Qoralama saqlandi")).toBeVisible();
  await expect(page).toHaveURL(/\/orders\/\d+/);
  await expect(page.locator(`dl[aria-label="Jami"]`).getByText(money(SALE), { exact: true }).last()).toBeVisible();
  await page.getByRole("button", { name: "Navbatga oʻtkazish" }).dblclick();
  await expect(page.getByText("Buyurtma navbatga yuborildi").first()).toBeVisible();
  await page.goBack();
  await page.goForward();

  const list = await orders(c, i);
  expect(
    list.map((o) => o.status),
    "bitta buyurtma, navbatda",
  ).toEqual(["QUEUED"]);
  const o = await c.get<Order>(`/api/orders/${list[0].id}`);
  expect(cents(o.total)).toBe(SALE);
  const rows = await stock(c, i);
  expect(rows.map((r) => `${r.batchNumber} ${r.reserved}`).sort(), "zahira FEFO: A toʻliq, qolgani B").toEqual([
    `${A.batch} ${A.qty}`,
    `${B.batch} ${SOLD_B}`,
  ]);
  expect(await debtOf(c, "customers", i, i.customers[0]), "yetkazilmaguncha qarz oʻzgarmaydi").toBe(DEBT0);
  await c.dispose();
});

test("Yigʻish → tekshiruv → reys → yetkazildi (har qadam oʻz roli, API): qoldiq 0 + 1 035, qarz = BQ + sotuv", async () => {
  test.setTimeout(180_000);
  const c = await ceo();
  const i = await ids(c);
  const order = await orderId(c, i);
  const url = `/api/orders/${order}`;
  const k = await as(KEEPER.login, PASSWORD);
  await k.post(`${url}/time`, { pickMinutes: 15, markMinutes: 10 });
  const picker = (await k.get<{ id: number; name: string }[]>(`/api/orders/pickers?branchId=${i.branch}`)).find((p) =>
    p.name.includes(PICKER.first),
  );
  expect(picker, "yigʻuvchi roʻyxatda").toBeTruthy();
  await k.post(`${url}/assign-picker`, { pickerId: picker!.id, reason: "Ssenariy-15" });
  const pk = await as(PICKER.login, PASSWORD);
  const picking = await pk.post<Order>(`${url}/pick/start`);
  await pk.post(`${url}/pick/finish`, { lines: picking.lines.map((l) => ({ lineId: l.id })) });
  await pk.dispose();
  const after = await k.get<Order>(url);
  if (after.status === "MARKING") {
    const mk = await as(MARKER.login, PASSWORD);
    const work = await mk.post<{ unmarkedLines: { lineId: number }[] }>(`/api/marking/orders/${order}/start`);
    await mk.post(`/api/marking/orders/${order}/confirm`, { lineIds: work.unmarkedLines.map((l) => l.lineId) });
    await mk.post(`/api/marking/orders/${order}/finish`, { verified: false });
    await mk.dispose();
  }
  await k.post(`${url}/check`, { checkedLines: after.lines.map((l) => l.id), places: 1 });
  await k.dispose();

  const opts = await c.get<{ vehicles: { id: number; plateNumber: string }[]; drivers: { id: number; fullName: string }[] }>(
    `/api/trips/options?branchId=${i.branch}`,
  );
  const trip = await c.post<{ id: number; stops: { id: number; orderId: number }[] }>("/api/trips", {
    vehicleId: opts.vehicles.find((v) => v.plateNumber === PLATE)!.id,
    driverId: opts.drivers.find((d) => d.fullName.includes(DRIVER.first))!.id,
    tripDate: today(),
    orderIds: [order],
  });
  const stop = `/api/trips/${trip.id}/stops/${trip.stops.find((s) => s.orderId === order)!.id}`;
  const dr = await as(DRIVER.login, PASSWORD);
  await dr.post(`/api/trips/${trip.id}/load-all`);
  await dr.post(`/api/trips/${trip.id}/start`);
  const photo = new FormData();
  photo.append("file", new File([new Uint8Array(PNG)], "yetkazildi.png", { type: "image/png" }));
  const up = await dr.multipart(`${stop}/photos`, photo);
  expect([200, 201], up.body.slice(0, 300)).toContain(up.status);
  // Ikki marta «Yetkazildi» (parallel) — sotuv va qarz bir marta
  const [x, y] = await Promise.all([dr.raw(`${stop}/deliver`, { cash: null }), dr.raw(`${stop}/deliver`, { cash: null })]);
  expect([x.status, y.status], `${x.body.slice(0, 200)} | ${y.body.slice(0, 200)}`).toContain(200);
  expect(Math.max(x.status, y.status), "ikkinchisi — 500 emas").toBeLessThan(500);
  await dr.post(`/api/trips/${trip.id}/finish`);
  await dr.dispose();

  const done = await c.get<Order>(url);
  expect(done.status).toBe("DELIVERED");
  await saleNumber(c, i);
  expect(stockMap(await stock(c, i)), "A tugadi, B dan 5 dona ketdi").toEqual([`${B.batch} MAIN ${B.qty - SOLD_B}`]);
  expect(await debtOf(c, "customers", i, i.customers[0]), "qarz = BQ + sotuv").toBe(DEBT0 + SALE);
  await c.dispose();
});

test("Kassir (UI): qisman toʻlov «250.000,25» — «Tasdiqlash» ikki marta, orqaga → bitta MT; BQ qarzi yopildi, qolgani sotuvga; chiqim 45 000,70", async ({
  page,
}) => {
  const c = await ceo();
  const i = await ids(c);
  await loginAs(page, CASHIER.login, PASSWORD);
  await page.goto("/payments/mt/new");
  await searchPick(page, "Mijoz", customers[0].name, new RegExp(customers[0].name));
  await choose(page, "Kassa", new RegExp(KASSA));
  const sum = field(page, "Summa");
  for (const typed of ["250 000,25", "250000.25", "250.000,25"]) {
    await sum.fill(typed);
    await sum.press("Tab");
    await expect(sum, `«${typed}»`).toHaveValue(money(PAY));
  }
  await page.getByRole("button", { name: "Tasdiqlash", exact: true }).first().click();
  const dlg = page.getByRole("dialog", { name: "Toʻlovni tasdiqlaysizmi?" });
  await expect(dlg.getByText(`${money(DEBT0 + SALE)} → ${money(DEBT0 + SALE - PAY)}`)).toBeVisible();
  await dlg.getByRole("button", { name: "Tasdiqlash", exact: true }).dblclick();
  await expect(page).toHaveURL(/\/payments\/mt\/\d+$/);
  await expect(page.getByText(/Tasdiqlangan toʻlov tahrirlanmaydi/)).toBeVisible();
  await page.goBack();
  await page.goForward();
  await expect(page.getByText(/Tasdiqlangan toʻlov tahrirlanmaydi/)).toBeVisible();

  const list = await payments(c, i);
  expect(
    list.map((p) => [p.status, cents(p.amount)]),
    "bitta oʻtkazilgan MT",
  ).toEqual([["POSTED", PAY]]);
  const mt = await c.get<{ advance: string | null; allocations: { docNumber: string; amount: string }[] }>(
    `/api/payments/customer/${list[0].id}`,
  );
  const bq = (await finDocs(c, i.branch)).find((d) => d.kind === "CUSTOMER_DEBT" && d.status === "POSTED")!;
  expect(
    mt.allocations.map((x) => [x.docNumber, cents(x.amount)]),
    "avval eski BQ qarzi, qolgani bugungi sotuvga",
  ).toEqual([
    [bq.number, DEBT0],
    [await saleNumber(c, i), PAY_SALE],
  ]);
  expect(cents(mt.advance), "avans yoʻq").toBe(0n);

  const cs = await as(CASHIER.login, PASSWORD);
  const items = await c.get<{ id: number; direction: string; system: boolean; active: boolean }[]>("/api/expense-items");
  const out = items.filter((x) => x.active && x.direction === "EXPENSE");
  const item = out.find((x) => !x.system) ?? out[0];
  expect(item, "xarajat moddasi").toBeTruthy();
  await cs.post("/api/cash-ops", { branchId: i.branch, accountId: i.kassa, direction: "OUT", itemId: item!.id, amount: "45 000,70" });
  await cs.dispose();
  expect(await balance(c, i, i.kassa), "kassa = BQ + toʻlov − chiqim").toBe(CASH_END);
  await c.dispose();
});

test("Yangi kirim (UI): shu dorining boshqa partiyasi 25 × «7 654,33» — «Oʻtkazish» ikki marta → bitta; YB qarzi = BQ + kirim", async ({
  page,
}) => {
  const c = await ceo();
  const i = await ids(c);
  await loginAs(page, CEO_LOGIN, CEO_PASSWORD);
  await page.goto("/receipts");
  await page.getByRole("button", { name: "Yangi kirim" }).first().click();
  await choose(page, "Ombor", new RegExp(WH));
  await searchPick(page, "Yetkazib beruvchi", supplier.name, new RegExp(supplier.name));
  await field(page, "Yetkazib beruvchi nakladnoyi raqami").fill("ZZ15-NAK-1");
  await searchPick(page, "Mahsulot", "Zz-15", new RegExp(PRODUCT.name));
  await choose(page, "Zona", /Asosiy saqlash/);
  await field(page, "Partiya").fill(C.batch);
  await field(page, "Yaroqlilik").fill(uz(C.expiry));
  await field(page, "Soni").fill(String(C.qty));
  await field(page, "Faktura narxi (1 dona)").fill(C.costTyped);
  await page.getByRole("button", { name: "Qator qoʻshish" }).click();
  await page.getByRole("button", { name: "Qoralamani saqlash" }).click();
  await expect(page.getByText("Qoralama saqlandi")).toBeVisible();
  await page.getByRole("button", { name: "Qabul qilish" }).click();
  const accept = page.getByRole("dialog", { name: "Tovarni qabul qilish" });
  await accept.getByLabel(/^Yaroqli\s*\*?$/).fill(String(C.qty));
  await accept.getByRole("button", { name: "Qabulni tasdiqlash" }).click();
  await expect(page.getByText("Tovar Qabul zonasida — sotuvga yopiq")).toBeVisible();
  await page.getByRole("button", { name: "Oʻtkazish", exact: true }).first().dblclick();
  const postDialog = page.getByRole("dialog", { name: "Kirimni oʻtkazish" });
  if (await postDialog.isVisible().catch(() => false)) await postDialog.getByRole("button", { name: "Oʻtkazish" }).dblclick();
  await expect(page.getByText("Kirim oʻtkazildi").first()).toBeVisible();

  expect(stockMap(await stock(c, i)), "C partiyasi alohida, B oʻzgarmadi").toEqual([
    `${B.batch} MAIN ${B.qty - SOLD_B}`,
    `${C.batch} MAIN ${C.qty}`,
  ]);
  expect(await debtOf(c, "suppliers", i, i.supplier), "YB qarzi = BQ + kirim (bir marta)").toBe(SUP_END);
  await c.dispose();
});

test("Mijoz qaytarishi: Operator (UI) A dan 1, B dan 2 → Ombor mudiri qabul qiladi (ikki marta bosish) → Karantin, qarz − 37 037,01", async ({
  page,
}) => {
  const c = await ceo();
  const i = await ids(c);
  await loginAs(page, OPERATOR.login, PASSWORD);
  await page.goto("/customer-returns/new");
  const main = page.getByRole("main");
  await main.getByRole("combobox", { name: "Mijoz", exact: true }).click();
  await page.getByPlaceholder("Qidirish").fill(customers[0].name);
  await page.getByRole("option", { name: new RegExp(customers[0].name) }).click();
  await main.getByRole("combobox", { name: "Asos — sotuv hujjati", exact: true }).click();
  await page
    .getByRole("option", { name: new RegExp(await saleNumber(c, i)) })
    .first()
    .click();
  for (const [n, [l, qty]] of (
    [
      [A, RET_A],
      [B, RET_B],
    ] as const
  ).entries()) {
    await main.getByLabel(new RegExp(`${PRODUCT.name}, ${l.batch}: qaytarilayotgan miqdor`)).fill(String(qty));
    await main
      .getByRole("combobox", { name: new RegExp(`${PRODUCT.name}.*: sabab`) })
      .nth(n)
      .click();
    await page.getByRole("option", { name: "Mijoz rad etdi" }).click();
  }
  await main.getByRole("button", { name: "Qabul qilishga yuborish" }).dblclick();
  await expect(page.getByText("Hujjat ombor mudiriga yuborildi").first()).toBeVisible();
  expect(await debtOf(c, "customers", i, i.customers[0]), "qabulgacha qarz oʻzgarmaydi").toBe(DEBT0 + SALE - PAY);

  await loginAs(page, KEEPER.login, PASSWORD);
  await page.goto("/customer-returns");
  const rows = page.getByRole("row", { name: /QM-/ }).filter({ hasText: customers[0].name });
  await expect(rows, "ikki marta yuborishda ham bitta QM").toHaveCount(1);
  await rows.first().click();
  await expect(page).toHaveURL(/\/customer-returns\/\d+$/);
  await page.getByRole("button", { name: "Qabul qilish va tasdiqlash" }).click();
  await page
    .getByRole("dialog", { name: "Qaytarishni tasdiqlaysizmi?" })
    .getByRole("button", { name: "Qabul qilish va tasdiqlash" })
    .dblclick();
  await expect(page.getByText("Hujjat tasdiqlangan").first()).toBeVisible();

  expect(stockMap(await stock(c, i)), "qaytgan tovar — oʻz partiyasida, Karantinda").toEqual(STOCK_END);
  expect(await debtOf(c, "customers", i, i.customers[0]), "qarz = BQ + sotuv − toʻlov − qaytarish").toBe(DEBT_END);
  await c.dispose();
});

const STOCK_END = [
  `${A.batch} QUARANTINE ${RET_A}`,
  `${B.batch} MAIN ${B.qty - SOLD_B}`,
  `${B.batch} QUARANTINE ${RET_B}`,
  `${C.batch} MAIN ${C.qty}`,
].sort();

test("Kassa kunini yopish (UI): «1.455.000,05» = BQ + toʻlov − chiqim — «Kunni yopish» ikki marta → CEO tasdiqlaydi; yopilgan kunga MT rad", async ({
  page,
}) => {
  const c = await ceo();
  const i = await ids(c);
  await loginAs(page, CASHIER.login, PASSWORD);
  await page.goto(`/cash/close?acct=${i.kassa}`);
  await expect(page.getByRole("heading", { name: "Kassa kunini yopish" })).toBeVisible();
  await page.getByRole("radio", { name: "Jami summa" }).click();
  await field(page, "Sanoq jami").fill("1.455.000,05");
  await field(page, "Sanoq jami").press("Tab");
  await expect(page.getByText("Mos keldi — sanoq tizim qoldigʻiga teng")).toBeVisible();
  await page.getByRole("button", { name: "Kunni yopish" }).last().click();
  await page.getByRole("dialog").getByRole("button", { name: "Kunni yopish" }).dblclick();
  await expect(page.getByText(/tasdiqqa yuborildi/).first()).toBeVisible();

  await loginAs(page, CEO_LOGIN, CEO_PASSWORD);
  await page.goto(`/cash/close?acct=${i.kassa}`);
  await page.getByRole("button", { name: "Tasdiqlash", exact: true }).click();
  await expect(page.getByText(/kassa kuni yopildi/).first()).toBeVisible();
  type Close = { status: string; counted: string; expected: string; diff: string };
  const closes = await c.get<Close[]>(`/api/cash-close?branchId=${i.branch}&accountId=${i.kassa}`);
  expect(
    closes.map((x) => [x.status, cents(x.expected), cents(x.counted), cents(x.diff)]),
    "bitta yopilgan kun, farq 0",
  ).toEqual([["CLOSED", CASH_END, CASH_END, 0n]]);

  // Yopilgandan keyin shu kunga toʻlov kirmaydi
  const body = { branchId: i.branch, customerId: i.customers[0], accountId: i.kassa, amount: "1 000,00" };
  const late = await c.raw("/api/payments/customer", body);
  const r = late.status < 300 ? await c.raw(`/api/payments/customer/${(JSON.parse(late.body) as { id: number }).id}/post`) : late;
  expect(r.status, `yopilgan kunga MT: ${r.body.slice(0, 200)}`).toBeGreaterThanOrEqual(400);
  expect(r.status).toBeLessThan(500);
  expect(await balance(c, i, i.kassa)).toBe(CASH_END);
  await c.dispose();
});

test("SOLISHTIRISH — tovar (tiyinigacha): har partiya va zonada qoldiq = jurnal; tannarx = BQ + kirim − sotuv + qaytarish", async () => {
  const c = await ceo();
  const i = await ids(c);
  const rows = await stock(c, i);
  expect(stockMap(rows)).toEqual(STOCK_END);
  type Move = { qty: number; docType: string; balance: number };
  for (const r of rows) {
    const b = await c.get<{ qty: number; moves: Move[] }>(`/api/stock/batch?batchId=${r.batchId}&zoneId=${r.zoneId}`);
    const what = `${r.batchNumber} ${r.zoneType}`;
    expect(
      b.moves.reduce((s, m) => s + m.qty, 0),
      `${what}: jurnal yigʻindisi = qoldiq`,
    ).toBe(r.qty);
    expect(b.qty, `${what}: partiya kartasi`).toBe(r.qty);
    expect(r.reserved, `${what}: zahira qolmagan`).toBe(0);
  }
  type Card = { total: number; moves: { docType: string; in: number; out: number }[] };
  const card = await c.get<Card>(`/api/stock/product-card/${i.product}?branchId=${i.branch}`);
  const by = (t: string) => card.moves.filter((m) => m.docType === t).reduce((s, m) => s + m.in - m.out, 0);
  expect(
    { BQ: by("BQ"), SV: by("SV"), KR: by("KR"), QM: by("QM") },
    `hujjat turlari boʻyicha: ${JSON.stringify(card.moves.map((m) => [m.docType, m.in, m.out]))}`,
  ).toEqual({ BQ: A.qty + B.qty, SV: -SOLD, KR: C.qty, QM: RET_A + RET_B });
  expect(
    card.moves.reduce((s, m) => s + m.in - m.out, 0),
    "jurnal = kartochka",
  ).toBe(card.total);
  expect(card.total).toBe(A.qty + B.qty - SOLD + C.qty + RET_A + RET_B);

  const value = A.cost * BigInt(RET_A) + B.cost * BigInt(B.qty - SOLD_B + RET_B) + C.cost * BigInt(C.qty); // = BQ + kirim − sotilgan + qaytgan
  expect(
    rows.reduce((s, r) => s + cents(r.costSum), 0n),
    "partiyalar tannarxi",
  ).toBe(value);
  expect(cents((await c.get<{ value: string }>(`/api/stock/summary?branchId=${i.branch}`)).value), "«Qoldiqlar» jami tannarxi").toBe(value);
  expect(cents((await c.get<{ costSum: string }>(`/api/stock/products?branchId=${i.branch}`)).costSum), "mahsulotlar boʻyicha").toBe(value);
  await c.dispose();
});

test("SOLISHTIRISH — qarz (tiyinigacha): mijoz = BQ + sotuv − toʻlov − qaytarish, YB = BQ + kirim; akt sverka, hujjatlar, hisobot; UI", async ({
  page,
}) => {
  const c = await ceo();
  const i = await ids(c);
  type Act = {
    opening: string;
    closing: string;
    debitTotal: string;
    creditTotal: string;
    lines: { docType: string; debit: string; credit: string; balance: string }[];
  };
  const act = (side: string, id: number, from: string, to: string) =>
    c.get<Act>(`/api/debts/${side}/${id}/act?branchId=${i.branch}&from=${from}&to=${to}`);
  const net = (a: Act, t: string) => a.lines.filter((l) => l.docType === t).reduce((s, l) => s + cents(l.debit) - cents(l.credit), 0n);
  for (const [side, id, parts, end] of [
    ["customers", i.customers[0], { BQ: DEBT0, SV: SALE, MT: -PAY, QM: -RET }, DEBT_END],
    ["customers", i.customers[1], { BQ: DEBT1 }, DEBT1],
    ["suppliers", i.supplier, { BQ: SUP0, KR: RECEIPT }, SUP_END],
  ] as const) {
    const a = await act(side, id, RUN_DAY, today());
    const what = `akt ${side} ${id}`;
    expect(cents(a.opening), `${what}: ochilish`).toBe(0n);
    for (const [t, v] of Object.entries(parts)) expect(net(a, t), `${what}: ${t} (${JSON.stringify(a.lines)})`).toBe(v);
    expect(
      a.lines.every((l) => l.docType in parts),
      `${what}: ortiqcha hujjat yoʻq`,
    ).toBe(true);
    expect(cents(a.closing), `${what}: yakun`).toBe(end);
    expect(cents(a.opening) + cents(a.debitTotal) - cents(a.creditTotal), `${what}: arifmetika`).toBe(end);
    expect(a.lines[0].docType, `${what}: BQ kunning boshqa hujjatlaridan oldin`).toBe("BQ");
    expect(cents(a.lines.at(-1)!.balance), `${what}: oxirgi qator qoldigʻi = yakun`).toBe(end);
    expect(await debtOf(c, side, i, id), `${what} = qarzlar hisoboti`).toBe(end);
    // Ertaga ochilish saldosi — bugungi yakun; kecha — hali hech narsa
    expect(cents((await act(side, id, shift(RUN_DAY, -30), shift(RUN_DAY, -1))).closing), `${what}: kecha yakuni`).toBe(0n);
  }
  const report = await debts(c, "customers", i);
  expect([cents(report.totals.debt), cents(report.totals.advance), cents(report.totals.overdue)], "hisobot jami").toEqual([
    DEBT_END,
    -DEBT1,
    0n,
  ]);
  type Doc = { docType: string; docNumber: string; total: string; paid: string; returned: string; open: string };
  const docs = (await c.get<Doc[]>(`/api/debts/customers/${i.customers[0]}/docs?branchId=${i.branch}`)).filter((d) => cents(d.open) !== 0n);
  expect(
    docs.map((d) => [d.docNumber, cents(d.total), cents(d.paid), cents(d.returned), cents(d.open)]),
    "ochiq hujjat — faqat sotuv (BQ yopilgan)",
  ).toEqual([[await saleNumber(c, i), SALE, PAY_SALE, RET, DEBT_END]]);

  await loginAs(page, CEO_LOGIN, CEO_PASSWORD);
  await page.goto("/debts/customers");
  await expect(page.getByRole("row").filter({ hasText: customers[0].name }).first()).toContainText(money(DEBT_END));
  await page.goto(`/debts/suppliers/${i.supplier}?name=${encodeURIComponent(supplier.name)}`);
  await expect(page.getByRole("main").getByText(money(SUP_END)).first(), "YB qarz kartasi").toBeVisible();
  await c.dispose();
});

test("SOLISHTIRISH — kassa va hisobotlar (tiyinigacha): koʻchirma, kassa paneli, savdo, mahsulot, qaytarish, foyda", async () => {
  const c = await ceo();
  const i = await ids(c);
  const period = `from=${RUN_DAY}&to=${today()}`;
  // Kassa va bank koʻchirmasi
  type Statement = { opening: string; income: string; expense: string; closing: string; moves: { amount: string; docType: string }[] };
  for (const [id, income, expense, end] of [
    [i.kassa, CASH0 + PAY, EXPENSE, CASH_END],
    [i.bank, BANK0, 0n, BANK0],
  ] as const) {
    const s = await c.get<Statement>(`/api/money-accounts/${id}/statement?${period}`);
    expect([cents(s.opening), cents(s.income), cents(s.expense), cents(s.closing)], "koʻchirma").toEqual([0n, income, expense, end]);
    expect(
      s.moves.reduce((t, m) => t + cents(m.amount), 0n),
      "harakatlar yigʻindisi",
    ).toBe(end);
    expect(await balance(c, i, id), "hisob qoldigʻi = koʻchirma").toBe(end);
  }
  type Panel = {
    balances: { cash: string; bank: string; total: string };
    accounts: { id: number; closing: string }[];
    flows: { customerPayments: string; otherExpense: string };
  };
  const panel = await c.get<Panel>(`/api/cash-panel?branchId=${i.branch}&${period}`);
  expect([panel.balances.cash, panel.balances.bank, panel.balances.total].map(cents)).toEqual([CASH_END, BANK0, CASH_END + BANK0]);
  expect([panel.flows.customerPayments, panel.flows.otherExpense].map(cents), "panel: toʻlov va chiqim").toEqual([PAY, EXPENSE]);

  // Savdo hisoboti: sotuv, qaytarish, tannarx (QQS toʻlovchi filialda — QQSsiz, sotuv qatori boʻyicha yaxlitlanadi)
  const vatPayer = (await c.get<{ id: number; vatPayer: boolean }[]>("/api/branches")).find((b) => b.id === i.branch)!.vatPayer;
  const exVat = (v: bigint) => (vatPayer ? (v * 100n * 2n + 112n) / (112n * 2n) : v);
  const cogs =
    exVat(A.cost * BigInt(A.qty)) + exVat(B.cost * BigInt(SOLD_B)) - exVat(A.cost * BigInt(RET_A)) - exVat(B.cost * BigInt(RET_B));
  type Sales = { sales: string; returns: string; net: string; cost: string; profit: string; orders: number };
  const sales = (await c.get<{ total: Sales }>(`/api/reports/sales?branchId=${i.branch}&${period}&groupBy=CUSTOMER`)).total;
  expect([sales.sales, sales.returns, sales.net, sales.cost].map(cents), "savdo hisoboti").toEqual([SALE, RET, SALE - RET, cogs]);
  type Product = { qtySold: number; qtyReturned: number; net: string; cost: string; profit: string };
  const prod = (await c.get<{ total: Product }>(`/api/reports/product-sales?branchId=${i.branch}&${period}`)).total;
  expect([prod.qtySold, prod.qtyReturned, cents(prod.net), cents(prod.cost), cents(prod.profit)], "mahsulotlar savdosi").toEqual([
    SOLD,
    RET_A + RET_B,
    SALE - RET,
    cogs,
    cents(sales.profit),
  ]);
  const ret = (await c.get<{ total: { qty: number; amount: string } }>(`/api/reports/returns?branchId=${i.branch}&${period}`)).total;
  expect([ret.qty, cents(ret.amount)], "qaytarishlar hisoboti").toEqual([RET_A + RET_B, RET]);

  // Foyda va zarar (oy) — oy almashgan boʻlsa (tungi CI) solishtirilmaydi
  if (RUN_DAY.slice(0, 7) === today().slice(0, 7)) {
    type Pnl = { months: { month: string; cost: string; gross: string; expenses: string; net: string }[] };
    const pnl = (await c.get<Pnl>(`/api/reports/director/profit-loss?branchId=${i.branch}&months=1`)).months.at(-1)!;
    expect([pnl.cost, pnl.gross, pnl.expenses, pnl.net].map(cents), "foyda va zarar (BQ foydaga kirmaydi)").toEqual([
      cogs,
      cents(sales.profit),
      EXPENSE,
      cents(sales.profit) - EXPENSE,
    ]);
  }
  await c.dispose();
});

// ===== Topilgan xatolarni tekshirish (B ombor, qoralama — solishtirishga taʼsir qilmaydi) =====

/** Yangi tovar BQ (B ombor, 1 qator × 3 dona), tugma ikki marta bosiladi → bekor qilinmagan hujjatlar holati; tozalaydi. */
async function newGoodsTwice(page: Page, login: string, password: string, button: string): Promise<string[]> {
  const c = await ceo();
  const i = await ids(c);
  const live = async () =>
    (
      await c.get<{ items: { id: number; warehouseId: number; status: string }[] }>(`/api/opening-balances?branchId=${i.branch}`)
    ).items.filter((d) => d.warehouseId === i.whB && d.status !== "CANCELLED");
  expect(await live(), "B omborda BQ yoʻq").toHaveLength(0);
  await loginAs(page, login, password);
  await page.goto("/opening/goods/new");
  await choose(page, "Ombor", new RegExp(WH_B));
  await choose(page, "Zona", /Asosiy saqlash/);
  await searchPick(page, "Mahsulot", "Zz-15", new RegExp(PRODUCT.name));
  await field(page, "Partiya").fill("Z15-2X");
  await field(page, "Yaroqlilik").fill(uz(A.expiry));
  await field(page, "Soni").fill("3");
  await field(page, "Tannarx (1 dona)").fill(A.costTyped);
  await page.getByRole("button", { name: "Qator qoʻshish" }).click();
  await expect(page.getByText("Qatorlar · 1")).toBeVisible();
  await page.getByRole("button", { name: button, exact: true }).dblclick();
  await expect(page).toHaveURL(/\/opening\/goods\/\d+$/, { timeout: 20_000 });
  await page.waitForLoadState("networkidle");
  const docs = await live();
  for (const d of docs) await c.post(`/api/opening-balances/${d.id}/cancel`, { reason: "Ssenariy-15: tekshiruv tozalash" });
  await c.dispose();
  return docs.map((d) => d.status);
}

/**
 * MAHSULOT XATOSI (qoldiq xavfi): yangi tovar BQ da tugma ikki marta tez bosilsa — ikkita hujjat yaratiladi (CI 52239076319, 52241033825:
 * BQ-…08 va BQ-…09, bir xil qatorlar). Ikkinchi qoralama ham oʻtkazilsa — qoldiq ikki baravar.
 * Taxminiy sabab: `opening-drawer.tsx` `saveDraft` — `if (busy) return` React holatiga qaraydi, u ikkinchi bosishgacha yangilanmaydi.
 */
test.fixme("Tekshiruv: yangi tovar BQ da «Qoralamani saqlash» ikki marta bosilsa — bitta qoralama boʻlishi kerak", async ({ page }) => {
  expect(await newGoodsTwice(page, KEEPER.login, PASSWORD, "Qoralamani saqlash")).toEqual(["DRAFT"]);
});

/** Shu xatoning ikkinchi koʻrinishi: Direktor saqlamasdan darhol «Oʻtkazish» — bittasi oʻtadi, bir xil ortiqcha qoralama qoladi (CI 52241033825). */
test.fixme("Tekshiruv: yangi tovar BQ da darhol «Oʻtkazish» ikki marta bosilsa — bitta hujjat boʻlishi kerak", async ({ page }) => {
  expect(await newGoodsTwice(page, CEO_LOGIN, CEO_PASSWORD, "Oʻtkazish")).toEqual(["POSTED"]);
});

/**
 * MAHSULOT XATOSI (pul — tannarx yoʻqoladi): Ombor mudirida `prices.cost` yoʻq, server unga tannarxni yubormaydi; muharrir
 * (`opening-drawer.tsx` `toDraft`: `l.cost ?? "0"`) oʻrniga 0 qoʻyadi va «Qoralamani saqlash» barcha qatorlarga tannarx 0 yozadi
 * (CI 52237862255: 8 000,15 → 0). Takrorlash: Ombor mudiri qoralama saqlaydi → qayta ochadi (yoki yana qator qoʻshadi) → saqlaydi.
 */
test.fixme("Tekshiruv: Ombor mudiri oʻz BQ qoralamasini qayta ochib saqlasa — tannarx yoʻqolmasligi kerak", async ({ page }) => {
  const c = await ceo();
  const i = await ids(c);
  const line = {
    productId: i.product,
    zoneId: i.zoneB,
    batchNumber: "Z15-T",
    producedOn: null,
    expiryDate: A.expiry,
    bonus: false,
    qty: 3,
  };
  const k = await as(KEEPER.login, PASSWORD);
  const d = await k.post<{ id: number }>("/api/opening-balances", {
    branchId: i.branch,
    warehouseId: i.whB,
    cutoffDate: today(),
    note: "Ssenariy-15: tekshiruv",
    lines: [{ ...line, cost: plain(A.cost) }],
  });
  await k.dispose();
  expect(cents((await goodsDoc(c, d.id)).lines[0].cost), "saqlangan tannarx").toBe(A.cost);
  await loginAs(page, KEEPER.login, PASSWORD);
  await page.goto(`/opening/goods/${d.id}`);
  await expect(page.getByText("Qatorlar · 1")).toBeVisible({ timeout: 20_000 });
  await expect(page.getByRole("combobox", { name: "Ombor", exact: true })).toContainText(WH_B, { timeout: 20_000 });
  await page.getByRole("button", { name: "Qoralamani saqlash" }).click();
  await expect(page.getByRole("status").getByText("Qoralama saqlandi").first()).toBeVisible({ timeout: 20_000 });
  const after = await goodsDoc(c, d.id);
  await c.post(`/api/opening-balances/${d.id}/cancel`, { reason: "Ssenariy-15: tekshiruv tozalash" });
  await c.dispose();
  expect(cents(after.lines[0].cost), "qayta saqlangandan keyin ham tannarx oʻsha").toBe(A.cost);
});

/**
 * MAHSULOT XATOSI (pul koʻrinishi): «Yetkazib beruvchilar qarzi» sahifasi (`/api/debts/suppliers/invoices`, `Debts.supplierInvoices`)
 * faqat kirim (KR) hujjatlarini oladi — BQ qarzi roʻyxatda ham, «Jami qarz»da ham yoʻq (CI 52240148099: 4 691 359,00 oʻrniga 191 358,25).
 * YB kartasi, akt sverka va `/api/debts/suppliers` toʻgʻri.
 */
test.fixme("Tekshiruv: «Yetkazib beruvchilar qarzi» sahifasi roʻyxatida BQ qarzi ham boʻlishi kerak (jami = qarzlar hisoboti)", async () => {
  const c = await ceo();
  const i = await ids(c);
  const list = await c.get<{ rows: { supplierId: number; left: string }[] }>(`/api/debts/suppliers/invoices?branchId=${i.branch}`);
  const shown = list.rows.filter((r) => r.supplierId === i.supplier).reduce((s, r) => s + cents(r.left), 0n);
  const real = await debtOf(c, "suppliers", i, i.supplier);
  await c.dispose();
  expect(real, "qarzlar hisoboti = BQ + kirim").toBe(SUP_END);
  expect(shown, "sahifadagi «Jami qarz» = qarzlar hisoboti").toBe(real);
});
