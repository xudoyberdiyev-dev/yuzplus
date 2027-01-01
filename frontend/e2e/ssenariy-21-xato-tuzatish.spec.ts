import { expect, test, type Page } from "@playwright/test";
import { as, CEO_LOGIN, CEO_PASSWORD, ceo, cents, ean13, flag, plain, problem, shift, today, type Api, type Raw } from "./kochirish";
import { loginAs } from "./login";
import { RUN_DAY } from "./run-day";

/**
 * Sinovchi xodim — 21-ssenariy: «Xodim xato kiritdi va tuzatdi» — 3-yanvardan yangi xodimlar maʼlumot kiritadi va koʻp xato qiladi.
 * Oʻtkazilgan hujjat tahrirlanmaydi (SPEC 7) — bekor qilinadi (sabab bilan) va toʻgʻrisi kiritiladi. Har xatodan keyin qoldiq, qarz va
 * kassa aynan xatogacha boʻlgan holatga qaytishi, ikkinchi marta bekor qilish esa rad etilishi kerak.
 *
 *  1. Kirim (UI): 100 dona × 65 002,50 (aslida 10 × 6 500,25) oʻtkazildi → bekor qilish → shu faktura raqami bilan toʻgʻrisi.
 *  2. Buyurtma: qoralamada tahrir; «Navbatda» va yigʻilgandan keyin bekor qilish; yetkazilgandan keyin — rad.
 *  3. Tovari navbatdagi buyurtmaga zahiralangan kirimni bekor qilish — rad (zahira tovarsiz qolmaydi).
 *  4. Mijoz toʻlovi (UI): kechagi sana bilan 300 001,50 (aslida 30 000,15), kecha yopilgan → bekor qilish bugungi sana bilan yoziladi.
 *  5. Avansi sotuvga hisoblangan (AH) toʻlovni bekor qilish — sotuv toʻlanmagan holatga qaytadi yoki amal rad etiladi.
 *  6. Kassa kirimi, chiqimi, hisoblar oʻtkazmasi, taʼminotchi toʻlovi: xato summa → bekor → toʻgʻrisi; puli sarflangani — rad.
 *  7. Hisobdan chiqarish: Ombor mudiri koʻp yozdi → rad etiladi → toʻgʻrisi (oʻtkazilgan HC ni bekor qilish dasturda yoʻq).
 *  8. Mijoz qaytarishi: 4 (aslida 2) → bekor → toʻgʻrisi; Karantindan chiqib ketgan tovarli qaytarish — rad.
 *  9. Sotilgan kirimni bekor qilish — rad.   10. Kassa kuni yopilgach pul hujjatini bekor qilish — rad, hech narsa oʻzgarmaydi.
 * 11. SOLISHTIRISH (tiyinigacha): qoldiq = jurnal; qarz = hujjatlar − toʻlovlar = akt; kassa = tushum − chiqim; hisobotlar — shu raqamlar.
 *
 * Testlar «serial» emas: bittasi yiqilsa ham keyingilari ishlaydi; 3 va 5 oʻz mahsuloti / mijozi bilan va oʻzidan keyin tozalaydi —
 * ularning xatosi solishtirishni buzmaydi. «Yangi imkoniyatlar» kaliti OʻCHIQ (standart). Faqat `first-run` kerak — CI da «boshqa»
 * guruhida (playwright.config.ts). Nomlar «Zz-21 …», filiali alohida.
 */

const PASSWORD = "Rol-parol-2026";
const TEMP_PASSWORD = "Vaqtincha-parol-2026";
const BRANCH = { code: "ZZR", name: "Zz-21 Tuzatish filiali", tin: "310219990" };
const WH = "Zz-21 ombor";
const KASSA = "Zz-21 kassa";
const BANK = "Zz-21 bank";
const KEEPER = { login: "keeper.s21", first: "Botir", last: "Tuzatov", roleCode: "WAREHOUSE_MANAGER", phone: "918770211" };
const PICKER = { login: "picker.s21", first: "Sardor", last: "Tuzatov", roleCode: "PICKER", phone: "918770212" };
const MARKER = { login: "marker.s21", first: "Zarina", last: "Tuzatova", roleCode: "MARKER", phone: "918770213" };
const OPERATOR = { login: "operator.s21", first: "Olim", last: "Tuzatov", roleCode: "OPERATOR", phone: "918770214" };
const CASHIER = { login: "cashier.s21", first: "Kamola", last: "Tuzatova", roleCode: "CASHIER", phone: "918770215" };

/** [0] — asosiy; [1] — faqat zahiralangan kirim (3-test). */
const PRODUCTS = [
  { name: "Zz-21 Tabletka 250 mg", barcode: ean13("478021000001") },
  { name: "Zz-21 Sirop 100 ml", barcode: ean13("478021000002") },
];
/** [0] — asosiy; [1] — avansi hisoblangan toʻlov (5-test). */
const customers = [
  { tin: "310210001", name: "Zz-21 Dorixona A" },
  { tin: "310210002", name: "Zz-21 Dorixona B" },
];
const suppliers = [
  { tin: "310210011", name: "Zz-21 Taʼminotchi A" },
  { tin: "310210012", name: "Zz-21 Taʼminotchi B" },
];
const INVOICE = "Z21-F-1";
const BATCH = "Z21-1";

// ===== Kutilgan raqamlar (tiyin / dona) =====
const IN = 10;
const COST = 650_025n; // 6 500,25
const RECEIPT = COST * BigInt(IN); // 65 002,50
const BAD_IN = 100; // xodim bitta nol ortiq yozdi
const BAD_COST = 6_500_250n; // 65 002,50 — jami summani narx oʻrniga
const PRICE = 987_654n; // 9 876,54
const SOLD_A = 6;
const SALE_A = PRICE * BigInt(SOLD_A); // 59 259,24
const SALE_B = PRICE; // 1 dona — 9 876,54
const RET = 2;
const RET_SUM = PRICE * BigInt(RET); // 19 753,08
const BAD_RET = 4;
const PAY = 3_000_015n; // 30 000,15
const BAD_PAY = 30_000_150n; // 300 001,50
const PAY_B = 500_000n; // 5 000,00
const CASH_IN = 10_000_000n; // 100 000,00
const BAD_CASH_IN = 100_000_000n; // 1 000 000,00
const TRANSFER = 7_000_000n; // 70 000,00
const BAD_TRANSFER = 10_000_000n; // 100 000,00
const KO = 450_000n; // 4 500,00
const BAD_KO = 4_500_000n; // 45 000,00
const YT = 5_000_050n; // 50 000,50
const BAD_YT = 6_000_000n; // 60 000,00
const KASSA_END = PAY + CASH_IN - TRANSFER - KO; // 55 500,15
const BANK_END = TRANSFER - YT; // 19 999,50
const DEBT_A = SALE_A - RET_SUM - PAY; // 9 506,01
const DEBT_S = RECEIPT - YT; // 15 002,00
const HC_MAIN = 1; // toʻgʻri hisobdan chiqarish (Asosiy zona)
const HC_QUARANTINE = 1; // qaytgan tovardan (Karantin)
const MAIN_END = IN - SOLD_A - 1 - HC_MAIN; // 2
const QUARANTINE_END = RET - HC_QUARANTINE; // 1
const YESTERDAY = shift(RUN_DAY, -1);
const WHY = { reason: "Ssenariy-21: xato kiritildi" };

const escape = (s: string) => s.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");

// ===== API yordamchilari =====
type Ids = {
  branch: number;
  wh: number;
  zone: number;
  quarantine: number;
  kassa: number;
  bank: number;
  products: number[];
  customers: number[];
  suppliers: number[];
};
type Warehouse = { id: number; name: string; zones: { id: number; type: string }[] };
async function ids(a: Api): Promise<Ids> {
  const branch = (await a.get<{ id: number; name: string }[]>("/api/branches")).find((b) => b.name === BRANCH.name)?.id;
  expect(branch, "ssenariy-21 filiali").toBeTruthy();
  const wh = (await a.get<Warehouse[]>(`/api/warehouses?branchId=${branch}`)).find((w) => w.name === WH)!;
  const acc = await a.get<{ id: number; name: string }[]>(`/api/money-accounts?branchId=${branch}`);
  const cps = async (role: string) =>
    (await a.get<{ items: { id: number; tin: string }[] }>(`/api/counterparties?role=${role}&q=Zz-21&size=50`)).items;
  const [cs, ss] = [await cps("CUSTOMER"), await cps("SUPPLIER")];
  const ps = (await a.get<{ items: { id: number; name: string }[] }>(`/api/products?q=${encodeURIComponent("Zz-21")}`)).items;
  return {
    branch: branch!,
    wh: wh.id,
    zone: wh.zones.find((z) => z.type === "MAIN")!.id,
    quarantine: wh.zones.find((z) => z.type === "QUARANTINE")!.id,
    kassa: acc.find((x) => x.name === KASSA)!.id,
    bank: acc.find((x) => x.name === BANK)!.id,
    products: PRODUCTS.map((p) => ps.find((x) => x.name === p.name)!.id),
    customers: customers.map((c) => cs.find((x) => x.tin === c.tin)!.id),
    suppliers: suppliers.map((s) => ss.find((x) => x.tin === s.tin)!.id),
  };
}

/** Kutilgan rad: aniq holat va xato kodi (500 emas, «oʻtib ketdi» emas). */
function refused(r: Raw, status: number, code: string, what: string) {
  expect([r.status, problem(r).code], `${what}: ${r.body.slice(0, 300)}`).toEqual([status, code]);
}
/** Ikki marta bosish (parallel): bittasi bekor qildi, ikkinchisi 409. */
async function cancelTwice(a: Api, url: string, code: string, what: string) {
  const pair = await Promise.all([a.raw(url, WHY), a.raw(url, WHY)]);
  const info = pair.map((r) => `${r.status} ${r.body.slice(0, 200)}`).join(" | ");
  expect(pair.map((r) => r.status).sort(), `${what}: ikki marta bosish — bir marta bekor: ${info}`).toEqual([200, 409]);
  refused(await a.raw(url, WHY), 409, code, `${what}: uchinchi marta`);
}

/** Mahsulot qoldigʻi: [zona, qoldiq, zahira] — zona nomi tartibida. */
async function stock(a: Api, i: Ids, product = i.products[0]!): Promise<[string, number, number][]> {
  const k = await card(a, i, product);
  return k.lines
    .filter((r) => r.qty !== 0 || r.reserved !== 0)
    .map((r): [string, number, number] => [r.zoneType, r.qty, r.reserved])
    .sort((x, y) => x[0].localeCompare(y[0]));
}
type Card = {
  total: number;
  lines: { zoneType: string; batchId: number; qty: number; reserved: number }[];
  moves: { docType: string; in: number; out: number }[];
};
const card = (a: Api, i: Ids, product: number) => a.get<Card>(`/api/stock/product-card/${product}?branchId=${i.branch}`);

type Buckets = { debt: string; advance: string };
type DebtReport = { rows: { counterpartyId: number; buckets: Buckets }[] };
/** Hisobotdagi sof qarz (qatori yoʻq — 0); avans — manfiy. */
async function debtOf(a: Api, side: "customers" | "suppliers", i: Ids, id: number) {
  const b = (await a.get<DebtReport>(`/api/debts/${side}?branchId=${i.branch}`)).rows.find((r) => r.counterpartyId === id)?.buckets;
  return cents(b?.debt) - cents(b?.advance);
}
/** [kassa, bank] qoldigʻi. */
async function balances(a: Api, i: Ids): Promise<[bigint, bigint]> {
  const acc = await a.get<{ id: number; balance: string }[]>(`/api/money-accounts?branchId=${i.branch}`);
  const of = (id: number) => cents(acc.find((x) => x.id === id)?.balance);
  return [of(i.kassa), of(i.bank)];
}

type Receipt = { id: number; number: string; status: string; lines: { id: number; qty: number }[] };
const receiptBody = (i: Ids, n: 0 | 1, invoice: string, batch: string, qty: number, price: bigint) => ({
  warehouseId: i.wh,
  supplierId: i.suppliers[n],
  receiptDate: today(),
  invoiceNumber: invoice,
  paymentType: "TRANSFER",
  prepaid: false,
  lines: [
    { productId: i.products[n], batchNumber: batch, expiryDate: "2030-06-30", zoneId: i.zone, qty, bonusQty: 0, price: plain(price) },
  ],
});
/** Qoralamani qabul qilib oʻtkazish. */
async function postReceipt(c: Api, kr: Receipt, qty: number) {
  await c.post(`/api/receipts/${kr.id}/accept`, { lines: kr.lines.map((l) => ({ lineId: l.id, receivedQty: qty, damagedQty: 0 })) });
  await c.post(`/api/receipts/${kr.id}/post`, { resolution: null });
}

type Order = {
  id: number;
  number: string;
  status: string;
  total: string;
  lines: { id: number }[];
  documents?: { saleNumber: string | null };
};
const orderBody = (i: Ids, customer: 0 | 1, product: 0 | 1, qty: number) => ({
  warehouseId: i.wh,
  customerId: i.customers[customer],
  deliveryType: "PICKUP",
  paymentType: "TRANSFER",
  lines: [{ productId: i.products[product], qty }],
});
type Sale = { id: number; number: string; total: string };
const salesOf = (a: Api, customer: number) => a.get<Sale[]>(`/api/customer-returns/sales?customerId=${customer}`);

type Payment = { id: number; number: string; amount: string; status: string };
const paymentsOf = (a: Api, i: Ids, customer: number) =>
  a.get<Payment[]>(`/api/payments/customer?branchId=${i.branch}&customerId=${customer}`);
async function pay(a: Api, i: Ids, customer: number, amount: bigint, date?: string): Promise<Payment> {
  const p = await a.post<Payment>("/api/payments/customer", {
    branchId: i.branch,
    customerId: customer,
    accountId: i.kassa,
    amount: plain(amount),
    paymentDate: date ?? null,
  });
  return a.post<Payment>(`/api/payments/customer/${p.id}/post`, {});
}
async function paySupplier(c: Api, i: Ids, amount: bigint): Promise<Payment> {
  const p = await c.post<Payment>("/api/payments/supplier", {
    branchId: i.branch,
    supplierId: i.suppliers[0],
    accountId: i.bank,
    amount: plain(amount),
  });
  await c.post(`/api/payments/supplier/${p.id}/send`);
  return c.post<Payment>(`/api/payments/supplier/${p.id}/approve`, {});
}
type CashOp = { id: number; number: string; accountId: number; direction: "IN" | "OUT"; amount: string; status: string };
const cashOps = (a: Api, i: Ids) => a.get<CashOp[]>(`/api/cash-ops?branchId=${i.branch}`);
type Item = { id: number; direction: string; system: boolean; active: boolean };
async function cashOp(a: Api, items: Item[], i: Ids, direction: "IN" | "OUT", amount: bigint): Promise<CashOp> {
  const fit = items.filter((x) => x.active && x.direction === (direction === "OUT" ? "EXPENSE" : "INCOME"));
  const item = fit.find((x) => !x.system) ?? fit[0];
  expect(item, `modda (${direction})`).toBeTruthy();
  const op = await a.post<CashOp>("/api/cash-ops", {
    branchId: i.branch,
    accountId: i.kassa,
    direction,
    itemId: item!.id,
    amount: plain(amount),
  });
  expect(op.status, "darhol oʻtkazildi (tasdiq chegarasidan kichik)").toBe("POSTED");
  return op;
}
type Transfer = { id: number; amount: string; status: string };
const transfersOf = (a: Api, i: Ids) => a.get<Transfer[]>(`/api/money-transfers?branchId=${i.branch}`);
const transfer = (a: Api, i: Ids, amount: bigint) =>
  a.post<Transfer>("/api/money-transfers", { branchId: i.branch, fromAccountId: i.kassa, toAccountId: i.bank, amount: plain(amount) });

type Hc = { id: number; status: string };
type Qm = { id: number; status: string; customerId: number; total: string };
const returnsOf = async (a: Api, i: Ids, customer: number) =>
  (await a.get<{ items: Qm[] }>(`/api/customer-returns?branchId=${i.branch}&size=100`)).items.filter((q) => q.customerId === customer);
type Statement = { opening: string; income: string; expense: string; closing: string; moves: { amount: string }[] };
const statement = (a: Api, account: number, from: string, to: string) =>
  a.get<Statement>(`/api/money-accounts/${account}/statement?from=${from}&to=${to}`);

/** Navbatdagi buyurtma: vaqt → yigʻuvchi → yigʻildi (Joʻnatish zonasida). */
async function pick(orderId: number) {
  const url = `/api/orders/${orderId}`;
  const k = await as(KEEPER.login, PASSWORD);
  await k.post(`${url}/time`, { pickMinutes: 15, markMinutes: 10 });
  const branch = (await k.get<{ id: number; name: string }[]>("/api/branches")).find((b) => b.name === BRANCH.name)!.id;
  const picker = (await k.get<{ id: number; name: string }[]>(`/api/orders/pickers?branchId=${branch}`)).find((p) =>
    p.name.includes(PICKER.first),
  );
  expect(picker, "yigʻuvchi roʻyxatda").toBeTruthy();
  await k.post(`${url}/assign-picker`, { pickerId: picker!.id, reason: "Ssenariy-21" });
  await k.dispose();
  const pk = await as(PICKER.login, PASSWORD);
  const picking = await pk.post<Order>(`${url}/pick/start`);
  await pk.post(`${url}/pick/finish`, { lines: picking.lines.map((l) => ({ lineId: l.id })) });
  await pk.dispose();
}
/** Buyurtma (Operator) → yigʻish → (markirovka) → tekshiruv → yuk xati → topshirish. Qaytaradi: sotuv. */
async function sell(customer: 0 | 1, qty: number): Promise<{ order: number; sale: Sale }> {
  const c = await ceo();
  const i = await ids(c);
  const op = await as(OPERATOR.login, PASSWORD);
  const d = await op.post<Order>("/api/orders", orderBody(i, customer, 0, qty));
  await op.post(`/api/orders/${d.id}/submit`, {});
  await op.dispose();
  await pick(d.id);
  const url = `/api/orders/${d.id}`;
  const after = await c.get<Order>(url);
  if (after.status === "MARKING") {
    const mk = await as(MARKER.login, PASSWORD);
    const work = await mk.post<{ unmarkedLines: { lineId: number }[] }>(`/api/marking/orders/${d.id}/start`);
    await mk.post(`/api/marking/orders/${d.id}/confirm`, { lineIds: work.unmarkedLines.map((l) => l.lineId) });
    await mk.post(`/api/marking/orders/${d.id}/finish`, { verified: false });
    await mk.dispose();
  }
  const k = await as(KEEPER.login, PASSWORD);
  await k.post(`${url}/check`, { checkedLines: after.lines.map((l) => l.id), places: 1 });
  await k.dispose();
  await c.post("/api/trips/pickup", { orderId: d.id });
  await c.post(`/api/trips/pickup/${d.id}/handover`);
  const done = await c.get<Order>(url);
  expect(done.status, "«Yetkazildi»").toBe("DELIVERED");
  const sale = (await salesOf(c, i.customers[customer]!)).find((s) => s.number === done.documents?.saleNumber);
  expect(sale, "sotuv hujjati").toBeTruthy();
  await c.dispose();
  return { order: d.id, sale: sale! };
}

/** UI: kirim sahifasida «Hujjatni bekor qilish» — sababsiz oʻtmaydi, sabab bilan oʻtadi. */
async function cancelReceiptInUi(page: Page, id: number) {
  await page.goto(`/receipts/${id}`);
  await page.getByRole("button", { name: "Hujjatni bekor qilish" }).click();
  const dlg = page.getByRole("dialog", { name: /ni bekor qilasizmi\?$/ });
  await expect(dlg.getByText(/qarz teskari yoziladi/)).toBeVisible();
  const confirm = dlg.getByRole("button", { name: "Hujjatni bekor qilish" });
  await confirm.click();
  await expect(dlg.getByText(/Sabab kiritilmagan/), "sababsiz bekor qilinmaydi").toBeVisible();
  await dlg.getByLabel(/^Sabab/).fill(WHY.reason);
  await confirm.click();
  await expect(dlg).toHaveCount(0);
}

// =====================================================================================================================

test("Tayyorlov (CEO, API): filial, ombor, kassa, bank, xodimlar, zona, mahsulotlar, mijozlar, YB, narx; kalit oʻchiq", async () => {
  test.setTimeout(180_000);
  const c = await ceo();
  expect(await flag(c), "«Yangi imkoniyatlar» — oʻchiq (standart)").toBe(false);
  const branch = (
    await c.post<{ id: number }>("/api/branches", {
      code: BRANCH.code,
      name: BRANCH.name,
      legalName: "Zz-21 Tuzatish MChJ",
      tin: BRANCH.tin,
      address: "Sinov koʻchasi 21",
    })
  ).id;
  await c.post("/api/warehouses", { branchId: branch, name: WH, address: "Sinov koʻchasi 21" });
  const kassa = await c.post<{ id: number }>("/api/money-accounts", { branchId: branch, kind: "CASH", name: KASSA });
  await c.post("/api/money-accounts", {
    branchId: branch,
    kind: "BANK",
    name: BANK,
    bankName: "E2E bank",
    accountNo: "20208000900000000021",
  });
  const emp: Record<string, number> = {};
  for (const { first, last, ...e } of [KEEPER, PICKER, MARKER, OPERATOR, CASHIER]) {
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
  const zone = await c.post<{ id: number }>("/api/sales-zones", { branchId: branch, name: "Zz-21 zona" });
  await c.post(`/api/sales-zones/${zone.id}/owner`, { employeeId: emp[OPERATOR.login] });

  const tpl = (await c.get<{ items: { id: number }[] }>(`/api/products?q=${encodeURIComponent("Paracetamol E2E")}`)).items[0];
  expect(tpl, "first-run mahsuloti").toBeTruthy();
  const t = await c.get<{ manufacturer?: { id: number } | null; unit: { id: number } }>(`/api/products/${tpl!.id}`);
  for (const p of PRODUCTS)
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
  for (const cu of customers) await c.post("/api/counterparties", { ...cu, customer: true, supplier: false, kind: "PHARMACY" });
  for (const s of suppliers) await c.post("/api/counterparties", { ...s, customer: false, supplier: true });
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
    note: "Ssenariy-21",
    lines: i.products.map((productId) => ({ productId, priceTypeId: base, newPrice: plain(PRICE) })),
  });
  await c.post(`/api/price-changes/${no.id}/submit`, {});
  await c.dispose();
});

test("Kirim (Direktor, UI): 100 × 65 002,50 xato oʻtkazildi → bekor qilish → oʻsha faktura bilan toʻgʻrisi: qoldiq 10, YB qarzi 65 002,50", async ({
  page,
}) => {
  const c = await ceo();
  const i = await ids(c);
  const bad = await c.post<Receipt>("/api/receipts", receiptBody(i, 0, INVOICE, BATCH, BAD_IN, BAD_COST));
  await postReceipt(c, bad, BAD_IN);
  expect(await debtOf(c, "suppliers", i, i.suppliers[0]!), "xato qarz yozildi").toBe(BAD_COST * BigInt(BAD_IN));

  // Oʻtkazilgan kirim tahrirlanmaydi; Ombor mudiri bekor qila olmaydi (faqat Direktor / Admin)
  refused(await c.raw(`/api/receipts/${bad.id}`, receiptBody(i, 0, INVOICE, BATCH, IN, COST), "put"), 409, "receipt.notDraft", "tahrir");
  const k = await as(KEEPER.login, PASSWORD);
  expect((await k.raw(`/api/receipts/${bad.id}/cancel`, WHY)).status, "Ombor mudiri").toBe(403);
  await k.dispose();

  await loginAs(page, CEO_LOGIN, CEO_PASSWORD);
  await cancelReceiptInUi(page, bad.id);
  await expect(page.getByText(new RegExp(`Bekor qilindi: ${escape(WHY.reason)}`)).first()).toBeVisible();
  await expect(page.getByRole("button", { name: "Hujjatni bekor qilish" }), "ikkinchi marta bekor qilish tugmasi yoʻq").toHaveCount(0);
  refused(await c.raw(`/api/receipts/${bad.id}/cancel`, WHY), 409, "receipt.badStatus", "ikkinchi marta bekor qilish");
  expect(await stock(c, i), "qoldiq 0").toEqual([]);
  expect(await debtOf(c, "suppliers", i, i.suppliers[0]!), "YB qarzi 0").toBe(0n);

  // Toʻgʻrisi: oʻsha faktura va partiya raqami; qoralamada yana xato (1 dona) — tahrir bilan tuzatiladi
  const draft = await c.post<Receipt>("/api/receipts", receiptBody(i, 0, INVOICE, BATCH, 1, COST));
  const good = await c.post<Receipt>(`/api/receipts/${draft.id}`, receiptBody(i, 0, INVOICE, BATCH, IN, COST), "put");
  expect(
    good.lines.map((l) => l.qty),
    "qoralama tuzatildi",
  ).toEqual([IN]);
  await postReceipt(c, good, IN);
  expect(await stock(c, i), "qoldiq 10").toEqual([["MAIN", IN, 0]]);
  expect(await debtOf(c, "suppliers", i, i.suppliers[0]!), "YB qarzi = toʻgʻri kirim").toBe(RECEIPT);
  await c.dispose();
});

test("Buyurtma: qoralamada tahrir (9 → 4); «Navbatda» va yigʻilgandan keyin bekor qilish — zahira 0, tovar Asosiy zonada 10", async () => {
  test.setTimeout(180_000);
  const c = await ceo();
  const i = await ids(c);
  const op = await as(OPERATOR.login, PASSWORD);
  const k = await as(KEEPER.login, PASSWORD);

  const d = await op.post<Order>("/api/orders", orderBody(i, 0, 0, 9));
  const fixed = await op.post<Order>(`/api/orders/${d.id}`, orderBody(i, 0, 0, 4), "put");
  expect(cents(fixed.total), "qoralama 4 dona").toBe(PRICE * 4n);
  await op.post(`/api/orders/${d.id}/submit`, {});
  expect(await stock(c, i), "zahira 4 (9 emas)").toEqual([["MAIN", IN, 4]]);
  refused(await op.raw(`/api/orders/${d.id}`, orderBody(i, 0, 0, 5), "put"), 409, "order.notDraft", "navbatdagini tahrirlash");
  refused(await op.raw(`/api/orders/${d.id}/cancel`, WHY), 403, "order.cancelForbidden", "Operator navbatdagini");
  await cancelTwice(k, `/api/orders/${d.id}/cancel`, "order.cannotCancel", "navbatdagi buyurtma");
  expect(await stock(c, i), "zahira boʻshadi").toEqual([["MAIN", IN, 0]]);

  // Yigʻilgan (Joʻnatish zonasida) — bekor qilinsa tovar olingan zonasiga qaytadi
  const p = await op.post<Order>("/api/orders", orderBody(i, 0, 0, 5));
  await op.post(`/api/orders/${p.id}/submit`, {});
  await pick(p.id);
  expect(await stock(c, i), "5 dona Joʻnatish zonasida").toEqual([
    ["MAIN", IN - 5, 0],
    ["SHIPPING", 5, 0],
  ]);
  await cancelTwice(k, `/api/orders/${p.id}/cancel`, "order.cannotCancel", "yigʻilgan buyurtma");
  expect(await stock(c, i), "tovar saqlash zonasiga qaytdi").toEqual([["MAIN", IN, 0]]);
  for (const x of [op, k, c]) await x.dispose();
});

test("Toʻgʻri buyurtma (6) yetkazildi: qarz 59 259,24; yetkazilgan buyurtma bekor qilinmaydi", async () => {
  test.setTimeout(180_000);
  const { order, sale } = await sell(0, SOLD_A);
  const c = await ceo();
  const i = await ids(c);
  expect(cents(sale.total), "sotuv summasi").toBe(SALE_A);
  refused(await c.raw(`/api/orders/${order}/cancel`, WHY), 409, "order.cannotCancel", "yetkazilgan buyurtma");
  expect(await debtOf(c, "customers", i, i.customers[0]!), "qarz = sotuv").toBe(SALE_A);
  expect(await stock(c, i), "qoldiq 4").toEqual([["MAIN", IN - SOLD_A, 0]]);
  await c.dispose();
});

test("Tovari navbatdagi buyurtmaga zahiralangan kirimni bekor qilish — rad: zahira tovarsiz qolmaydi", async () => {
  const c = await ceo();
  const i = await ids(c);
  const kr = await c.post<Receipt>("/api/receipts", receiptBody(i, 1, "Z21-F-2", "Z21-2", 5, COST));
  await postReceipt(c, kr, 5);
  const op = await as(OPERATOR.login, PASSWORD);
  const o = await op.post<Order>("/api/orders", orderBody(i, 0, 1, 3));
  await op.post(`/api/orders/${o.id}/submit`, {});
  await op.dispose();
  expect(await stock(c, i, i.products[1]), "zahira 3").toEqual([["MAIN", 5, 3]]);

  const r = await c.raw(`/api/receipts/${kr.id}/cancel`, WHY);
  const rows = await stock(c, i, i.products[1]);
  const order = (await c.get<Order>(`/api/orders/${o.id}`)).status;
  const debt = await debtOf(c, "suppliers", i, i.suppliers[1]!);

  // Tozalash (natijadan qatʼi nazar): buyurtma bekor → endi kirim ham bekor qilinadi
  await c.post(`/api/orders/${o.id}/cancel`, WHY);
  if ((await c.get<Receipt>(`/api/receipts/${kr.id}`)).status !== "CANCELLED") await c.post(`/api/receipts/${kr.id}/cancel`, WHY);

  expect(r.status, `zahiradagi tovarli kirim bekor qilinmaydi (buyurtma: ${order}): ${r.body.slice(0, 300)}`).toBe(409);
  expect(rows, "qoldiq va zahira oʻzgarmadi").toEqual([["MAIN", 5, 3]]);
  expect(order, "buyurtma navbatda").toBe("QUEUED");
  expect(debt, "YB qarzi oʻzgarmadi").toBe(COST * 5n);
  await c.dispose();
});

test("Mijoz toʻlovi (UI): kechagi 300 001,50 xato, kecha yopilgan → bekor qilish bugunga yoziladi, yopilgan kun oʻzgarmaydi → toʻgʻrisi 30 000,15", async ({
  page,
}) => {
  const c = await ceo();
  const i = await ids(c);
  const cs = await as(CASHIER.login, PASSWORD);
  const bad = await pay(cs, i, i.customers[0]!, BAD_PAY, YESTERDAY);
  expect(await debtOf(c, "customers", i, i.customers[0]!), "qarzdan koʻp — avans").toBe(SALE_A - BAD_PAY);
  await c.post("/api/cash-close", { accountId: i.kassa, closeDate: YESTERDAY, denominations: [], coins: plain(BAD_PAY) });
  expect((await cs.raw(`/api/payments/customer/${bad.id}/cancel`, WHY)).status, "Kassir bekor qila olmaydi").toBe(403);

  await loginAs(page, CEO_LOGIN, CEO_PASSWORD);
  await page.goto(`/payments/mt/${bad.id}`);
  await page.getByRole("button", { name: "Amallar" }).first().click();
  await page.getByRole("menuitem", { name: "Bekor qilish" }).click();
  const dlg = page.getByRole("dialog", { name: /toʻlovini bekor qilasizmi\?$/ });
  await dlg.getByLabel(/^Bekor qilish sababi/).fill(WHY.reason);
  await dlg.getByRole("button", { name: "Bekor qilish", exact: true }).click();
  await expect(dlg).toHaveCount(0);
  await expect(page.getByText(/Bekor qilingan: /).first()).toBeVisible();
  refused(await c.raw(`/api/payments/customer/${bad.id}/cancel`, WHY), 409, "payment.alreadyCancelled", "ikkinchi marta");

  expect(await debtOf(c, "customers", i, i.customers[0]!), "qarz toʻlovgacha holatda").toBe(SALE_A);
  expect(await balances(c, i), "kassa 0").toEqual([0n, 0n]);
  expect(cents((await statement(c, i.kassa, YESTERDAY, YESTERDAY)).closing), "yopilgan kun oxiri oʻzgarmadi").toBe(BAD_PAY);

  await pay(cs, i, i.customers[0]!, PAY);
  expect(await debtOf(c, "customers", i, i.customers[0]!), "qarz = sotuv − toʻgʻri toʻlov").toBe(SALE_A - PAY);
  expect(await balances(c, i), "kassa = toʻgʻri toʻlov").toEqual([PAY, 0n]);
  await cs.dispose();
  await c.dispose();
});

test("Boshqa mijozga yozilgan toʻlov avansi sotuvga hisoblangan (AH) → toʻlovni bekor qilish: rad yoki sotuv yana toʻliq ochiq", async () => {
  test.setTimeout(180_000);
  const c = await ceo();
  const i = await ids(c);
  const b = i.customers[1]!;
  const cs = await as(CASHIER.login, PASSWORD);
  const wrong = await pay(cs, i, b, PAY_B);
  await cs.dispose();
  expect(await debtOf(c, "customers", i, b), "qarzi yoʻq mijozda — avans").toBe(-PAY_B);
  const { sale } = await sell(1, 1);
  const open = async () => cents((await c.get<{ open: string }>(`/api/payments/customer/doc?docType=SV&docId=${sale.id}`)).open);
  const ah = await c.post<{ id: number; amount: string }>("/api/advance-offsets/customer", { branchId: i.branch, counterpartyId: b });
  expect(cents(ah.amount), "avans toʻliq hisoblandi").toBe(PAY_B);
  expect(await open(), "sotuvning ochiq qismi").toBe(SALE_B - PAY_B);

  const r = await c.raw(`/api/payments/customer/${wrong.id}/cancel`, WHY);
  const openAfter = await open();

  // Tozalash (natijadan qatʼi nazar): AH va toʻlov bekor
  await c.raw(`/api/advance-offsets/${ah.id}/cancel`, WHY);
  if (r.status !== 200) await c.post(`/api/payments/customer/${wrong.id}/cancel`, WHY);
  expect([await open(), await debtOf(c, "customers", i, b)], "tozalangach: sotuv toʻliq ochiq, qarz = sotuv").toEqual([SALE_B, SALE_B]);
  expect(await balances(c, i), "kassa — faqat toʻgʻri toʻlov").toEqual([PAY, 0n]);

  if (r.status === 200) expect(openAfter, "toʻlov bekor qilindi — sotuv toʻlanmagan (ochiq qismi toʻliq) boʻlishi kerak").toBe(SALE_B);
  else expect(r.status, `tushunarli rad: ${r.body.slice(0, 300)}`).toBe(409);
  await c.dispose();
});

test("Kassa kirimi, chiqimi, oʻtkazma va YB toʻlovi: xato summa → bekor (ikki marta bosish — bir marta) → toʻgʻrisi; sarflangan pul — rad", async () => {
  test.setTimeout(180_000);
  const c = await ceo();
  const i = await ids(c);
  const cs = await as(CASHIER.login, PASSWORD);
  const items = await c.get<Item[]>("/api/expense-items");

  const badIn = await cashOp(cs, items, i, "IN", BAD_CASH_IN);
  expect((await cs.raw(`/api/cash-ops/${badIn.id}/cancel`, WHY)).status, "Kassir bekor qila olmaydi").toBe(403);
  await cancelTwice(c, `/api/cash-ops/${badIn.id}/cancel`, "cash.alreadyCancelled", "kassa kirimi");
  expect(await balances(c, i), "kirimgacha holat").toEqual([PAY, 0n]);
  const goodIn = await cashOp(cs, items, i, "IN", CASH_IN);

  const badOut = await cashOp(cs, items, i, "OUT", BAD_KO);
  await cancelTwice(c, `/api/cash-ops/${badOut.id}/cancel`, "cash.alreadyCancelled", "kassa chiqimi");
  expect(await balances(c, i), "chiqimgacha holat").toEqual([PAY + CASH_IN, 0n]);
  await cashOp(cs, items, i, "OUT", KO);

  const badIo = await transfer(cs, i, BAD_TRANSFER);
  await cancelTwice(c, `/api/money-transfers/${badIo.id}/cancel`, "cash.alreadyCancelled", "oʻtkazma");
  expect(await balances(c, i), "ikkala hisob oʻtkazmagacha holatda").toEqual([PAY + CASH_IN - KO, 0n]);
  const goodIo = await transfer(cs, i, TRANSFER);

  const badYt = await paySupplier(c, i, BAD_YT);
  expect(await debtOf(c, "suppliers", i, i.suppliers[0]!), "xato YT").toBe(RECEIPT - BAD_YT);
  await cancelTwice(c, `/api/payments/supplier/${badYt.id}/cancel`, "payment.alreadyCancelled", "YB toʻlovi");
  expect(await debtOf(c, "suppliers", i, i.suppliers[0]!), "YB qarzi toʻlovgacha holatda").toBe(RECEIPT);
  expect(await balances(c, i), "bank toʻlovgacha holatda").toEqual([KASSA_END, TRANSFER]);
  await paySupplier(c, i, YT);
  expect(await balances(c, i), "toʻgʻri summalar").toEqual([KASSA_END, BANK_END]);

  // Puli allaqachon sarflangan kirim va oʻtkazma — hisob manfiyga tushmaydi, yarim bekor ham boʻlmaydi
  refused(await c.raw(`/api/cash-ops/${goodIn.id}/cancel`, WHY), 409, "money.insufficient", "sarflangan kassa kirimi");
  refused(await c.raw(`/api/money-transfers/${goodIo.id}/cancel`, WHY), 409, "money.insufficient", "sarflangan oʻtkazma");
  expect(await balances(c, i), "rad etilgach oʻzgarmadi").toEqual([KASSA_END, BANK_END]);
  expect((await transfersOf(c, i)).find((t) => t.id === goodIo.id)?.status, "oʻtkazma oʻz holida").toBe("POSTED");
  await cs.dispose();
  await c.dispose();
});

test("Hisobdan chiqarish: Ombor mudiri 3 dona yozdi (aslida 1) → rad etiladi, qoldiq oʻzgarmaydi → toʻgʻrisi tasdiqlanadi", async () => {
  const c = await ceo();
  const i = await ids(c);
  const before = IN - SOLD_A - 1;
  expect(await stock(c, i), "boshlanishi").toEqual([["MAIN", before, 0]]);
  const batchId = (await card(c, i, i.products[0]!)).lines.find((l) => l.zoneType === "MAIN")!.batchId;
  const k = await as(KEEPER.login, PASSWORD);
  const hc = (qty: number) =>
    k.post<Hc>("/api/write-offs", { zoneId: i.zone, reason: "DAMAGED", note: "Ssenariy-21: singan", lines: [{ batchId, qty }] });
  const bad = await hc(3);
  expect(bad.status, "tasdiq kutmoqda").toBe("PENDING");
  await c.post(`/api/write-offs/${bad.id}/reject`, WHY);
  refused(await c.raw(`/api/write-offs/${bad.id}/reject`, WHY), 409, "hc.notPending", "ikkinchi marta rad etish");
  refused(await c.raw(`/api/write-offs/${bad.id}/approve`), 409, "hc.notPending", "rad etilganni tasdiqlash");
  expect(await stock(c, i), "qoldiq oʻzgarmadi").toEqual([["MAIN", before, 0]]);

  const good = await hc(HC_MAIN);
  await c.post(`/api/write-offs/${good.id}/approve`);
  expect(await stock(c, i), "1 dona chiqdi").toEqual([["MAIN", MAIN_END, 0]]);
  await k.dispose();
  await c.dispose();
});

test("Mijoz qaytarishi: 4 (aslida 2) qabul qilindi → bekor → toʻgʻrisi; Karantindan chiqqan tovarli qaytarish bekor qilinmaydi", async () => {
  const c = await ceo();
  const i = await ids(c);
  const a = i.customers[0]!;
  const op = await as(OPERATOR.login, PASSWORD);
  const k = await as(KEEPER.login, PASSWORD);
  const sale = (await salesOf(op, a))[0]!;
  const line = async () => (await op.get<{ saleLineId: number; left: number }[]>(`/api/customer-returns/sales/${sale.id}/lines`))[0]!;
  const giveBack = async (qty: number) => {
    const qm = await op.post<Qm>("/api/customer-returns", {
      saleId: sale.id,
      lines: [{ saleLineId: (await line()).saleLineId, qty, reason: "REFUSED" }],
    });
    await k.post(`/api/customer-returns/${qm.id}/approve`);
    return qm;
  };

  const bad = await giveBack(BAD_RET);
  expect(await debtOf(c, "customers", i, a), "xato qaytarish qarzni kamaytirdi").toBe(SALE_A - PAY - PRICE * BigInt(BAD_RET));
  expect((await op.raw(`/api/customer-returns/${bad.id}/cancel`, WHY)).status, "Operator bekor qila olmaydi").toBe(403);
  await cancelTwice(c, `/api/customer-returns/${bad.id}/cancel`, "qm.notPosted", "mijoz qaytarishi");
  expect(await debtOf(c, "customers", i, a), "qarz qaytarishgacha holatda").toBe(SALE_A - PAY);
  expect(await stock(c, i), "Karantin boʻsh").toEqual([["MAIN", MAIN_END, 0]]);
  expect((await line()).left, "yana 6 dona qaytarsa boʻladi").toBe(SOLD_A);

  const good = await giveBack(RET);
  expect(await debtOf(c, "customers", i, a), "toʻgʻri qaytarish").toBe(DEBT_A);
  const batchId = (await card(c, i, i.products[0]!)).lines.find((l) => l.zoneType === "QUARANTINE")!.batchId;
  const hc = await c.post<Hc>("/api/write-offs", {
    zoneId: i.quarantine,
    reason: "DAMAGED",
    note: "Ssenariy-21: qaytgan tovar yaroqsiz",
    lines: [{ batchId, qty: HC_QUARANTINE }],
  });
  expect(hc.status, "Direktor — darhol oʻtkazildi").toBe("POSTED");
  refused(await c.raw(`/api/customer-returns/${good.id}/cancel`, WHY), 409, "qm.cancelBlocked", "tovari chiqib ketgan qaytarish");
  expect(await debtOf(c, "customers", i, a), "rad etilgach qarz oʻzgarmadi").toBe(DEBT_A);
  expect(await stock(c, i), "qoldiq").toEqual([
    ["MAIN", MAIN_END, 0],
    ["QUARANTINE", QUARANTINE_END, 0],
  ]);
  for (const x of [op, k, c]) await x.dispose();
});

test("Sotilgan kirimni bekor qilish — rad: kirim, qoldiq va YB qarzi oʻzgarmaydi", async () => {
  const c = await ceo();
  const i = await ids(c);
  const list = await c.get<{ items: { id: number; status: string; supplierId?: number; number: string }[] }>(
    `/api/receipts?branchId=${i.branch}&status=POSTED&size=50`,
  );
  expect(list.items, "filialda bitta oʻtkazilgan kirim").toHaveLength(1);
  const [before, debt] = [await stock(c, i), await debtOf(c, "suppliers", i, i.suppliers[0]!)];
  const r = await c.raw(`/api/receipts/${list.items[0]!.id}/cancel`, WHY);
  refused(r, 409, "receipt.batchUsed", "sotilgan kirim");
  expect(problem(r).detail ?? "", "nima qilish kerakligi aytilgan").toMatch(/YB ga qaytarish/);
  expect((await c.get<Receipt>(`/api/receipts/${list.items[0]!.id}`)).status).toBe("POSTED");
  expect(await stock(c, i)).toEqual(before);
  expect(await debtOf(c, "suppliers", i, i.suppliers[0]!)).toBe(debt);
  await c.dispose();
});

test("Kassa kuni yopilgach toʻlov, kassa operatsiyasi va oʻtkazmani bekor qilish — rad, qarz va hisoblar oʻzgarmaydi", async () => {
  const c = await ceo();
  const i = await ids(c);
  const before = await balances(c, i);
  const debt = await debtOf(c, "customers", i, i.customers[0]!);
  const close = await c.post<{ status: string; diff: string }>("/api/cash-close", {
    accountId: i.kassa,
    closeDate: today(),
    denominations: [],
    coins: plain(before[0]),
  });
  expect([close.status, cents(close.diff)], "bugungi kun farqsiz yopildi").toEqual(["CLOSED", 0n]);

  const mt = (await paymentsOf(c, i, i.customers[0]!)).find((p) => p.status === "POSTED")!;
  const out = (await cashOps(c, i)).find((o) => o.direction === "OUT" && o.status === "POSTED")!;
  const io = (await transfersOf(c, i)).find((t) => t.status === "POSTED")!;
  for (const [url, what] of [
    [`/api/payments/customer/${mt.id}/cancel`, "mijoz toʻlovi"],
    [`/api/cash-ops/${out.id}/cancel`, "kassa chiqimi"],
    [`/api/money-transfers/${io.id}/cancel`, "oʻtkazma"],
  ] as const) {
    const r = await c.raw(url, WHY);
    expect(r.status, `${what}: ${r.body.slice(0, 300)}`).toBe(409);
    // Oʻtkazmada bank puli ham yetmaydi — ikkala sabab ham toʻgʻri
    expect(problem(r).code, what).toMatch(url.includes("money-transfers") ? /^money\.(dayClosed|insufficient)$/ : /^money\.dayClosed$/);
  }
  expect((await paymentsOf(c, i, i.customers[0]!)).find((p) => p.id === mt.id)?.status, "toʻlov oʻz holida").toBe("POSTED");
  expect(await balances(c, i), "hisoblar oʻzgarmadi").toEqual(before);
  expect(await debtOf(c, "customers", i, i.customers[0]!), "qarz oʻzgarmadi").toBe(debt);
  await c.dispose();
});

test("SOLISHTIRISH (tiyinigacha): qoldiq = jurnal; qarzlar = hujjatlar − toʻlovlar = akt; kassa va bank = tushum − chiqim; hisobotlar", async () => {
  const c = await ceo();
  const i = await ids(c);
  const d = today();
  const period = `from=${YESTERDAY}&to=${d}`;
  const sum = (xs: { amount: string }[]) => xs.reduce((s, x) => s + cents(x.amount), 0n);

  // 1) Qoldiq = jurnal = kutilgan; bekor qilingan kirimlar va buyurtmalardan iz yoʻq, osilib qolgan zahira yoʻq
  for (const [n, rows] of [
    [
      0,
      [
        ["MAIN", MAIN_END, 0],
        ["QUARANTINE", QUARANTINE_END, 0],
      ],
    ],
    [1, []],
  ] as const) {
    const k = await card(c, i, i.products[n]!);
    expect(
      k.moves.reduce((s, m) => s + m.in - m.out, 0),
      `${PRODUCTS[n].name}: jurnal yigʻindisi = qoldiq`,
    ).toBe(k.total);
    expect(await stock(c, i, i.products[n]), `${PRODUCTS[n].name}: qoldiq`).toEqual(rows);
  }
  const all = (await c.get<{ items: { qty: number; reserved: number }[] }>(`/api/stock?branchId=${i.branch}&size=200`)).items;
  expect([all.reduce((s, r) => s + r.qty, 0), all.reduce((s, r) => s + r.reserved, 0)], "/api/stock: qoldiq va zahira").toEqual([
    MAIN_END + QUARANTINE_END,
    0,
  ]);

  // 2) Mijozlar: haqiqiy hujjatlar − toʻlovlar = qarz hisoboti = akt = kutilgan
  type Act = { opening: string; closing: string; debitTotal: string; creditTotal: string; lines: { debit: string; credit: string }[] };
  const act = (side: string, id: number) => c.get<Act>(`/api/debts/${side}/${id}/act?branchId=${i.branch}&${period}`);
  const checkAct = async (side: "customers" | "suppliers", id: number, expected: bigint, what: string) => {
    const x = await act(side, id);
    expect([cents(x.opening), cents(x.closing)], `${what}: akt boshi va oxiri`).toEqual([0n, expected]);
    const net = (x.lines ?? []).reduce((s, l) => s + cents(l.debit) - cents(l.credit), 0n);
    expect(net, `${what}: akt qatorlari`).toBe(expected);
    expect(await debtOf(c, side, i, id), `${what}: qarz hisoboti = akt`).toBe(expected);
  };
  let customerPaid = 0n;
  for (const [n, expected] of [
    [0, DEBT_A],
    [1, SALE_B],
  ] as const) {
    const id = i.customers[n]!;
    const sales = (await salesOf(c, id)).reduce((s, x) => s + cents(x.total), 0n);
    const returned = (await returnsOf(c, i, id)).filter((q) => q.status === "POSTED").reduce((s, q) => s + cents(q.total), 0n);
    const paid = sum((await paymentsOf(c, i, id)).filter((p) => p.status === "POSTED"));
    customerPaid += paid;
    expect(sales - returned - paid, `${customers[n].name}: hujjatlar − toʻlovlar`).toBe(expected);
    await checkAct("customers", id, expected, customers[n].name);
  }

  // 3) Taʼminotchilar: kirim − toʻlov; bekor qilingan kirimlar qarzlar roʻyxatida yoʻq
  const supplierPaid = sum(
    (await c.get<Payment[]>(`/api/payments/supplier?branchId=${i.branch}&supplierId=${i.suppliers[0]}`)).filter(
      (p) => p.status === "POSTED",
    ),
  );
  expect(supplierPaid, "bitta toʻgʻri YT").toBe(YT);
  await checkAct("suppliers", i.suppliers[0]!, DEBT_S, suppliers[0]!.name);
  await checkAct("suppliers", i.suppliers[1]!, 0n, suppliers[1]!.name);
  type Invoice = { supplierId: number; sum: string; paid: string; left: string };
  const invoices = (await c.get<{ rows: Invoice[] }>(`/api/debts/suppliers/invoices?branchId=${i.branch}`)).rows;
  expect(
    invoices.map((r) => [r.supplierId, cents(r.sum), cents(r.paid), cents(r.left)]),
    "YB qarzi — kirimlar boʻyicha",
  ).toEqual([[i.suppliers[0], RECEIPT, YT, DEBT_S]]);

  // 4) Kassa va bank: haqiqiy hujjatlardan = koʻchirma = qoldiq = kutilgan
  const ops = (await cashOps(c, i)).filter((o) => o.status === "POSTED");
  const opsIn = sum(ops.filter((o) => o.direction === "IN"));
  const opsOut = sum(ops.filter((o) => o.direction === "OUT"));
  const moved = sum((await transfersOf(c, i)).filter((t) => t.status === "POSTED"));
  expect([customerPaid + opsIn - opsOut - moved, moved - supplierPaid], "kassa va bank = tushum − chiqim").toEqual([KASSA_END, BANK_END]);
  expect(await balances(c, i), "hisob qoldiqlari").toEqual([KASSA_END, BANK_END]);
  for (const [id, end] of [
    [i.kassa, KASSA_END],
    [i.bank, BANK_END],
  ] as const) {
    const s = await statement(c, id, YESTERDAY, d);
    expect([cents(s.opening), cents(s.closing), cents(s.income) - cents(s.expense)], "koʻchirma").toEqual([0n, end, end]);
    expect(sum(s.moves), "harakatlar yigʻindisi").toBe(end);
  }

  // 5) Hisobotlar: bekor qilingan hujjatlar kirmaydi
  const q = `branchId=${i.branch}&${period}`;
  type Sales = { sales: string; returns: string; net: string };
  const sales = (await c.get<{ total: Sales }>(`/api/reports/sales?${q}&groupBy=CUSTOMER`)).total;
  expect([sales.sales, sales.returns, sales.net].map(cents), "savdo hisoboti").toEqual([
    SALE_A + SALE_B,
    RET_SUM,
    SALE_A + SALE_B - RET_SUM,
  ]);
  const prod = (await c.get<{ total: { qtySold: number; qtyReturned: number; net: string } }>(`/api/reports/product-sales?${q}`)).total;
  expect([prod.qtySold, prod.qtyReturned, cents(prod.net)], "mahsulotlar savdosi").toEqual([SOLD_A + 1, RET, SALE_A + SALE_B - RET_SUM]);
  const ret = (await c.get<{ total: { qty: number; amount: string } }>(`/api/reports/returns?${q}`)).total;
  expect([ret.qty, cents(ret.amount)], "qaytarishlar hisoboti").toEqual([RET, RET_SUM]);
  for (const [direction, expected] of [
    ["OUT", KO],
    ["IN", CASH_IN],
  ] as const) {
    const e = (await c.get<{ total: { ops: number; total: string } }>(`/api/reports/expenses?${q}&direction=${direction}`)).total;
    expect([e.ops, cents(e.total)], `xarajat / kirim hisoboti (${direction})`).toEqual([1, expected]);
  }
  type Goods = { id: number; brought: string; sold: string; other: string; left: string };
  const goods = (await c.get<{ rows: Goods[] }>(`/api/reports/supplier-goods?${q}&kind=COMPANY`)).rows;
  expect(
    goods.map((r) => [r.id, ...[r.brought, r.sold, r.other, r.left].map(cents)]),
    "taʼminotchi tovari (tannarxda): olib keldi, sotildi, hisobdan chiqdi, qoldi",
  ).toEqual([
    [
      i.suppliers[0],
      RECEIPT,
      COST * BigInt(SOLD_A + 1 - RET),
      COST * BigInt(HC_MAIN + HC_QUARANTINE),
      COST * BigInt(MAIN_END + QUARANTINE_END),
    ],
  ]);
  await c.dispose();
});
