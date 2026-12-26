import { expect, request, test, type APIRequestContext, type Locator, type Page } from "@playwright/test";
import { RUN_DAY } from "./run-day";

/**
 * Sinovchi xodim — 3-ssenariy: kassa kunini yopish va kam pul.
 * Buyurtma-A (3 dona) va buyurtma-B (2 dona) bitta reysda naqd yetkaziladi → kassir (cashier.s3) haydovchidan KAM pul qabul qiladi:
 * farq = «Mijoz toʻlamagan» (B bekati) + «Haydovchi kamomadi» (masʼul — haydovchi, xodim kamomadi jurnali) → kassada MT (UI) →
 * kassa chiqimi KO, katta chiqim tasdiqqa (kun yopishni toʻsadi, rad etiladi), bankka inkassatsiya (IO) →
 * kunni yopish: notoʻgʻri sanoqlar (API) rad etiladi, 0 sanoq izoh bilan yuboriladi va rad etiladi (ikki parallel yuborish — bittasi),
 * kassir UI’da kam sanaydi (vergul/nuqta/boʻsh joy) → izohsiz yuborib boʻlmaydi → izoh bilan («Kunni yopish» ikki marta) → CEO tasdiqlaydi →
 * kamomad tuzatuvchi KO bilan yoziladi. Yopilgan kunga ikkinchi yopish, MT va KO kiritilmaydi.
 * Oxirida SOLISHTIRISH (API, tiyinigacha): kassa = tushum − chiqim, kamomad = kutilgan − haqiqiy, mijoz qarzi = hujjatlar − toʻlovlar,
 * haydovchi kamomadi qoldigʻi, qarz va savdo hisobotlari.
 *
 * Ombor zanjiri (yigʻish → markirovka → hisobdan oʻtkazish → reys → yetkazish) 1-ssenariyda UI orqali sinalgan — bu yerda rollar API’si
 * orqali. `ssenariy-1` dan keyin ishlaydi: uning haydovchisi (driver.s1) va mashinasi ishlatiladi. Oʻz kassasi va kassiri — boshqa
 * spec’lar kassasiga tegmaydi (kun yopilgach unga yozib boʻlmaydi).
 */
test.describe.configure({ mode: "serial" });

const BASE = process.env.E2E_BASE_URL ?? "http://localhost:3000";
const CEO_LOGIN = process.env.E2E_CEO_LOGIN ?? "ceo";
const CEO_PASSWORD = "Yangi-CEO-parol-2026";
const OPERATOR_PASSWORD = "Operator-parol-2026";
const PASSWORD = "Rol-parol-2026";
const TEMP_PASSWORD = "Vaqtincha-parol-2026";
const OP_ZONE = "Markaz E2E";
const DRIVER = "driver.s1";
const PLATE = "01 S 501 SA";
const CASHIER = { login: "cashier.s3", first: "Shahlo", last: "Uchinchiyeva" };

const CUSTOMER = "Ssenariy-3 Dorixona";
const PRODUCT = "Ssenariy-3 Sitramon";
const BARCODE = "4780000000045";
const BATCH = "SSN-03";
const KASSA = "Ssenariy-3 kassa";
const BANK = "Ssenariy-3 bank";

// ===== Kutilgan raqamlar (tiyin) =====
const PRICE = 3_333_333n; // 33 333,33
const COST = 2_000_020n; // 20 000,20
const RECEIVED = 10;
const QA = 3;
const QB = 2;
const OA = PRICE * BigInt(QA); // 99 999,99
const OB = PRICE * BigInt(QB); // 66 666,66
const COLLECTED = OA + OB; // 166 666,65 — haydovchi mijozlardan olgan naqd
const HANDED = 15_000_015n; // 150 000,15 — kassir haqiqatda sanagan
const UNPAID = 1_000_000n; // 10 000,00 — B mijozi toʻlamagan (qarzda qoladi)
const DRIVER_SHORT = COLLECTED - HANDED - UNPAID; // 6 666,50 — haydovchi kamomadi
const MT = 750_050n; // 7 500,50 — kassada mijoz toʻlovi
const KO_OUT = 1_234_567n; // 12 345,67 — kassa chiqimi
const BIG_OUT = 250_000_000n; // 2 500 000,00 — tasdiqqa (rad etiladi)
const IO = 5_000_000n; // 50 000,00 — bankka inkassatsiya
const EXPECTED = HANDED + MT - KO_OUT - IO; // 95 154,98 — tizim qoldigʻi
const SHORT = 125_050n; // 1 250,50 — kassadagi kamomad
const COUNTED = EXPECTED - SHORT; // 93 904,48
const INCOME = OA + (OB - UNPAID) + MT; // 164 167,15 (MT-lar)
const EXPENSE = DRIVER_SHORT + KO_OUT + IO + SHORT; // 70 262,67
const DEBT = OA + OB - OA - (OB - UNPAID) - MT; // 2 499,50

const PNG = Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==", "base64");

/** «61728.35» → 6172835n (float ishlatilmaydi). */
function cents(s: string | null | undefined): bigint {
  const t = (s ?? "0").trim();
  const neg = t.startsWith("-");
  const [i, f = ""] = (neg ? t.slice(1) : t).split(".");
  const v = BigInt(i || "0") * 100n + BigInt((f + "00").slice(0, 2));
  return neg ? -v : v;
}

/** 6172835n → «61 728,35» (U+00A0). */
function money(c: bigint): string {
  const neg = c < 0n;
  const a = neg ? -c : c;
  const int = (a / 100n).toString().replace(/\B(?=(\d{3})+(?!\d))/g, "\u00a0");
  return `${neg ? "-" : ""}${int},${(a % 100n).toString().padStart(2, "0")}`;
}

/** 6172835n → «61728.35» (API). */
function plain(c: bigint): string {
  return `${c / 100n}.${(c % 100n).toString().padStart(2, "0")}`;
}

function today(): string {
  return new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Tashkent" }).format(new Date());
}

function dmy(iso: string): string {
  const [y, m, d] = iso.split("-");
  return `${d}.${m}.${y}`;
}

function field(page: Page | Locator, label: string) {
  const escaped = label.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  return page.getByLabel(new RegExp(`^${escaped}\\s*\\*?$`));
}

async function login(page: Page, user: string, password: string) {
  await page.context().clearCookies();
  await page.goto("/login");
  await field(page, "Login").fill(user);
  await field(page, "Parol").fill(password);
  await page.getByRole("button", { name: "Kirish", exact: true }).click();
}

async function loginHome(page: Page, user: string, password: string) {
  await login(page, user, password);
  await expect(page).toHaveURL(/\/$/);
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

/** Rol nomidan API sessiyasi (brauzersiz, CSRF bilan). Xato boʻlsa — holat va javob matni bilan yiqiladi. */
async function as(login: string, password: string) {
  const ctx: APIRequestContext = await request.newContext({ baseURL: BASE });
  const xsrf = async () => decodeURIComponent((await ctx.storageState()).cookies.find((c) => c.name === "XSRF-TOKEN")?.value ?? "");
  await ctx.get("/api/auth/csrf");
  const r = await ctx.post("/api/auth/login", { headers: { "X-XSRF-TOKEN": await xsrf() }, data: { login, password } });
  expect(r.ok(), `${login} kirishi: ${r.status()} ${await r.text()}`).toBeTruthy();
  await ctx.get("/api/auth/csrf");
  async function get<T>(url: string): Promise<T> {
    const g = await ctx.get(url);
    expect(g.status(), `${login} GET ${url}: ${await g.text()}`).toBe(200);
    return (await g.json()) as T;
  }
  /** Javob holati va matni (tekshiruvni chaqiruvchi qiladi). */
  async function raw(url: string, data: unknown = {}, method: "post" | "put" = "post") {
    const p = await ctx[method](url, { headers: { "X-XSRF-TOKEN": await xsrf() }, data });
    return { status: p.status(), body: await p.text() };
  }
  async function post<T>(url: string, data: unknown = {}): Promise<T> {
    const p = await raw(url, data);
    expect([200, 201, 204], `${login} POST ${url}: ${p.status} ${p.body}`).toContain(p.status);
    return (p.body ? JSON.parse(p.body) : null) as T;
  }
  async function put<T>(url: string, data: unknown = {}): Promise<T> {
    const p = await raw(url, data, "put");
    expect([200, 201, 204], `${login} PUT ${url}: ${p.status} ${p.body}`).toContain(p.status);
    return (p.body ? JSON.parse(p.body) : null) as T;
  }
  async function upload(url: string, file: { name: string; mimeType: string; buffer: Buffer }) {
    const p = await ctx.post(url, { headers: { "X-XSRF-TOKEN": await xsrf() }, multipart: { file } });
    expect([200, 201], `${login} POST ${url}: ${p.status()} ${await p.text()}`).toContain(p.status());
  }
  return { get, post, put, raw, upload, dispose: () => ctx.dispose() };
}

type Api = Awaited<ReturnType<typeof as>>;
const ceo = () => as(CEO_LOGIN, CEO_PASSWORD);
const cashier = () => as(CASHIER.login, PASSWORD);

function expect4xx(r: { status: number; body: string }, what: string) {
  expect(r.status, `${what}: ${r.body}`).toBeGreaterThanOrEqual(400);
  expect(r.status, `${what}: ${r.body}`).toBeLessThan(500);
}

async function ids(a: Api) {
  const branches = await a.get<{ id: number; name: string }[]>("/api/branches");
  const branch = branches.find((b) => /Toshkent/.test(b.name))?.id;
  expect(branch, "first-run «Toshkent» filialini yaratadi").toBeTruthy();
  const products = await a.get<{ items: { id: number; name: string }[] }>(`/api/products?q=${encodeURIComponent("Ssenariy-3")}`);
  const product = products.items.find((p) => p.name === PRODUCT)?.id;
  expect(product, "mahsulot yaratilgan").toBeTruthy();
  const cps = await a.get<{ items: { id: number; name: string }[] }>(
    `/api/counterparties?role=CUSTOMER&q=${encodeURIComponent("Ssenariy-3")}`,
  );
  const customer = cps.items.find((c) => c.name === CUSTOMER)?.id;
  expect(customer, "mijoz yaratilgan").toBeTruthy();
  const accounts = await a.get<{ id: number; name: string; balance: string }[]>(`/api/money-accounts?branchId=${branch}`);
  const kassa = accounts.find((x) => x.name === KASSA)?.id;
  const bank = accounts.find((x) => x.name === BANK)?.id;
  expect(kassa && bank, "kassa va bank hisobi yaratilgan").toBeTruthy();
  const whs = await a.get<{ id: number; name: string }[]>(`/api/warehouses?branchId=${branch}`);
  const warehouse = whs.find((w) => /Markaziy ombor/.test(w.name))?.id;
  expect(warehouse, "«Markaziy ombor»").toBeTruthy();
  return { branch: branch!, product: product!, customer: customer!, kassa: kassa!, bank: bank!, warehouse: warehouse! };
}

type Order = { id: number; number: string; status: string; total: string; lines: { id: number }[] };
type OpenDocs = { debt: string; advance: string; docs: { docType: string; docId: number; docNumber: string; open: string }[] };
type Payment = { id: number; number: string; amount: string; status: string };
type CashOp = { id: number; number: string; direction: "IN" | "OUT"; amount: string; source: string; status: string; accountId: number };
type Close = {
  id: number;
  accountId: number;
  closeDate: string;
  expected: string;
  counted: string;
  diff: string;
  status: "PENDING" | "CLOSED" | "REJECTED";
  note: string | null;
  correctionNumber: string | null;
  rejectReason: string | null;
};
type Preview = {
  expected: string;
  income: string;
  expense: string;
  pendingOps: number;
  pendingCloseId: number | null;
  lastClosed: string | null;
};
type Statement = {
  opening: string;
  income: string;
  expense: string;
  closing: string;
  closedThrough: string | null;
  moves: { amount: string; docType: string; docNumber: string }[];
};
type Shortage = {
  balances: { employeeId: number; employee: string; balance: string; total: string }[];
  entries: { employee: string; kind: string; amount: string; trip: string | null; cashOp: string | null }[];
};

/** Buyurtma → navbat → vaqt → yigʻish → markirovka (markirovkasiz qator tasdigʻi) → hisobdan oʻtkazish (reysga tayyor). */
async function readyOrder(qty: number): Promise<Order> {
  const c = await ceo();
  const { branch, customer, product, warehouse } = await ids(c);
  const op = await as("operator.1", OPERATOR_PASSWORD);
  const draft = await op.post<Order>("/api/orders", {
    warehouseId: warehouse,
    customerId: customer,
    deliveryType: "DELIVERY",
    paymentType: "CASH",
    lines: [{ productId: product, qty }],
  });
  expect(cents(draft.total), "buyurtma summasi = narx × miqdor").toBe(PRICE * BigInt(qty));
  let o = await op.post<Order>(`/api/orders/${draft.id}/submit`);
  if (o.status === "PENDING_APPROVAL") o = await c.post<Order>(`/api/orders/${draft.id}/approve`, {});
  expect(o.status).toBe("QUEUED");
  await op.dispose();

  const keeper = await as("keeper.1", PASSWORD);
  await keeper.post(`/api/orders/${o.id}/time`, { pickMinutes: 15, markMinutes: 10 });
  const pickers = await keeper.get<{ id: number; name: string }[]>(`/api/orders/pickers?branchId=${branch}`);
  const picker = pickers.find((p) => /Yigʻuvchiyev/.test(p.name));
  expect(picker, "picker.1 yigʻuvchilar roʻyxatida").toBeTruthy();
  await keeper.post(`/api/orders/${o.id}/assign-picker`, { pickerId: picker!.id, reason: "Ssenariy-3 sinovi" });
  const pk = await as("picker.1", PASSWORD);
  const picking = await pk.post<Order>(`/api/orders/${o.id}/pick/start`);
  await pk.post(`/api/orders/${o.id}/pick/finish`, { lines: picking.lines.map((l) => ({ lineId: l.id })) });
  await pk.dispose();
  const after = await keeper.get<Order>(`/api/orders/${o.id}`);
  if (after.status === "MARKING") {
    const mk = await as("marker.1", PASSWORD);
    const work = await mk.post<{ unmarkedLines: { lineId: number }[] }>(`/api/marking/orders/${o.id}/start`);
    await mk.post(`/api/marking/orders/${o.id}/confirm`, { lineIds: work.unmarkedLines.map((l) => l.lineId) });
    await mk.post(`/api/marking/orders/${o.id}/finish`, { verified: false });
    await mk.dispose();
  }
  await keeper.post(`/api/orders/${o.id}/check`, { checkedLines: o.lines.map((l) => l.id), places: 1 });
  await keeper.dispose();
  await c.dispose();
  return o;
}

async function closes(a: Api) {
  const { branch, kassa } = await ids(a);
  return a.get<Close[]>(`/api/cash-close?branchId=${branch}&accountId=${kassa}`);
}

async function livePayments(a: Api) {
  const { branch, customer } = await ids(a);
  return (await a.get<Payment[]>(`/api/payments/customer?branchId=${branch}&customerId=${customer}`)).filter((p) => p.status === "POSTED");
}

/**
 * MT qoralamasi yopilgan (yopilmoqda) kunga yaratilishi mumkin — pul harakati «Oʻtkazish» da. Shuning uchun: qoralama → oʻtkazish
 * rad etilishi kerak → qoralama CEO tomonidan bekor qilinadi (keyingi solishtirishga taʼsir qilmasin).
 */
async function tryPostMt(a: Api, c: Api, amount: string) {
  const { branch, customer, kassa } = await ids(c);
  const d = await a.raw("/api/payments/customer", { branchId: branch, customerId: customer, accountId: kassa, amount });
  if (d.status !== 201) return d;
  const id = (JSON.parse(d.body) as Payment).id;
  const r = await a.raw(`/api/payments/customer/${id}/post`, {});
  await cancelDrafts(c);
  return r;
}

async function cancelDrafts(c: Api) {
  const { branch, customer } = await ids(c);
  const all = await c.get<Payment[]>(`/api/payments/customer?branchId=${branch}&customerId=${customer}`);
  for (const p of all.filter((x) => x.status === "DRAFT")) {
    await c.post(`/api/payments/customer/${p.id}/cancel`, { reason: "Ssenariy-3: yopilgan kun" });
  }
}

async function kassaOps(a: Api) {
  const { branch, kassa } = await ids(a);
  return a.get<CashOp[]>(`/api/cash-ops?branchId=${branch}&accountId=${kassa}`);
}

async function expenseItem(a: Api, direction: "OUT" | "IN"): Promise<number> {
  const items = await a.get<{ id: number; direction: string; name: string; system: boolean; active: boolean }[]>("/api/expense-items");
  const want = direction === "OUT" ? "EXPENSE" : "INCOME";
  const it = items.find((i) => i.active && !i.system && i.direction === want) ?? items.find((i) => i.active && i.direction === want);
  expect(it, `faol ${want} moddasi`).toBeTruthy();
  return it!.id;
}

// Reys maʼlumoti testlar orasida (serial)
let TRIP = 0;
let STOP_A = 0;
let STOP_B = 0;

// =====================================================================================================================

test("Tayyorlov (CEO): mahsulot, narx «33 333,33», mijoz, kirim 10 dona; API — kassa, bank hisobi, kassir", async ({ page }) => {
  await loginHome(page, CEO_LOGIN, CEO_PASSWORD);

  await page.goto("/products");
  await page.getByRole("button", { name: "Mahsulot qoʻshish" }).first().click();
  await field(page, "Mahsulot nomi").fill(PRODUCT);
  await field(page, "Shartnomadagi nomi").fill("Цитрамон таблетки");
  await field(page, "Klassifikator nomi").fill("Sitramon");
  await choose(page, "Ishlab chiqaruvchi", /Nobel E2E/);
  await choose(page, "Kategoriya", /Analgetiklar E2E/);
  await field(page, "IKPU kodi").fill("03004001001000011");
  await field(page, "Farm ID").fill("FRM-SSN-0003");
  await field(page, "Shtrix-kodlar").fill(BARCODE);
  await field(page, "Shtrix-kodlar").press("Enter");
  await page.getByRole("button", { name: "Saqlash", exact: true }).click();
  await expect(page.getByText("Mahsulot saqlandi")).toBeVisible();

  await page.goto("/prices");
  await page.getByRole("button", { name: "Narx oʻrnatish" }).click();
  await page.getByRole("searchbox", { name: "Qidiruv" }).fill("Ssenariy-3");
  await page.getByRole("textbox", { name: /Yangi narx \(QQS bilan\) — Ssenariy-3 Sitramon/ }).fill("33 333,33");
  await page.getByRole("button", { name: "Saqlash" }).first().click();
  await page.getByRole("dialog", { name: "Narxlarni saqlash" }).getByRole("button", { name: "Saqlash" }).click();
  await expect(page.getByText(/Saqlandi: NO-[A-Z]{3}-\d{6} — 1 ta narx/)).toBeVisible();

  await page.goto("/customers");
  await page.getByRole("button", { name: "Mijoz qoʻshish" }).first().click();
  await field(page, "STIR").fill("307773003");
  await field(page, "Qisqa nomi").fill(CUSTOMER);
  await choose(page, "Turi", /Dorixona/);
  await field(page, "Litsenziya raqami").fill("FA-SSN-3");
  await field(page, "Amal qilish muddati").fill("31.12.2030");
  const fil = page.getByRole("combobox", { name: "Filial", exact: true });
  if ((await fil.count()) && (await fil.isEnabled())) {
    await fil.click();
    await page.getByRole("option", { name: /Toshkent/ }).click();
  }
  await page.getByRole("combobox", { name: "Savdo zonasi", exact: true }).click();
  await page.getByRole("option", { name: new RegExp(OP_ZONE) }).click();
  await page.getByRole("button", { name: "Kartani saqlash" }).click();
  await expect(page.getByText("Kontragent qoʻshildi")).toBeVisible();
  await page.keyboard.press("Escape");

  await page.goto("/receipts");
  await page.getByRole("button", { name: "Yangi kirim" }).first().click();
  await choose(page, "Ombor", /Markaziy ombor/);
  await searchPick(page, "Yetkazib beruvchi", "Pharm", /Pharm Supply E2E/);
  await field(page, "Yetkazib beruvchi nakladnoyi raqami").fill("SSN-NAK-3");
  await searchPick(page, "Mahsulot", "Ssenariy-3", /Ssenariy-3 Sitramon/);
  await choose(page, "Zona", /Asosiy saqlash/);
  await field(page, "Partiya").fill(BATCH);
  await field(page, "Yaroqlilik").fill("31.12.2029");
  await field(page, "Soni").fill(String(RECEIVED));
  await field(page, "Faktura narxi (1 dona)").fill("20 000,20");
  await page.getByRole("button", { name: "Qator qoʻshish" }).click();
  await page.getByRole("button", { name: "Qoralamani saqlash" }).click();
  await expect(page.getByText("Qoralama saqlandi")).toBeVisible();
  await page.getByRole("button", { name: "Qabul qilish" }).click();
  const accept = page.getByRole("dialog", { name: "Tovarni qabul qilish" });
  await accept.getByLabel(/^Yaroqli\s*\*?$/).fill(String(RECEIVED));
  await accept.getByRole("button", { name: "Qabulni tasdiqlash" }).click();
  await expect(page.getByText("Tovar Qabul zonasida — sotuvga yopiq")).toBeVisible();
  await page.getByRole("button", { name: "Oʻtkazish", exact: true }).first().click();
  const postDialog = page.getByRole("dialog", { name: "Kirimni oʻtkazish" });
  if (await postDialog.isVisible().catch(() => false)) await postDialog.getByRole("button", { name: "Oʻtkazish" }).click();
  await expect(page.getByText("Kirim oʻtkazildi").first()).toBeVisible();

  const a = await ceo();
  const branches = await a.get<{ id: number; name: string }[]>("/api/branches");
  const branch = branches.find((b) => /Toshkent/.test(b.name))!.id;
  const kassa = await a.post<{ id: number }>("/api/money-accounts", { branchId: branch, kind: "CASH", name: KASSA });
  await a.post("/api/money-accounts", {
    branchId: branch,
    kind: "BANK",
    name: BANK,
    bankName: "E2E bank",
    accountNo: "20208000900000000003",
  });
  const emp = await a.post<{ id: number }>("/api/employees", {
    branchId: branch,
    firstName: CASHIER.first,
    lastName: CASHIER.last,
    fullName: `${CASHIER.first} ${CASHIER.last}`,
    login: CASHIER.login,
    phone: "918770003",
    roleCode: "CASHIER",
    temporaryPassword: TEMP_PASSWORD,
    cashAccountIds: [kassa.id],
  });
  await a.put(`/api/money-accounts/${kassa.id}/cashier`, { cashierId: emp.id });
  await a.dispose();

  // Kassirning birinchi kirishi: vaqtinchalik parol → doimiy
  await login(page, CASHIER.login, TEMP_PASSWORD);
  await expect(page).toHaveURL(/\/password/);
  await field(page, "Yangi parol").fill(PASSWORD);
  await field(page, "Yangi parolni takrorlang").fill(PASSWORD);
  await page.getByRole("button", { name: "Parolni saqlash" }).click();
  await page.getByRole("button", { name: "Davom etish" }).click();
  await expect(page).toHaveURL(/\/$/);
});

test("Reys: buyurtma-A (99 999,99) va buyurtma-B (66 666,66) naqd yetkaziladi — haydovchida 166 666,65", async () => {
  const oa = await readyOrder(QA);
  const ob = await readyOrder(QB);
  const c = await ceo();
  const { branch } = await ids(c);
  const opts = await c.get<{ vehicles: { id: number; plateNumber: string }[]; drivers: { id: number; fullName: string }[] }>(
    `/api/trips/options?branchId=${branch}`,
  );
  const vehicle = opts.vehicles.find((v) => v.plateNumber === PLATE);
  const driver = opts.drivers.find((d) => /Sobir/.test(d.fullName) && /Ssenariyev/.test(d.fullName));
  expect(vehicle && driver, "1-ssenariy haydovchisi va mashinasi boʻsh").toBeTruthy();
  const trip = await c.post<{ id: number; stops: { id: number; orderId: number }[] }>("/api/trips", {
    vehicleId: vehicle!.id,
    driverId: driver!.id,
    tripDate: today(),
    orderIds: [oa.id, ob.id],
  });
  TRIP = trip.id;
  STOP_A = trip.stops.find((s) => s.orderId === oa.id)!.id;
  STOP_B = trip.stops.find((s) => s.orderId === ob.id)!.id;

  const dr = await as(DRIVER, PASSWORD);
  await dr.post(`/api/trips/${TRIP}/load-all`);
  await dr.post(`/api/trips/${TRIP}/start`);
  for (const [stop, cash] of [
    [STOP_A, OA],
    [STOP_B, OB],
  ] as const) {
    await dr.upload(`/api/trips/${TRIP}/stops/${stop}/photos`, { name: "yetkazildi.png", mimeType: "image/png", buffer: PNG });
    await dr.post(`/api/trips/${TRIP}/stops/${stop}/deliver`, { cash: plain(cash) });
  }
  await dr.post(`/api/trips/${TRIP}/finish`);
  await dr.dispose();

  const cs = await cashier();
  const waiting = (await cs.get<{ tripId: number; amount: string }[]>(`/api/trips/cash?branchId=${branch}`)).filter(
    (x) => x.tripId === TRIP,
  );
  expect(
    waiting.reduce((s, x) => s + cents(x.amount), 0n),
    "haydovchidagi naqd = A + B",
  ).toBe(COLLECTED);
  await cs.dispose();
  for (const o of [oa, ob]) expect((await c.get<Order>(`/api/orders/${o.id}`)).status).toBe("DELIVERED");
  await c.dispose();
});

test("Kassir haydovchidan KAM qabul qiladi: sabab va izohsiz rad etiladi; «150 000,15» = mijoz toʻlamagan 10 000 + haydovchi kamomadi 6 666,50; ikki parallel qabul — bittasi", async () => {
  const cs = await cashier();
  const c = await ceo();
  const { kassa } = await ids(c);
  const url = `/api/trips/${TRIP}/cash/accept`;
  // Ataylab: farq bor, izoh yoʻq
  expect4xx(await cs.raw(url, { accountId: kassa, received: "150 000,15" }), "izohsiz kam qabul");
  // Ataylab: izoh bor, sabab (taqsimot) yoʻq
  expect4xx(await cs.raw(url, { accountId: kassa, received: "150 000,15", note: "kam keldi" }), "sababsiz kam qabul");
  // Ataylab: taqsimot farqqa teng emas (1 tiyin kam)
  expect4xx(
    await cs.raw(url, {
      accountId: kassa,
      received: "150 000,15",
      note: "kam keldi",
      unpaid: [{ stopId: STOP_B, amount: "10 000" }],
      shortage: "6 666,49",
    }),
    "taqsimot ≠ farq",
  );
  // Ataylab: mijoz toʻlamagan > bekat naqdi
  expect4xx(
    await cs.raw(url, {
      accountId: kassa,
      received: "0",
      note: "kam keldi",
      unpaid: [
        { stopId: STOP_A, amount: "99999.99" },
        { stopId: STOP_B, amount: "66666.67" },
      ],
    }),
    "toʻlamagan > naqd",
  );
  expect(await livePayments(c), "xato urinishlarda MT yozilmagan").toHaveLength(0);

  // Haqiqiy qabul — boʻsh joy, vergul, U+00A0 va nuqta aralash; ikki parallel soʻrov
  const body = {
    accountId: kassa,
    received: "150\u00a0000,15",
    note: "Haydovchi kam topshirdi; B mijozi 10 000 toʻlamagan",
    unpaid: [{ stopId: STOP_B, amount: " 10 000,00 " }],
    shortage: "6666.5",
  };
  const [r1, r2] = await Promise.all([cs.raw(url, body), cs.raw(url, body)]);
  const ok = [r1, r2].filter((r) => r.status === 200);
  expect(ok, `bittasi oʻtadi: ${r1.status} ${r1.body} | ${r2.status} ${r2.body}`).toHaveLength(1);
  const bad = [r1, r2].find((r) => r.status !== 200)!;
  expect4xx(bad, "ikkinchi parallel qabul");
  const res = JSON.parse(ok[0].body) as {
    expected: string;
    received: string;
    diff: string;
    unpaid: string;
    shortage: string;
    payments: string[];
  };
  expect(cents(res.expected), "kutilgan = yigʻilgan naqd").toBe(COLLECTED);
  expect(cents(res.received)).toBe(HANDED);
  expect(cents(res.diff), "farq = haqiqiy − kutilgan").toBe(HANDED - COLLECTED);
  expect(cents(res.unpaid)).toBe(UNPAID);
  expect(cents(res.shortage)).toBe(DRIVER_SHORT);
  expect(res.payments, "ikki bekat — ikki MT").toHaveLength(2);
  await cs.dispose();

  const pays = await livePayments(c);
  expect(pays.map((p) => cents(p.amount)).sort(), "MT: A toʻliq, B − toʻlamagan").toEqual([OA, OB - UNPAID].sort());
  const od = await c.get<OpenDocs>(
    `/api/payments/customer/open-docs?branchId=${(await ids(c)).branch}&customerId=${(await ids(c)).customer}`,
  );
  expect(cents(od.debt), "mijoz qarzida toʻlamagan qism").toBe(UNPAID);
  await c.dispose();
});

test("Kamomad masʼulga tushadi: haydovchi kamomadi qoldigʻi 6 666,50 va KO «Haydovchi kamomadi»", async () => {
  const c = await ceo();
  const { branch } = await ids(c);
  const sh = await c.get<Shortage>(`/api/shortages?branchId=${branch}`);
  const bal = sh.balances.find((b) => /Sobir/.test(b.employee) && /Ssenariyev/.test(b.employee));
  expect(bal, "haydovchi kamomadlar roʻyxatida").toBeTruthy();
  expect(cents(bal!.balance), "haydovchi qoldigʻi = kamomad (boshqa spec’lar driver.s1 ga kamomad yozmaydi)").toBe(DRIVER_SHORT);
  const entries = sh.entries.filter((e) => /Sobir/.test(e.employee) && /Ssenariyev/.test(e.employee) && e.kind === "SHORTAGE");
  expect(entries, "bitta kamomad yozuvi (ikki parallel qabulda ham)").toHaveLength(1);
  expect(cents(entries[0].amount)).toBe(DRIVER_SHORT);
  expect(entries[0].cashOp, "kamomad KO bilan").toMatch(/^KO-/);
  const ops = await kassaOps(c);
  const ko = ops.filter((o) => o.source === "SHORTAGE" && o.status === "POSTED");
  expect(ko, "bitta kamomad KO").toHaveLength(1);
  expect(ko[0].direction).toBe("OUT");
  expect(cents(ko[0].amount)).toBe(DRIVER_SHORT);
  expect(ko[0].number).toBe(entries[0].cashOp);
  // Kassir xodim kamomadi emas — kassa kamomadi kun yopishda tuzatuvchi KO bilan (SPEC 5.5, Q12-3)
  expect(sh.balances.filter((b) => /Shahlo/.test(b.employee))).toHaveLength(0);
  await c.dispose();
});

test("Kassir: mijozdan toʻlov MT «7500,5» (UI, «Tasdiqlash» ikki marta) — qarz 2 499,50", async ({ page }) => {
  await loginHome(page, CASHIER.login, PASSWORD);
  await page.goto("/payments/mt/new");
  await searchPick(page, "Mijoz", "Ssenariy-3", new RegExp(CUSTOMER));
  await choose(page, "Kassa", new RegExp(KASSA));
  const sum = field(page, "Summa");
  await sum.fill("7500,5");
  await sum.press("Tab");
  await expect(sum).toHaveValue(money(MT));
  await page.getByRole("button", { name: "Tasdiqlash", exact: true }).first().click();
  const dlg = page.getByRole("dialog", { name: "Toʻlovni tasdiqlaysizmi?" });
  await expect(dlg.getByText(`${money(UNPAID)} → ${money(DEBT)}`)).toBeVisible();
  await dlg.getByRole("button", { name: "Tasdiqlash", exact: true }).dblclick();
  await expect(page).toHaveURL(/\/payments\/mt\/\d+$/);
  await expect(page.getByText(/Tasdiqlangan toʻlov tahrirlanmaydi/)).toBeVisible();

  const c = await ceo();
  expect(await livePayments(c), "ikki marta bosishda ham bitta yangi MT").toHaveLength(3);
  await c.dispose();
});

test("Kassa chiqimi KO 12 345,67; katta chiqim 2 500 000 — tasdiqqa, kun yopishni toʻsadi, rad etiladi; bankka IO 50 000", async () => {
  const cs = await cashier();
  const c = await ceo();
  const { branch, kassa, bank } = await ids(c);
  const out = await expenseItem(c, "OUT");
  // Ataylab: 0 va manfiy chiqim
  for (const amount of ["0", "0,00", "-5"]) {
    expect4xx(
      await cs.raw("/api/cash-ops", { branchId: branch, accountId: kassa, direction: "OUT", itemId: out, amount }),
      `KO «${amount}»`,
    );
  }
  await cs.post("/api/cash-ops", {
    branchId: branch,
    accountId: kassa,
    direction: "OUT",
    itemId: out,
    amount: "12 345,67",
    note: "Ssenariy-3",
  });
  await cs.post("/api/cash-ops", {
    branchId: branch,
    accountId: kassa,
    direction: "OUT",
    itemId: out,
    amount: "2 500 000,00",
    note: "Ssenariy-3 katta",
  });
  const pending = (await kassaOps(c)).filter((o) => o.status === "PENDING");
  expect(pending, "katta chiqim tasdiqda").toHaveLength(1);
  expect(cents(pending[0].amount)).toBe(BIG_OUT);

  // Tasdiq kutayotgan chiqim bor — kunni yopib boʻlmaydi
  const pv = await cs.get<Preview>(`/api/cash-close/preview?accountId=${kassa}`);
  expect(pv.pendingOps).toBe(1);
  const blocked = await cs.raw("/api/cash-close", { accountId: kassa, denominations: [], coins: "1", note: "sinov" });
  expect(blocked.status, blocked.body).toBe(409);
  expect(blocked.body).toMatch(/Tasdiqlashni kutayotgan chiqim bor/);
  expect(
    (await closes(c)).filter((x) => x.closeDate === today()),
    "yopish yozuvi yoʻq",
  ).toHaveLength(0);

  // CEO rad etadi — kassaga taʼsir yoʻq
  await c.post(`/api/cash-ops/${pending[0].id}/reject`, { reason: "Ssenariy-3: rad" });

  // Inkassatsiya: kassa → bank
  expect4xx(await cs.raw("/api/money-transfers", { branchId: branch, fromAccountId: kassa, toAccountId: bank, amount: "0" }), "IO 0");
  await cs.post("/api/money-transfers", {
    branchId: branch,
    fromAccountId: kassa,
    toAccountId: bank,
    amount: "50 000",
    note: "Inkassatsiya",
  });

  const pv2 = await cs.get<Preview>(`/api/cash-close/preview?accountId=${kassa}`);
  expect(pv2.pendingOps).toBe(0);
  expect(cents(pv2.expected), "tizim qoldigʻi = 150 000,15 + 7 500,50 − 12 345,67 − 50 000").toBe(EXPECTED);
  await cs.dispose();
  await c.dispose();
});

test("Ataylab (API): notoʻgʻri sanoqlar rad etiladi — yozuv yaratilmaydi", async () => {
  const cs = await cashier();
  const c = await ceo();
  const { kassa, bank } = await ids(c);
  const u = "/api/cash-close";
  // 0 sanoq izohsiz (farq > chegara)
  const noNote = await cs.raw(u, { accountId: kassa, denominations: [] });
  expect(noNote.status, noNote.body).toBe(400);
  expect(noNote.body).toMatch(/izohda yozing/);
  // Notoʻgʻri kupyura, takrorlangan kupyura, manfiy soni
  expect4xx(await cs.raw(u, { accountId: kassa, denominations: [{ nominal: 300, count: 1 }], note: "x" }), "kupyura 300");
  expect4xx(
    await cs.raw(u, {
      accountId: kassa,
      denominations: [
        { nominal: 1000, count: 1 },
        { nominal: 1000, count: 2 },
      ],
      note: "x",
    }),
    "takrorlangan kupyura",
  );
  expect4xx(await cs.raw(u, { accountId: kassa, denominations: [{ nominal: 1000, count: -1 }], note: "x" }), "manfiy soni");
  // Mayda pul: manfiy, harf, ikki vergul
  for (const coins of ["-1", "abc", "12,5,0"]) {
    expect4xx(await cs.raw(u, { accountId: kassa, denominations: [], coins, note: "x" }), `coins «${coins}»`);
  }
  // Bank hisobida kun yopilmaydi; ertangi kun yopilmaydi
  expect4xx(await cs.raw(u, { accountId: bank, denominations: [], note: "x" }), "bank");
  const tomorrow = new Date(`${today()}T12:00:00Z`);
  tomorrow.setUTCDate(tomorrow.getUTCDate() + 1);
  expect4xx(
    await cs.raw(u, { accountId: kassa, closeDate: tomorrow.toISOString().slice(0, 10), denominations: [], note: "x" }),
    "ertangi kun",
  );
  expect(await closes(c), "hech qanday yopish yozuvi yaratilmagan").toHaveLength(0);
  await cs.dispose();
  await c.dispose();
});

test("Ataylab (API): juda katta sanoq (NUMERIC(18,2) dan katta) — 400 va tushunarli xato, yozuv yaratilmaydi", async () => {
  const cs = await cashier();
  const c = await ceo();
  const { kassa } = await ids(c);
  const r = await cs.raw("/api/cash-close", {
    accountId: kassa,
    denominations: [],
    coins: "99999999999999999999.99",
    note: "juda katta",
  });
  const left = await closes(c);
  // Yozuv qolsa — keyingi testlar uchun rad etib qoʻyiladi (ataylab xato natijasi saqlanadi)
  for (const x of left.filter((x) => x.status === "PENDING")) await c.post(`/api/cash-close/${x.id}/reject`, { reason: "juda katta" });
  expect(left, "yozuv yaratilmagan").toHaveLength(0);
  expect(r.status, r.body).toBe(400);
  expect(r.body).toMatch(/Mayda pul summasi notoʻgʻri/);
  await cs.dispose();
  await c.dispose();
});

test("0 sanoq izoh bilan: ikki parallel yuborish — bitta «Yopilmoqda»; yopilmoqda kunga MT/KO yozilmaydi; rad etish sababsiz — yoʻq, sabab bilan — rad", async () => {
  const cs = await cashier();
  const c = await ceo();
  const { branch, kassa } = await ids(c);
  const body = { accountId: kassa, denominations: [], note: "Ssenariy-3: sanoq 0" };
  const [r1, r2] = await Promise.all([cs.raw("/api/cash-close", body), cs.raw("/api/cash-close", body)]);
  const ok = [r1, r2].filter((r) => r.status === 201);
  expect(ok, `bittasi oʻtadi: ${r1.status} ${r1.body} | ${r2.status} ${r2.body}`).toHaveLength(1);
  expect4xx(
    [r1, r2].find((r) => r.status !== 201)!,
    "ikkinchi parallel yopish",
  );
  const rec = JSON.parse(ok[0].body) as Close;
  expect(rec.status).toBe("PENDING");
  expect(cents(rec.expected)).toBe(EXPECTED);
  expect(cents(rec.counted)).toBe(0n);
  expect(cents(rec.diff), "farq = 0 − kutilgan").toBe(-EXPECTED);

  // Ikkinchi marta yopish — yopilmoqda
  const again = await cs.raw("/api/cash-close", body);
  expect(again.status, again.body).toBe(409);
  expect(again.body).toMatch(/allaqachon yopilmoqda/);

  // Yopilmoqda kunga pul harakati yozilmaydi
  const before = (await livePayments(c)).length;
  const mt = await tryPostMt(c, c, "1.00");
  expect4xx(mt, "MT yopilmoqda kunga");
  expect(mt.body).toMatch(/yopil/);
  expect((await livePayments(c)).length).toBe(before);
  const out = await expenseItem(c, "OUT");
  const opsBefore = (await kassaOps(c)).length;
  expect4xx(
    await cs.raw("/api/cash-ops", { branchId: branch, accountId: kassa, direction: "OUT", itemId: out, amount: "1" }),
    "KO yopilmoqda kunga",
  );
  expect((await kassaOps(c)).length).toBe(opsBefore);

  // Kassir oʻzi tasdiqlay olmaydi
  expect((await cs.raw(`/api/cash-close/${rec.id}/approve`)).status).toBe(403);
  // Rad etish: sababsiz — yoʻq
  expect4xx(await c.raw(`/api/cash-close/${rec.id}/reject`, { reason: "  " }), "sababsiz rad");
  const rj = await c.post<Close>(`/api/cash-close/${rec.id}/reject`, { reason: "Qayta sanang" });
  expect(rj.status).toBe("REJECTED");
  expect4xx(await c.raw(`/api/cash-close/${rec.id}/approve`), "rad etilganni tasdiqlash");
  const pv = await cs.get<Preview>(`/api/cash-close/preview?accountId=${kassa}`);
  expect(pv.pendingCloseId).toBeNull();
  expect(cents(pv.expected), "rad etishdan keyin kassa oʻzgarmagan").toBe(EXPECTED);
  expect(
    (await kassaOps(c)).filter((o) => o.source === "CLOSE"),
    "rad etilganda tuzatuvchi KO yoʻq",
  ).toHaveLength(0);
  await cs.dispose();
  await c.dispose();
});

test("Kassir UI: «Jami summa» — vergul/nuqta/boʻsh joy; 1 250,50 kam; izohsiz yuborilmaydi; izoh bilan «Kunni yopish» ikki marta → bitta", async ({
  page,
}) => {
  const c = await ceo();
  const { kassa } = await ids(c);
  await loginHome(page, CASHIER.login, PASSWORD);
  await page.goto(`/cash/close?acct=${kassa}`);
  await expect(page.getByRole("heading", { name: "Kassa kunini yopish" })).toBeVisible();
  await expect(page.getByText(/Oldingi sanoq rad etildi/).first()).toBeVisible();
  await page.getByRole("radio", { name: "Jami summa" }).click();
  const total = field(page, "Sanoq jami");
  const shown = money(COUNTED); // «93 904,48»
  for (const typed of ["93 904,48", "93904.48", "93904,48", "93 904.48", "93\u00a0904,48", "  93904.48  "]) {
    await total.fill(typed);
    await total.press("Tab");
    await expect(total, `«${typed}» → ${shown}`).toHaveValue(shown);
  }
  await expect(page.getByText(new RegExp(`Kamomad: [−-]?${money(SHORT)} soʻm`)).first()).toBeVisible();

  // Izohsiz — yuborilmaydi
  await page.getByRole("button", { name: "Kunni yopish" }).last().click();
  const problems = page.getByRole("dialog", { name: /^Kunni yopib boʻlmaydi: \d+ ta muammo$/ });
  await expect(problems.getByText("Farq bor — izoh majburiy")).toBeVisible();
  await problems.getByRole("button", { name: "Yopish", exact: true }).last().click();
  expect(
    (await closes(c)).filter((x) => x.status === "PENDING"),
    "izohsiz yozuv yaratilmagan",
  ).toHaveLength(0);

  await field(page, "Farq sababi (izoh)").fill("Kassada 1 250,50 kam — kassir tushuntirish yozdi");
  await page.getByRole("button", { name: "Kunni yopish" }).last().click();
  await page.getByRole("dialog").getByRole("button", { name: "Kunni yopish" }).dblclick();
  await expect(page.getByText(/tasdiqqa yuborildi/).first()).toBeVisible();

  const pend = (await closes(c)).filter((x) => x.status === "PENDING");
  expect(pend, "ikki marta bosishda ham bitta yozuv").toHaveLength(1);
  expect(cents(pend[0].expected)).toBe(EXPECTED);
  expect(cents(pend[0].counted)).toBe(COUNTED);
  expect(cents(pend[0].diff), "kamomad = haqiqiy − kutilgan").toBe(-SHORT);
  await c.dispose();
});

test("CEO UI tasdiqlaydi — kamomad tuzatuvchi KO (chiqim 1 250,50); kun «Yopilgan»", async ({ page }) => {
  const c = await ceo();
  const { kassa } = await ids(c);
  await loginHome(page, CEO_LOGIN, CEO_PASSWORD);
  await page.goto(`/cash/close?acct=${kassa}`);
  await page.getByRole("button", { name: "Tasdiqlash", exact: true }).click();
  await expect(page.getByText(/kassa kuni yopildi/).first()).toBeVisible();
  await expect(page.getByText(`${dmy(today())} kassa kuni yopilgan`).first()).toBeVisible();

  const done = (await closes(c)).filter((x) => x.closeDate === today() && x.status === "CLOSED");
  expect(done, "bitta yopilgan kun").toHaveLength(1);
  expect(done[0].correctionNumber, "tuzatuvchi KO").toMatch(/^KO-/);
  const corr = (await kassaOps(c)).filter((o) => o.source === "CLOSE");
  expect(corr).toHaveLength(1);
  expect(corr[0].direction).toBe("OUT");
  expect(cents(corr[0].amount), "tuzatuvchi KO = kutilgan − haqiqiy").toBe(SHORT);
  expect(corr[0].number).toBe(done[0].correctionNumber);
  await c.dispose();
});

test("Yopilgan kun: ikkinchi yopish, MT (kassir va CEO), KO, haydovchi puli — rad etiladi; hujjat yaratilmaydi", async ({ page }) => {
  const cs = await cashier();
  const c = await ceo();
  const { branch, kassa } = await ids(c);
  const again = await cs.raw("/api/cash-close", { accountId: kassa, denominations: [], coins: plain(COUNTED) });
  expect(again.status, again.body).toBe(409);
  expect(again.body).toMatch(/gacha kun yopilgan/);
  const ceoAgain = await c.raw("/api/cash-close", { accountId: kassa, closeDate: today(), denominations: [], coins: plain(COUNTED) });
  expect(ceoAgain.status, ceoAgain.body).toBe(409);
  // Oʻtgan kun ham (yopilgan kundan oldingi) — yopilmaydi
  const y = new Date(`${today()}T12:00:00Z`);
  y.setUTCDate(y.getUTCDate() - 1);
  expect4xx(await cs.raw("/api/cash-close", { accountId: kassa, closeDate: y.toISOString().slice(0, 10), denominations: [] }), "kecha");

  const pays = (await livePayments(c)).length;
  for (const [who, a] of [
    ["kassir", cs],
    ["CEO", c],
  ] as const) {
    const r = await tryPostMt(a, c, "1000.00");
    expect4xx(r, `${who}: MT yopilgan kunga`);
    expect(r.body).toMatch(/yopilgan/);
  }
  expect((await livePayments(c)).length, "MT yaratilmagan").toBe(pays);
  const out = await expenseItem(c, "OUT");
  const inn = await expenseItem(c, "IN");
  const ops = (await kassaOps(c)).length;
  expect4xx(await cs.raw("/api/cash-ops", { branchId: branch, accountId: kassa, direction: "OUT", itemId: out, amount: "1" }), "KO chiqim");
  expect4xx(await c.raw("/api/cash-ops", { branchId: branch, accountId: kassa, direction: "IN", itemId: inn, amount: "1" }), "KO kirim");
  expect((await kassaOps(c)).length, "KO yaratilmagan").toBe(ops);
  // Ataylab: reys pulini qayta qabul qilish
  expect4xx(await cs.raw(`/api/trips/${TRIP}/cash/accept`, { accountId: kassa, received: "1" }), "reys puli qayta");

  // UI: MT sahifasida yopilgan kassaga toʻlov — xato koʻrinadi, hujjat yoʻq
  await loginHome(page, CASHIER.login, PASSWORD);
  await page.goto("/payments/mt/new");
  await searchPick(page, "Mijoz", "Ssenariy-3", new RegExp(CUSTOMER));
  await choose(page, "Kassa", new RegExp(KASSA));
  await field(page, "Summa").fill("1 000");
  await field(page, "Summa").press("Tab");
  await page.getByRole("button", { name: "Tasdiqlash", exact: true }).first().click();
  const dlg = page.getByRole("dialog", { name: "Toʻlovni tasdiqlaysizmi?" });
  const closedText = page.getByText(/yopilgan/).first();
  await expect(dlg.or(closedText).first()).toBeVisible();
  if (await dlg.isVisible()) await dlg.getByRole("button", { name: "Tasdiqlash", exact: true }).click();
  await expect(page.getByText(/yopilgan/).first()).toBeVisible();
  expect((await livePayments(c)).length, "UI: MT oʻtkazilmagan").toBe(pays);
  await cancelDrafts(c);
  await cs.dispose();
  await c.dispose();
});

test("SOLISHTIRISH (API, tiyinigacha): kassa = tushum − chiqim, kamomad = kutilgan − haqiqiy, mijoz qarzi, haydovchi kamomadi, hisobotlar", async ({
  page,
}) => {
  const a = await ceo();
  const { branch, product, customer, kassa, bank } = await ids(a);
  const d = today();

  // 1) Kassa koʻchirmasi
  const st = await a.get<Statement>(`/api/money-accounts/${kassa}/statement?from=${RUN_DAY}&to=${d}`);
  expect(cents(st.opening)).toBe(0n);
  expect(cents(st.income), "tushum = MT-lar").toBe(INCOME);
  expect(cents(st.expense), "chiqim = haydovchi kamomadi KO + KO + IO + kun yopish kamomadi").toBe(EXPENSE);
  expect(
    st.moves.reduce((s, m) => s + cents(m.amount), 0n),
    "harakatlar = tushum − chiqim",
  ).toBe(INCOME - EXPENSE);
  expect(cents(st.closing), "yakuniy = boshlangʻich + tushum − chiqim").toBe(cents(st.opening) + INCOME - EXPENSE);
  expect(cents(st.closing), "yakuniy = haqiqiy sanoq").toBe(COUNTED);
  expect(st.closedThrough).toBe(d);
  const accounts = await a.get<{ id: number; balance: string }[]>(`/api/money-accounts?branchId=${branch}`);
  expect(cents(accounts.find((x) => x.id === kassa)?.balance), "kassa qoldigʻi = koʻchirma").toBe(COUNTED);
  expect(cents(accounts.find((x) => x.id === bank)?.balance), "bank = inkassatsiya").toBe(IO);
  const bst = await a.get<Statement>(`/api/money-accounts/${bank}/statement?from=${RUN_DAY}&to=${d}`);
  expect(cents(bst.income)).toBe(IO);

  // 2) Kassa hujjatlari = koʻchirma
  const ops = (await kassaOps(a)).filter((o) => o.status === "POSTED");
  const opsOut = ops.filter((o) => o.direction === "OUT").reduce((s, o) => s + cents(o.amount), 0n);
  expect(opsOut, "KO chiqimlar: haydovchi kamomadi + chiqim + tuzatuvchi").toBe(DRIVER_SHORT + KO_OUT + SHORT);
  expect(ops.filter((o) => o.direction === "IN")).toHaveLength(0);
  const pays = await livePayments(a);
  expect(
    pays.reduce((s, p) => s + cents(p.amount), 0n),
    "MT jami = tushum",
  ).toBe(INCOME);

  // 3) Kun yopish: kamomad = kutilgan − haqiqiy
  const all = await closes(a);
  const closed = all.filter((x) => x.status === "CLOSED");
  expect(closed).toHaveLength(1);
  expect(
    all.filter((x) => x.status === "REJECTED"),
    "rad etilgan 0 sanoq",
  ).toHaveLength(1);
  expect(cents(closed[0].expected)).toBe(EXPECTED);
  expect(cents(closed[0].counted)).toBe(COUNTED);
  expect(cents(closed[0].expected) - cents(closed[0].counted), "kamomad = kutilgan − haqiqiy").toBe(SHORT);
  expect(cents(closed[0].diff)).toBe(cents(closed[0].counted) - cents(closed[0].expected));
  expect(cents(st.closing) - cents(closed[0].counted), "kun yopilgach tizim = sanoq").toBe(0n);

  // 4) Haydovchi kamomadi
  const sh = await a.get<Shortage>(`/api/shortages?branchId=${branch}`);
  const bal = sh.balances.find((b) => /Sobir/.test(b.employee) && /Ssenariyev/.test(b.employee));
  expect(cents(bal?.balance), "haydovchi kamomadi qoldigʻi").toBe(DRIVER_SHORT);

  // 5) Mijoz qarzi = hujjatlar − toʻlovlar
  const od = await a.get<OpenDocs>(`/api/payments/customer/open-docs?branchId=${branch}&customerId=${customer}`);
  expect(cents(od.debt), "ochiq qarz").toBe(DEBT);
  expect(cents(od.advance)).toBe(0n);
  expect(
    od.docs.reduce((s, x) => s + cents(x.open), 0n),
    "ochiq hujjatlar = qarz",
  ).toBe(DEBT);
  type Act = {
    opening: string;
    closing: string;
    debitTotal: string;
    creditTotal: string;
    lines: { docType: string; debit: string; credit: string }[];
  };
  const act = await a.get<Act>(`/api/debts/customers/${customer}/act?branchId=${branch}&from=${RUN_DAY}&to=${d}`);
  const debit = act.lines.reduce((s, l) => s + cents(l.debit), 0n);
  const credit = act.lines.reduce((s, l) => s + cents(l.credit), 0n);
  expect(cents(act.opening)).toBe(0n);
  expect(debit, "akt: debet = sotuvlar").toBe(OA + OB);
  expect(credit, "akt: kredit = toʻlovlar").toBe(INCOME);
  expect(cents(act.debitTotal)).toBe(debit);
  expect(cents(act.creditTotal)).toBe(credit);
  expect(cents(act.closing), "akt: mijoz qarzi = hujjatlar − toʻlovlar").toBe(DEBT);
  type Debt = { rows: { counterpartyId: number; buckets: { debt: string; advance: string } }[] };
  const drow = (await a.get<Debt>(`/api/debts/customers?branchId=${branch}`)).rows.find((r) => r.counterpartyId === customer);
  expect(cents(drow?.buckets.debt), "qarz hisoboti = akt").toBe(DEBT);

  // 6) Savdo hisoboti va qoldiq
  type Row = { name: string; sales: string; returns: string; net: string };
  const srow = (await a.get<{ rows: Row[] }>(`/api/reports/sales?branchId=${branch}&from=${RUN_DAY}&to=${d}&groupBy=CUSTOMER`)).rows.find(
    (r) => r.name === CUSTOMER,
  );
  expect(cents(srow?.sales), "savdo hisoboti").toBe(OA + OB);
  expect(cents(srow?.returns)).toBe(0n);
  type Card = { total: number; avgCost: string; moves: { in: number; out: number }[] };
  const card = await a.get<Card>(`/api/stock/product-card/${product}`);
  expect(
    card.moves.reduce((s, m) => s + m.in - m.out, 0),
    "qoldiq = jurnal",
  ).toBe(card.total);
  expect(card.total).toBe(RECEIVED - QA - QB);
  expect(cents(card.avgCost)).toBe(COST);
  await a.dispose();

  // 7) UI: qarz hisobotida shu raqam
  await loginHome(page, CEO_LOGIN, CEO_PASSWORD);
  await page.goto("/debts/customers");
  await expect(page.getByRole("row").filter({ hasText: CUSTOMER }).first()).toContainText(money(DEBT));
});
