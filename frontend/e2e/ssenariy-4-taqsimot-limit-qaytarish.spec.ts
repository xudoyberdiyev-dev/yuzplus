import { expect, request, test, type APIRequestContext, type Locator, type Page } from "@playwright/test";
import { RUN_DAY } from "./run-day";

/**
 * Sinovchi xodim — 4-ssenariy: tadqiqot (`docs/v2/soha/xodim-qulayligi-kelishuvlar-tadqiqot.md`, 6-boʻlim) raqamlari —
 * 2-misol (toʻlov tartibi), 9-misol (qarz limiti), 10-misol (hammasi birga: hujjatsiz toʻlov + aralash qaytarish).
 * PENYA va RETRO-BONUS qismi yoʻq (dasturda yoʻq). Muddat/kechikish kunlari ham yoʻq: e2e da hujjat sanasini orqaga surib boʻlmaydi.
 *
 * Dasturdagi qoida (SPEC 5.5, 6) tadqiqotdan farq qilsa — dastur ustun:
 *  - 9-misol: limit oshsa dastur buyurtmani TOʻXTATMAYDI, tasdiqqa yuboradi (≤ 20 % — Filial rahbari, > 20 % — Direktor).
 *    «Yoʻldagi buyurtma» = hisobdan oʻtkazilgan (sotuv yozilgan) buyurtma — qarzga kiradi, tadqiqot bilan bir xil.
 *  - 2-misol «B uchun»: MT da qoʻlda taqsimot (B — 3 000 000, A — 3 000 000).
 *  - 10-misol: retro-bonus 336 000 yoʻq — asosiy qarz 8 240 000 (tadqiqotda bonus bilan 7 904 000).
 *
 * Ataylab: MT «Tasdiqlash» ikki marta; parallel oʻtkazish/bekor qilish/QM qabuli (ikki xodim bir vaqtda); summa «6 000 000»,
 * «2000000,00», «3 000 000,01»; API da boʻsh joy/vergul/3 kasr/juda katta son; limit 0 va juda katta; limitdan bir tiyin oshish.
 * Oxirida SOLISHTIRISH (API, tiyinigacha): qoldiq = jurnal, qarz = hujjatlar − toʻlovlar − qaytarishlar, akt sverka, qarz va savdo
 * hisobotlari, kassa = tushum − chiqim. `ssenariy-1` dan keyin ishlaydi: uning haydovchisi (driver.s1) va mashinasi ishlatiladi.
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
const KASSA = "Ssenariy-4 kassa";

const P1 = "Ssenariy-4 Sefaleksin 500 mg";
const P2 = "Ssenariy-4 Amoksitsillin 250 mg";
const C2 = "Ssenariy-4 Alfa Dorixona"; // 2-misol
const C9 = "Ssenariy-4 Beta Dorixona"; // 9-misol
const C10 = "Ssenariy-4 Gamma Dorixona"; // 10-misol

// ===== Kutilgan raqamlar (tiyin) =====
const PRICE1 = 10_000_000n; // 100 000,00
const PRICE2 = 11_200_000n; // 112 000,00
const IN1 = 200;
const IN2 = 160;
// 2-misol: A 5 000 000, B 3 000 000, toʻlov 6 000 000
const QA = 50;
const QB = 30;
const A = PRICE1 * BigInt(QA);
const B = PRICE1 * BigInt(QB);
const PAY2 = 600_000_000n;
// 9-misol: limit 10 000 000; qarz 7 200 000; yoʻlda 1 000 000; yangi 3 400 000; toʻlov 2 000 000
const Q9_DEBT = 72;
const Q9_TRANSIT = 10;
const Q9_NEW = 34;
const DEBT9 = PRICE1 * BigInt(Q9_DEBT);
const TRANSIT9 = PRICE1 * BigInt(Q9_TRANSIT);
const NEW9 = PRICE1 * BigInt(Q9_NEW);
const LIMIT9 = 1_000_000_000n;
const PAY9 = 200_000_000n;
// 10-misol: 1-faktura 11 200 000, 2-faktura 5 600 000, hujjatsiz 8 000 000, 2-fakturadan 560 000 qaytdi
const Q10_1 = 100;
const Q10_2 = 50;
const Q10_RET = 5;
const I1 = PRICE2 * BigInt(Q10_1);
const I2 = PRICE2 * BigInt(Q10_2);
const PAY10 = 800_000_000n;
const RET10 = PRICE2 * BigInt(Q10_RET);

const PNG = Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==", "base64");

/** «61728.35» → 6172835n (float ishlatilmaydi). */
function cents(s: string | null | undefined): bigint {
  const t = (s ?? "0").trim();
  const neg = t.startsWith("-");
  const [i, f = ""] = (neg ? t.slice(1) : t).split(".");
  const v = BigInt(i || "0") * 100n + BigInt((f + "00").slice(0, 2));
  return neg ? -v : v;
}

const abs = (v: bigint) => (v < 0n ? -v : v);

/** 6172835n → «61 728,35» (U+00A0). */
function money(c: bigint): string {
  const neg = c < 0n;
  const a = neg ? -c : c;
  const int = (a / 100n).toString().replace(/\B(?=(\d{3})+(?!\d))/g, "\u00a0");
  return `${neg ? "-" : ""}${int},${(a % 100n).toString().padStart(2, "0")}`;
}

/** 6172835n → «61728.35» (API shakli). */
function plain(c: bigint): string {
  return `${c / 100n}.${(c % 100n).toString().padStart(2, "0")}`;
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

/** Rol nomidan API sessiyasi (brauzersiz, CSRF bilan). */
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
  async function raw(url: string, data: unknown = {}, method: "post" | "put" = "post") {
    const p = await ctx[method](url, { headers: { "X-XSRF-TOKEN": await xsrf() }, data });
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

type Ids = { branch: number; warehouse: number; kassa: number; p1: number; p2: number; c2: number; c9: number; c10: number };

async function ids(a: Api): Promise<Ids> {
  const branches = await a.get<{ id: number; name: string }[]>("/api/branches");
  const branch = branches.find((b) => /Toshkent/.test(b.name))?.id;
  expect(branch, "first-run «Toshkent» filialini yaratadi").toBeTruthy();
  const products = await a.get<{ items: { id: number; name: string }[] }>(`/api/products?q=${encodeURIComponent("Ssenariy-4")}`);
  const prod = (n: string) => products.items.find((p) => p.name === n)?.id;
  const cps = await a.get<{ items: { id: number; name: string }[] }>(
    `/api/counterparties?role=CUSTOMER&q=${encodeURIComponent("Ssenariy-4")}`,
  );
  const cust = (n: string) => cps.items.find((c) => c.name === n)?.id;
  const accounts = await a.get<{ id: number; name: string }[]>(`/api/money-accounts?branchId=${branch}`);
  const kassa = accounts.find((x) => x.name === KASSA)?.id;
  const whs = await a.get<{ id: number; name: string }[]>(`/api/warehouses?branchId=${branch}`);
  const warehouse = whs.find((w) => /Markaziy ombor/.test(w.name))?.id;
  const out = { branch, warehouse, kassa, p1: prod(P1), p2: prod(P2), c2: cust(C2), c9: cust(C9), c10: cust(C10) };
  for (const [k, v] of Object.entries(out)) expect(v, `tayyorlov: ${k}`).toBeTruthy();
  return out as Ids;
}

type Order = { id: number; number: string; status: string; total: string; approvalLevel: string | null; lines: { id: number }[] };
type OpenDoc = { docType: string; docId: number; docNumber: string; open: string; total: string; returned: string; paid: string };
type OpenDocs = { debt: string; advance: string; docs: OpenDoc[] };
type Payment = { id: number; number: string; amount: string; status: string; accountId: number };
type PaymentDetail = Payment & { allocations: { docType: string; docId: number; docNumber: string; amount: string }[] };
type Card = { total: number; moves: { docType: string; in: number; out: number }[] };
type Advice = { outcome: string; level: string | null; approver: string | null; reasons: string[]; errors: string[]; total: string };

/**
 * Buyurtma → navbat → vaqt → yigʻish → markirovka → hisobdan oʻtkazish (sotuv va qarz shu yerda yoziladi, «Yoʻlda») →
 * reys → (deliver = true boʻlsa) yetkazildi, toʻlovsiz. deliver = false — reys boshlangan, buyurtma yoʻlda qoladi.
 */
async function ship(customer: number, product: number, qty: number, deliver = true): Promise<Order> {
  const c = await ceo();
  const { branch, warehouse } = await ids(c);
  const op = await as("operator.1", OPERATOR_PASSWORD);
  const draft = await op.post<Order>("/api/orders", {
    warehouseId: warehouse,
    customerId: customer,
    deliveryType: "DELIVERY",
    paymentType: "TRANSFER",
    lines: [{ productId: product, qty }],
  });
  let o = await op.post<Order>(`/api/orders/${draft.id}/submit`);
  if (o.status === "PENDING_APPROVAL") o = await c.post<Order>(`/api/orders/${draft.id}/approve`, {});
  expect(o.status).toBe("QUEUED");
  await op.dispose();

  const keeper = await as("keeper.1", PASSWORD);
  await keeper.post(`/api/orders/${o.id}/time`, { pickMinutes: 15, markMinutes: 10 });
  const pickers = await keeper.get<{ id: number; name: string }[]>(`/api/orders/pickers?branchId=${branch}`);
  const picker = pickers.find((p) => /Yigʻuvchiyev/.test(p.name));
  expect(picker, "picker.1 yigʻuvchilar roʻyxatida").toBeTruthy();
  await keeper.post(`/api/orders/${o.id}/assign-picker`, { pickerId: picker!.id, reason: "Ssenariy-4 sinovi" });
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
  if (deliver) {
    await dr.upload(`/api/trips/${trip.id}/stops/${stop}/photos`, { name: "yetkazildi.png", mimeType: "image/png", buffer: PNG });
    await dr.post(`/api/trips/${trip.id}/stops/${stop}/deliver`, { cash: null });
    await dr.post(`/api/trips/${trip.id}/finish`);
  }
  await dr.dispose();
  const done = await c.get<Order>(`/api/orders/${o.id}`);
  expect(done.status).toBe(deliver ? "DELIVERED" : "IN_TRANSIT");
  expect(cents(done.total), "buyurtma summasi = narx × miqdor").toBe((product === (await ids(c)).p1 ? PRICE1 : PRICE2) * BigInt(qty));
  await c.dispose();
  return done;
}

async function openDocs(a: Api, customer: number) {
  const { branch } = await ids(a);
  return a.get<OpenDocs>(`/api/payments/customer/open-docs?branchId=${branch}&customerId=${customer}`);
}

/** Ochiq hujjatlar: «raqam → ochiq qoldiq» (FIFO dan oldingi, hujjatga taqsimlangan holat). */
async function openByNumber(a: Api, customer: number) {
  const od = await openDocs(a, customer);
  return { od, open: new Map(od.docs.map((d) => [d.docNumber, cents(d.open)])) };
}

async function posted(a: Api, customer: number) {
  const { branch } = await ids(a);
  return (await a.get<Payment[]>(`/api/payments/customer?branchId=${branch}&customerId=${customer}`)).filter((p) => p.status === "POSTED");
}

async function allPayments(a: Api, customer: number) {
  const { branch } = await ids(a);
  return a.get<Payment[]>(`/api/payments/customer?branchId=${branch}&customerId=${customer}`);
}

type TermsView = {
  branchId: number;
  creditLimit?: string | null;
  paymentDays?: number | null;
  priceType?: { id: number } | null;
  minShelfLifeDays?: number | null;
  operator?: { id: number } | null;
  supplierPaymentDays?: number | null;
  defaultPaymentType?: string | null;
  supplyEmployee?: { id: number } | null;
  discountPct?: string | null;
  supplierDeliveryDays?: number | null;
  salesZone?: { id: number } | null;
};

/** Shartlar (filial) — mavjudlari saqlanadi, faqat limit oʻzgaradi. Javob holati va matni qaytadi. */
async function setLimit(a: Api, customer: number, creditLimit: string | null) {
  const { branch } = await ids(a);
  const det = await a.get<{ terms: TermsView[] }>(`/api/counterparties/${customer}`);
  const cur = det.terms.find((x) => x.branchId === branch);
  return a.raw(
    `/api/counterparties/${customer}/terms/${branch}`,
    {
      creditLimit,
      paymentDays: cur?.paymentDays ?? null,
      priceTypeId: cur?.priceType?.id ?? null,
      minShelfLifeDays: cur?.minShelfLifeDays ?? null,
      operatorId: cur?.operator?.id ?? null,
      supplierPaymentDays: cur?.supplierPaymentDays ?? null,
      defaultPaymentType: cur?.defaultPaymentType ?? null,
      supplyEmployeeId: cur?.supplyEmployee?.id ?? null,
      discountPct: cur?.discountPct ?? null,
      supplierDeliveryDays: cur?.supplierDeliveryDays ?? null,
      salesZoneId: cur?.salesZone?.id ?? null,
    },
    "put",
  );
}

async function limitOf(a: Api, customer: number) {
  const { branch } = await ids(a);
  const det = await a.get<{ terms: TermsView[] }>(`/api/counterparties/${customer}`);
  return det.terms.find((x) => x.branchId === branch)?.creditLimit ?? null;
}

async function newProduct(page: Page, name: string, ru: string, cls: string, ikpu: string, farm: string, barcode: string) {
  await page.goto("/products");
  await page.getByRole("button", { name: "Mahsulot qoʻshish" }).first().click();
  await field(page, "Mahsulot nomi").fill(name);
  await field(page, "Shartnomadagi nomi").fill(ru);
  await field(page, "Klassifikator nomi").fill(cls);
  await choose(page, "Ishlab chiqaruvchi", /Nobel E2E/);
  await choose(page, "Kategoriya", /Analgetiklar E2E/);
  await field(page, "IKPU kodi").fill(ikpu);
  await field(page, "Farm ID").fill(farm);
  await field(page, "Shtrix-kodlar").fill(barcode);
  await field(page, "Shtrix-kodlar").press("Enter");
  await page.getByRole("button", { name: "Saqlash", exact: true }).click();
  await expect(page.getByText("Mahsulot saqlandi")).toBeVisible();
}

async function newCustomer(page: Page, name: string, tin: string, license: string) {
  await page.goto("/customers");
  await page.getByRole("button", { name: "Mijoz qoʻshish" }).first().click();
  await field(page, "STIR").fill(tin);
  await field(page, "Qisqa nomi").fill(name);
  await choose(page, "Turi", /Dorixona/);
  await field(page, "Litsenziya raqami").fill(license);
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
}

async function receive(page: Page, product: RegExp, qty: number, batch: string, nak: string, cost: string) {
  await page.goto("/receipts");
  await page.getByRole("button", { name: "Yangi kirim" }).first().click();
  await choose(page, "Ombor", /Markaziy ombor/);
  await searchPick(page, "Yetkazib beruvchi", "Pharm", /Pharm Supply E2E/);
  await field(page, "Yetkazib beruvchi nakladnoyi raqami").fill(nak);
  await searchPick(page, "Mahsulot", "Ssenariy-4", product);
  await choose(page, "Zona", /Asosiy saqlash/);
  await field(page, "Partiya").fill(batch);
  await field(page, "Yaroqlilik").fill("31.12.2029");
  await field(page, "Soni").fill(String(qty));
  await field(page, "Faktura narxi (1 dona)").fill(cost);
  await page.getByRole("button", { name: "Qator qoʻshish" }).click();
  await page.getByRole("button", { name: "Qoralamani saqlash" }).click();
  await expect(page.getByText("Qoralama saqlandi")).toBeVisible();
  await page.getByRole("button", { name: "Qabul qilish" }).click();
  const accept = page.getByRole("dialog", { name: "Tovarni qabul qilish" });
  await accept.getByLabel(/^Yaroqli\s*\*?$/).fill(String(qty));
  await accept.getByRole("button", { name: "Qabulni tasdiqlash" }).click();
  await expect(page.getByText("Tovar Qabul zonasida — sotuvga yopiq")).toBeVisible();
  await page.getByRole("button", { name: "Oʻtkazish", exact: true }).first().click();
  const postDialog = page.getByRole("dialog", { name: "Kirimni oʻtkazish" });
  if (await postDialog.isVisible().catch(() => false)) await postDialog.getByRole("button", { name: "Oʻtkazish" }).click();
  await expect(page.getByText("Kirim oʻtkazildi").first()).toBeVisible();
}

/** MT formasi: mijoz, kassa, summa (yozilgani → koʻrinishi). */
async function mtForm(page: Page, customer: string, typed: string, shown: string) {
  await page.goto("/payments/mt/new");
  await toshkent(page);
  await searchPick(page, "Mijoz", "Ssenariy-4", new RegExp(customer));
  await choose(page, "Kassa", new RegExp(KASSA));
  const sum = field(page, "Summa");
  await sum.fill(typed);
  await sum.press("Tab");
  await expect(sum, `«${typed}»`).toHaveValue(shown);
}

/** «Tasdiqlash» → tasdiq oynasida «Tasdiqlash» ikki marta bosiladi. */
async function confirmMt(page: Page) {
  await page.getByRole("button", { name: "Tasdiqlash", exact: true }).first().click();
  const dlg = page.getByRole("dialog", { name: "Toʻlovni tasdiqlaysizmi?" });
  await dlg.getByRole("button", { name: "Tasdiqlash", exact: true }).dblclick();
  await expect(page).toHaveURL(/\/payments\/mt\/\d+$/);
  await expect(page.getByText(/Tasdiqlangan toʻlov tahrirlanmaydi/)).toBeVisible();
}

/** API: MT qoralamasi → oʻtkazish (taqsimotsiz — eng eski qarzdan). */
async function apiMt(a: Api, customer: number, amount: bigint): Promise<PaymentDetail> {
  const { branch, kassa } = await ids(a);
  const d = await a.post<Payment>("/api/payments/customer", {
    branchId: branch,
    customerId: customer,
    accountId: kassa,
    amount: plain(amount),
  });
  return a.post<PaymentDetail>(`/api/payments/customer/${d.id}/post`, {});
}

// Buyurtmalar (testlar orasida)
const st: { a?: Order; b?: Order; i1?: Order; i2?: Order; d9?: Order; t9?: Order } = {};

// =====================================================================================================================

test("Tayyorlov (CEO): 2 mahsulot, narx «100 000,00» va «112000», 3 mijoz, 2 kirim; API — kassa", async ({ page }) => {
  test.setTimeout(240_000);
  await loginHome(page, CEO_LOGIN, CEO_PASSWORD);
  await newProduct(page, P1, "Цефалексин капсулы 500 мг", "Sefaleksin", "03004001001000012", "FRM-SSN-0004", "4780000000052");
  await newProduct(page, P2, "Амоксициллин капсулы 250 мг", "Amoksitsillin", "03004001001000013", "FRM-SSN-0005", "4780000000069");

  await page.goto("/prices");
  await page.getByRole("button", { name: "Narx oʻrnatish" }).click();
  await page.getByRole("searchbox", { name: "Qidiruv" }).fill("Ssenariy-4");
  await page.getByRole("textbox", { name: /Yangi narx \(QQS bilan\) — Ssenariy-4 Sefaleksin/ }).fill("100 000,00");
  await page.getByRole("textbox", { name: /Yangi narx \(QQS bilan\) — Ssenariy-4 Amoksitsillin/ }).fill("112000");
  await page.getByRole("button", { name: "Saqlash" }).first().click();
  await page.getByRole("dialog", { name: "Narxlarni saqlash" }).getByRole("button", { name: "Saqlash" }).click();
  await expect(page.getByText(/Saqlandi: NO-[A-Z]{3}-\d{6} — 2 ta narx/)).toBeVisible();

  await newCustomer(page, C2, "307774004", "FA-SSN-4A");
  await newCustomer(page, C9, "307774005", "FA-SSN-4B");
  await newCustomer(page, C10, "307774006", "FA-SSN-4G");

  await receive(page, /Ssenariy-4 Sefaleksin/, IN1, "SSN-04A", "SSN-NAK-4A", "60 000,00");
  await receive(page, /Ssenariy-4 Amoksitsillin/, IN2, "SSN-04B", "SSN-NAK-4B", "70 000,00");

  const a = await ceo();
  const branches = await a.get<{ id: number; name: string }[]>("/api/branches");
  const branch = branches.find((b) => /Toshkent/.test(b.name))!.id;
  await a.post("/api/money-accounts", { branchId: branch, kind: "CASH", name: KASSA });
  const { p1, p2 } = await ids(a);
  expect((await a.get<Card>(`/api/stock/product-card/${p1}`)).total).toBe(IN1);
  expect((await a.get<Card>(`/api/stock/product-card/${p2}`)).total).toBe(IN2);
  await a.dispose();
});

// ===== 2-misol: toʻlov tartibi =====

test("2-misol: A 5 000 000 va B 3 000 000 yetkaziladi; hujjatsiz 6 000 000 — A yopiladi, B da 2 000 000 (parallel oʻtkazish — bitta)", async () => {
  test.setTimeout(180_000);
  const c = await ceo();
  const { c2, p1, branch, kassa } = await ids(c);
  st.a = await ship(c2, p1, QA);
  st.b = await ship(c2, p1, QB);
  let { od, open } = await openByNumber(c, c2);
  expect(cents(od.debt), "qarz = A + B").toBe(A + B);
  expect(
    od.docs.map((d) => cents(d.open)),
    "eng eskisi birinchi: A, keyin B",
  ).toEqual([A, B]);
  const [numA, numB] = od.docs.map((d) => d.docNumber);

  // Ikki xodim bir vaqtda «Oʻtkazish» — bitta oʻtadi
  const d = await c.post<Payment>("/api/payments/customer", { branchId: branch, customerId: c2, accountId: kassa, amount: plain(PAY2) });
  const kassir = await ceo();
  const [r1, r2] = await Promise.all([
    c.raw(`/api/payments/customer/${d.id}/post`, {}),
    kassir.raw(`/api/payments/customer/${d.id}/post`, {}),
  ]);
  await kassir.dispose();
  expect(
    [r1.status, r2.status].filter((s) => s === 200).length,
    `${r1.status} ${r1.body} | ${r2.status} ${r2.body}`,
  ).toBeGreaterThanOrEqual(1);
  expect(Math.max(r1.status, r2.status), "ikkinchisi — 4xx, 500 emas").toBeLessThan(500);
  expect(await posted(c, c2), "bitta MT").toHaveLength(1);

  const det = await c.get<PaymentDetail>(`/api/payments/customer/${d.id}`);
  expect(det.allocations.map((x) => [x.docNumber, cents(x.amount)])).toEqual([
    [numA, A],
    [numB, PAY2 - A],
  ]);
  ({ od, open } = await openByNumber(c, c2));
  expect(open.has(numA), "A yopildi").toBe(false);
  expect(open.get(numB), "B da 2 000 000 qoldi").toBe(A + B - PAY2);
  expect(cents(od.debt)).toBe(A + B - PAY2);
  expect(cents(od.advance)).toBe(0n);

  // Bekor qilish (parallel, ikki marta) — qarz toʻliq qaytadi
  const [x1, x2] = await Promise.all([
    c.raw(`/api/payments/customer/${d.id}/cancel`, { reason: "Ssenariy-4: «B uchun» deb yozilgan ekan" }),
    c.raw(`/api/payments/customer/${d.id}/cancel`, { reason: "Ssenariy-4: «B uchun» deb yozilgan ekan" }),
  ]);
  expect(
    [x1.status, x2.status].filter((s) => s === 200).length,
    `${x1.status} ${x1.body} | ${x2.status} ${x2.body}`,
  ).toBeGreaterThanOrEqual(1);
  expect(Math.max(x1.status, x2.status)).toBeLessThan(500);
  ({ od, open } = await openByNumber(c, c2));
  expect(cents(od.debt), "bekor qilingach qarz = A + B").toBe(A + B);
  expect(open.get(numA)).toBe(A);
  expect(open.get(numB)).toBe(B);
  expect(await posted(c, c2)).toHaveLength(0);
  await c.dispose();
});

test("2-misol «B uchun» (UI, qoʻlda taqsimot): «3 000 000,01» — rad; B 3 000 000 + A 3 000 000 → B yopiladi, A da 2 000 000", async ({
  page,
}) => {
  const c = await ceo();
  const { c2 } = await ids(c);
  const { od } = await openByNumber(c, c2);
  const [numA, numB] = od.docs.map((d) => d.docNumber);

  await loginHome(page, CEO_LOGIN, CEO_PASSWORD);
  await mtForm(page, C2, "6 000 000", money(PAY2));
  const rowA = page.getByLabel(`Shu toʻlovdan · ${numA}`, { exact: true });
  const rowB = page.getByLabel(`Shu toʻlovdan · ${numB}`, { exact: true });
  // Avtomatik taqsimot: A 5 000 000, B 1 000 000
  await expect(rowA).toHaveValue(money(A));
  await expect(rowB).toHaveValue(money(PAY2 - A));
  // Ataylab: B ga hujjatdan bir tiyin koʻp
  await rowB.fill("3 000 000,01");
  await rowB.press("Tab");
  await rowA.fill("2 999 999,99");
  await rowA.press("Tab");
  await page.getByRole("button", { name: "Tasdiqlash", exact: true }).first().click();
  const problems = page.getByRole("dialog", { name: /^Tasdiqlab boʻlmaydi: \d+ ta muammo$/ });
  await expect(problems).toBeVisible();
  await problems.getByRole("button", { name: "Yopish", exact: true }).last().click();
  expect(await posted(c, c2), "xato taqsimot bilan toʻlov oʻtmagan").toHaveLength(0);

  await rowB.fill("3000000");
  await rowB.press("Tab");
  await rowA.fill("3 000 000,00");
  await rowA.press("Tab");
  await confirmMt(page);

  const pays = await posted(c, c2);
  expect(pays, "ikki marta bosishda ham bitta MT").toHaveLength(1);
  expect(cents(pays[0].amount)).toBe(PAY2);
  const det = await c.get<PaymentDetail>(`/api/payments/customer/${pays[0].id}`);
  const alloc = new Map(det.allocations.map((x) => [x.docNumber, cents(x.amount)]));
  expect(alloc.get(numB), "B ga 3 000 000").toBe(B);
  expect(alloc.get(numA), "A ga 3 000 000").toBe(PAY2 - B);
  const { od: after, open } = await openByNumber(c, c2);
  expect(open.has(numB), "B yopildi").toBe(false);
  expect(open.get(numA), "A da 2 000 000 qoldi").toBe(A + B - PAY2);
  expect(cents(after.debt)).toBe(A + B - PAY2);
  expect(cents(after.advance)).toBe(0n);
  await c.dispose();
});

// ===== 10-misol: hammasi birga =====

test("10-misol: 1-faktura 11 200 000, 2-faktura 5 600 000; API da notoʻgʻri summalar rad; hujjatsiz 8 000 000 → 1-fakturada 3 200 000", async () => {
  test.setTimeout(180_000);
  const c = await ceo();
  const { c10, p2, branch, kassa } = await ids(c);
  st.i1 = await ship(c10, p2, Q10_1);
  st.i2 = await ship(c10, p2, Q10_2);
  let { od, open } = await openByNumber(c, c10);
  expect(od.docs.map((d) => cents(d.open))).toEqual([I1, I2]);
  const [n1, n2] = od.docs.map((d) => d.docNumber);

  // Ataylab (API): boʻsh joy / U+00A0 / vergul — Money.parseInput ataylab qabul qiladi (qiymat aynan 8 000 000,00), qoralama bekor qilinadi
  for (const amount of ["8 000 000.00", "8000000,00", "8\u00a0000\u00a0000,00", "  8000000  "]) {
    const r = await c.raw("/api/payments/customer", { branchId: branch, customerId: c10, accountId: kassa, amount });
    expect(r.status, `«${amount}»: ${r.body}`).toBe(201);
    const p = JSON.parse(r.body) as Payment;
    expect(cents(p.amount), `«${amount}» → 8 000 000,00`).toBe(PAY10);
    await c.post(`/api/payments/customer/${p.id}/cancel`, { reason: "Ssenariy-4: format sinovi" });
  }
  // 3 kasr, nuqtali minglar, harf, boʻsh, juda katta, 0, manfiy — 4xx, hujjat yaratilmaydi
  const before = (await allPayments(c, c10)).length;
  for (const amount of ["8000000.001", "8.000.000", "8e6", "", "99999999999999999.99", "0", "-8000000"]) {
    const r = await c.raw("/api/payments/customer", { branchId: branch, customerId: c10, accountId: kassa, amount });
    expect(r.status, `«${amount}»: ${r.body}`).toBeGreaterThanOrEqual(400);
    expect(r.status, `«${amount}»: ${r.body}`).toBeLessThan(500);
  }
  expect((await allPayments(c, c10)).length, "notoʻgʻri summa bilan hujjat yaratilmagan").toBe(before);
  expect(await posted(c, c10), "hali oʻtkazilgan MT yoʻq").toHaveLength(0);

  const mt = await apiMt(c, c10, PAY10);
  expect(mt.allocations.map((x) => [x.docNumber, cents(x.amount)])).toEqual([[n1, PAY10]]);
  ({ od, open } = await openByNumber(c, c10));
  expect(open.get(n1), "1-faktura: 11 200 000 − 8 000 000").toBe(I1 - PAY10);
  expect(open.get(n2), "2-faktura tegilmagan").toBe(I2);
  await c.dispose();
});

test("10-misol: 2-fakturadan 560 000 qaytdi (QM, keeper.1 va CEO bir vaqtda qabul qiladi — bitta) → aynan 2-faktura kamayadi", async () => {
  const c = await ceo();
  const { c10, branch } = await ids(c);
  const { od } = await openByNumber(c, c10);
  const [n1, n2] = od.docs.map((d) => d.docNumber);

  const op = await as("operator.1", OPERATOR_PASSWORD);
  const sales = await op.get<{ id: number; number: string; total: string }[]>(`/api/customer-returns/sales?customerId=${c10}`);
  const sale2 = sales.find((s) => s.number === n2);
  expect(sale2, `2-faktura (${n2}) qaytarishga ochiq`).toBeTruthy();
  const lines = await op.get<{ saleLineId: number; sold: number; left: number }[]>(`/api/customer-returns/sales/${sale2!.id}/lines`);
  expect(lines[0].sold).toBe(Q10_2);
  const qm = await op.post<{ id: number; status: string; total: string }>("/api/customer-returns", {
    saleId: sale2!.id,
    lines: [{ saleLineId: lines[0].saleLineId, qty: Q10_RET, reason: "REFUSED" }],
  });
  expect(cents(qm.total), "QM = 5 × 112 000").toBe(RET10);
  await op.dispose();

  const keeper = await as("keeper.1", PASSWORD);
  const [r1, r2] = await Promise.all([
    keeper.raw(`/api/customer-returns/${qm.id}/approve`, {}),
    c.raw(`/api/customer-returns/${qm.id}/approve`, {}),
  ]);
  await keeper.dispose();
  expect(
    [r1.status, r2.status].filter((s) => s === 200).length,
    `${r1.status} ${r1.body} | ${r2.status} ${r2.body}`,
  ).toBeGreaterThanOrEqual(1);
  expect(Math.max(r1.status, r2.status)).toBeLessThan(500);
  type Qm = { items: { id: number; status: string; customerId: number }[] };
  const qms = (await c.get<Qm>(`/api/customer-returns?branchId=${branch}&size=100`)).items.filter((q) => q.customerId === c10);
  expect(qms, "bitta QM").toHaveLength(1);

  const { od: after, open } = await openByNumber(c, c10);
  expect(open.get(n1), "1-faktura oʻzgarmadi — qaytarish unga tushmagan").toBe(I1 - PAY10);
  expect(open.get(n2), "2-faktura: 5 600 000 − 560 000").toBe(I2 - RET10);
  const d1 = after.docs.find((d) => d.docNumber === n1)!;
  const d2 = after.docs.find((d) => d.docNumber === n2)!;
  expect(abs(cents(d1.returned)), "1-fakturada qaytarish yoʻq").toBe(0n);
  expect(abs(cents(d2.returned)), "2-fakturada qaytarish 560 000").toBe(RET10);
  expect(cents(after.debt), "asosiy qarz 3 200 000 + 5 040 000 (retro-bonussiz)").toBe(I1 + I2 - PAY10 - RET10);
  await c.dispose();
});

// ===== 9-misol: qarz limiti =====

test("9-misol: qarz 7 200 000 + yoʻlda 1 000 000; limit — notoʻgʻri qiymatlar rad, 10 000 000 saqlanadi", async () => {
  test.setTimeout(180_000);
  const c = await ceo();
  const { c9, p1 } = await ids(c);
  st.d9 = await ship(c9, p1, Q9_DEBT);
  st.t9 = await ship(c9, p1, Q9_TRANSIT, false);
  const od = await openDocs(c, c9);
  expect(cents(od.debt), "yoʻldagi (hisobdan oʻtkazilgan) buyurtma ham qarzda").toBe(DEBT9 + TRANSIT9);

  // Ataylab: limit — boʻsh joy, vergul, 3 kasr, manfiy, 17 xonali → 400; limit oʻzgarmaydi
  for (const v of ["10 000 000", "10000000,00", "10000000.001", "-1", "12345678901234567"]) {
    const r = await setLimit(c, c9, v);
    expect(r.status, `limit «${v}»: ${r.body}`).toBe(400);
  }
  expect(await limitOf(c, c9), "notoʻgʻri limit saqlanmagan").toBeNull();
  const ok = await setLimit(c, c9, plain(LIMIT9));
  expect(ok.status, ok.body).toBe(200);
  expect(cents(await limitOf(c, c9))).toBe(LIMIT9);
  await c.dispose();
});

test("9-misol: yangi 3 400 000 — limitdan 1 600 000 oshadi (16 %) → Filial rahbari tasdigʻi (UI maslahat + server); ikki marta yuborish — bitta", async ({
  page,
}) => {
  const c = await ceo();
  const { c9, p1, warehouse } = await ids(c);
  const op = await as("operator.1", OPERATOR_PASSWORD);
  const draft = await op.post<Order>("/api/orders", {
    warehouseId: warehouse,
    customerId: c9,
    deliveryType: "DELIVERY",
    paymentType: "TRANSFER",
    lines: [{ productId: p1, qty: Q9_NEW }],
  });
  expect(cents(draft.total)).toBe(NEW9);
  const adv = await op.get<Advice>(`/api/orders/${draft.id}/advice`);
  const over = DEBT9 + TRANSIT9 + NEW9 - LIMIT9;
  expect(adv.outcome, JSON.stringify(adv)).toBe("APPROVAL");
  expect(adv.level).toBe("BRANCH");
  expect(adv.reasons.join(" | ")).toContain(`Limitdan ${money(over)} soʻm oshadi — Filial rahbari tasdigʻi kerak`);

  // UI: operator qoralamada sababni koʻradi
  await loginHome(page, "operator.1", OPERATOR_PASSWORD);
  await page.goto(`/orders/${draft.id}`);
  await expect(page.getByText(`Limitdan ${money(over)} soʻm oshadi`).first()).toBeVisible();

  // Server: ikki marta yuborish (parallel) — bitta, «Tasdiqlashda», navbatga oʻtmaydi
  const [s1, s2] = await Promise.all([op.raw(`/api/orders/${draft.id}/submit`, {}), op.raw(`/api/orders/${draft.id}/submit`, {})]);
  expect(
    [s1.status, s2.status].filter((s) => s === 200).length,
    `${s1.status} ${s1.body} | ${s2.status} ${s2.body}`,
  ).toBeGreaterThanOrEqual(1);
  expect(Math.max(s1.status, s2.status)).toBeLessThan(500);
  const sent = await c.get<Order>(`/api/orders/${draft.id}`);
  expect(sent.status, "limit oshgan buyurtma navbatga oʻtmaydi").toBe("PENDING_APPROVAL");
  expect(sent.approvalLevel).toBe("BRANCH");
  await c.post(`/api/orders/${draft.id}/cancel`, { reason: "Ssenariy-4: limit sinovi" });
  await op.dispose();
  await c.dispose();
});

test("9-misol: mijoz «2000000,00» toʻlaydi (UI) → eng eski qarz kamayadi; 3 400 000 ruxsat; bir tiyin oshsa — tasdiq; limit 0 — Direktor", async ({
  page,
}) => {
  const c = await ceo();
  const { c9, p1, warehouse } = await ids(c);
  const nD = (await openDocs(c, c9)).docs.map((d) => d.docNumber);

  await loginHome(page, CEO_LOGIN, CEO_PASSWORD);
  await mtForm(page, C9, "2000000,00", money(PAY9));
  await confirmMt(page);
  const pays = await posted(c, c9);
  expect(pays, "bitta MT").toHaveLength(1);
  expect(cents(pays[0].amount)).toBe(PAY9);
  const { od, open } = await openByNumber(c, c9);
  expect(open.get(nD[0]), "eng eski qarz: 7 200 000 − 2 000 000").toBe(DEBT9 - PAY9);
  expect(open.get(nD[1]), "yoʻldagi tegilmagan").toBe(TRANSIT9);
  expect(cents(od.debt)).toBe(DEBT9 + TRANSIT9 - PAY9);

  const op = await as("operator.1", OPERATOR_PASSWORD);
  const draft = await op.post<Order>("/api/orders", {
    warehouseId: warehouse,
    customerId: c9,
    deliveryType: "DELIVERY",
    paymentType: "TRANSFER",
    lines: [{ productId: p1, qty: Q9_NEW }],
  });
  const advice = () => op.get<Advice>(`/api/orders/${draft.id}/advice`);
  const exposure = DEBT9 + TRANSIT9 - PAY9 + NEW9; // 9 600 000
  let a = await advice();
  expect(a.outcome, `9 600 000 ≤ 10 000 000: ${JSON.stringify(a)}`).toBe("READY");

  // Chegara: limit = 9 599 999,99 — bir tiyin oshadi
  expect((await setLimit(c, c9, plain(exposure - 1n))).status).toBe(200);
  a = await advice();
  expect(a.outcome, JSON.stringify(a)).toBe("APPROVAL");
  expect(a.level).toBe("BRANCH");
  expect(a.reasons.join(" | ")).toContain(`Limitdan ${money(1n)} soʻm oshadi`);
  // Aynan teng — ruxsat
  expect((await setLimit(c, c9, plain(exposure))).status).toBe(200);
  expect((await advice()).outcome).toBe("READY");
  // Limit 0 — har qanday buyurtma Direktor tasdigʻiga
  expect((await setLimit(c, c9, "0")).status).toBe(200);
  a = await advice();
  expect(a.outcome).toBe("APPROVAL");
  expect(a.level, "limit 0 — Direktor").toBe("DIRECTOR");
  // Juda katta limit (16 xona) — qabul, ruxsat
  expect((await setLimit(c, c9, "9999999999999999.99")).status).toBe(200);
  expect((await advice()).outcome).toBe("READY");
  // 10 000 000 ga qaytadi; buyurtma navbatga oʻtadi (tasdiqsiz), soʻng tozalanadi
  expect((await setLimit(c, c9, plain(LIMIT9))).status).toBe(200);
  const sent = await op.post<Order>(`/api/orders/${draft.id}/submit`);
  expect(sent.status, "limit ichida — tasdiqsiz navbatga").toBe("QUEUED");
  await c.post(`/api/orders/${draft.id}/cancel`, { reason: "Ssenariy-4: limit sinovi" });
  await op.dispose();
  await c.dispose();
});

// ===== Solishtirish =====

test("SOLISHTIRISH (API, tiyinigacha): qoldiq = jurnal; har mijoz qarzi = hujjatlar − toʻlovlar − qaytarishlar; akt, hisobotlar, kassa", async ({
  page,
}) => {
  const a = await ceo();
  const { branch, p1, p2, c2, c9, c10, kassa } = await ids(a);
  const d = today();

  // 1) Qoldiq = jurnal
  const want = new Map([
    [p1, IN1 - QA - QB - Q9_DEBT - Q9_TRANSIT],
    [p2, IN2 - Q10_1 - Q10_2 + Q10_RET],
  ]);
  for (const [p, qty] of want) {
    const card = await a.get<Card>(`/api/stock/product-card/${p}`);
    expect(
      card.moves.reduce((s, m) => s + m.in - m.out, 0),
      `jurnal yigʻindisi = qoldiq (${p})`,
    ).toBe(card.total);
    expect(card.total, `kutilgan qoldiq (${p})`).toBe(qty);
    const stock = await a.get<{ items: { productId: number; qty: number }[] }>(
      `/api/stock?branchId=${branch}&q=${encodeURIComponent("Ssenariy-4")}&size=100`,
    );
    expect(
      stock.items.filter((r) => r.productId === p).reduce((s, r) => s + r.qty, 0),
      "/api/stock = kartochka",
    ).toBe(card.total);
  }

  // 2) Har mijoz: hujjatlar − toʻlovlar − qaytarishlar
  type Act = {
    opening: string;
    closing: string;
    debitTotal: string;
    creditTotal: string;
    lines: { docType: string; debit: string; credit: string }[];
  };
  type Debt = { rows: { counterpartyId: number; buckets: { debt: string; advance: string } }[] };
  type Row = { name: string; sales: string; returns: string; net: string };
  const debtRows = (await a.get<Debt>(`/api/debts/customers?branchId=${branch}`)).rows;
  const salesRows = (await a.get<{ rows: Row[] }>(`/api/reports/sales?branchId=${branch}&from=${RUN_DAY}&to=${d}&groupBy=CUSTOMER`)).rows;
  const cases = [
    { id: c2, name: C2, sales: A + B, pay: PAY2, ret: 0n },
    { id: c9, name: C9, sales: DEBT9 + TRANSIT9, pay: PAY9, ret: 0n },
    { id: c10, name: C10, sales: I1 + I2, pay: PAY10, ret: RET10 },
  ];
  let paidTotal = 0n;
  for (const x of cases) {
    const debt = x.sales - x.pay - x.ret;
    const pays = await posted(a, x.id);
    const paid = pays.reduce((s, p) => s + cents(p.amount), 0n);
    expect(paid, `${x.name}: oʻtkazilgan MT jami`).toBe(x.pay);
    paidTotal += paid;
    const od = await openDocs(a, x.id);
    expect(cents(od.debt), `${x.name}: ochiq qarz`).toBe(debt);
    expect(cents(od.advance), `${x.name}: avans yoʻq`).toBe(0n);
    expect(
      od.docs.reduce((s, z) => s + cents(z.open), 0n),
      `${x.name}: ochiq hujjatlar yigʻindisi = qarz`,
    ).toBe(debt);

    const act = await a.get<Act>(`/api/debts/customers/${x.id}/act?branchId=${branch}&from=${RUN_DAY}&to=${d}`);
    const sum = (types: string[], k: "debit" | "credit") =>
      act.lines.filter((l) => types.includes(l.docType)).reduce((s, l) => s + cents(l[k]), 0n);
    const debit = act.lines.reduce((s, l) => s + cents(l.debit), 0n);
    const credit = act.lines.reduce((s, l) => s + cents(l.credit), 0n);
    expect(cents(act.opening)).toBe(0n);
    expect(debit, `${x.name}: akt debet = jami`).toBe(cents(act.debitTotal));
    expect(credit, `${x.name}: akt kredit = jami`).toBe(cents(act.creditTotal));
    expect(cents(act.closing), `${x.name}: akt yakuniy = debet − kredit`).toBe(debit - credit);
    expect(sum(["SV"], "debit") - sum(["SV"], "credit"), `${x.name}: akt sotuvlar`).toBe(x.sales);
    expect(sum(["MT"], "credit") - sum(["MT"], "debit"), `${x.name}: akt toʻlovlar (bekor qilingani nolga chiqadi)`).toBe(x.pay);
    expect(sum(["QM"], "credit") - sum(["QM"], "debit"), `${x.name}: akt qaytarish`).toBe(x.ret);
    expect(cents(act.closing), `${x.name}: akt = qarz`).toBe(debt);

    const drow = debtRows.find((r) => r.counterpartyId === x.id);
    expect(drow, `${x.name}: qarz hisobotida bor`).toBeTruthy();
    expect(cents(drow!.buckets.debt), `${x.name}: qarz hisoboti = akt`).toBe(debt);
    expect(cents(drow!.buckets.advance)).toBe(0n);

    const srow = salesRows.find((r) => r.name === x.name);
    expect(srow, `${x.name}: savdo hisobotida bor`).toBeTruthy();
    expect(cents(srow!.sales), `${x.name}: savdo hisoboti — sotuv`).toBe(x.sales);
    expect(cents(srow!.returns), `${x.name}: savdo hisoboti — qaytarish`).toBe(x.ret);
    expect(cents(srow!.net), `${x.name}: savdo hisoboti — sof`).toBe(x.sales - x.ret);
  }

  // 3) Kassa = tushum − chiqim = oʻtkazilgan MT lar (bekor qilingan MT nolga chiqadi)
  type Statement = { opening: string; income: string; expense: string; closing: string; moves: { amount: string }[] };
  const stmt = await a.get<Statement>(`/api/money-accounts/${kassa}/statement?from=${RUN_DAY}&to=${d}`);
  expect(cents(stmt.income) - cents(stmt.expense), "kassa: tushum − chiqim = MT lar").toBe(paidTotal);
  expect(paidTotal).toBe(PAY2 + PAY9 + PAY10);
  expect(
    stmt.moves.reduce((s, m) => s + cents(m.amount), 0n),
    "kassa harakatlari = tushum − chiqim",
  ).toBe(cents(stmt.income) - cents(stmt.expense));
  expect(cents(stmt.closing)).toBe(cents(stmt.opening) + cents(stmt.income) - cents(stmt.expense));
  await a.dispose();

  // 4) UI: qarz hisobotida shu raqamlar
  await loginHome(page, CEO_LOGIN, CEO_PASSWORD);
  await page.goto("/debts/customers");
  for (const x of cases) {
    await expect(page.getByRole("row").filter({ hasText: x.name }).first()).toContainText(money(x.sales - x.pay - x.ret));
  }
});
