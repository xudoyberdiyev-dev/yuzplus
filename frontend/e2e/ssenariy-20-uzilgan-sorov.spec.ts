import { expect, test, type Page, type Response, type Route } from "@playwright/test";
import { as, CEO_LOGIN, CEO_PASSWORD, ceo, cents, ean13, flag, plain, today, type Api } from "./kochirish";
import { loginAs } from "./login";
import { RUN_DAY } from "./run-day";

/**
 * Sinovchi xodim — 20-ssenariy: «Uzilgan soʻrov va orqaga qaytish». Xodim tugmani bosdi — soʻrov serverga YETDI va BAJARILDI,
 * lekin javob yoʻlda yoʻqoldi (internet uzildi). Ekranda «Server bilan aloqa yoʻq … qayta urinib koʻring» — xodim QAYTA bosadi
 * (yoki sahifani yangilaydi / orqaga qaytadi va yana yuboradi). Playwright `page.route`: soʻrov `route.fetch()` bilan serverga
 * yuboriladi, javob esa brauzerga berilmaydi (`route.abort("internetdisconnected")`).
 *
 *  1. Kirimni «Oʻtkazish» (Direktor) — javob yoʻqoldi → qayta bosish → sahifani yangilash: qoldiq va YB qarzi BIR marta.
 *  2. Buyurtmani «Navbatga oʻtkazish» (Operator) — javob yoʻqoldi → qayta bosish → orqaga/oldinga: bitta buyurtma navbatda, zahira bir marta.
 *  3. Mijoz toʻlovi (Kassir) «Tasdiqlash» — javob yoʻqoldi: qoʻlda kiritilgan summa formada qoladi; qayta tasdiqlash — BITTA MT.
 *  4. Kassa chiqimi (Kassir) «Oʻtkazish» — javob yoʻqoldi: summa formada qoladi; qayta bosish — BITTA chiqim.
 *  5. Mijoz qaytarishi (Operator) «Qabul qilishga yuborish» — javob yoʻqoldi: miqdor formada qoladi; qayta bosish — BITTA QM.
 *  6. SOLISHTIRISH (tiyinigacha, haqiqiy hujjatlardan): qoldiq = jurnal = /api/stock; mijoz qarzi = hujjatlar − toʻlovlar = akt =
 *     hisobot; kassa = tushum − chiqim = koʻchirma; oxirida — kutilgan raqamlar (har amal bir marta).
 *
 * Qayta yuborishda kutilgan natija: amal bir marta yozilgan, ikkinchi soʻrov — tushunarli 4xx (yoki oʻsha natija), 500 emas.
 * Testlar «serial» emas: bittasi yiqilsa ham keyingilari ishlaydi (holat har testda API dan olinadi), tartib — fayldagidek (workers: 1).
 * «Yangi imkoniyatlar» kaliti OʻCHIQ (standart). Faqat `first-run` kerak (CEO, «Paracetamol E2E») — CI da «boshqa» guruhida
 * (playwright.config.ts). Nomlar «Zz-20 …», filiali alohida.
 */

const PASSWORD = "Rol-parol-2026";
const TEMP_PASSWORD = "Vaqtincha-parol-2026";
const BRANCH = { code: "ZZW", name: "Zz-20 Uzilish filiali", tin: "310209990" };
const WH = "Zz-20 ombor";
const KASSA = "Zz-20 kassa";
const KEEPER = { login: "keeper.s20", first: "Botir", last: "Uzilishov", roleCode: "WAREHOUSE_MANAGER", phone: "918770201" };
const PICKER = { login: "picker.s20", first: "Sardor", last: "Uzilishov", roleCode: "PICKER", phone: "918770202" };
const MARKER = { login: "marker.s20", first: "Zarina", last: "Uzilishova", roleCode: "MARKER", phone: "918770203" };
const OPERATOR = { login: "operator.s20", first: "Olim", last: "Uzilishov", roleCode: "OPERATOR", phone: "918770204" };
const CASHIER = { login: "cashier.s20", first: "Kamola", last: "Uzilishova", roleCode: "CASHIER", phone: "918770205" };

const PRODUCT = { name: "Zz-20 Kapsula 250 mg", barcode: ean13("478020000001") };
const customer = { tin: "310200001", name: "Zz-20 Dorixona" };
const supplier = { tin: "310200011", name: "Zz-20 Taʼminotchi" };
const BATCH = "Z20-1";

// ===== Kutilgan raqamlar (tiyin / dona) =====
const IN = 10;
const COST = 650_025n; // 6 500,25
const RECEIPT = COST * BigInt(IN); // 65 002,50
const PRICE = 987_654n; // 9 876,54
const SOLD = 7;
const SALE = PRICE * BigInt(SOLD); // 69 135,78
const RET = 2;
const RET_SUM = PRICE * BigInt(RET); // 19 753,08
const PAY = 3_000_015n; // 30 000,15 — qisman toʻlov
const PAY_TYPED = "30 000,15";
const KO = 1_234_560n; // 12 345,60 — kassa chiqimi
const KO_TYPED = "12345.6";
const DEBT_END = SALE - RET_SUM - PAY; // 19 382,55
const CASH_END = PAY - KO; // 17 655,55

function money(c: bigint): string {
  const a = c < 0n ? -c : c;
  const int = (a / 100n).toString().replace(/\B(?=(\d{3})+(?!\d))/g, "\u00a0");
  return `${c < 0n ? "-" : ""}${int},${(a % 100n).toString().padStart(2, "0")}`;
}
const escape = (s: string) => s.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");

// ===== UI yordamchilari =====
function field(page: Page, label: string) {
  return page.getByLabel(new RegExp(`^${escape(label)}\\s*\\*?$`));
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

type Lost = { status: number; body: string };
/**
 * «Internet uzildi»: keyingi mos soʻrov serverga yetadi va bajariladi (`route.fetch`), javobi esa brauzerga bermaydi.
 * Bir marta ishlaydi — qayta yuborilgan soʻrov odatdagidek oʻtadi.
 */
async function loseNextResponse(page: Page, method: string, path: RegExp) {
  const lost: Lost[] = [];
  let armed = true;
  const handler = async (route: Route) => {
    const req = route.request();
    if (!armed || req.method() !== method || !path.test(new URL(req.url()).pathname)) return route.fallback();
    armed = false;
    const r = await route.fetch();
    lost.push({ status: r.status(), body: await r.text() });
    await route.abort("internetdisconnected");
  };
  await page.route("**/api/**", handler);
  return {
    lost,
    /** Birinchi soʻrov serverda bajarildi (2xx), javob yoʻqoldi; ekranda — tarmoq xatosi. */
    async confirm(what: string) {
      await expect.poll(() => lost.length, `${what}: soʻrov serverga yetdi`).toBe(1);
      expect(lost[0]!.status, `${what}: serverda bajarildi — ${lost[0]!.body.slice(0, 300)}`).toBeLessThan(300);
      await expect(page.getByText(/Server bilan aloqa yoʻq/).first(), `${what}: xodimga «aloqa yoʻq» koʻrsatildi`).toBeVisible();
      await page.unroute("**/api/**", handler);
    },
  };
}
/** Qayta yuborilgan soʻrov javobi: oʻtdi (2xx) yoki tushunarli rad (4xx), 500 emas. */
function retryOk(r: { status: number; body: string }, what: string) {
  expect(r.status, `${what}: qayta yuborish 500 emas — ${r.body.slice(0, 300)}`).toBeLessThan(500);
}
const waitFor = (page: Page, method: string, path: RegExp) =>
  page.waitForResponse((r) => r.request().method() === method && path.test(new URL(r.url()).pathname));

// ===== API yordamchilari =====
type Ids = { branch: number; wh: number; zone: number; kassa: number; product: number; customer: number; supplier: number };
type Warehouse = { id: number; name: string; zones: { id: number; type: string }[] };
async function ids(a: Api): Promise<Ids> {
  const branch = (await a.get<{ id: number; name: string }[]>("/api/branches")).find((b) => b.name === BRANCH.name)?.id;
  expect(branch, "ssenariy-20 filiali").toBeTruthy();
  const wh = (await a.get<Warehouse[]>(`/api/warehouses?branchId=${branch}`)).find((w) => w.name === WH)!;
  const acc = await a.get<{ id: number; name: string }[]>(`/api/money-accounts?branchId=${branch}`);
  const cps = async (role: string) =>
    (await a.get<{ items: { id: number; tin: string }[] }>(`/api/counterparties?role=${role}&q=Zz-20&size=50`)).items;
  const p = (await a.get<{ items: { id: number; name: string }[] }>(`/api/products?q=${encodeURIComponent(PRODUCT.name)}`)).items;
  return {
    branch: branch!,
    wh: wh.id,
    zone: wh.zones.find((z) => z.type === "MAIN")!.id,
    kassa: acc.find((x) => x.name === KASSA)!.id,
    product: p.find((x) => x.name === PRODUCT.name)!.id,
    customer: (await cps("CUSTOMER")).find((x) => x.tin === customer.tin)!.id,
    supplier: (await cps("SUPPLIER")).find((x) => x.tin === supplier.tin)!.id,
  };
}

type StockRow = { batchId: number; zoneId: number; zoneType: string; batchNumber: string; qty: number; reserved: number };
async function stock(a: Api, i: Ids): Promise<StockRow[]> {
  return (await a.get<{ items: StockRow[] }>(`/api/stock?branchId=${i.branch}&size=200`)).items.filter(
    (r) => r.qty !== 0 || r.reserved !== 0,
  );
}
type Card = { total: number; moves: { docType: string; in: number; out: number }[] };
const card = (a: Api, i: Ids) => a.get<Card>(`/api/stock/product-card/${i.product}?branchId=${i.branch}`);

type Buckets = { debt: string; advance: string };
type DebtReport = { rows: { counterpartyId: number; buckets: Buckets }[] };
async function debtOf(a: Api, side: "customers" | "suppliers", i: Ids, id: number) {
  const b = (await a.get<DebtReport>(`/api/debts/${side}?branchId=${i.branch}`)).rows.find((r) => r.counterpartyId === id)?.buckets;
  return cents(b?.debt) - cents(b?.advance);
}
const balance = async (a: Api, i: Ids) =>
  cents(
    (await a.get<{ id: number; balance: string }[]>(`/api/money-accounts?branchId=${i.branch}`)).find((x) => x.id === i.kassa)?.balance,
  );

type Order = {
  id: number;
  number: string;
  status: string;
  total: string;
  lines: { id: number }[];
  documents?: { saleNumber: string | null };
};
const ordersOf = async (a: Api, i: Ids) =>
  (await a.get<{ items: { id: number; number: string; status: string }[] }>(`/api/orders?branchId=${i.branch}&customerId=${i.customer}`))
    .items;
type Qm = { id: number; status: string; customerId: number; total: string };
const returnsOf = async (a: Api, i: Ids) =>
  (await a.get<{ items: Qm[] }>(`/api/customer-returns?branchId=${i.branch}&size=100`)).items.filter((q) => q.customerId === i.customer);
type Payment = { id: number; number: string; amount: string; status: string };
const paymentsOf = (a: Api, i: Ids) => a.get<Payment[]>(`/api/payments/customer?branchId=${i.branch}&customerId=${i.customer}`);
type CashOp = { id: number; number: string; accountId: number; direction: string; itemId: number; amount: string; status: string };
const cashOutsOf = async (a: Api, i: Ids) =>
  (await a.get<CashOp[]>(`/api/cash-ops?branchId=${i.branch}`)).filter(
    (o) => o.accountId === i.kassa && o.direction === "OUT" && o.status !== "CANCELLED" && o.status !== "REJECTED",
  );
type Item = { id: number; name: string; direction: string; system: boolean; active: boolean };
async function expenseItem(a: Api): Promise<Item> {
  const out = (await a.get<Item[]>("/api/expense-items")).filter((x) => x.active && x.direction === "EXPENSE");
  const item = out.find((x) => !x.system) ?? out[0];
  expect(item, "xarajat moddasi").toBeTruthy();
  return item!;
}

/** «Oʻzi olib ketadi» buyurtma: vaqt → yigʻish → (markirovka) → tekshiruv → yuk xati → topshirish (API, har qadam oʻz roli). */
async function pickupDeliver(orderId: number) {
  const c = await ceo();
  const i = await ids(c);
  const url = `/api/orders/${orderId}`;
  const k = await as(KEEPER.login, PASSWORD);
  await k.post(`${url}/time`, { pickMinutes: 15, markMinutes: 10 });
  const picker = (await k.get<{ id: number; name: string }[]>(`/api/orders/pickers?branchId=${i.branch}`)).find((p) =>
    p.name.includes(PICKER.first),
  );
  expect(picker, "yigʻuvchi roʻyxatda").toBeTruthy();
  await k.post(`${url}/assign-picker`, { pickerId: picker!.id, reason: "Ssenariy-20" });
  const pk = await as(PICKER.login, PASSWORD);
  const picking = await pk.post<Order>(`${url}/pick/start`);
  await pk.post(`${url}/pick/finish`, { lines: picking.lines.map((l) => ({ lineId: l.id })) });
  await pk.dispose();
  const after = await k.get<Order>(url);
  if (after.status === "MARKING") {
    const mk = await as(MARKER.login, PASSWORD);
    const work = await mk.post<{ unmarkedLines: { lineId: number }[] }>(`/api/marking/orders/${orderId}/start`);
    await mk.post(`/api/marking/orders/${orderId}/confirm`, { lineIds: work.unmarkedLines.map((l) => l.lineId) });
    await mk.post(`/api/marking/orders/${orderId}/finish`, { verified: false });
    await mk.dispose();
  }
  await k.post(`${url}/check`, { checkedLines: after.lines.map((l) => l.id), places: 1 });
  await k.dispose();
  await c.post("/api/trips/pickup", { orderId });
  await c.post(`/api/trips/pickup/${orderId}/handover`);
  const done = await c.get<Order>(url);
  expect(done.status, "«Yetkazildi»").toBe("DELIVERED");
  expect(done.documents?.saleNumber, "sotuv hujjati").toMatch(/^SV-/);
  await c.dispose();
  return done.documents!.saleNumber!;
}

// =====================================================================================================================

test("Tayyorlov (CEO, API): filial, ombor, kassa, xodimlar, zona, mahsulot, mijoz, YB, narx; kalit oʻchiq", async () => {
  test.setTimeout(180_000);
  const c = await ceo();
  expect(await flag(c), "«Yangi imkoniyatlar» — oʻchiq (standart)").toBe(false);
  const branch = (
    await c.post<{ id: number }>("/api/branches", {
      code: BRANCH.code,
      name: BRANCH.name,
      legalName: "Zz-20 Uzilish MChJ",
      tin: BRANCH.tin,
      address: "Sinov koʻchasi 20",
    })
  ).id;
  await c.post("/api/warehouses", { branchId: branch, name: WH, address: "Sinov koʻchasi 20" });
  const kassa = await c.post<{ id: number }>("/api/money-accounts", { branchId: branch, kind: "CASH", name: KASSA });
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
  const zone = await c.post<{ id: number }>("/api/sales-zones", { branchId: branch, name: "Zz-20 zona" });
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
  await c.post("/api/counterparties", { ...customer, customer: true, supplier: false, kind: "PHARMACY" });
  await c.post("/api/counterparties", { ...supplier, customer: false, supplier: true });
  const i = await ids(c);
  await c.post(
    `/api/counterparties/${i.customer}/terms/${i.branch}`,
    { creditLimit: "10000000.00", paymentDays: 10, salesZoneId: zone.id },
    "put",
  );
  const base = (await c.get<{ id: number; base: boolean }[]>("/api/price-types")).find((x) => x.base)!.id;
  const no = await c.post<{ id: number }>("/api/price-changes", {
    branchId: i.branch,
    effectiveFrom: today(),
    note: "Ssenariy-20",
    lines: [{ productId: i.product, priceTypeId: base, newPrice: plain(PRICE) }],
  });
  await c.post(`/api/price-changes/${no.id}/submit`, {});
  expect(await stock(c, i), "yangi filial — qoldiq yoʻq").toHaveLength(0);
  await c.dispose();
});

test("Kirim (Direktor, UI): «Oʻtkazish» — javob yoʻqoldi → qayta bosish → sahifani yangilash: qoldiq 10 va YB qarzi 65 002,50 bir marta", async ({
  page,
}) => {
  const c = await ceo();
  const i = await ids(c);
  const kr = await c.post<{ id: number; lines: { id: number }[] }>("/api/receipts", {
    warehouseId: i.wh,
    supplierId: i.supplier,
    receiptDate: today(),
    invoiceNumber: "Z20-F-1",
    paymentType: "TRANSFER",
    prepaid: false,
    lines: [
      { productId: i.product, batchNumber: BATCH, expiryDate: "2030-06-30", zoneId: i.zone, qty: IN, bonusQty: 0, price: plain(COST) },
    ],
  });
  await c.post(`/api/receipts/${kr.id}/accept`, { lines: kr.lines.map((l) => ({ lineId: l.id, receivedQty: IN, damagedQty: 0 })) });

  await loginAs(page, CEO_LOGIN, CEO_PASSWORD);
  await page.goto(`/receipts/${kr.id}`);
  await expect(page.getByText("Tovar Qabul zonasida — sotuvga yopiq").first()).toBeVisible({ timeout: 20_000 });
  const path = new RegExp(`^/api/receipts/${kr.id}/post$`);
  const cut = await loseNextResponse(page, "POST", path);
  const postDialog = page.getByRole("dialog", { name: "Kirimni oʻtkazish" });
  const clickPost = async () => {
    await page.getByRole("button", { name: "Oʻtkazish", exact: true }).first().click();
    if (
      await postDialog.waitFor({ timeout: 3_000 }).then(
        () => true,
        () => false,
      )
    )
      await postDialog.getByRole("button", { name: "Oʻtkazish" }).click();
  };
  await clickPost();
  await cut.confirm("kirim «Oʻtkazish»");

  // Xodim qayta bosadi (ekran hali «oʻtkazilmagan» deb turgan boʻlsa)
  const button = page.getByRole("button", { name: "Oʻtkazish", exact: true }).first();
  if (await button.isVisible()) {
    const again = waitFor(page, "POST", path);
    await clickPost();
    const r = await again;
    retryOk({ status: r.status(), body: await r.text() }, "kirim qayta «Oʻtkazish»");
  }
  await page.reload();
  await expect(page.getByText("Tovar Qabul zonasida — sotuvga yopiq")).toHaveCount(0, { timeout: 20_000 });

  const k = await card(c, i);
  expect(k.total, "qoldiq 10 (ikki baravar emas)").toBe(IN);
  expect(
    k.moves.reduce((s, m) => s + m.in - m.out, 0),
    "jurnal = qoldiq",
  ).toBe(IN);
  expect(await debtOf(c, "suppliers", i, i.supplier), "YB qarzi = kirim (bir marta)").toBe(RECEIPT);
  await c.dispose();
});

test("Buyurtma (Operator, UI): «Navbatga oʻtkazish» — javob yoʻqoldi → qayta bosish → orqaga/oldinga: bitta buyurtma navbatda, zahira 7", async ({
  page,
}) => {
  const c = await ceo();
  const i = await ids(c);
  const op = await as(OPERATOR.login, PASSWORD);
  const d = await op.post<Order>("/api/orders", {
    warehouseId: i.wh,
    customerId: i.customer,
    deliveryType: "PICKUP",
    paymentType: "TRANSFER",
    lines: [{ productId: i.product, qty: SOLD }],
  });
  expect(cents(d.total), "qoralama summasi").toBe(SALE);
  await op.dispose();

  await loginAs(page, OPERATOR.login, PASSWORD);
  await page.goto(`/orders/${d.id}`);
  const submit = page.getByRole("button", { name: "Navbatga oʻtkazish" });
  await expect(submit).toBeVisible({ timeout: 20_000 });
  const path = new RegExp(`^/api/orders/${d.id}/submit$`);
  const cut = await loseNextResponse(page, "POST", path);
  await submit.click();
  await cut.confirm("«Navbatga oʻtkazish»");
  if (await submit.isVisible()) {
    // Qayta bosishda forma avval qoralamani saqlaydi (PUT) — navbatdagi buyurtmaga server rad etadi va «submit» umuman yuborilmasligi
    // mumkin: shu buyurtmaga ketgan har yozish soʻrovi 500 boʻlmasligi kerak
    const writes: { status: number; body: string }[] = [];
    const onResponse = (r: Response) => {
      if (r.request().method() !== "GET" && new URL(r.url()).pathname.startsWith(`/api/orders/${d.id}`))
        void r.text().then(
          (body) => writes.push({ status: r.status(), body }),
          () => writes.push({ status: r.status(), body: "" }),
        );
    };
    page.on("response", onResponse);
    await submit.click();
    await expect.poll(() => writes.length, "qayta bosish serverga soʻrov yubordi").toBeGreaterThan(0);
    await page.waitForLoadState("networkidle");
    page.off("response", onResponse);
    for (const w of writes) retryOk(w, "qayta «Navbatga oʻtkazish»");
  }
  await page.goBack();
  await page.goForward();
  await expect(submit, "navbatdagi buyurtmada «Navbatga oʻtkazish» yoʻq").toHaveCount(0, { timeout: 20_000 });

  const list = await ordersOf(c, i);
  expect(
    list.map((o) => o.status),
    "bitta buyurtma, navbatda",
  ).toEqual(["QUEUED"]);
  const rows = await stock(c, i);
  expect(
    rows.map((r) => [r.zoneType, r.qty, r.reserved]),
    "qoldiq 10, zahira bir marta 7",
  ).toEqual([["MAIN", IN, SOLD]]);
  await c.dispose();
});

test("Yetkazish (API): «Oʻzi olib ketadi» — bitta sotuv 69 135,78, qarz = sotuv", async () => {
  test.setTimeout(180_000);
  const c = await ceo();
  const i = await ids(c);
  const queued = (await ordersOf(c, i)).filter((o) => o.status === "QUEUED");
  expect(queued, "navbatda bitta buyurtma").toHaveLength(1);
  await pickupDeliver(queued[0]!.id);
  const sales = await c.get<{ number: string; total: string }[]>(`/api/customer-returns/sales?customerId=${i.customer}`);
  expect(
    sales.map((s) => cents(s.total)),
    "bitta sotuv",
  ).toEqual([SALE]);
  expect(await debtOf(c, "customers", i, i.customer), "qarz = sotuv").toBe(SALE);
  await c.dispose();
});

test("Mijoz toʻlovi (Kassir, UI): «Tasdiqlash» — javob yoʻqoldi; summa formada qoladi; qayta tasdiqlash — BITTA MT 30 000,15", async ({
  page,
}) => {
  const c = await ceo();
  const i = await ids(c);
  await loginAs(page, CASHIER.login, PASSWORD);
  await page.goto("/payments/mt/new");
  await searchPick(page, "Mijoz", customer.name, new RegExp(escape(customer.name)));
  await choose(page, "Kassa", new RegExp(escape(KASSA)));
  const sum = field(page, "Summa");
  await sum.fill(PAY_TYPED);
  await sum.press("Tab");
  await expect(sum).toHaveValue(money(PAY));

  const confirmPay = async () => {
    await page.getByRole("button", { name: "Tasdiqlash", exact: true }).first().click();
    const dlg = page.getByRole("dialog", { name: "Toʻlovni tasdiqlaysizmi?" });
    await expect(dlg.getByText(`${money(SALE)} → ${money(SALE - PAY)}`)).toBeVisible();
    await dlg.getByRole("button", { name: "Tasdiqlash", exact: true }).click();
  };
  const post = /^\/api\/payments\/customer\/\d+\/post$/;
  const cut = await loseNextResponse(page, "POST", post);
  await confirmPay();
  await cut.confirm("MT «Tasdiqlash»");
  await expect(sum, "qoʻlda kiritilgan summa formadan yoʻqolmadi").toHaveValue(money(PAY));

  // Xodim «qayta urinib koʻring» deganidek yana tasdiqlaydi
  const again = waitFor(page, "POST", post);
  await confirmPay();
  const r = await again.catch(() => null);
  if (r) retryOk({ status: r.status(), body: await r.text() }, "MT qayta «Tasdiqlash»");

  const list = await paymentsOf(c, i);
  expect(
    list.filter((p) => p.status === "POSTED").map((p) => cents(p.amount)),
    `bitta oʻtkazilgan MT (ikki marta emas): ${list.map((p) => `${p.number} ${p.status} ${p.amount}`).join(", ")}`,
  ).toEqual([PAY]);
  expect(await debtOf(c, "customers", i, i.customer), "qarz = sotuv − bitta toʻlov").toBe(SALE - PAY);
  expect(await balance(c, i), "kassa = bitta toʻlov").toBe(PAY);
  await c.dispose();
});

test("Kassa chiqimi (Kassir, UI): «Oʻtkazish» — javob yoʻqoldi; summa formada qoladi; qayta bosish — BITTA chiqim 12 345,60", async ({
  page,
}) => {
  const c = await ceo();
  const i = await ids(c);
  const item = await expenseItem(c);
  const before = await balance(c, i);
  const outsBefore = (await cashOutsOf(c, i)).length;
  await loginAs(page, CASHIER.login, PASSWORD);
  await page.goto("/cash/ops/new");
  await choose(page, "Xarajat moddasi", new RegExp(`^${escape(item.name)}`));
  const sum = field(page, "Summa");
  await sum.fill(KO_TYPED);
  await sum.press("Tab");
  const typed = await sum.inputValue();
  expect(cents(typed.replace(/[\s\u00a0]/g, "").replace(",", ".")), `summa «${KO_TYPED}» → «${typed}»`).toBe(KO);

  const path = /^\/api\/cash-ops$/;
  const cut = await loseNextResponse(page, "POST", path);
  const postBtn = page.getByRole("button", { name: "Oʻtkazish", exact: true }).last();
  await postBtn.click();
  await cut.confirm("kassa chiqimi «Oʻtkazish»");
  await expect(sum, "qoʻlda kiritilgan summa formadan yoʻqolmadi").toHaveValue(typed);

  const again = waitFor(page, "POST", path);
  await postBtn.click();
  const r = await again;
  retryOk({ status: r.status(), body: await r.text() }, "kassa chiqimi qayta «Oʻtkazish»");

  const outs = await cashOutsOf(c, i);
  expect(
    outs.length - outsBefore,
    `bitta chiqim yozildi (ikki marta emas): ${outs.map((o) => `${o.number} ${o.status} ${o.amount}`).join(", ")}`,
  ).toBe(1);
  expect(await balance(c, i), "kassa = oldingi − bitta chiqim").toBe(before - KO);
  await c.dispose();
});

test("Mijoz qaytarishi (Operator, UI): «Qabul qilishga yuborish» — javob yoʻqoldi; miqdor formada; qayta bosish — BITTA QM; qabul → qarz − 19 753,08", async ({
  page,
}) => {
  const c = await ceo();
  const i = await ids(c);
  const sale = (await c.get<{ id: number; number: string }[]>(`/api/customer-returns/sales?customerId=${i.customer}`))[0];
  expect(sale, "sotuv bor").toBeTruthy();
  await loginAs(page, OPERATOR.login, PASSWORD);
  await page.goto("/customer-returns/new");
  const main = page.getByRole("main");
  await main.getByRole("combobox", { name: "Mijoz", exact: true }).click();
  await page.getByPlaceholder("Qidirish").fill(customer.name);
  await page.getByRole("option", { name: new RegExp(escape(customer.name)) }).click();
  await main.getByRole("combobox", { name: "Asos — sotuv hujjati", exact: true }).click();
  await page
    .getByRole("option", { name: new RegExp(escape(sale!.number)) })
    .first()
    .click();
  const qty = main.getByLabel(new RegExp(`${escape(PRODUCT.name)}, ${BATCH}: qaytarilayotgan miqdor`));
  await qty.fill(String(RET));
  await main
    .getByRole("combobox", { name: new RegExp(`${escape(PRODUCT.name)}.*: sabab`) })
    .first()
    .click();
  await page.getByRole("option", { name: "Mijoz rad etdi" }).click();

  const path = /^\/api\/customer-returns$/;
  const cut = await loseNextResponse(page, "POST", path);
  const send = main.getByRole("button", { name: "Qabul qilishga yuborish" });
  await send.click();
  await cut.confirm("QM «Qabul qilishga yuborish»");
  await expect(qty, "kiritilgan miqdor formadan yoʻqolmadi").toHaveValue(String(RET));

  if (await send.isVisible()) {
    const again = waitFor(page, "POST", path);
    await send.click();
    const r = await again;
    retryOk({ status: r.status(), body: await r.text() }, "QM qayta yuborish");
  }
  const active = (await returnsOf(c, i)).filter((q) => q.status !== "REJECTED" && q.status !== "CANCELLED");
  expect(
    active.map((q) => [q.status, cents(q.total)]),
    "bitta faol qaytarish (ikki marta emas)",
  ).toEqual([["PENDING", RET_SUM]]);

  // Ombor mudiri qabul qiladi (birinchisi) — qarz kamayadi, tovar Karantinga
  const k = await as(KEEPER.login, PASSWORD);
  await k.post(`/api/customer-returns/${active[0]!.id}/approve`);
  await k.dispose();
  expect(
    (await returnsOf(c, i)).filter((q) => q.status === "POSTED").map((q) => cents(q.total)),
    "bitta oʻtkazilgan QM",
  ).toEqual([RET_SUM]);
  await c.dispose();
});

test("SOLISHTIRISH (tiyinigacha): qoldiq = jurnal = /api/stock; qarz = hujjatlar − toʻlovlar = akt = hisobot; kassa = tushum − chiqim", async () => {
  const c = await ceo();
  const i = await ids(c);
  const d = today();

  // Haqiqiy hujjatlar (ikki marta yozilgan boʻlsa — shu holicha)
  const posted = (await paymentsOf(c, i)).filter((p) => p.status === "POSTED");
  const paid = posted.reduce((s, p) => s + cents(p.amount), 0n);
  const qms = (await returnsOf(c, i)).filter((q) => q.status === "POSTED");
  const returned = qms.reduce((s, q) => s + cents(q.total), 0n);
  const outs = (await cashOutsOf(c, i)).filter((o) => o.status === "POSTED");
  const spent = outs.reduce((s, o) => s + cents(o.amount), 0n);

  // 1) Qoldiq = jurnal = /api/stock, osilib qolgan zahira yoʻq
  const k = await card(c, i);
  expect(
    k.moves.reduce((s, m) => s + m.in - m.out, 0),
    "jurnal yigʻindisi = qoldiq",
  ).toBe(k.total);
  const rows = await stock(c, i);
  expect(
    rows.reduce((s, r) => s + r.qty, 0),
    "/api/stock = kartochka",
  ).toBe(k.total);
  expect(
    rows.reduce((s, r) => s + r.reserved, 0),
    "zahira 0",
  ).toBe(0);
  expect(k.total, "qoldiq = kirim − sotuv + qaytarish (haqiqiy QM lar)").toBe(IN - SOLD + Number(returned / PRICE));

  // 2) Mijoz: akt = hujjatlar − toʻlovlar = qarz hisoboti
  type Act = { opening: string; closing: string; debitTotal: string; creditTotal: string; lines: { debit: string; credit: string }[] };
  const act = await c.get<Act>(`/api/debts/customers/${i.customer}/act?branchId=${i.branch}&from=${RUN_DAY}&to=${d}`);
  expect(
    [act.lines.reduce((s, l) => s + cents(l.debit), 0n), act.lines.reduce((s, l) => s + cents(l.credit), 0n)],
    "akt qatorlari = jami",
  ).toEqual([cents(act.debitTotal), cents(act.creditTotal)]);
  expect(
    [cents(act.opening), cents(act.debitTotal), cents(act.creditTotal), cents(act.closing)],
    "akt: 0 + sotuv − (qaytarish + toʻlovlar)",
  ).toEqual([0n, SALE, returned + paid, SALE - returned - paid]);
  expect(await debtOf(c, "customers", i, i.customer), "hisobot = akt").toBe(cents(act.closing));
  expect(await debtOf(c, "suppliers", i, i.supplier), "YB qarzi = kirim").toBe(RECEIPT);

  // 3) Kassa = tushum − chiqim = koʻchirma = qoldiq
  type Statement = { opening: string; income: string; expense: string; closing: string; moves: { amount: string }[] };
  const stm = await c.get<Statement>(`/api/money-accounts/${i.kassa}/statement?from=${RUN_DAY}&to=${d}`);
  expect([cents(stm.opening), cents(stm.income), cents(stm.expense), cents(stm.closing)], "kassa koʻchirmasi").toEqual([
    0n,
    paid,
    spent,
    paid - spent,
  ]);
  expect(
    stm.moves.reduce((s, m) => s + cents(m.amount), 0n),
    "harakatlar = tushum − chiqim",
  ).toBe(paid - spent);
  expect(await balance(c, i), "kassa qoldigʻi = koʻchirma").toBe(paid - spent);

  // 4) Kutilgan raqamlar — har amal BIR marta (uzilgan soʻrov ikki marta yozilmagan)
  expect.soft(posted.length, "MT — bitta").toBe(1);
  expect.soft(outs.length, "kassa chiqimi — bitta").toBe(1);
  expect.soft(qms.length, "QM — bitta").toBe(1);
  expect.soft(k.total, "qoldiq 5").toBe(IN - SOLD + RET);
  expect.soft(cents(act.closing), "mijoz qarzi 19 382,55").toBe(DEBT_END);
  expect.soft(paid - spent, "kassa 17 655,55").toBe(CASH_END);
  await c.dispose();
});
