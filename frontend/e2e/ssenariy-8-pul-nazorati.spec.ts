import { expect, request, test, type APIRequestContext, type Page } from "@playwright/test";
import { RUN_DAY, tashkentDay } from "./run-day";

/**
 * Sinovchi xodim — 8-ssenariy: «Pul nazorati» (AI2, `/money-alerts`) haqiqiy zanjir orqali, «Yangi imkoniyatlar» kaliti YOQILGAN.
 *
 * Holatlar (faqat oddiy hujjatlar bilan, toʻgʻridan-toʻgʻri bazaga yozilmaydi):
 *  - BIG_DISCOUNT: chegara Sozlamalarda 10 → 12 % qilinadi; 15 % (3 dona, yetkaziladi) va aynan 12 % (2 dona) — ogohlantirish,
 *    11,99 % — yoʻq. Summa = Σ miqdor × (roʻyxat narxi − sotuv narxi).
 *  - DEBT_OVERDUE: «E2E Samarqand» filialida boshlangʻich qarz (BQ, muddati 45 kun oldin) − avans toʻlov («250 000,25») — FIFO dan
 *    keyin qolgan 1 000 000,25, 45 kun. Toshkentdagi bugungi sotuv qarzi — ogohlantirish emas (muddati oʻtmagan).
 *  - PRICE_OFF: toza zanjirda (narx turi mijozniki, chegirma roʻyxat narxidan) — chiqmasligi kerak.
 *  - CASH_UNHANDED: chegarasi kamida 1 kun (`DAY` 1–365) — e2e da vaqtni surib boʻlmaydi, shuning uchun bu yerda sinalmaydi.
 *
 * Aniqlash faqat fon tekshiruvida (`MoneyAlertJob`, har 15 daqiqada :07/:22/:37/:52) — test keyingi tekshiruvni kutadi (≤ 16 daqiqa).
 * Shuning uchun fayl alohida CI guruhida (`E2E_GROUP=pul`: first-run + shu fayl) — «zanjir» guruhi 25 daqiqadan oshmasin.
 *
 * Tekshiriladi: roʻyxatda tur, kim, hujjat, summa (tiyinigacha), kun, foiz; «Koʻrildi» — faqat belgi (qayta/ikki marta/ikki tab —
 * bitta vaqt, boshqa hech narsa oʻzgarmaydi); filial filtri (API va UI); ruxsatsiz rollar (Operator, Kassir, Ombor mudiri) — API 403,
 * sahifa «Ruxsat yoʻq», menyuda yoʻq; Direktor koʻradi; bosh sahifa nishoni = yangi ogohlantirishlar soni; kalit oʻchiq — 403
 * `feature.off`, sahifa/menyu/nishon yoʻq. Oxirida SOLISHTIRISH: qoldiq = jurnal, qarz = hujjatlar − toʻlovlar, kassa = tushum −
 * chiqim, qarz va savdo hisobotlari = shu raqamlar = ogohlantirish summasi — tiyinigacha.
 *
 * Kalit va chegara oxirida (yiqilsa ham, afterAll) oldingi holatiga qaytariladi.
 */
test.describe.configure({ mode: "serial" });

const BASE = process.env.E2E_BASE_URL ?? "http://localhost:3000";
const CEO_LOGIN = process.env.E2E_CEO_LOGIN ?? "ceo";
const CEO_PASSWORD = "Yangi-CEO-parol-2026";
const OPERATOR_PASSWORD = "Operator-parol-2026";
const PASSWORD = "Rol-parol-2026";
const TEMP_PASSWORD = "Vaqtincha-parol-2026";
const KEY = "new_features";
const B_NAME = "E2E Samarqand";

const PRODUCT = "Ssenariy-8 Azitromitsin 250 mg";
const CUSTOMER_A = "Ssenariy-8 Nazorat Dorixona";
const CUSTOMER_B = "Ssenariy-8 Samarqand Apteka";
const KASSA_A = "Ssenariy-8 kassa";
const KASSA_B = "Ssenariy-8 Samarqand kassa";
const BATCH = "SSN8-0001";
const RECEIVER = "Laziz Nazoratov";

const KEEPER = { login: "keeper.s8", first: "Komil", last: "Sakkizov", role: "WAREHOUSE_MANAGER", phone: "918880001" };
const PICKER = { login: "picker.s8", first: "Pirmat", last: "Sakkizov", role: "PICKER", phone: "918880002" };
const MARKER = { login: "marker.s8", first: "Malohat", last: "Sakkizova", role: "MARKER", phone: "918880005" };
const CASHIER = { login: "cashier.s8", first: "Kamola", last: "Sakkizova", role: "CASHIER", phone: "918880003" };
const DIRECTOR = { login: "director.s8", first: "Doniyor", last: "Sakkizov", role: "DIRECTOR", phone: "918880004" };

// ===== Kutilgan raqamlar (tiyin / dona) =====
const IN = 20;
const COST = 800_000n; // 8 000,00
const PRICE = 1_000_000n; // 10 000,00 — bazaviy narx
const PCT_LIMIT = "12"; // Sozlamalar → Pul: «Katta chegirma» chegarasi (standart 10)
const Q1 = 3; // 15 % — yetkaziladi
const Q2 = 2; // aynan 12 % — tasdiqda qoladi
const Q3 = 1; // 11,99 % — chegaradan past
const P1 = 850_000n; // 10 000,00 − 15 %
const SALE_A = P1 * BigInt(Q1); // 25 500,00
const DISC1 = (PRICE - P1) * BigInt(Q1); // 4 500,00
const DISC2 = 120_000n * BigInt(Q2); // 2 400,00
const PAY_A = 500_000n; // «5 000» — Toshkent
const PAY_A_TYPED = "5 000";
const BQ_B = 125_000_050n; // 1 250 000,50 — boshlangʻich qarz (Samarqand)
const PAY_B = 25_000_025n; // «250 000,25» — avans, keyin BQ ga FIFO
const PAY_B_TYPED = "250 000,25";
const DEBT_B = BQ_B - PAY_B; // 1 000 000,25
const OVERDUE_DAYS = 45;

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

/** Ekrandagi pul: «1 000 000,25» (minglar — U+00A0). */
function money(c: bigint): string {
  const neg = c < 0n;
  const a = neg ? -c : c;
  const int = (a / 100n).toString().replace(/\B(?=(\d{3})+(?!\d))/g, "\u00a0");
  return `${neg ? "-" : ""}${int},${(a % 100n).toString().padStart(2, "0")}`;
}

function today(): string {
  return new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Tashkent" }).format(new Date());
}

/** `YYYY-MM-DD` ± kun (kalendar boʻyicha, vaqt mintaqasiz). */
function shiftDay(day: string, delta: number): string {
  const [y, m, d] = day.split("-").map(Number);
  return new Date(Date.UTC(y!, m! - 1, d! + delta)).toISOString().slice(0, 10);
}

function daysBetween(from: string, to: string): number {
  const ms = (s: string) => {
    const [y, m, d] = s.split("-").map(Number);
    return Date.UTC(y!, m! - 1, d!);
  };
  return Math.round((ms(to) - ms(from)) / 86_400_000);
}

function field(page: Page, label: string) {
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
  async function rawGet(url: string): Promise<Raw> {
    const g = await ctx.get(url);
    return { status: g.status(), body: await g.text() };
  }
  async function get<T>(url: string): Promise<T> {
    const g = await rawGet(url);
    expect(g.status, `${login} GET ${url}: ${g.body}`).toBe(200);
    return JSON.parse(g.body) as T;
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
  return { get, rawGet, post, raw, multipart, dispose: () => ctx.dispose() };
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

type FeatureRow = { key: string; enabled: boolean };
async function flagOf(api: Api): Promise<boolean> {
  return (await api.get<FeatureRow[]>("/api/settings/features")).find((r) => r.key === KEY)?.enabled ?? false;
}
async function setFlag(api: Api, enabled: boolean) {
  if ((await flagOf(api)) === enabled) return;
  await api.post(`/api/settings/features/${KEY}`, { enabled }, "put");
}

type SettingsView = { values: { key: string; value: string }[] };
async function settingValue(api: Api, key: string): Promise<string | undefined> {
  return (await api.get<SettingsView>("/api/settings")).values.find((v) => v.key === key)?.value;
}

type Zone = { id: number; type: string };
type Warehouse = { id: number; name: string; zones: Zone[] };
type Ids = {
  a: number;
  b: number;
  warehouse: number;
  product: number;
  customerA: number;
  customerB: number;
  kassaA: number;
  kassaB: number;
};

async function ids(c: Api): Promise<Ids> {
  const branches = await c.get<{ id: number; name: string }[]>("/api/branches");
  const a = branches.find((x) => /Toshkent/.test(x.name))?.id;
  const b = branches.find((x) => x.name === B_NAME)?.id;
  const whs = a ? await c.get<Warehouse[]>(`/api/warehouses?branchId=${a}`) : [];
  const products = await c.get<{ items: { id: number; name: string }[] }>(`/api/products?q=${encodeURIComponent("Ssenariy-8")}`);
  const cps = await c.get<{ items: { id: number; name: string }[] }>(
    `/api/counterparties?role=CUSTOMER&q=${encodeURIComponent("Ssenariy-8")}`,
  );
  const accA = a ? await c.get<{ id: number; name: string }[]>(`/api/money-accounts?branchId=${a}`) : [];
  const accB = b ? await c.get<{ id: number; name: string }[]>(`/api/money-accounts?branchId=${b}`) : [];
  const out = {
    a,
    b,
    warehouse: whs.find((w) => /Markaziy ombor/.test(w.name))?.id,
    product: products.items.find((p) => p.name === PRODUCT)?.id,
    customerA: cps.items.find((x) => x.name === CUSTOMER_A)?.id,
    customerB: cps.items.find((x) => x.name === CUSTOMER_B)?.id,
    kassaA: accA.find((x) => x.name === KASSA_A)?.id,
    kassaB: accB.find((x) => x.name === KASSA_B)?.id,
  };
  for (const [k, v] of Object.entries(out)) expect(v, `tayyorlov: ${k}`).toBeTruthy();
  return out as Ids;
}

async function newEmployee(c: Api, branch: number, e: typeof KEEPER, extra: Record<string, unknown> = {}) {
  const emp = await c.post<{ id: number }>("/api/employees", {
    branchId: branch,
    firstName: e.first,
    lastName: e.last,
    fullName: `${e.first} ${e.last}`,
    login: e.login,
    phone: e.phone,
    roleCode: e.role,
    temporaryPassword: TEMP_PASSWORD,
    ...extra,
  });
  const u = await as(e.login, TEMP_PASSWORD);
  await u.post("/api/auth/password", { currentPassword: TEMP_PASSWORD, newPassword: PASSWORD });
  await u.dispose();
  return emp.id;
}

type Order = { id: number; number: string; status: string; total: string; lines: { id: number }[] };

function orderBody(i: Ids, qty: number, discountPct?: string) {
  return {
    warehouseId: i.warehouse,
    customerId: i.customerA,
    deliveryType: "PICKUP",
    paymentType: "TRANSFER",
    lines: [discountPct === undefined ? { productId: i.product, qty } : { productId: i.product, qty, discountPct }],
  };
}

/** Navbatdagi «Oʻzi olib ketadi» buyurtma: vaqt → yigʻish → (markirovka) → tekshiruv → yuk xati (LOADING). */
async function toLoading(c: Api, i: Ids, orderId: number) {
  const keeper = await as(KEEPER.login, PASSWORD);
  await keeper.post(`/api/orders/${orderId}/time`, { pickMinutes: 15, markMinutes: 10 });
  const pickers = await keeper.get<{ id: number; name: string }[]>(`/api/orders/pickers?branchId=${i.a}`);
  const picker = pickers.find((p) => p.name.includes(PICKER.first));
  expect(picker, `${PICKER.login} yigʻuvchilar roʻyxatida: ${JSON.stringify(pickers)}`).toBeTruthy();
  await keeper.post(`/api/orders/${orderId}/assign-picker`, { pickerId: picker!.id, reason: "Ssenariy-8 sinovi" });
  const pk = await as(PICKER.login, PASSWORD);
  const picking = await pk.post<Order>(`/api/orders/${orderId}/pick/start`);
  await pk.post(`/api/orders/${orderId}/pick/finish`, { lines: picking.lines.map((l) => ({ lineId: l.id })) });
  await pk.dispose();
  const after = await keeper.get<Order>(`/api/orders/${orderId}`);
  if (after.status === "MARKING") {
    // Markirovka bosqichi kompaniya sozlamasiga koʻra (markirovkasiz mahsulotda ham) — kodsiz tasdiqlanadi
    const mk = await as(MARKER.login, PASSWORD);
    const work = await mk.post<{ unmarkedLines: { lineId: number }[] }>(`/api/marking/orders/${orderId}/start`);
    await mk.post(`/api/marking/orders/${orderId}/confirm`, { lineIds: work.unmarkedLines.map((l) => l.lineId) });
    await mk.post(`/api/marking/orders/${orderId}/finish`, { verified: false });
    await mk.dispose();
  }
  await keeper.post(`/api/orders/${orderId}/check`, { checkedLines: after.lines.map((l) => l.id), places: 1 });
  await keeper.dispose();
  await c.post("/api/trips/pickup", { orderId });
  expect((await c.get<Order>(`/api/orders/${orderId}`)).status, "yuk xati yozildi — mijoz kutilmoqda").toBe("LOADING");
}

type Alert = {
  id: number;
  branchId: number;
  branchName: string;
  kind: "DEBT_OVERDUE" | "CASH_UNHANDED" | "BIG_DISCOUNT" | "PRICE_OFF";
  subjectType: string;
  subjectId: number;
  subjectName: string | null;
  docNumber: string | null;
  amount: string | null;
  days: number | null;
  pct: string | null;
  priorCount: number;
  detectedAt: string;
  seenAt: string | null;
  reason: string | null;
};
type AlertList = { items: Alert[]; newByKind: Record<string, number>; newTotal: number };

async function alerts(c: Api, query = "status=ALL"): Promise<AlertList> {
  return c.get<AlertList>(`/api/money-alerts?${query}`);
}

const PNG = Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==", "base64");

type DebtRow = {
  counterpartyId: number;
  maxOverdueDays: number;
  buckets: { debt: string; advance: string; overdue: string; d31to60: string };
};

/** «Koʻrildi» faqat belgi: pul, qoldiq, buyurtmalar va ogohlantirish qiymatlari surati. */
async function snapshot(c: Api, i: Ids): Promise<string> {
  const out: string[] = [];
  for (const [b, cp] of [
    [i.a, i.customerA],
    [i.b, i.customerB],
  ] as const) {
    const d = await c.get<{ rows: DebtRow[] }>(`/api/debts/customers?branchId=${b}`);
    const r = d.rows.find((x) => x.counterpartyId === cp);
    // Kun (maxOverdueDays, ogohlantirish days) yozilmaydi — u bugungi sanadan hisoblanadi va tun yarmida oʻzgaradi
    out.push(`qarz:${b}:${r?.buckets.debt}/${r?.buckets.advance}/${r?.buckets.overdue}`);
    const acc = await c.get<{ id: number; balance: string }[]>(`/api/money-accounts?branchId=${b}`);
    for (const x of acc) out.push(`hisob:${x.id}:${x.balance}`);
  }
  const card = await c.get<{ total: number }>(`/api/stock/product-card/${i.product}`);
  out.push(`qoldiq:${card.total}`);
  for (const o of [st.o1, st.o2, st.o3]) {
    const x = await c.get<Order>(`/api/orders/${o!.id}`);
    out.push(`buyurtma:${x.number}:${x.status}:${x.total}`);
  }
  for (const a of (await alerts(c)).items) out.push(`ogoh:${a.id}:${a.kind}:${a.amount}:${a.pct}:${a.docNumber}`);
  return out.join("\n");
}

const st: {
  flagBefore?: boolean;
  pctBefore?: string;
  o1?: Order;
  o2?: Order;
  o3?: Order;
  bq?: string;
  /** BQ qatori muddati (`YYYY-MM-DD`, Toshkent) — kutilgan kun shundan va aniqlash kunidan */
  due?: string;
  /** BQ yuborilishidan oldingi vaqt (ms) — aniqlash vaqti undan oldin boʻlmaydi */
  t0?: number;
  dataReadyAt?: number;
  disc1?: Alert;
  disc2?: Alert;
  debt?: Alert;
} = {};

test.afterAll(async () => {
  // Yiqilsa ham: kalit va chegara ssenariydan oldingi holatiga. Bu yerdagi xato asl xatoni koʻmmasligi uchun faqat logga.
  try {
    const c = await ceo();
    try {
      if (st.pctBefore !== undefined) await c.raw("/api/settings", { values: { aiDiscountPct: st.pctBefore } }, "put");
      await setFlag(c, st.flagBefore ?? false);
    } finally {
      await c.dispose();
    }
  } catch (e) {
    console.warn("ssenariy-8 afterAll: kalit/chegara tiklanmadi —", e);
  }
});

// ===== Tayyorlov =====

test("Tayyorlov (CEO, API): kalit yoqiladi; xodimlar, mahsulot, kirim 20 × 8 000,00, narx 10 000,00, ikki mijoz, ikki kassa", async () => {
  test.setTimeout(150_000);
  const c = await ceo();
  st.flagBefore = await flagOf(c);
  await setFlag(c, true);
  expect((await c.get<{ features: string[] }>("/api/auth/me")).features, "kalit yoqildi").toContain(KEY);

  const branches = await c.get<{ id: number; name: string }[]>("/api/branches");
  const a = branches.find((b) => /Toshkent/.test(b.name))!.id;
  const b = branches.find((x) => x.name === B_NAME)?.id;
  expect(b, "first-run «E2E Samarqand» filialini yaratadi").toBeTruthy();
  const wh = (await c.get<Warehouse[]>(`/api/warehouses?branchId=${a}`)).find((w) => /Markaziy ombor/.test(w.name))!;
  const main = wh.zones.find((z) => z.type === "MAIN")!.id;

  const kassaA = await c.post<{ id: number }>("/api/money-accounts", { branchId: a, kind: "CASH", name: KASSA_A });
  await c.post("/api/money-accounts", { branchId: b, kind: "CASH", name: KASSA_B });
  await newEmployee(c, a, KEEPER);
  await newEmployee(c, a, PICKER);
  await newEmployee(c, a, MARKER);
  const cashier = await newEmployee(c, a, CASHIER, { cashAccountIds: [kassaA.id] });
  await c.post(`/api/money-accounts/${kassaA.id}/cashier`, { cashierId: cashier }, "put");
  await newEmployee(c, a, DIRECTOR);

  const tpl = (await c.get<{ items: { id: number }[] }>(`/api/products?q=${encodeURIComponent("Paracetamol E2E")}`)).items[0];
  expect(tpl, "first-run mahsuloti").toBeTruthy();
  const t = await c.get<{ manufacturer?: { id: number } | null; unit: { id: number } }>(`/api/products/${tpl!.id}`);
  const product = await c.post<{ id: number }>("/api/products", {
    name: PRODUCT,
    manufacturerId: t.manufacturer?.id ?? null,
    unitId: t.unit.id,
    barcodes: ["4780088800018"],
    controlled: false,
    marked: false,
    prescription: false,
    vatRate: "12",
  });

  let suppliers = (await c.get<{ items: { id: number }[] }>("/api/counterparties?role=SUPPLIER&size=5")).items;
  if (suppliers.length === 0) {
    await c.post("/api/counterparties", { tin: "308888009", name: "Ssenariy-8 Yetkazib beruvchi", customer: false, supplier: true });
    suppliers = (await c.get<{ items: { id: number }[] }>("/api/counterparties?role=SUPPLIER&size=5")).items;
  }
  const kr = await c.post<{ id: number; lines: { id: number }[] }>("/api/receipts", {
    warehouseId: wh.id,
    supplierId: suppliers[0]!.id,
    receiptDate: today(),
    invoiceNumber: "SSN8-F-1",
    paymentType: "TRANSFER",
    prepaid: false,
    lines: [
      {
        productId: product.id,
        batchNumber: BATCH,
        expiryDate: shiftDay(today(), 730),
        zoneId: main,
        qty: IN,
        bonusQty: 0,
        price: plain(COST),
      },
    ],
  });
  await c.post(`/api/receipts/${kr.id}/accept`, { lines: kr.lines.map((l) => ({ lineId: l.id, receivedQty: IN, damagedQty: 0 })) });
  await c.post(`/api/receipts/${kr.id}/post`, { resolution: null });

  const base = (await c.get<{ id: number; base: boolean }[]>("/api/price-types")).find((x) => x.base)!;
  const no = await c.post<{ id: number }>("/api/price-changes", {
    branchId: a,
    effectiveFrom: today(),
    note: "Ssenariy-8",
    lines: [{ productId: product.id, priceTypeId: base.id, newPrice: plain(PRICE) }],
  });
  await c.post(`/api/price-changes/${no.id}/submit`, {});

  await c.post("/api/counterparties", { tin: "308888001", name: CUSTOMER_A, customer: true, supplier: false, kind: "PHARMACY" });
  await c.post("/api/counterparties", { tin: "308888002", name: CUSTOMER_B, customer: true, supplier: false, kind: "PHARMACY" });

  const i = await ids(c);
  const card = await c.get<{ total: number }>(`/api/stock/product-card/${i.product}?branchId=${i.a}`);
  expect(card.total, "kirim — 20 dona").toBe(IN);
  await c.dispose();
});

// ===== Chegara (Sozlamalar → Pul) =====

test("Sozlamalar (API): «Katta chegirma» chegarasi — 0, 101, «12.5», boʻsh — rad; 12 — saqlanadi", async () => {
  const c = await ceo();
  st.pctBefore = await settingValue(c, "aiDiscountPct");
  expect(st.pctBefore, "standart chegara (AI2-reja: 10 %)").toBe("10");
  for (const bad of ["0", "101", "12.5", "", "-1", "abc"]) {
    const r = await c.raw("/api/settings", { values: { aiDiscountPct: bad } }, "put");
    expect(r.status, `aiDiscountPct «${bad}»: ${r.body}`).toBe(400);
  }
  const r0 = await c.raw("/api/settings", { values: { aiDebtOverdueDays: "0" } }, "put");
  expect(r0.status, `aiDebtOverdueDays 0 — rad (1–365): ${r0.body}`).toBe(400);
  expect(await settingValue(c, "aiDiscountPct"), "rad etilganlardan keyin — oʻzgarmadi").toBe("10");
  expect(await settingValue(c, "aiDebtOverdueDays"), "qarz chegarasi — standart 30").toBe("30");
  await c.post("/api/settings", { values: { aiDiscountPct: PCT_LIMIT } }, "put");
  expect(await settingValue(c, "aiDiscountPct")).toBe(PCT_LIMIT);
  await c.dispose();
});

// ===== Holatlarni yaratish (zanjir) =====

test("Buyurtmalar (API): 11,99 % va 12 % — tasdiqda; 15 % — tasdiq → yigʻish → topshirish (sotuv 25 500,00); toʻlov «5 000»", async () => {
  test.setTimeout(150_000);
  const c = await ceo();
  const i = await ids(c);

  const submit = async (qty: number, pct: string) => {
    const d = await c.post<Order>("/api/orders", orderBody(i, qty, pct));
    await c.post(`/api/orders/${d.id}/submit`, {});
    return c.get<Order>(`/api/orders/${d.id}`);
  };
  st.o3 = await submit(Q3, "11.99");
  st.o2 = await submit(Q2, "12");
  st.o1 = await submit(Q1, "15");
  for (const o of [st.o3, st.o2, st.o1]) expect(o.status, `${o.number}: 5 % dan ortiq chegirma — tasdiqda`).toBe("PENDING_APPROVAL");
  expect(cents(st.o1.total), "3 × 8 500,00").toBe(SALE_A);
  expect(cents(st.o2.total), "2 × 8 800,00").toBe(2n * (PRICE - 120_000n));

  await c.post(`/api/orders/${st.o1.id}/approve`, {});
  expect((await c.get<Order>(`/api/orders/${st.o1.id}`)).status).toBe("QUEUED");
  await toLoading(c, i, st.o1.id);
  const h = await c.multipart(`/api/trips/pickup/${st.o1.id}/handover-proof`, {
    photos: { name: "s8.png", mimeType: "image/png", buffer: PNG },
    receiverName: RECEIVER,
  });
  expect(h.status, `topshirish: ${h.body}`).toBe(200);
  expect((await c.get<Order>(`/api/orders/${st.o1.id}`)).status).toBe("DELIVERED");

  const pay = await c.post<{ id: number; amount: string }>("/api/payments/customer", {
    branchId: i.a,
    customerId: i.customerA,
    accountId: i.kassaA,
    amount: PAY_A_TYPED,
  });
  expect(cents(pay.amount), "«5 000» → 5 000,00").toBe(PAY_A);
  await c.post(`/api/payments/customer/${pay.id}/post`, {});
  await c.dispose();
});

test("Qarz (API, Samarqand): avans «250 000,25», keyin boshlangʻich qarz 1 250 000,50 (muddati 45 kun oldin) — qoldiq 1 000 000,25", async () => {
  const c = await ceo();
  const i = await ids(c);
  for (const bad of ["0", "-5", "1,005", "1.250.000,50"]) {
    const r = await c.raw("/api/payments/customer", { branchId: i.b, customerId: i.customerB, accountId: i.kassaB, amount: bad });
    expect(r.status, `summa «${bad}»: ${r.body}`).toBe(400);
  }
  const pay = await c.post<{ id: number; amount: string }>("/api/payments/customer", {
    branchId: i.b,
    customerId: i.customerB,
    accountId: i.kassaB,
    amount: PAY_B_TYPED,
  });
  expect(cents(pay.amount), "«250 000,25» → 250 000,25").toBe(PAY_B);
  await c.post(`/api/payments/customer/${pay.id}/post`, {});

  // Avval toʻlov, keyin BQ: oraliqda fon tekshiruvi ishlasa ham qarz hali yoʻq — summa birinchi aniqlashdayoq yakuniy
  st.t0 = Date.now();
  st.due = shiftDay(today(), -OVERDUE_DAYS);
  const bq = await c.post<{ id: number; number: string }>("/api/opening-finance", {
    kind: "CUSTOMER_DEBT",
    branchId: i.b,
    cutoffDate: today(),
    note: "Ssenariy-8: eski qarz",
    lines: [{ counterpartyId: i.customerB, amount: plain(BQ_B), dueDate: st.due, docRef: "SSN8-ESKI-1" }],
  });
  await c.post(`/api/opening-finance/${bq.id}/post`, {});
  st.bq = bq.number;
  const d = await c.get<{ rows: DebtRow[] }>(`/api/debts/customers?branchId=${i.b}`);
  const row = d.rows.find((r) => r.counterpartyId === i.customerB);
  expect(row, "qarz hisobotida mijoz bor").toBeTruthy();
  expect(cents(row!.buckets.debt) - cents(row!.buckets.advance), "sof qarz = BQ − avans").toBe(DEBT_B);
  st.dataReadyAt = Date.now();
  await c.dispose();
});

// ===== Aniqlash (fon tekshiruvi) =====

test("Aniqlash: keyingi fon tekshiruvidan keyin (≤ 16 daqiqa) — 12 % va 15 % chegirma, Samarqand qarzi; 11,99 % va notoʻgʻri narx yoʻq", async () => {
  test.setTimeout(17 * 60_000);
  const c = await ceo();
  const i = await ids(c);
  const mine = (l: AlertList) => ({
    disc1: l.items.find((a) => a.kind === "BIG_DISCOUNT" && a.subjectId === st.o1!.id),
    disc2: l.items.find((a) => a.kind === "BIG_DISCOUNT" && a.subjectId === st.o2!.id),
    debt: l.items.find((a) => a.kind === "DEBT_OVERDUE" && a.subjectId === i.customerB && a.branchId === i.b),
  });
  await expect
    .poll(
      async () => {
        const m = mine(await alerts(c));
        return !!(m.disc1 && m.disc2 && m.debt);
      },
      { message: "fon tekshiruvi (har 15 daqiqada) ogohlantirishlarni yozdi", timeout: 16 * 60_000, intervals: [15_000] },
    )
    .toBe(true);
  const list = await alerts(c);
  const m = mine(list);
  st.disc1 = m.disc1;
  st.disc2 = m.disc2;
  st.debt = m.debt;
  console.log(`ssenariy-8: ogohlantirishlar ${Math.round((Date.now() - st.dataReadyAt!) / 1000)} s dan keyin chiqdi`);

  // Katta chegirma: summa = Σ miqdor × (roʻyxat narxi − sotuv narxi), foiz — eng katta chegirma
  expect(
    [m.disc1!.subjectType, m.disc1!.branchId, m.disc1!.subjectName, m.disc1!.docNumber, cents(m.disc1!.amount), cents(m.disc1!.pct)],
    "15 % chegirma",
  ).toEqual(["ORDER", i.a, CUSTOMER_A, st.o1!.number, DISC1, 1500n]);
  expect([m.disc2!.docNumber, cents(m.disc2!.amount), cents(m.disc2!.pct)], "aynan 12 % (chegara, ≥)").toEqual([
    st.o2!.number,
    DISC2,
    1200n,
  ]);
  expect(
    list.items.filter((a) => a.subjectType === "ORDER" && a.subjectId === st.o3!.id),
    "11,99 % — chegaradan past, ogohlantirish yoʻq",
  ).toEqual([]);
  // Toʻlamaslik xavfi: FIFO dan keyin qolgan kechikkan qism, kun — eng eski hujjat
  expect(
    [m.debt!.subjectType, m.debt!.subjectName, m.debt!.branchName, m.debt!.docNumber, cents(m.debt!.amount), m.debt!.priorCount],
    "Samarqand qarzi",
  ).toEqual(["CUSTOMER", CUSTOMER_B, B_NAME, st.bq, DEBT_B, 0]);
  // Kun — fon tekshiruvi oʻz Toshkent kunidan hisoblaydi: aniqlash kuni boʻyicha. Tun yarmidan keyingi tekshiruv uni yangilagan
  // boʻlishi mumkin — unda bugungi kun ham toʻgʻri (va annotatsiya)
  const detectedDay = tashkentDay(new Date(m.debt!.detectedAt));
  const daysAtDetect = daysBetween(st.due!, detectedDay);
  if (detectedDay === today()) {
    expect(m.debt!.days, "qarz kuni = muddat → aniqlash kuni").toBe(daysAtDetect);
  } else {
    expect([daysAtDetect, daysBetween(st.due!, today())], "qarz kuni (tun yarmidan oʻtdi)").toContain(m.debt!.days);
    test.info().annotations.push({ type: "tun-yarmi", description: `aniqlash ${detectedDay}, bugun ${today()} — kun ${m.debt!.days}` });
  }
  // Toshkentdagi bugungi sotuv qarzi muddati oʻtmagan; toza zanjirda notoʻgʻri narx yoʻq; holat — bir marta
  expect(
    list.items.filter((a) => a.kind === "DEBT_OVERDUE" && a.subjectId === i.customerA),
    "A qarzi — muddati oʻtmagan",
  ).toEqual([]);
  expect(
    list.items.filter((a) => a.kind === "PRICE_OFF" && [st.o1!.id, st.o2!.id, st.o3!.id].includes(a.subjectId)),
    "narx turi mijozniki, chegirma roʻyxat narxidan — notoʻgʻri narx emas",
  ).toEqual([]);
  for (const a of [m.disc1!, m.disc2!, m.debt!]) {
    expect(
      list.items.filter((x) => x.kind === a.kind && x.subjectId === a.subjectId && x.branchId === a.branchId),
      `${a.kind}/${a.subjectId}: bir holat — bir yozuv`,
    ).toHaveLength(1);
    expect(a.seenAt, "yangi").toBeNull();
    expect(Date.parse(a.detectedAt), "aniqlangan vaqt — hozirdan keyin emas").toBeLessThanOrEqual(Date.now());
    if (a === m.debt) expect(Date.parse(a.detectedAt), "aniqlangan vaqt — BQ yuborilishidan oldin emas").toBeGreaterThanOrEqual(st.t0!);
  }
  // Tur boʻyicha yangi soni = roʻyxatdagi koʻrilmaganlar
  const fresh = list.items.filter((a) => a.seenAt === null);
  expect(list.newTotal, "newTotal = koʻrilmaganlar").toBe(fresh.length);
  for (const k of ["BIG_DISCOUNT", "DEBT_OVERDUE"]) {
    expect(list.newByKind[k] ?? 0, `newByKind.${k}`).toBe(fresh.filter((a) => a.kind === k).length);
  }
  await c.dispose();
});

// ===== Filial, rol, nishon =====

test("Filial filtri (API): Samarqand — faqat qarz; Toshkent — faqat chegirmalar; nomaʼlum filial — boʻsh; Direktor ikkalasini koʻradi", async () => {
  const c = await ceo();
  const i = await ids(c);
  const sam = await alerts(c, `status=ALL&branchId=${i.b}`);
  expect(
    sam.items.every((a) => a.branchId === i.b),
    "Samarqand roʻyxatida boshqa filial yoʻq",
  ).toBe(true);
  expect(
    sam.items.map((a) => a.id),
    "Samarqand: qarz bor",
  ).toContain(st.debt!.id);
  expect(
    sam.items.map((a) => a.id),
    "Samarqand: Toshkent chegirmasi yoʻq",
  ).not.toContain(st.disc1!.id);
  const tsh = await alerts(c, `status=ALL&branchId=${i.a}`);
  expect(
    tsh.items.every((a) => a.branchId === i.a),
    "Toshkent roʻyxatida boshqa filial yoʻq",
  ).toBe(true);
  expect(tsh.items.map((a) => a.id)).toEqual(expect.arrayContaining([st.disc1!.id, st.disc2!.id]));
  expect(
    tsh.items.map((a) => a.id),
    "Toshkent: Samarqand qarzi yoʻq",
  ).not.toContain(st.debt!.id);
  const kindOnly = await alerts(c, `status=ALL&kind=DEBT_OVERDUE&branchId=${i.a}`);
  expect(
    kindOnly.items.map((a) => a.id),
    "tur + filial filtri",
  ).not.toContain(st.debt!.id);
  const unknown = await c.rawGet("/api/money-alerts?status=ALL&branchId=987654321");
  expect(unknown.status, `nomaʼlum filial: ${unknown.body}`).toBeLessThan(500);
  if (unknown.status === 200) expect((JSON.parse(unknown.body) as AlertList).items, "nomaʼlum filial — boʻsh").toEqual([]);
  else expect(unknown.status).toBe(404);
  for (const bad of ["status=YANGI", "kind=NOPE"]) {
    expect((await c.rawGet(`/api/money-alerts?${bad}`)).status, `${bad} — 400`).toBe(400);
  }

  const dir = await as(DIRECTOR.login, PASSWORD);
  const dl = await alerts(dir);
  expect(
    dl.items.map((a) => a.id),
    "Direktor ikkala filialni koʻradi",
  ).toEqual(expect.arrayContaining([st.debt!.id, st.disc1!.id]));
  await dir.dispose();
  await c.dispose();
});

test("Ruxsat (API): Operator, Kassir, Ombor mudiri — roʻyxat va «Koʻrildi» 403; hech narsa belgilanmaydi", async () => {
  for (const [login, pw] of [
    ["operator.1", OPERATOR_PASSWORD],
    [CASHIER.login, PASSWORD],
    [KEEPER.login, PASSWORD],
  ] as const) {
    const u = await as(login, pw);
    for (const q of ["", "?status=ALL", "?countOnly=true"]) {
      expect((await u.rawGet(`/api/money-alerts${q}`)).status, `${login}: GET${q} — 403`).toBe(403);
    }
    expect((await u.raw(`/api/money-alerts/${st.disc1!.id}/seen`)).status, `${login}: «Koʻrildi» — 403`).toBe(403);
    await u.dispose();
  }
  const c = await ceo();
  const fresh = (await alerts(c)).items.find((a) => a.id === st.disc1!.id);
  expect(fresh?.seenAt, "ruxsatsiz urinish belgi qoʻymadi").toBeNull();
  await c.dispose();
});

test("Ruxsat (UI): Operator va Kassir — menyuda «Pul nazorati» yoʻq, sahifa «Ruxsat yoʻq», bosh sahifada nishon yoʻq", async ({ page }) => {
  for (const [login, pw] of [
    ["operator.1", OPERATOR_PASSWORD],
    [CASHIER.login, PASSWORD],
  ] as const) {
    await loginHome(page, login, pw);
    await expect(page.locator("nav a").first(), `${login}: menyu yuklandi`).toBeAttached();
    await expect(page.locator('a[href="/money-alerts"]'), `${login}: menyuda yoʻq`).toHaveCount(0);
    await expect(page.getByText(/Pul nazorati: \d+ ta yangi ogohlantirish/), `${login}: nishon yoʻq`).toHaveCount(0);
    await page.goto("/money-alerts");
    await expect(page.getByText("Ruxsat yoʻq")).toBeVisible();
    await expect(page.getByText("Pul nazorati faqat Direktor va Bosh administratorga ochiq.")).toBeVisible();
    await expect(page.getByRole("table")).toHaveCount(0);
  }
});

test("UI (CEO): nishon soni = yangi ogohlantirishlar = sahifadagi qatorlar; tur, kim, summa, sabab; filial tanlansa — faqat shu filial", async ({
  page,
}) => {
  const c = await ceo();
  const i = await ids(c);
  const list = await alerts(c, "status=NEW");
  expect(list.items, "NEW roʻyxati = newTotal").toHaveLength(list.newTotal);

  await loginHome(page, CEO_LOGIN, CEO_PASSWORD);
  await expect(page.getByText(`Pul nazorati: ${list.newTotal} ta yangi ogohlantirish`), "bosh sahifa nishoni").toBeVisible();
  await expect(page.locator('a[href="/money-alerts"]').first(), "menyuda bor (kalit yoqiq)").toBeAttached();
  await page.getByText(`Pul nazorati: ${list.newTotal} ta yangi ogohlantirish`).click();
  await expect(page).toHaveURL(/\/money-alerts$/);
  await expect(page.getByRole("heading", { name: "Pul nazorati", level: 1 })).toBeVisible();
  const rows = page.getByRole("table").locator('tbody tr[tabindex="0"]');
  await expect(rows, "sahifadagi qatorlar = nishon").toHaveCount(list.newTotal);

  const r1 = rows.filter({ hasText: st.o1!.number });
  await expect(r1).toContainText("Katta chegirma");
  await expect(r1).toContainText(CUSTOMER_A);
  await expect(r1).toContainText(money(DISC1));
  await expect(r1).toContainText("Chegirma 15 %");
  await expect(rows.filter({ hasText: st.o2!.number })).toContainText(money(DISC2));
  await expect(rows.filter({ hasText: st.o3!.number }), "11,99 % — qator yoʻq").toHaveCount(0);
  const rd = rows.filter({ hasText: st.bq! });
  await expect(rd).toContainText("Toʻlamaslik xavfi");
  await expect(rd).toContainText(CUSTOMER_B);
  await expect(rd).toContainText(B_NAME);
  await expect(rd).toContainText(money(DEBT_B));
  // Kun — sahifa ochilishidan oldingi roʻyxatdan (tun yarmida fon tekshiruvi uni yangilashi mumkin, saqlangani eskirgan boʻlardi)
  const debtNow = list.items.find((a) => a.id === st.debt!.id) ?? st.debt!;
  await expect(rd).toContainText(`Qarz muddati ${debtNow.days} kun oʻtgan`);

  // Filial tanlangan (Samarqand) — faqat shu filial qatorlari, nishon ham shu filial soni
  const samNew = await alerts(c, `status=NEW&branchId=${i.b}`);
  await page.evaluate((b) => localStorage.setItem("yuzplus-branch", JSON.stringify({ state: { branchId: b }, version: 0 })), i.b);
  await page.reload();
  await expect(page.getByRole("heading", { name: "Pul nazorati", level: 1 })).toBeVisible();
  await expect(rows.filter({ hasText: st.bq! })).toHaveCount(1);
  await expect(rows.filter({ hasText: st.o1!.number }), "Samarqand tanlangan — Toshkent chegirmasi koʻrinmaydi").toHaveCount(0);
  await expect(rows).toHaveCount(samNew.newTotal);
  await page.goto("/");
  await expect(page.getByText(`Pul nazorati: ${samNew.newTotal} ta yangi ogohlantirish`), "nishon — tanlangan filial").toBeVisible();
  await page.evaluate(() => localStorage.removeItem("yuzplus-branch"));
  await c.dispose();
});

// ===== «Koʻrildi» — faqat belgi =====

test("«Koʻrildi» (UI, ikki marta bosish): faqat belgi — qator yangilardan ketadi, nishon −1; pul, qoldiq, buyurtma oʻzgarmaydi; qayta POST — oʻsha vaqt", async ({
  page,
}) => {
  const c = await ceo();
  const i = await ids(c);
  const before = await snapshot(c, i);
  const n0 = (await alerts(c, "status=NEW&countOnly=true")).newTotal;

  await loginHome(page, CEO_LOGIN, CEO_PASSWORD);
  await page.goto("/money-alerts");
  const rows = page.getByRole("table").locator('tbody tr[tabindex="0"]');
  const r1 = rows.filter({ hasText: st.o1!.number });
  await expect(r1).toHaveCount(1);
  await r1.getByRole("button", { name: "Koʻrildi deb belgilash" }).dblclick();
  await expect(page.getByText("Koʻrildi deb belgilandi").first()).toBeVisible();
  await expect(r1, "yangilar roʻyxatidan ketdi").toHaveCount(0);
  await expect(page.getByText(/Belgilab boʻlmadi/), "ikki marta bosish — xato chiqmaydi").toHaveCount(0);

  const after = await alerts(c);
  const a1 = after.items.find((a) => a.id === st.disc1!.id)!;
  expect(a1.seenAt, "belgi qoʻyildi").not.toBeNull();
  expect((await alerts(c, "status=NEW&countOnly=true")).newTotal, "yangi soni −1").toBe(n0 - 1);
  const again = await c.raw(`/api/money-alerts/${st.disc1!.id}/seen`);
  expect(again.status, `qayta «Koʻrildi» — xato emas: ${again.body}`).toBe(204);
  expect((await alerts(c)).items.find((a) => a.id === st.disc1!.id)!.seenAt, "qayta bosish vaqtni oʻzgartirmaydi").toBe(a1.seenAt);
  expect(await snapshot(c, i), "«Koʻrildi» — faqat belgi: pul, qoldiq, buyurtmalar, ogohlantirish qiymatlari oʻzgarmadi").toBe(before);
  const others = after.items.filter((a) => a.id === st.disc2!.id || a.id === st.debt!.id);
  expect(
    others.map((a) => a.seenAt),
    "boshqa ogohlantirishlar belgilanmadi",
  ).toEqual([null, null]);

  // «Hammasi» filtrida koʻrilgan qator — «Koʻrildi» holati bilan, tugmasiz
  await page.getByRole("tab", { name: "Hammasi" }).last().click();
  const seenRow = rows.filter({ hasText: st.o1!.number });
  await expect(seenRow).toHaveCount(1);
  await expect(seenRow.getByRole("button", { name: "Koʻrildi deb belgilash" })).toHaveCount(0);
  await page.goto("/");
  await expect(page.getByText(`Pul nazorati: ${n0 - 1} ta yangi ogohlantirish`), "bosh sahifa nishoni −1").toBeVisible();

  const missing = await c.raw("/api/money-alerts/987654321/seen");
  expect(missing.status, `yoʻq ogohlantirish: ${missing.body}`).toBe(404);
  await c.dispose();
});

test("«Koʻrildi» (UI, ikki tab): ikkalasida bosiladi — bitta belgi, xato yoʻq; ikki parallel POST — bitta vaqt", async ({ browser }) => {
  const c = await ceo();
  const ctx = await browser.newContext();
  const p1 = await ctx.newPage();
  await loginHome(p1, CEO_LOGIN, CEO_PASSWORD);
  const p2 = await ctx.newPage();
  for (const p of [p1, p2]) {
    await p.goto("/money-alerts");
    await expect(p.getByRole("table").locator('tbody tr[tabindex="0"]').filter({ hasText: st.bq! })).toHaveCount(1);
  }
  const row = (p: Page) => p.getByRole("table").locator('tbody tr[tabindex="0"]').filter({ hasText: st.bq! });
  await row(p1).getByRole("button", { name: "Koʻrildi deb belgilash" }).click();
  await expect(p1.getByText("Koʻrildi deb belgilandi").first()).toBeVisible();
  const t1 = (await alerts(c)).items.find((a) => a.id === st.debt!.id)!.seenAt;
  expect(t1, "birinchi tab belgiladi").not.toBeNull();
  // Ikkinchi tab eski roʻyxatda — tugma hali bor (yoki roʻyxat yangilangan boʻlsa — qator ketgan)
  const stale = row(p2).getByRole("button", { name: "Koʻrildi deb belgilash" });
  if ((await stale.count()) > 0) {
    await stale.click();
    await expect(p2.getByText(/Koʻrildi deb belgilandi|Belgilab boʻlmadi/).first()).toBeVisible();
    await expect(p2.getByText(/Belgilab boʻlmadi/), "ikkinchi tab — xato emas (belgi allaqachon bor)").toHaveCount(0);
  } else {
    test.info().annotations.push({ type: "ikki-tab", description: "ikkinchi tab roʻyxati oʻzi yangilandi — eski tugma bosilmadi" });
  }
  await expect(row(p2), "ikkinchi tab ham yangilandi").toHaveCount(0);
  expect((await alerts(c)).items.find((a) => a.id === st.debt!.id)!.seenAt, "ikkinchi tab vaqtni oʻzgartirmadi").toBe(t1);

  const [s1, s2] = await Promise.all([c.raw(`/api/money-alerts/${st.disc2!.id}/seen`), c.raw(`/api/money-alerts/${st.disc2!.id}/seen`)]);
  expect([s1.status, s2.status], `ikki parallel «Koʻrildi»: ${s1.body} | ${s2.body}`).toEqual([204, 204]);
  const a2 = (await alerts(c)).items.find((a) => a.id === st.disc2!.id)!;
  expect(a2.seenAt, "parallel — belgi bor").not.toBeNull();
  expect(cents(a2.amount), "summa oʻzgarmadi").toBe(DISC2);
  await ctx.close();
  await c.dispose();
});

// ===== Kalit oʻchiq =====

test("Kalit oʻchiq: API — 403 «feature.off» (roʻyxat, soni, «Koʻrildi»); sahifa «Ruxsat yoʻq», menyu va nishon yoʻq; yoqilsa — yozuvlar joyida", async ({
  page,
}) => {
  const c = await ceo();
  const before = (await alerts(c)).items.map((a) => `${a.id}:${a.seenAt}:${a.amount}`);
  await setFlag(c, false);
  for (const url of ["/api/money-alerts", "/api/money-alerts?status=ALL", "/api/money-alerts?countOnly=true"]) {
    const r = await c.rawGet(url);
    expect([r.status, problem(r).code], `${url}: kalit oʻchiq`).toEqual([403, "feature.off"]);
  }
  const s = await c.raw(`/api/money-alerts/${st.debt!.id}/seen`);
  expect([s.status, problem(s).code], "«Koʻrildi» — kalit oʻchiq").toEqual([403, "feature.off"]);
  const dir = await as(DIRECTOR.login, PASSWORD);
  expect(problem(await dir.rawGet("/api/money-alerts")).code, "Direktor ham — feature.off").toBe("feature.off");
  await dir.dispose();

  await loginHome(page, CEO_LOGIN, CEO_PASSWORD);
  await expect(page.locator('a[href="/stock"]').first(), "menyu yuklandi").toBeAttached();
  await expect(page.locator('a[href="/money-alerts"]'), "kalit oʻchiq — menyuda yoʻq").toHaveCount(0);
  await expect(page.getByText(/Pul nazorati: \d+ ta yangi ogohlantirish/), "kalit oʻchiq — nishon yoʻq").toHaveCount(0);
  await page.goto("/money-alerts");
  await expect(page.getByText("Ruxsat yoʻq")).toBeVisible();
  await expect(page.getByRole("table")).toHaveCount(0);

  await setFlag(c, true);
  expect(
    (await alerts(c)).items.map((a) => `${a.id}:${a.seenAt}:${a.amount}`),
    "oʻchirib-yoqish yozuvlarni oʻzgartirmaydi",
  ).toEqual(before);
  await c.dispose();
});

// ===== SOLISHTIRISH =====

test("SOLISHTIRISH (API, tiyinigacha): qoldiq = jurnal = /api/stock; qarz = hujjatlar − toʻlovlar; kassa; qarz va savdo hisobotlari = ogohlantirish summasi", async () => {
  const c = await ceo();
  const i = await ids(c);
  const d = today();

  // 1) Qoldiq = jurnal (tasdiqdagi buyurtmalar qoldiqqa tegmaydi)
  const card = await c.get<{ total: number; moves: { docType: string; in: number; out: number }[] }>(
    `/api/stock/product-card/${i.product}`,
  );
  expect(
    card.moves.reduce((s, m) => s + m.in - m.out, 0),
    "jurnal yigʻindisi = qoldiq",
  ).toBe(card.total);
  expect(card.total, "20 kirim − 3 sotuv").toBe(IN - Q1);
  const stock = await c.get<{ items: { productId: number; qty: number }[] }>(
    `/api/stock?branchId=${i.a}&q=${encodeURIComponent("Ssenariy-8")}&size=100`,
  );
  expect(
    stock.items.filter((r) => r.productId === i.product).reduce((s, r) => s + r.qty, 0),
    "/api/stock = kartochka",
  ).toBe(card.total);

  // 2) Mijoz A (Toshkent): qarz = sotuv − toʻlov (akt va qarz hisoboti)
  type Act = { opening: string; closing: string; debitTotal: string; creditTotal: string; lines: { debit: string; credit: string }[] };
  const actA = await c.get<Act>(`/api/debts/customers/${i.customerA}/act?branchId=${i.a}&from=${RUN_DAY}&to=${d}`);
  expect(
    [cents(actA.opening), cents(actA.debitTotal), cents(actA.creditTotal), cents(actA.closing)],
    "akt A: 0 + 25 500,00 − 5 000,00",
  ).toEqual([0n, SALE_A, PAY_A, SALE_A - PAY_A]);
  expect(
    actA.lines.reduce((s, l) => s + cents(l.debit) - cents(l.credit), 0n),
    "akt A: qatorlar = yakun",
  ).toBe(SALE_A - PAY_A);

  // 3) Mijoz B (Samarqand): BQ − avans; akt yopilishi = qarz hisoboti = muddati oʻtgan = ogohlantirish summasi
  const actB = await c.get<Act>(`/api/debts/customers/${i.customerB}/act?branchId=${i.b}&from=${RUN_DAY}&to=${d}`);
  expect(cents(actB.closing), "akt B: yakuniy 1 000 000,25").toBe(DEBT_B);
  expect(cents(actB.opening) + cents(actB.debitTotal) - cents(actB.creditTotal), "akt B: boshi + debet − kredit = yakun").toBe(
    cents(actB.closing),
  );
  expect(cents(actB.creditTotal), "akt B: toʻlov 250 000,25").toBe(PAY_B);

  const debtsA = await c.get<{ rows: DebtRow[] }>(`/api/debts/customers?branchId=${i.a}`);
  const rowA = debtsA.rows.find((r) => r.counterpartyId === i.customerA)!;
  expect([cents(rowA.buckets.debt), cents(rowA.buckets.advance), cents(rowA.buckets.overdue)], "qarz hisoboti A").toEqual([
    SALE_A - PAY_A,
    0n,
    0n,
  ]);
  const debtsB = await c.get<{ rows: DebtRow[] }>(`/api/debts/customers?branchId=${i.b}`);
  const rowB = debtsB.rows.find((r) => r.counterpartyId === i.customerB)!;
  const alertB = (await alerts(c, `status=ALL&kind=DEBT_OVERDUE&branchId=${i.b}`)).items.find((a) => a.id === st.debt!.id)!;
  expect(
    [cents(rowB.buckets.debt) - cents(rowB.buckets.advance), cents(rowB.buckets.overdue), cents(rowB.buckets.d31to60)],
    "qarz hisoboti B: sof qarz = muddati oʻtgan = 31–60 kun",
  ).toEqual([DEBT_B, DEBT_B, DEBT_B]);
  expect(cents(alertB.amount), "ogohlantirish = qarz hisoboti (summa)").toBe(cents(rowB.buckets.overdue));
  // Kun: hisobot bugungi sanadan, ogohlantirish — oxirgi fon tekshiruvi kunidan. Teng boʻlishi faqat bugun = aniqlash kuni boʻlsa
  const alertDay = tashkentDay(new Date(alertB.detectedAt));
  if (alertDay === d) {
    expect(alertB.days, "ogohlantirish kuni = qarz hisoboti kuni").toBe(rowB.maxOverdueDays);
  } else {
    test.info().annotations.push({
      type: "tun-yarmi",
      description: `aniqlash ${alertDay}, bugun ${d}: ogohlantirish ${alertB.days} kun, hisobot ${rowB.maxOverdueDays} kun — tenglik tekshirilmadi`,
    });
  }

  // 4) Kassa = tushum − chiqim (ikkala filial)
  type Statement = { opening: string; income: string; expense: string; closing: string; moves: { amount: string }[] };
  for (const [acc, branch, pay] of [
    [i.kassaA, i.a, PAY_A],
    [i.kassaB, i.b, PAY_B],
  ] as const) {
    const stm = await c.get<Statement>(`/api/money-accounts/${acc}/statement?from=${RUN_DAY}&to=${d}`);
    expect([cents(stm.opening), cents(stm.income), cents(stm.expense), cents(stm.closing)], `kassa ${acc}`).toEqual([0n, pay, 0n, pay]);
    expect(
      stm.moves.reduce((s, m) => s + cents(m.amount), 0n),
      `kassa ${acc}: harakatlar = tushum − chiqim`,
    ).toBe(pay);
    const accounts = await c.get<{ id: number; balance: string }[]>(`/api/money-accounts?branchId=${branch}`);
    expect(cents(accounts.find((x) => x.id === acc)?.balance), `kassa ${acc}: qoldiq = koʻchirma`).toBe(pay);
  }

  // 5) Savdo hisoboti (Toshkent): faqat yetkazilgan 15 % li buyurtma
  type Row = { name: string; sales: string; returns: string; net: string };
  const sales = await c.get<{ rows: Row[] }>(`/api/reports/sales?branchId=${i.a}&from=${RUN_DAY}&to=${d}&groupBy=CUSTOMER`);
  const srow = sales.rows.find((r) => r.name === CUSTOMER_A);
  expect(srow, "savdo hisobotida A bor").toBeTruthy();
  expect([cents(srow!.sales), cents(srow!.returns), cents(srow!.net)], "savdo = 25 500,00").toEqual([SALE_A, 0n, SALE_A]);
  // Chegirma ogohlantirishi = roʻyxat narxidagi summa − sotuv summasi (yetkazilgan buyurtma)
  expect(PRICE * BigInt(Q1) - cents(srow!.sales), "chegirma summasi = savdodagi farq").toBe(cents(st.disc1!.amount));
  await c.dispose();
});
