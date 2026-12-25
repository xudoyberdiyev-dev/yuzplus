import { expect, request, test, type APIRequestContext, type Locator, type Page } from "@playwright/test";

/**
 * Sinovchi xodim — 2-ssenariy: qisman toʻlov, avans, qaytarish.
 * Buyurtma-1 (4 dona) yetkaziladi → kassada 60 % toʻlov (MT-1) → qolgan qarz → mijoz ortiqcha toʻlaydi (MT-2, avans) →
 * buyurtma-2 (2 dona) yetkaziladi → avans buyurtma-2 ga hisoblanadi (AH) → buyurtma-2 dan 1 dona qaytarish (QM) → qarz qayta.
 * Oxirida SOLISHTIRISH (API, tiyinigacha): qoldiq = jurnal, qarz = hujjatlar − toʻlovlar − qaytarishlar, avans balansi,
 * akt sverka, qarz hisoboti, kassa koʻchirmasi.
 * Ataylab: MT/AH/QM tasdigʻi ikki marta bosiladi (bitta hujjat), summa «60 000,84» / «50000.5» / «1 250,50» / «1250.5» / boʻsh joy,
 * 0 summa (UI va API), qaytarishda sotilgandan koʻp miqdor (UI va API).
 *
 * UI: mahsulot, narx, mijoz, kirim, MT, AH, QM. Ombor zanjiri (yigʻish → markirovka → hisobdan oʻtkazish → reys → yetkazish)
 * — 1-ssenariyda UI orqali sinalgan, bu yerda tezlik uchun rollar API’si orqali (har qadam oʻz roli bilan).
 * `ssenariy-1` dan keyin ishlaydi: uning haydovchisi (driver.s1) va mashinasi ishlatiladi.
 */
test.describe.configure({ mode: "serial" });

const BASE = process.env.E2E_BASE_URL ?? "http://localhost:3000";
const CEO_LOGIN = process.env.E2E_CEO_LOGIN ?? "ceo";
const CEO_PASSWORD = "Yangi-CEO-parol-2026";
const OPERATOR_PASSWORD = "Operator-parol-2026";
const PASSWORD = "Rol-parol-2026";
const OP_ZONE = "Markaz E2E";
const DRIVER = "driver.s1";
const PLATE = "01 S 501 SA";

const CUSTOMER = "Ssenariy-2 Dorixona";
const PRODUCT = "Ssenariy-2 Paratsetamol 500 mg";
const BARCODE = "4780000000038";
const BATCH = "SSN-02";
const KASSA = "Ssenariy-2 kassa";

// ===== Kutilgan raqamlar (tiyin) =====
const PRICE = 2_500_035n; // 25 000,35
const COST = 1_500_010n; // 15 000,10
const RECEIVED = 20;
const Q1 = 4;
const Q2 = 2;
const RETURNED = 1;
const O1 = PRICE * BigInt(Q1); // 100 001,40
const O2 = PRICE * BigInt(Q2); // 50 000,70
const MT1 = (O1 * 60n) / 100n; // 60 000,84 — 60 %
const DEBT1 = O1 - MT1; // 40 000,56
const MT2 = 5_000_050n; // 50 000,50 — ortiqcha
const ADV = MT2 - DEBT1; // 9 999,94 — avans
const RET = PRICE * BigInt(RETURNED); // 25 000,35
const DEBT = O1 + O2 - MT1 - MT2 - RET; // 15 000,41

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

function today(): string {
  return new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Tashkent" }).format(new Date());
}

function field(page: Page | Locator, label: string) {
  const escaped = label.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  return page.getByLabel(new RegExp(`^${escaped}\\s*\\*?$`));
}

async function loginHome(page: Page, user: string, password: string) {
  await page.context().clearCookies();
  await page.goto("/login");
  await field(page, "Login").fill(user);
  await field(page, "Parol").fill(password);
  await page.getByRole("button", { name: "Kirish", exact: true }).click();
  await expect(page).toHaveURL(/\/$/);
}

async function choose(page: Page, label: string, option: RegExp) {
  await page.getByRole("combobox", { name: label, exact: true }).click();
  await page.getByRole("option", { name: option }).first().click();
}

/** CEO «Barcha filiallar» rejimida kassa va ochiq sotuvlar koʻrinmaydi — yuqori paneldan «Toshkent» filiali tanlanadi. */
async function toshkent(page: Page) {
  const btn = page.getByRole("button", { name: /^Filial:/ });
  if (/Toshkent/.test((await btn.textContent()) ?? "")) return;
  await btn.click();
  await page
    .getByRole("option", { name: /Toshkent/ })
    .first()
    .click();
  await expect(btn).toContainText("Toshkent");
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
  async function raw(url: string, data: unknown = {}) {
    const p = await ctx.post(url, { headers: { "X-XSRF-TOKEN": await xsrf() }, data });
    return { status: p.status(), body: await p.text() };
  }
  async function post<T>(url: string, data: unknown = {}): Promise<T> {
    const p = await raw(url, data);
    expect([200, 201, 204], `${login} POST ${url}: ${p.status} ${p.body}`).toContain(p.status);
    return (p.body ? JSON.parse(p.body) : null) as T;
  }
  async function upload(url: string, file: { name: string; mimeType: string; buffer: Buffer }) {
    const p = await ctx.post(url, { headers: { "X-XSRF-TOKEN": await xsrf() }, multipart: { file } });
    expect([200, 201], `${login} POST ${url}: ${p.status()} ${await p.text()}`).toContain(p.status());
  }
  return { get, post, raw, upload, dispose: () => ctx.dispose() };
}

type Api = Awaited<ReturnType<typeof as>>;
const ceo = () => as(CEO_LOGIN, CEO_PASSWORD);

async function ids(a: Api) {
  const branches = await a.get<{ id: number; name: string }[]>("/api/branches");
  const branch = branches.find((b) => /Toshkent/.test(b.name))?.id;
  expect(branch, "first-run «Toshkent» filialini yaratadi").toBeTruthy();
  const products = await a.get<{ items: { id: number; name: string }[] }>(`/api/products?q=${encodeURIComponent("Ssenariy-2")}`);
  const product = products.items.find((p) => p.name === PRODUCT)?.id;
  expect(product, "mahsulot yaratilgan").toBeTruthy();
  const cps = await a.get<{ items: { id: number; name: string }[] }>(
    `/api/counterparties?role=CUSTOMER&q=${encodeURIComponent("Ssenariy-2")}`,
  );
  const customer = cps.items.find((c) => c.name === CUSTOMER)?.id;
  expect(customer, "mijoz yaratilgan").toBeTruthy();
  const accounts = await a.get<{ id: number; name: string }[]>(`/api/money-accounts?branchId=${branch}`);
  const kassa = accounts.find((x) => x.name === KASSA)?.id;
  expect(kassa, "kassa yaratilgan").toBeTruthy();
  const whs = await a.get<{ id: number; name: string }[]>(`/api/warehouses?branchId=${branch}`);
  const warehouse = whs.find((w) => /Markaziy ombor/.test(w.name))?.id;
  expect(warehouse, "«Markaziy ombor»").toBeTruthy();
  return { branch: branch!, product: product!, customer: customer!, kassa: kassa!, warehouse: warehouse! };
}

type Order = { id: number; number: string; status: string; total: string; lines: { id: number }[] };
type OpenDocs = { debt: string; advance: string; docs: { docType: string; docId: number; docNumber: string; open: string }[] };
type Payment = { id: number; number: string; amount: string; status: string };
type Offset = { id: number; number: string; counterpartyId: number; amount: string; status: string };
type Card = { total: number; avgCost: string; moves: { docType: string; docNumber: string; in: number; out: number }[] };

/** Buyurtma → navbat → vaqt → yigʻish → markirovka (markirovkasiz qator tasdigʻi) → hisobdan oʻtkazish → reys → yetkazildi (toʻlovsiz). */
async function deliverOrder(qty: number, pickup = false): Promise<Order> {
  const c = await ceo();
  const { branch, customer, product, warehouse } = await ids(c);

  const op = await as("operator.1", OPERATOR_PASSWORD);
  const draft = await op.post<Order>("/api/orders", {
    warehouseId: warehouse,
    customerId: customer,
    deliveryType: pickup ? "PICKUP" : "DELIVERY",
    paymentType: "TRANSFER",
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
  await keeper.post(`/api/orders/${o.id}/assign-picker`, { pickerId: picker!.id, reason: "Ssenariy-2 sinovi" });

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

  if (pickup) {
    await c.post("/api/trips/pickup", { orderId: o.id });
    await c.post(`/api/trips/pickup/${o.id}/handover`);
    const handed = await c.get<Order>(`/api/orders/${o.id}`);
    await c.dispose();
    return handed;
  }
  const opts = await c.get<{ vehicles: { id: number; plateNumber: string }[]; drivers: { id: number; fullName: string }[] }>(
    `/api/trips/options?branchId=${branch}`,
  );
  const vehicle = opts.vehicles.find((v) => v.plateNumber === PLATE);
  const driver = opts.drivers.find((d) => /Sobir/.test(d.fullName) && /Ssenariyev/.test(d.fullName));
  expect(vehicle && driver, "1-ssenariy haydovchisi va mashinasi").toBeTruthy();
  const trip = await c.post<{ id: number; stops: { id: number; orderId: number }[] }>("/api/trips", {
    vehicleId: vehicle!.id,
    driverId: driver!.id,
    tripDate: today(),
    orderIds: [o.id],
  });
  const stop = trip.stops.find((s) => s.orderId === o.id)!.id;

  const dr = await as(DRIVER, PASSWORD);
  await dr.post(`/api/trips/${trip.id}/load-all`);
  await dr.post(`/api/trips/${trip.id}/start`);
  await dr.upload(`/api/trips/${trip.id}/stops/${stop}/photos`, { name: "yetkazildi.png", mimeType: "image/png", buffer: PNG });
  await dr.post(`/api/trips/${trip.id}/stops/${stop}/deliver`, { cash: null });
  await dr.post(`/api/trips/${trip.id}/finish`);
  await dr.dispose();

  const done = await c.get<Order>(`/api/orders/${o.id}`);
  expect(done.status, "buyurtma yetkazildi").toBe("DELIVERED");
  await c.dispose();
  return done;
}

async function openDocs(a: Api) {
  const { branch, customer } = await ids(a);
  return a.get<OpenDocs>(`/api/payments/customer/open-docs?branchId=${branch}&customerId=${customer}`);
}

async function livePayments(a: Api) {
  const { branch, customer } = await ids(a);
  return (await a.get<Payment[]>(`/api/payments/customer?branchId=${branch}&customerId=${customer}`)).filter(
    (p) => p.status !== "CANCELLED",
  );
}

/** MT: mijoz va kassa tanlanadi, summa kiritiladi; tasdiq oynasida «Tasdiqlash» ikki marta bosiladi. */
async function payMt(page: Page, typed: string, expectValue: string, debtLine?: string) {
  await page.goto("/payments/mt/new");
  await toshkent(page);
  await searchPick(page, "Mijoz", "Ssenariy-2", new RegExp(CUSTOMER));
  await choose(page, "Kassa", new RegExp(KASSA));
  const sum = field(page, "Summa");
  await sum.fill(typed);
  await sum.press("Tab");
  await expect(sum, `«${typed}»`).toHaveValue(expectValue);
  await page.getByRole("button", { name: "Tasdiqlash", exact: true }).first().click();
  const dlg = page.getByRole("dialog", { name: "Toʻlovni tasdiqlaysizmi?" });
  if (debtLine) await expect(dlg.getByText(debtLine)).toBeVisible();
  await dlg.getByRole("button", { name: "Tasdiqlash", exact: true }).dblclick();
  await expect(page).toHaveURL(/\/payments\/mt\/\d+$/);
  await expect(page.getByText(/Tasdiqlangan toʻlov tahrirlanmaydi/)).toBeVisible();
}

// =====================================================================================================================

test("Tayyorlov (CEO): mahsulot, narx «25 000,35», mijoz, kirim 20 dona; API — kassa", async ({ page }) => {
  await loginHome(page, CEO_LOGIN, CEO_PASSWORD);

  await page.goto("/products");
  await page.getByRole("button", { name: "Mahsulot qoʻshish" }).first().click();
  await field(page, "Mahsulot nomi").fill(PRODUCT);
  await field(page, "Shartnomadagi nomi").fill("Парацетамол таблетки 500 мг");
  await field(page, "Klassifikator nomi").fill("Paratsetamol");
  await choose(page, "Ishlab chiqaruvchi", /Nobel E2E/);
  await choose(page, "Kategoriya", /Analgetiklar E2E/);
  await field(page, "IKPU kodi").fill("03004001001000010");
  await field(page, "Farm ID").fill("FRM-SSN-0002");
  await field(page, "Shtrix-kodlar").fill(BARCODE);
  await field(page, "Shtrix-kodlar").press("Enter");
  await page.getByRole("button", { name: "Saqlash", exact: true }).click();
  await expect(page.getByText("Mahsulot saqlandi")).toBeVisible();

  await page.goto("/prices");
  await page.getByRole("button", { name: "Narx oʻrnatish" }).click();
  await page.getByRole("searchbox", { name: "Qidiruv" }).fill("Ssenariy-2");
  await page.getByRole("textbox", { name: /Yangi narx \(QQS bilan\) — Ssenariy-2 Paratsetamol/ }).fill("25 000,35");
  await page.getByRole("button", { name: "Saqlash" }).first().click();
  await page.getByRole("dialog", { name: "Narxlarni saqlash" }).getByRole("button", { name: "Saqlash" }).click();
  await expect(page.getByText(/Saqlandi: NO-[A-Z]{3}-\d{6} — 1 ta narx/)).toBeVisible();

  await page.goto("/customers");
  await page.getByRole("button", { name: "Mijoz qoʻshish" }).first().click();
  await field(page, "STIR").fill("307772002");
  await field(page, "Qisqa nomi").fill(CUSTOMER);
  await choose(page, "Turi", /Dorixona/);
  await field(page, "Litsenziya raqami").fill("FA-SSN-2");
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
  await field(page, "Yetkazib beruvchi nakladnoyi raqami").fill("SSN-NAK-2");
  await searchPick(page, "Mahsulot", "Ssenariy-2", /Ssenariy-2 Paratsetamol/);
  await choose(page, "Zona", /Asosiy saqlash/);
  await field(page, "Partiya").fill(BATCH);
  await field(page, "Yaroqlilik").fill("31.12.2029");
  await field(page, "Soni").fill(String(RECEIVED));
  await field(page, "Faktura narxi (1 dona)").fill("15 000,10");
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
  await a.post("/api/money-accounts", { branchId: branch, kind: "CASH", name: KASSA });
  const { product } = await ids(a);
  expect((await a.get<Card>(`/api/stock/product-card/${product}`)).total).toBe(RECEIVED);
  await a.dispose();
});

test("Buyurtma-1 (4 dona, 100 001,40) yetkaziladi — toʻliq qarz", async () => {
  await deliverOrder(Q1);
  const a = await ceo();
  const od = await openDocs(a);
  expect(cents(od.debt), "qarz = buyurtma-1").toBe(O1);
  expect(cents(od.advance)).toBe(0n);
  await a.dispose();
});

test("MT-1: 0 summa xatosi; 60 % «60 000,84» — «Tasdiqlash» ikki marta, bitta toʻlov; qolgan qarz 40 000,56", async ({ page }) => {
  await loginHome(page, CEO_LOGIN, CEO_PASSWORD);
  // Ataylab: 0 — UI rad etadi
  await page.goto("/payments/mt/new");
  await toshkent(page);
  await searchPick(page, "Mijoz", "Ssenariy-2", new RegExp(CUSTOMER));
  await choose(page, "Kassa", new RegExp(KASSA));
  await field(page, "Summa").fill("0");
  await field(page, "Summa").press("Tab");
  await page.getByRole("button", { name: "Tasdiqlash", exact: true }).first().click();
  const problems = page.getByRole("dialog", { name: /^Tasdiqlab boʻlmaydi: \d+ ta muammo$/ });
  await expect(problems.getByText("Summa 0 dan katta boʻlishi kerak")).toBeVisible();
  await problems.getByRole("button", { name: "Yopish", exact: true }).last().click();

  await payMt(page, "60 000,84", money(MT1), `${money(O1)} → ${money(DEBT1)}`);

  const a = await ceo();
  const pays = await livePayments(a);
  expect(pays, "ikki marta bosishda ham bitta MT").toHaveLength(1);
  expect(cents(pays[0].amount)).toBe(MT1);
  const od = await openDocs(a);
  expect(cents(od.debt), "qolgan qarz = 40 %").toBe(DEBT1);
  expect(cents(od.advance)).toBe(0n);
  await a.dispose();
});

test("Ataylab (API): 0 summa va manfiy summa — MT yaratilmaydi", async () => {
  const a = await ceo();
  const { branch, customer, kassa } = await ids(a);
  const before = (await livePayments(a)).length;
  for (const amount of ["0", "0.00", "-1.00"]) {
    const r = await a.raw("/api/payments/customer", { branchId: branch, customerId: customer, accountId: kassa, amount });
    expect(r.status, `«${amount}»: ${r.body}`).toBeGreaterThanOrEqual(400);
    expect(r.status, `«${amount}»: ${r.body}`).toBeLessThan(500);
  }
  expect((await livePayments(a)).length, "hujjat yaratilmagan").toBe(before);
  await a.dispose();
});

test("MT-2: ortiqcha «50000.5» — qarz yopiladi, avans 9 999,94", async ({ page }) => {
  await loginHome(page, CEO_LOGIN, CEO_PASSWORD);
  await payMt(page, "50000.5", money(MT2));
  const a = await ceo();
  const pays = await livePayments(a);
  expect(pays, "ikkita MT").toHaveLength(2);
  expect(pays.reduce((s, p) => s + cents(p.amount), 0n)).toBe(MT1 + MT2);
  const od = await openDocs(a);
  expect(cents(od.debt), "sof qoldiq = −avans (open-docs debt — sof, manfiy boʻlishi mumkin)").toBe(-ADV);
  expect(cents(od.advance), "avans = ortiqcha").toBe(ADV);
  await a.dispose();
});

test("Buyurtma-2 (2 dona, 50 000,70) yetkaziladi → AH: avans hisobga olinadi («Tasdiqlash» ikki marta, bitta AH)", async ({ page }) => {
  await deliverOrder(Q2);
  const a = await ceo();
  const { branch, customer } = await ids(a);
  let od = await openDocs(a);
  expect(cents(od.debt), "sof qarz = buyurtma-2 − avans").toBe(O2 - ADV);
  expect(cents(od.advance), "avans hali hisobga olinmagan").toBe(ADV);
  type Debt = { rows: { counterpartyId: number; buckets: { debt: string; advance: string } }[] };
  let drow = (await a.get<Debt>(`/api/debts/customers?branchId=${branch}`)).rows.find((r) => r.counterpartyId === customer);
  expect(cents(drow?.buckets.debt), "qarz hisoboti: sof qarz").toBe(O2 - ADV);
  // Qarz hisoboti (Aging, SPEC 5.5) avansni ochiq qarzdan FIFO ayiradi: qolgan avans = max(0, avans − qarz) = 0 (sof qarz — yuqorida)
  expect(cents(drow?.buckets.advance), "qarz hisoboti: avans qarzdan ayrilgan").toBe(0n);

  await loginHome(page, CEO_LOGIN, CEO_PASSWORD);
  await page.goto(`/debts/advance/new?side=CUSTOMER&party=${customer}&branch=${branch}`);
  await expect(page.getByText(money(ADV)).first()).toBeVisible();
  await page.getByRole("button", { name: "Tasdiqlash", exact: true }).first().dblclick();
  await expect(page).toHaveURL(/\/debts\/advance\/\d+$/);

  const offs = (await a.get<Offset[]>(`/api/advance-offsets/customer?branchId=${branch}`)).filter(
    (o) => o.counterpartyId === customer && o.status !== "CANCELLED",
  );
  expect(offs, "ikki marta bosishda ham bitta AH").toHaveLength(1);
  expect(cents(offs[0].amount), "AH = butun avans").toBe(ADV);
  od = await openDocs(a);
  expect(cents(od.advance), "avans qolmadi").toBe(0n);
  expect(cents(od.debt), "qarz = buyurtma-2 − avans").toBe(O2 - ADV);
  drow = (await a.get<Debt>(`/api/debts/customers?branchId=${branch}`)).rows.find((r) => r.counterpartyId === customer);
  expect(cents(drow?.buckets.advance)).toBe(0n);
  expect(cents(drow?.buckets.debt)).toBe(O2 - ADV);
  await a.dispose();
});

test("Qaytarish: sotilgandan koʻp (UI va API) rad etiladi; 1 dona QM → keeper.1 tasdiqlaydi (ikki marta bosish)", async ({ page }) => {
  const op = await as("operator.1", OPERATOR_PASSWORD);
  const c = await ceo();
  const { customer, branch } = await ids(c);
  const sales = await op.get<{ id: number; number: string; total: string }[]>(`/api/customer-returns/sales?customerId=${customer}`);
  const sale2 = sales.find((s) => cents(s.total) === O2);
  expect(sale2, "buyurtma-2 sotuvi qaytarishga ochiq").toBeTruthy();
  const lines = await op.get<{ saleLineId: number; sold: number; left: number }[]>(`/api/customer-returns/sales/${sale2!.id}/lines`);
  expect(lines[0].sold).toBe(Q2);
  type Qm = { items: { id: number; status: string; customerId: number; total: string }[] };
  const qmCount = async () =>
    (await c.get<Qm>(`/api/customer-returns?branchId=${branch}&size=100`)).items.filter((q) => q.customerId === customer).length;
  const before = await qmCount();

  // Ataylab (API): 3 > 2 sotilgan
  const over = await op.raw("/api/customer-returns", {
    saleId: sale2!.id,
    lines: [{ saleLineId: lines[0].saleLineId, qty: Q2 + 1, reason: "REFUSED" }],
  });
  expect(over.status, over.body).toBeGreaterThanOrEqual(400);
  expect(over.status, over.body).toBeLessThan(500);
  expect(await qmCount(), "API: hujjat yaratilmagan").toBe(before);
  await op.dispose();

  // UI: avval 3 (koʻp) — yuborilmaydi, keyin 1
  await loginHome(page, "operator.1", OPERATOR_PASSWORD);
  await page.goto("/customer-returns/new");
  const main = page.getByRole("main");
  await main.getByRole("combobox", { name: "Mijoz", exact: true }).click();
  await page.getByPlaceholder("Qidirish").fill("Ssenariy-2");
  await page.getByRole("option", { name: new RegExp(CUSTOMER) }).click();
  await main.getByRole("combobox", { name: "Asos — sotuv hujjati", exact: true }).click();
  await page
    .getByRole("option", { name: new RegExp(sale2!.number) })
    .first()
    .click();
  const qty = main.getByLabel(/Ssenariy-2 Paratsetamol.*qaytarilayotgan miqdor/).first();
  await main
    .getByRole("combobox", { name: /Ssenariy-2 Paratsetamol.*: sabab/ })
    .first()
    .click();
  await page.getByRole("option", { name: "Mijoz rad etdi" }).click();
  await qty.fill(String(Q2 + 1));
  await main.getByRole("button", { name: "Qabul qilishga yuborish" }).click();
  await expect(page.getByText(`Qaytarish mumkin: ${Q2}`).first()).toBeVisible();
  expect(await qmCount(), "UI: koʻp miqdor bilan hujjat yaratilmagan").toBe(before);
  await page.keyboard.press("Escape");
  await qty.fill(String(RETURNED));
  await main.getByRole("button", { name: "Qabul qilishga yuborish" }).click();
  await expect(page.getByText("Hujjat ombor mudiriga yuborildi").first()).toBeVisible();

  await loginHome(page, "keeper.1", PASSWORD);
  await page.goto("/customer-returns");
  await page.getByRole("row", { name: /QM-/ }).filter({ hasText: "Qabul kutilmoqda" }).filter({ hasText: CUSTOMER }).first().click();
  await expect(page).toHaveURL(/\/customer-returns\/\d+$/);
  await page.getByRole("button", { name: "Qabul qilish va tasdiqlash" }).click();
  await page
    .getByRole("dialog", { name: "Qaytarishni tasdiqlaysizmi?" })
    .getByRole("button", { name: "Qabul qilish va tasdiqlash" })
    .dblclick();
  await expect(page.getByText("Hujjat tasdiqlangan").first()).toBeVisible();

  expect(await qmCount(), "bitta QM").toBe(before + 1);
  const od = await openDocs(c);
  expect(cents(od.debt), "qarz = buyurtma-2 − avans − qaytarish").toBe(DEBT);
  expect(cents(od.advance)).toBe(0n);
  await c.dispose();
});

test("SOLISHTIRISH (API, tiyinigacha): qoldiq = jurnal, qarz, avans, akt sverka, qarz hisoboti, kassa", async ({ page }) => {
  const a = await ceo();
  const { branch, product, customer, kassa } = await ids(a);
  const d = today();

  // 1) Qoldiq = jurnal
  const card = await a.get<Card>(`/api/stock/product-card/${product}`);
  expect(
    card.moves.reduce((s, m) => s + m.in - m.out, 0),
    "jurnal yigʻindisi = qoldiq",
  ).toBe(card.total);
  expect(card.total, "20 − 4 − 2 + 1").toBe(RECEIVED - Q1 - Q2 + RETURNED);
  const stock = await a.get<{ items: { productId: number; qty: number }[] }>(
    `/api/stock?branchId=${branch}&q=${encodeURIComponent("Ssenariy-2")}&size=100`,
  );
  expect(
    stock.items.filter((r) => r.productId === product).reduce((s, r) => s + r.qty, 0),
    "/api/stock = kartochka",
  ).toBe(card.total);
  expect(cents(card.avgCost), "tannarx «15 000,10»").toBe(COST);

  // 2) Toʻlovlar va avans hujjatlari
  const pays = await livePayments(a);
  expect(
    pays.reduce((s, p) => s + cents(p.amount), 0n),
    "MT jami",
  ).toBe(MT1 + MT2);
  const od = await openDocs(a);
  expect(cents(od.debt), "ochiq qarz").toBe(DEBT);
  expect(cents(od.advance), "avans balansi").toBe(0n);
  expect(
    od.docs.reduce((s, x) => s + cents(x.open), 0n),
    "ochiq hujjatlar yigʻindisi = sof qarz",
  ).toBe(cents(od.debt));

  // 3) Akt sverka: qarz = hujjatlar − toʻlovlar − qaytarishlar (AH — debet va kredit teng, yigʻindiga taʼsir qilmaydi)
  type Act = {
    opening: string;
    closing: string;
    debitTotal: string;
    creditTotal: string;
    lines: { docType: string; debit: string; credit: string }[];
  };
  const act = await a.get<Act>(`/api/debts/customers/${customer}/act?branchId=${branch}&from=${d}&to=${d}`);
  const sum = (types: string[], k: "debit" | "credit") =>
    act.lines.filter((l) => types.includes(l.docType)).reduce((s, l) => s + cents(l[k]), 0n);
  const debit = act.lines.reduce((s, l) => s + cents(l.debit), 0n);
  const credit = act.lines.reduce((s, l) => s + cents(l.credit), 0n);
  expect(cents(act.opening)).toBe(0n);
  expect(debit, "akt: debet qatorlari = jami").toBe(cents(act.debitTotal));
  expect(credit, "akt: kredit qatorlari = jami").toBe(cents(act.creditTotal));
  expect(cents(act.closing), "akt: yakuniy = debet − kredit").toBe(debit - credit);
  expect(sum(["SV"], "debit") - sum(["SV"], "credit"), "akt: sotuvlar").toBe(O1 + O2);
  expect(sum(["MT"], "credit") - sum(["MT"], "debit"), "akt: toʻlovlar").toBe(MT1 + MT2);
  expect(sum(["QM"], "credit") - sum(["QM"], "debit"), "akt: qaytarish").toBe(RET);
  expect(sum(["AH"], "debit"), "akt: AH debet = kredit").toBe(sum(["AH"], "credit"));
  expect(cents(act.closing), "akt: mijoz qarzi").toBe(DEBT);

  // 4) Qarz hisoboti
  type Debt = { rows: { counterpartyId: number; buckets: { debt: string; advance: string } }[] };
  const drow = (await a.get<Debt>(`/api/debts/customers?branchId=${branch}`)).rows.find((r) => r.counterpartyId === customer);
  expect(drow, "qarz hisobotida mijoz bor").toBeTruthy();
  expect(cents(drow!.buckets.debt), "qarz hisoboti = akt").toBe(DEBT);
  expect(cents(drow!.buckets.advance)).toBe(0n);

  // 5) Kassa = tushum − chiqim
  type Statement = { opening: string; income: string; expense: string; closing: string; moves: { amount: string }[] };
  const st = await a.get<Statement>(`/api/money-accounts/${kassa}/statement?from=${d}&to=${d}`);
  expect(cents(st.income), "kassa tushumi = MT-1 + MT-2").toBe(MT1 + MT2);
  expect(cents(st.expense)).toBe(0n);
  expect(
    st.moves.reduce((s, m) => s + cents(m.amount), 0n),
    "harakatlar = tushum − chiqim",
  ).toBe(cents(st.income) - cents(st.expense));
  expect(cents(st.closing)).toBe(cents(st.opening) + cents(st.income) - cents(st.expense));

  // 6) Savdo hisoboti
  type Row = { name: string; sales: string; returns: string; net: string };
  const srow = (await a.get<{ rows: Row[] }>(`/api/reports/sales?branchId=${branch}&from=${d}&to=${d}&groupBy=CUSTOMER`)).rows.find(
    (r) => r.name === CUSTOMER,
  );
  expect(srow, "savdo hisobotida mijoz bor").toBeTruthy();
  expect(cents(srow!.sales)).toBe(O1 + O2);
  expect(cents(srow!.returns)).toBe(RET);
  expect(cents(srow!.net)).toBe(O1 + O2 - RET);
  await a.dispose();

  // 7) UI: qarz hisobotida shu raqam
  await loginHome(page, CEO_LOGIN, CEO_PASSWORD);
  await page.goto("/debts/customers");
  await expect(page.getByRole("row").filter({ hasText: CUSTOMER }).first()).toContainText(money(DEBT));
});

test("Ataylab: summa maydoni — «1 250,50», «1250.5», «1250,5», «1 250.50», U+00A0, chetdagi boʻsh joy → 1 250,50", async ({ page }) => {
  await loginHome(page, CEO_LOGIN, CEO_PASSWORD);
  await page.goto("/payments/mt/new");
  await toshkent(page);
  await searchPick(page, "Mijoz", "Ssenariy-2", new RegExp(CUSTOMER));
  const sum = field(page, "Summa");
  for (const typed of ["1 250,50", "1250.5", "1250,5", "1 250.50", "1\u00a0250,50", "  1250.50  "]) {
    await sum.fill(typed);
    await sum.press("Tab");
    await expect(sum, `«${typed}» → 1 250,50`).toHaveValue("1\u00a0250,50");
  }
});

// XATO (sinovchi, 24.12.2026): «Oʻzi olib ketadi» buyurtmasi topshirilgach «Yoʻlda» (IN_TRANSIT) da qoladi va hech qachon
// «Yetkazildi» boʻlmaydi; QM faqat DELIVERED sotuvlardan (`CustomerReturns.sales`: o.status = 'DELIVERED') — bunday mijoz
// tovarni qaytara olmaydi. Hozir B oqimda tuzatilmoqda: `test.fail` — kutilgan yiqilish (qolgan ssenariy yashil).
// B oqim tuzatgach olib tashlanadi: test «unexpectedly passed» boʻlib qizaradi — shunda `test.fail` → `test`.
test.fail("«Oʻzi olib ketadi»: mijoz olib ketgan sotuv qaytarishga ochiq boʻlishi kerak (hozir yoʻq)", async () => {
  const o = await deliverOrder(1, true);
  const op = await as("operator.1", OPERATOR_PASSWORD);
  const c = await ceo();
  const { customer } = await ids(c);
  const sales = await op.get<{ number: string; total: string }[]>(`/api/customer-returns/sales?customerId=${customer}`);
  await op.dispose();
  await c.dispose();
  expect(
    sales.map((s) => cents(s.total)),
    `buyurtma ${o.number} (${o.status}) sotuvi qaytarishga ochiq`,
  ).toContain(PRICE);
});
