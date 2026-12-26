import { expect, request, test, type APIRequestContext, type Locator, type Page } from "@playwright/test";
import { RUN_DAY } from "./run-day";

/**
 * Sinovchi xodim — 7-ssenariy: «Yangi imkoniyatlar» kaliti YOQILGAN holdagi yangi ishlar.
 *
 *  - TK-9 tannarxdan past sotuv: tannarxdan past narxli buyurtma — yuborishda sabab soʻraladi (sababsiz / «Boshqa» izohsiz — rad),
 *    sabab bilan — Direktor tasdigʻiga; ikki parallel yuborish va ikki parallel tasdiq — bitta oʻtish. Oddiy narxli buyurtma
 *    bloklanmaydi (darhol navbatga, sabab soʻralmaydi).
 *  - OLIB-RASM «Oʻzi olib ketadi» topshirish isboti: eski topshirish (isbotsiz), rasmsiz, ismsiz, notoʻgʻri telefon — rad, sotuv
 *    yozilmaydi; toʻgʻri topshirish = sotuv + «Yetkazildi», buyurtma kartasida «Topshirish isboti»; ikki marta «Topshirish»
 *    (API — parallel, UI — ikki marta bosish) — bitta sotuv.
 *  - Ataylab: miqdor 0 va juda katta, summa 0 / juda katta / boʻsh joy va vergul bilan («7 500,50»), «1,005».
 *  - Oxirida SOLISHTIRISH (API, tiyinigacha): qoldiq = jurnal = /api/stock, mijoz qarzi = sotuvlar − toʻlovlar (akt, qarz
 *    hisoboti), kassa = tushum − chiqim, savdo hisoboti shu raqamlarga teng.
 *  - Oxirgi test (UI): yangi buyurtmada «Qoralamani saqlash» ikki marta bosiladi — bitta qoralama.
 *
 * Maʼlumot oʻzi yaratiladi (alohida mahsulot, mijoz, kassa) — oldingi ssenariylar qoldigʻiga bogʻliq emas; faqat first-run
 * (CEO, «Toshkent» filiali, «Markaziy ombor», Paracetamol E2E) va 1-ssenariy xodimlari (keeper.1, picker.1, marker.1) kerak.
 * Kalit oxirida (va yiqilsa ham, afterAll) OʻCHIRIB qoʻyiladi — keyingi e2e fayllari eski koʻrinishni kutadi.
 */
test.describe.configure({ mode: "serial" });

const BASE = process.env.E2E_BASE_URL ?? "http://localhost:3000";
const CEO_LOGIN = process.env.E2E_CEO_LOGIN ?? "ceo";
const CEO_PASSWORD = "Yangi-CEO-parol-2026";
const PASSWORD = "Rol-parol-2026";
const KEY = "new_features";

const PRODUCT = "Ssenariy-7 Siprofloksatsin 500 mg";
const CUSTOMER = "Ssenariy-7 Delta Dorixona";
const CUSTOMER_TIN = "307777001";
const KASSA = "Ssenariy-7 kassa";
const BATCH = "SSN7-0001";
const RECEIVER = "Dilshod Olibketuvchiyev";

// ===== Kutilgan raqamlar (tiyin / dona) =====
const IN = 20;
const COST = 800_000n; // 8 000,00 — kirim narxi (QQS bilan) = partiya tannarxi
const PRICE = 1_000_000n; // 10 000,00 — sotuv narxi (bazaviy)
const DISCOUNT = "25"; // 10 000,00 − 25% = 7 500,00 < 8 000,00
const LOW_PRICE = 750_000n;
const Q_LOW = 2; // TK-9 buyurtmasi
const Q_OK = 3; // oddiy narxli buyurtma
const LOW_SUM = LOW_PRICE * BigInt(Q_LOW); // 15 000,00
const OK_SUM = PRICE * BigInt(Q_OK); // 30 000,00
const PAY = 750_050n; // «7 500,50» — boʻsh joy va vergul bilan kiritiladi
const PAY_TYPED = "7 500,50";
const DEBT = LOW_SUM + OK_SUM - PAY; // 37 499,50

const PNG = Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==", "base64");
const photo = (name = "topshirish.png") => ({ name, mimeType: "image/png", buffer: PNG });

/** «61728.35» → 6172835n (float ishlatilmaydi). */
function cents(s: string | null | undefined): bigint {
  const t = (s ?? "0").trim();
  const neg = t.startsWith("-");
  const [i, f = ""] = (neg ? t.slice(1) : t).split(".");
  const v = BigInt(i || "0") * 100n + BigInt((f + "00").slice(0, 2));
  return neg ? -v : v;
}

function plain(c: bigint): string {
  return `${c / 100n}.${(c % 100n).toString().padStart(2, "0")}`;
}

function money(c: bigint): string {
  const neg = c < 0n;
  const a = neg ? -c : c;
  const int = (a / 100n).toString().replace(/\B(?=(\d{3})+(?!\d))/g, "\u00a0");
  return `${neg ? "-" : ""}${int},${(a % 100n).toString().padStart(2, "0")}`;
}

function today(): string {
  return new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Tashkent" }).format(new Date());
}

function plusYears(n: number): string {
  const [y, m, d] = today().split("-");
  return `${Number(y) + n}-${m}-${d === "29" && m === "02" ? "28" : d}`;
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

async function searchPick(page: Page, label: string, q: string, option: RegExp) {
  await page.getByRole("combobox", { name: label, exact: true }).click();
  await page.getByPlaceholder("Qidirish").fill(q);
  await page.getByRole("option", { name: option }).first().click();
}

type Raw = { status: number; body: string };
type Multipart = Record<string, string | { name: string; mimeType: string; buffer: Buffer }>;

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
    const body = await g.text();
    expect(g.status(), `${login} GET ${url}: ${body}`).toBe(200);
    return JSON.parse(body) as T;
  }
  async function raw(url: string, data: unknown = {}, method: "post" | "put" = "post"): Promise<Raw> {
    const p = await ctx[method](url, { headers: { "X-XSRF-TOKEN": await xsrf() }, data });
    return { status: p.status(), body: await p.text() };
  }
  async function post<T>(url: string, data: unknown = {}, method: "post" | "put" = "post"): Promise<T> {
    const p = await raw(url, data, method);
    expect([200, 201, 204], `${login} ${method.toUpperCase()} ${url}: ${p.status} ${p.body}`).toContain(p.status);
    return (p.body ? JSON.parse(p.body) : null) as T;
  }
  async function multipart(url: string, form: Multipart): Promise<Raw> {
    const p = await ctx.post(url, { headers: { "X-XSRF-TOKEN": await xsrf() }, multipart: form });
    return { status: p.status(), body: await p.text() };
  }
  return { get, post, raw, multipart, dispose: () => ctx.dispose() };
}

type Api = Awaited<ReturnType<typeof as>>;
const ceo = () => as(CEO_LOGIN, CEO_PASSWORD);

const problem = (r: Raw): { code?: string; detail?: string } => {
  try {
    return JSON.parse(r.body) as { code?: string; detail?: string };
  } catch {
    return {};
  }
};
const ok = (r: Raw) => r.status === 200 || r.status === 201;

type FeatureRow = { key: string; enabled: boolean };
async function setFlag(api: Api, enabled: boolean) {
  const rows = await api.get<FeatureRow[]>("/api/settings/features");
  if (rows.find((r) => r.key === KEY)?.enabled === enabled) return;
  await api.post(`/api/settings/features/${KEY}`, { enabled }, "put");
}

type Zone = { id: number; type: string };
type Warehouse = { id: number; name: string; zones: Zone[] };
type Ids = { branch: number; warehouse: number; main: number; product: number; customer: number; kassa: number };

async function ids(a: Api): Promise<Ids> {
  const branches = await a.get<{ id: number; name: string }[]>("/api/branches");
  const branch = branches.find((b) => /Toshkent/.test(b.name))?.id;
  expect(branch, "first-run «Toshkent» filialini yaratadi").toBeTruthy();
  const whs = await a.get<Warehouse[]>(`/api/warehouses?branchId=${branch}`);
  const wh = whs.find((w) => /Markaziy ombor/.test(w.name));
  const products = await a.get<{ items: { id: number; name: string }[] }>(`/api/products?q=${encodeURIComponent("Ssenariy-7")}`);
  const cps = await a.get<{ items: { id: number; name: string }[] }>(
    `/api/counterparties?role=CUSTOMER&q=${encodeURIComponent("Ssenariy-7")}`,
  );
  const accounts = await a.get<{ id: number; name: string }[]>(`/api/money-accounts?branchId=${branch}`);
  const out = {
    branch,
    warehouse: wh?.id,
    main: wh?.zones.find((z) => z.type === "MAIN")?.id,
    product: products.items.find((p) => p.name === PRODUCT)?.id,
    customer: cps.items.find((c) => c.name === CUSTOMER)?.id,
    kassa: accounts.find((x) => x.name === KASSA)?.id,
  };
  for (const [k, v] of Object.entries(out)) expect(v, `tayyorlov: ${k}`).toBeTruthy();
  return out as Ids;
}

type Order = {
  id: number;
  number: string;
  status: string;
  total: string;
  approvalLevel: string | null;
  approvalReasons: string[];
  lines: { id: number }[];
};
type Advice = { outcome: string; level: string | null; reasons: string[]; errors: string[]; total: string; belowCost: boolean };
type Card = {
  total: number;
  moves: { docType: string; in: number; out: number }[];
  lines: { batch: string; cost: string | null; qty: number }[];
};
type Proof = {
  proof: { sale: string; receiverName: string; receiverPhone: string | null; photos: { id: number; kind: string }[] } | null;
};

function draftBody(i: Ids, qty: number, discountPct?: string) {
  return {
    warehouseId: i.warehouse,
    customerId: i.customer,
    deliveryType: "PICKUP",
    paymentType: "TRANSFER",
    lines: [discountPct === undefined ? { productId: i.product, qty } : { productId: i.product, qty, discountPct }],
  };
}

/** Navbatdagi «Oʻzi olib ketadi» buyurtma: vaqt → yigʻish → (markirovka) → tekshiruv → yuk xati (LOADING). */
async function toLoading(orderId: number) {
  const c = await ceo();
  const i = await ids(c);
  const keeper = await as("keeper.1", PASSWORD);
  await keeper.post(`/api/orders/${orderId}/time`, { pickMinutes: 15, markMinutes: 10 });
  const pickers = await keeper.get<{ id: number; name: string }[]>(`/api/orders/pickers?branchId=${i.branch}`);
  const picker = pickers.find((p) => /Yigʻuvchiyev/.test(p.name));
  expect(picker, "picker.1 yigʻuvchilar roʻyxatida").toBeTruthy();
  await keeper.post(`/api/orders/${orderId}/assign-picker`, { pickerId: picker!.id, reason: "Ssenariy-7 sinovi" });
  const pk = await as("picker.1", PASSWORD);
  const picking = await pk.post<Order>(`/api/orders/${orderId}/pick/start`);
  await pk.post(`/api/orders/${orderId}/pick/finish`, { lines: picking.lines.map((l) => ({ lineId: l.id })) });
  await pk.dispose();
  const after = await keeper.get<Order>(`/api/orders/${orderId}`);
  if (after.status === "MARKING") {
    const mk = await as("marker.1", PASSWORD);
    const work = await mk.post<{ unmarkedLines: { lineId: number }[] }>(`/api/marking/orders/${orderId}/start`);
    await mk.post(`/api/marking/orders/${orderId}/confirm`, { lineIds: work.unmarkedLines.map((l) => l.lineId) });
    await mk.post(`/api/marking/orders/${orderId}/finish`, { verified: false });
    await mk.dispose();
  }
  await keeper.post(`/api/orders/${orderId}/check`, { checkedLines: after.lines.map((l) => l.id), places: 1 });
  await keeper.dispose();
  await c.post("/api/trips/pickup", { orderId });
  const o = await c.get<Order>(`/api/orders/${orderId}`);
  expect(o.status, "yuk xati yozildi — mijoz kutilmoqda").toBe("LOADING");
  await c.dispose();
}

async function salesOf(a: Api, customer: number): Promise<{ id: number; number: string }[]> {
  return a.get<{ id: number; number: string }[]>(`/api/customer-returns/sales?customerId=${customer}`);
}

const st: { low?: Order; ok?: Order; lowSale?: string; okSale?: string; flagBefore?: boolean } = {};

test.afterAll(async () => {
  // Yiqilsa ham: kalit ssenariydan oldingi holatiga qaytadi (nomaʼlum boʻlsa — standart, oʻchiq). Bu yerdagi xato (masalan,
  // kirish yiqilsa) asl test xatosini koʻmmasligi uchun faqat logga yoziladi.
  try {
    const c = await ceo();
    try {
      await setFlag(c, st.flagBefore ?? false);
    } finally {
      await c.dispose();
    }
  } catch (e) {
    console.warn(`ssenariy-7 afterAll: «${KEY}» kaliti tiklanmadi —`, e);
  }
});

// ===== Tayyorlov =====

test("Tayyorlov (CEO, API): kalit yoqiladi; mahsulot, kirim 20 dona × 8 000,00, narx 10 000,00, mijoz, kassa", async () => {
  test.setTimeout(120_000);
  const c = await ceo();
  st.flagBefore = (await c.get<FeatureRow[]>("/api/settings/features")).find((r) => r.key === KEY)?.enabled ?? false;
  await setFlag(c, true);
  expect((await c.get<{ features: string[] }>("/api/auth/me")).features, "kalit yoqildi").toContain(KEY);

  const branches = await c.get<{ id: number; name: string }[]>("/api/branches");
  const branch = branches.find((b) => /Toshkent/.test(b.name))!.id;
  const whs = await c.get<Warehouse[]>(`/api/warehouses?branchId=${branch}`);
  const wh = whs.find((w) => /Markaziy ombor/.test(w.name))!;
  const main = wh.zones.find((z) => z.type === "MAIN")!.id; // kirim qatori — saqlash zonasiga (qabul zonasi rad etiladi)

  // Mahsulot: Paracetamol E2E (first-run) birligi va ishlab chiqaruvchisi bilan
  const tpl = (await c.get<{ items: { id: number }[] }>(`/api/products?q=${encodeURIComponent("Paracetamol E2E")}`)).items[0];
  expect(tpl, "first-run mahsuloti").toBeTruthy();
  const t = await c.get<{ manufacturer?: { id: number } | null; unit: { id: number } }>(`/api/products/${tpl!.id}`);
  const product = await c.post<{ id: number }>("/api/products", {
    name: PRODUCT,
    manufacturerId: t.manufacturer?.id ?? null,
    unitId: t.unit.id,
    barcodes: ["4780077700017"],
    controlled: false,
    marked: false,
    prescription: false,
    vatRate: "12",
  });

  // Kirim: qoralama → qabul → oʻtkazish
  let suppliers = (await c.get<{ items: { id: number }[] }>("/api/counterparties?role=SUPPLIER&size=5")).items;
  if (suppliers.length === 0) {
    await c.post("/api/counterparties", { tin: "307777002", name: "Ssenariy-7 Yetkazib beruvchi", customer: false, supplier: true });
    suppliers = (await c.get<{ items: { id: number }[] }>("/api/counterparties?role=SUPPLIER&size=5")).items;
  }
  const kr = await c.post<{ id: number; lines: { id: number }[] }>("/api/receipts", {
    warehouseId: wh.id,
    supplierId: suppliers[0]!.id,
    receiptDate: today(),
    invoiceNumber: "SSN7-F-1",
    paymentType: "TRANSFER",
    prepaid: false,
    lines: [
      { productId: product.id, batchNumber: BATCH, expiryDate: plusYears(2), zoneId: main, qty: IN, bonusQty: 0, price: plain(COST) },
    ],
  });
  await c.post(`/api/receipts/${kr.id}/accept`, { lines: kr.lines.map((l) => ({ lineId: l.id, receivedQty: IN, damagedQty: 0 })) });
  await c.post(`/api/receipts/${kr.id}/post`, { resolution: null });

  // Narx: bazaviy narx turi
  const types = await c.get<{ id: number; base: boolean }[]>("/api/price-types");
  const base = types.find((x) => x.base)!;
  const no = await c.post<{ id: number }>("/api/price-changes", {
    branchId: branch,
    effectiveFrom: today(),
    note: "Ssenariy-7",
    lines: [{ productId: product.id, priceTypeId: base.id, newPrice: plain(PRICE) }],
  });
  await c.post(`/api/price-changes/${no.id}/submit`, {});

  await c.post("/api/counterparties", { tin: CUSTOMER_TIN, name: CUSTOMER, customer: true, supplier: false, kind: "PHARMACY" });
  await c.post("/api/money-accounts", { branchId: branch, kind: "CASH", name: KASSA });

  const i = await ids(c);
  const card = await c.get<Card>(`/api/stock/product-card/${i.product}?branchId=${i.branch}`);
  expect(card.total, "kirim — 20 dona").toBe(IN);
  const line = card.lines.find((l) => l.batch === BATCH && l.qty > 0);
  expect(cents(line?.cost), "partiya tannarxi 8 000,00").toBe(COST);
  await c.dispose();
});

// ===== TK-9: tannarxdan past sotuv =====

test("TK-9 (API): 25% chegirma — narx tannarxdan past; sababsiz va «Boshqa» izohsiz — rad; sabab bilan — Direktor tasdigʻiga (ikki parallel yuborish — bitta)", async () => {
  const c = await ceo();
  const i = await ids(c);
  const draft = await c.post<Order>("/api/orders", draftBody(i, Q_LOW, DISCOUNT));
  expect(cents(draft.total), "2 × 7 500,00").toBe(LOW_SUM);

  const adv = await c.get<Advice>(`/api/orders/${draft.id}/advice`);
  expect(adv.belowCost, "maslahat: tannarxdan past").toBe(true);
  expect([adv.outcome, adv.level], "tasdiq — Direktor").toEqual(["APPROVAL", "DIRECTOR"]);
  expect(adv.errors, "bloklovchi xato yoʻq").toEqual([]);

  const noReason = await c.raw(`/api/orders/${draft.id}/submit`, {});
  expect([noReason.status, problem(noReason).code], "sababsiz — rad").toEqual([400, "order.belowCostReasonRequired"]);
  expect(problem(noReason).detail ?? "", "aniq xabar").toMatch(/Sababini tanlang/);
  const noNote = await c.raw(`/api/orders/${draft.id}/submit`, { belowCostReason: "OTHER", belowCostNote: "   " });
  expect([noNote.status, problem(noNote).code], "«Boshqa» izohsiz — rad").toEqual([400, "order.belowCostNoteRequired"]);
  const badReason = await c.raw(`/api/orders/${draft.id}/submit`, { belowCostReason: "ARZON" });
  expect(badReason.status, "nomaʼlum sabab — rad").toBe(400);
  expect((await c.get<Order>(`/api/orders/${draft.id}`)).status, "rad etilganlardan keyin — hali qoralama").toBe("DRAFT");

  const [s1, s2] = await Promise.all([
    c.raw(`/api/orders/${draft.id}/submit`, { belowCostReason: "PROMO" }),
    c.raw(`/api/orders/${draft.id}/submit`, { belowCostReason: "PROMO" }),
  ]);
  expect([s1, s2].filter(ok).length, `ikki parallel yuborish — bittasi: ${s1.status} ${s2.status}`).toBe(1);
  const loser = [s1, s2].find((r) => !ok(r))!;
  expect(loser.status, `ikkinchisi — 4xx, 500 emas: ${loser.body}`).toBeLessThan(500);

  const sent = await c.get<Order>(`/api/orders/${draft.id}`);
  expect([sent.status, sent.approvalLevel], "Direktor tasdigʻida").toEqual(["PENDING_APPROVAL", "DIRECTOR"]);
  expect(sent.approvalReasons.join(" | "), "sabab tasdiqda koʻrinadi").toMatch(/Tannarxdan past sotuv sababi: Aksiya/);
  expect(sent.approvalReasons.join(" | "), "qator sababi").toMatch(/tannarxdan past/);
  st.low = sent;
  await c.dispose();
});

test("TK-9 (API): tasdiqlash huquqi — ombor mudiri rad; Direktor ikki parallel tasdiq — bitta, navbatga; zahira 2 dona", async () => {
  const c = await ceo();
  const keeper = await as("keeper.1", PASSWORD);
  const k = await keeper.raw(`/api/orders/${st.low!.id}/approve`, {});
  expect(k.status, `ombor mudiri tannarxdan past buyurtmani tasdiqlay olmaydi: ${k.body}`).toBeGreaterThanOrEqual(400);
  expect(k.status).toBeLessThan(500);
  await keeper.dispose();

  const [a1, a2] = await Promise.all([c.raw(`/api/orders/${st.low!.id}/approve`, {}), c.raw(`/api/orders/${st.low!.id}/approve`, {})]);
  expect([a1, a2].filter(ok).length, `ikki parallel tasdiq — bittasi: ${a1.status} ${a2.status}`).toBe(1);
  expect(Math.max(a1.status, a2.status), "ikkinchisi — 4xx, 500 emas").toBeLessThan(500);
  const o = await c.get<Order>(`/api/orders/${st.low!.id}`);
  expect(o.status, "tasdiqlangach — navbatda").toBe("QUEUED");
  expect(cents(o.total), "narx muzlatilgan — 15 000,00").toBe(LOW_SUM);
  st.low = o;
  await c.dispose();
});

test("Oddiy narx (API): chegirmasiz buyurtma bloklanmaydi — sabab soʻralmaydi, darhol navbatga", async () => {
  const c = await ceo();
  const i = await ids(c);
  const draft = await c.post<Order>("/api/orders", draftBody(i, Q_OK));
  const adv = await c.get<Advice>(`/api/orders/${draft.id}/advice`);
  expect([adv.belowCost, adv.outcome], "oddiy narx — tayyor").toEqual([false, "READY"]);
  expect(cents(adv.total)).toBe(OK_SUM);
  const o = await c.post<Order>(`/api/orders/${draft.id}/submit`, {});
  expect(o.status, "sababsiz — navbatga").toBe("QUEUED");
  expect(o.approvalLevel).toBeNull();
  st.ok = await c.get<Order>(`/api/orders/${draft.id}`);
  await c.dispose();
});

// ===== OLIB-RASM: topshirish isboti =====

test("OLIB-RASM (API): isbotsiz, rasmsiz, ismsiz, notoʻgʻri telefon — rad, sotuv yoʻq; toʻgʻri — sotuv + «Yetkazildi» (ikki parallel — bitta sotuv)", async () => {
  test.setTimeout(120_000);
  await toLoading(st.low!.id);
  const c = await ceo();
  const i = await ids(c);
  const id = st.low!.id;
  const url = `/api/trips/pickup/${id}/handover-proof`;

  const old = await c.raw(`/api/trips/pickup/${id}/handover`, {});
  expect([old.status, problem(old).code], "kalit yoqiq — eski (isbotsiz) topshirish yopiq").toEqual([400, "pickup.photoRequired"]);
  const noPhoto = await c.multipart(url, { receiverName: RECEIVER });
  expect([noPhoto.status, problem(noPhoto).code], "rasmsiz — rad").toEqual([400, "pickup.photoRequired"]);
  expect(problem(noPhoto).detail ?? "", "nima qilish kerakligi").toMatch(/Kamida 1 ta rasm/);
  const noName = await c.multipart(url, { photos: photo() });
  expect([noName.status, problem(noName).code], "ismsiz — rad").toEqual([400, "pickup.receiverRequired"]);
  const blankName = await c.multipart(url, { photos: photo(), receiverName: "   " });
  expect([blankName.status, problem(blankName).code], "faqat boʻsh joy — ismsiz").toEqual([400, "pickup.receiverRequired"]);
  const badPhone = await c.multipart(url, { photos: photo(), receiverName: RECEIVER, receiverPhone: "telefon yoʻq" });
  expect([badPhone.status, problem(badPhone).code], "notoʻgʻri telefon — rad").toEqual([400, "pickup.phoneInvalid"]);

  expect(await salesOf(c, i.customer), "rad etilganlardan keyin sotuv yoʻq").toHaveLength(0);
  expect((await c.get<Order>(`/api/orders/${id}`)).status, "hali mijoz kutilmoqda").toBe("LOADING");
  expect((await c.get<Proof>(`/api/trips/pickup/${id}/proof`)).proof, "isbot yoʻq").toBeNull();

  const form = { photos: photo(), receiverName: ` ${RECEIVER} `, receiverPhone: "+998 90 123 45 67" };
  const [h1, h2] = await Promise.all([c.multipart(url, form), c.multipart(url, form)]);
  expect([h1.status, h2.status], `ikki parallel topshirish — ikkalasi bir xil javob: ${h1.body} | ${h2.body}`).toEqual([200, 200]);
  const sale1 = (JSON.parse(h1.body) as { sale: string }).sale;
  expect((JSON.parse(h2.body) as { sale: string }).sale, "ikkinchisi — oʻsha sotuv").toBe(sale1);
  const again = await c.multipart(url, form);
  expect([again.status, (JSON.parse(again.body) as { sale: string }).sale], "keyin yana — oʻsha sotuv").toEqual([200, sale1]);

  const sales = await salesOf(c, i.customer);
  expect(
    sales.map((s) => s.number),
    "bitta sotuv",
  ).toEqual([sale1]);
  const o = await c.get<Order>(`/api/orders/${id}`);
  expect(o.status, "«Yetkazildi»").toBe("DELIVERED");
  const p = (await c.get<Proof>(`/api/trips/pickup/${id}/proof`)).proof;
  expect(p, "isbot yozildi").not.toBeNull();
  expect([p!.sale, p!.receiverName, p!.receiverPhone], "isbot: sotuv, kim (boʻsh joysiz), telefon").toEqual([
    sale1,
    RECEIVER,
    "+998 90 123 45 67",
  ]);
  expect(
    p!.photos.filter((x) => x.kind === "PHOTO"),
    "bitta rasm (takrorlar qoʻshilmagan)",
  ).toHaveLength(1);
  st.lowSale = sale1;
  await c.dispose();
});

test("OLIB-RASM (UI, CEO): «Mijozga topshirish» — rasmsiz va ismsiz xato; rasm + ism bilan «Topshirish» ikki marta — bitta sotuv; kartada «Topshirish isboti»", async ({
  page,
}) => {
  test.setTimeout(150_000);
  await toLoading(st.ok!.id);
  await loginHome(page, CEO_LOGIN, CEO_PASSWORD);
  await page.goto("/shipments");
  const card = page.locator("li").filter({ hasText: CUSTOMER }).filter({ hasText: st.ok!.number });
  await card.getByRole("button", { name: "Mijozga topshirish" }).click();
  const dlg = page.getByRole("dialog", { name: "Mijozga topshirish" });
  await expect(dlg).toBeVisible();
  await dlg.getByRole("button", { name: "Topshirish", exact: true }).click();
  await expect(dlg.getByText("Topshirish rasmi yoʻq — kamida 1 ta rasm oling.")).toBeVisible();
  await expect(dlg.getByText("Olib ketayotgan odamning ismini yozing.")).toBeVisible();

  const c = await ceo();
  expect((await c.get<Order>(`/api/orders/${st.ok!.id}`)).status, "xato — topshirilmadi").toBe("LOADING");

  await dlg.locator('input[type="file"]').setInputFiles(photo("olib-ketish.png"));
  await expect(dlg.getByRole("img", { name: "Topshirish rasmi 1" })).toBeVisible();
  await field(dlg, "Kim olib ketdi").fill(RECEIVER);
  await dlg.getByRole("button", { name: "Topshirish", exact: true }).dblclick();
  await expect(page.getByText("Mijoz olib ketdi").first()).toBeVisible();
  await expect(dlg).toBeHidden();

  const i = await ids(c);
  const o = await c.get<Order>(`/api/orders/${st.ok!.id}`);
  expect(o.status, "«Yetkazildi»").toBe("DELIVERED");
  const sales = await salesOf(c, i.customer);
  expect(sales.length, "jami ikki sotuv (har buyurtmaga bitta)").toBe(2);
  st.okSale = sales.map((s) => s.number).find((n) => n !== st.lowSale);
  expect(st.okSale, "UI topshirish sotuvi").toBeTruthy();
  await c.dispose();

  await page.goto(`/orders/${st.ok!.id}`);
  const proof = page.getByRole("region", { name: "Topshirish isboti" });
  await expect(proof).toBeVisible();
  await expect(proof.getByText("Oʻzi olib ketdi")).toBeVisible();
  await expect(proof.getByText(RECEIVER)).toBeVisible();
  await expect(proof.getByText(st.okSale!)).toBeVisible();
  await expect(proof.getByText(money(OK_SUM))).toBeVisible();
  await expect(proof.getByRole("img", { name: "Topshirish rasmi 1" })).toHaveCount(1);
});

// ===== Ataylab =====

test("Ataylab (API): miqdor 0 va juda katta, chegirma 100% — rad, buyurtma yaratilmaydi; toʻlov 0, juda katta, «1,005» — rad; «7 500,50» — 7 500,50", async () => {
  const c = await ceo();
  const i = await ids(c);
  const list = async () => (await c.get<{ total: number }>(`/api/orders?customerId=${i.customer}&size=1`)).total;
  const before = await list();
  for (const qty of [0, -1, 2_147_483_648, 1_000_000_000]) {
    const r = await c.raw("/api/orders", draftBody(i, qty));
    expect(r.status, `miqdor ${qty}: ${r.body}`).toBe(400);
  }
  for (const d of ["100", "-5", "12.345"]) {
    const r = await c.raw("/api/orders", draftBody(i, 1, d));
    expect(r.status, `chegirma ${d}: ${r.body}`).toBe(400);
  }
  expect(await list(), "yangi buyurtma yoʻq").toBe(before);

  const pay = (amount: string) =>
    c.raw("/api/payments/customer", { branchId: i.branch, customerId: i.customer, accountId: i.kassa, amount });
  for (const bad of ["0", "0,00", "-100", "10000000000000000", "99999999999999999999,99", "1,005", "12,5,0", "1.250.000,50", ""]) {
    const r = await pay(bad);
    expect(r.status, `summa «${bad}»: ${r.body}`).toBe(400);
  }
  const d = await c.post<{ id: number; amount: string }>("/api/payments/customer", {
    branchId: i.branch,
    customerId: i.customer,
    accountId: i.kassa,
    amount: PAY_TYPED,
  });
  expect(cents(d.amount), "«7 500,50» → 7 500,50 (tiyinigacha)").toBe(PAY);
  const [p1, p2] = await Promise.all([c.raw(`/api/payments/customer/${d.id}/post`, {}), c.raw(`/api/payments/customer/${d.id}/post`, {})]);
  expect([p1, p2].filter(ok).length, `ikki marta «Tasdiqlash» — kamida bittasi: ${p1.status} ${p2.status}`).toBeGreaterThanOrEqual(1);
  expect(Math.max(p1.status, p2.status), "500 emas").toBeLessThan(500);
  const all = await c.get<{ id: number; status: string; amount: string }[]>(
    `/api/payments/customer?branchId=${i.branch}&customerId=${i.customer}`,
  );
  const posted = all.filter((x) => x.status === "POSTED");
  expect(
    posted.map((x) => cents(x.amount)),
    "bitta oʻtkazilgan toʻlov",
  ).toEqual([PAY]);
  await c.dispose();
});

// ===== SOLISHTIRISH =====

test("SOLISHTIRISH (API, tiyinigacha): qoldiq = jurnal = /api/stock; qarz = sotuvlar − toʻlov; kassa; savdo va qarz hisobotlari", async () => {
  const c = await ceo();
  const i = await ids(c);
  const d = today();

  // 1) Qoldiq = jurnal
  const card = await c.get<Card>(`/api/stock/product-card/${i.product}`);
  expect(
    card.moves.reduce((s, m) => s + m.in - m.out, 0),
    "jurnal yigʻindisi = qoldiq",
  ).toBe(card.total);
  expect(card.total, "20 kirim − 2 − 3 sotuv").toBe(IN - Q_LOW - Q_OK);
  const stock = await c.get<{ items: { productId: number; qty: number }[] }>(
    `/api/stock?branchId=${i.branch}&q=${encodeURIComponent("Ssenariy-7")}&size=100`,
  );
  expect(
    stock.items.filter((r) => r.productId === i.product).reduce((s, r) => s + r.qty, 0),
    "/api/stock = kartochka",
  ).toBe(card.total);
  // Hujjat turi boʻyicha sof harakat: ichki koʻchirishlar (yigʻish zonasi va h.k.) 0 ga teng, kirim +20, sotuv −5 (takroriy topshirish yozmagan)
  const net = new Map<string, number>();
  for (const m of card.moves) net.set(m.docType, (net.get(m.docType) ?? 0) + m.in - m.out);
  const nonZero = [...net.entries()]
    .filter(([, v]) => v !== 0)
    .map(([, v]) => v)
    .sort((a, b) => a - b);
  expect(nonZero, `hujjat turlari boʻyicha sof harakat: ${JSON.stringify([...net.entries()])}`).toEqual([-(Q_LOW + Q_OK), IN]);

  // 2) Mijoz qarzi = sotuvlar − toʻlov (akt sverka)
  type Act = { opening: string; closing: string; debitTotal: string; creditTotal: string; lines: { debit: string; credit: string }[] };
  const act = await c.get<Act>(`/api/debts/customers/${i.customer}/act?branchId=${i.branch}&from=${RUN_DAY}&to=${d}`);
  const debit = act.lines.reduce((s, l) => s + cents(l.debit), 0n);
  const credit = act.lines.reduce((s, l) => s + cents(l.credit), 0n);
  expect(cents(act.opening)).toBe(0n);
  expect(debit, "akt: debet qatorlari = jami").toBe(cents(act.debitTotal));
  expect(credit, "akt: kredit qatorlari = jami").toBe(cents(act.creditTotal));
  expect(cents(act.debitTotal), "akt: sotuvlar 15 000,00 + 30 000,00").toBe(LOW_SUM + OK_SUM);
  expect(cents(act.creditTotal), "akt: toʻlov 7 500,50").toBe(PAY);
  expect(cents(act.closing), "akt: yakuniy = debet − kredit").toBe(DEBT);

  // 3) Qarz hisoboti
  type Debt = { rows: { counterpartyId: number; buckets: { debt: string; advance: string } }[] };
  const debts = await c.get<Debt>(`/api/debts/customers?branchId=${i.branch}`);
  const row = debts.rows.find((r) => r.counterpartyId === i.customer);
  expect(row, "qarz hisobotida mijoz bor").toBeTruthy();
  expect([cents(row!.buckets.debt), cents(row!.buckets.advance)], "qarz hisoboti = akt").toEqual([DEBT, 0n]);

  // 4) Kassa = tushum − chiqim
  type Statement = { opening: string; income: string; expense: string; closing: string; moves: { amount: string }[] };
  const stm = await c.get<Statement>(`/api/money-accounts/${i.kassa}/statement?from=${RUN_DAY}&to=${d}`);
  expect([cents(stm.opening), cents(stm.income), cents(stm.expense)], "kassa: 0 + 7 500,50 − 0").toEqual([0n, PAY, 0n]);
  expect(
    stm.moves.reduce((s, m) => s + cents(m.amount), 0n),
    "harakatlar = tushum − chiqim",
  ).toBe(PAY);
  expect(cents(stm.closing)).toBe(PAY);
  const accounts = await c.get<{ id: number; balance: string }[]>(`/api/money-accounts?branchId=${i.branch}`);
  expect(cents(accounts.find((x) => x.id === i.kassa)?.balance), "kassa qoldigʻi = koʻchirma").toBe(PAY);

  // 5) Savdo hisoboti
  type Row = { name: string; sales: string; returns: string; net: string };
  const sales = await c.get<{ rows: Row[] }>(`/api/reports/sales?branchId=${i.branch}&from=${RUN_DAY}&to=${d}&groupBy=CUSTOMER`);
  const srow = sales.rows.find((r) => r.name === CUSTOMER);
  expect(srow, "savdo hisobotida mijoz bor").toBeTruthy();
  expect([cents(srow!.sales), cents(srow!.returns), cents(srow!.net)], "savdo = 45 000,00").toEqual([
    LOW_SUM + OK_SUM,
    0n,
    LOW_SUM + OK_SUM,
  ]);
  await c.dispose();
});

// ===== Ikki marta bosish (UI) — oxirida, zanjir raqamlariga taʼsir qilmaydi (qoralama qoldiq va qarzga tegmaydi) =====

test("Ataylab (UI): yangi buyurtmada «Qoralamani saqlash» ikki marta bosiladi — bitta qoralama", async ({ page }) => {
  const c = await ceo();
  const i = await ids(c);
  const drafts = async () =>
    (await c.get<{ items: { id: number }[] }>(`/api/orders?customerId=${i.customer}&status=DRAFT&size=50`)).items.map((x) => x.id);
  const before = await drafts();

  await loginHome(page, CEO_LOGIN, CEO_PASSWORD);
  await page.goto("/orders");
  await page.getByRole("button", { name: "Yangi buyurtma" }).first().click();
  await searchPick(page, "Mijoz", "Ssenariy-7", new RegExp(CUSTOMER));
  await choose(page, "Joʻnatiladigan ombor", /Markaziy ombor/);
  await choose(page, "Toʻlov turi", /^Naqd/);
  await searchPick(page, "Mahsulot", "Ssenariy-7", /Ssenariy-7 Siprofloksatsin/);
  await field(page, "Miqdor").first().fill("1");
  await page.getByRole("button", { name: "Qator qoʻshish" }).click();
  await page.getByRole("button", { name: "Qoralamani saqlash" }).dblclick();
  await expect(page.getByText("Qoralama saqlandi").first()).toBeVisible();
  await expect(page).toHaveURL(/\/orders\/\d+/);
  await expect
    .poll(async () => (await drafts()).length, { message: "ikki marta bosish — bitta qoralama", timeout: 5_000 })
    .toBe(before.length + 1);
  for (const id of (await drafts()).filter((x) => !before.includes(x))) {
    await c.post(`/api/orders/${id}/cancel`, { reason: "Ssenariy-7: ikki marta bosish sinovi" });
  }
  await c.dispose();
});
