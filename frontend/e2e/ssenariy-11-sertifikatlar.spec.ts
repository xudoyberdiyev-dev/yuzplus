import { expect, request, test, type APIRequestContext, type Locator, type Page } from "@playwright/test";
import { RUN_DAY } from "./run-day";
import { loginAs } from "./login";

/**
 * Sinovchi xodim — 11-ssenariy: «Sertifikatlar» (Ombor → Sertifikatlar; `mod_pharma` + «Yangi imkoniyatlar» kaliti; docs/v2/SERT-reja.md).
 *
 * Zanjir: kalit OʻCHIQ — menyuda yoʻq, sahifa «Ruxsat yoʻq», API (oʻqish va yuklash) — 403 → kalit yoqiladi → kirim (4 partiya: S11-A +
 * bonus S11-A-B, S11-C, S11-D) → S11-C dan 8 dona B filialga (FS) → roʻyxatda hammasi «Sertifikat yoʻq» → sertifikat bitta partiyaga
 * (UI, S11-C) va bir nechta partiyaga (UI, S11-A + S11-D) → bonus «-B» asl seriya sertifikatini oladi → almashtirish (API, bonus tanlab —
 * asl partiyaga yoziladi, eskisi tarixda) → muddati oʻtgan sertifikat belgisi, lekin SOTUV OʻTADI (buyurtma → topshirish) →
 * ruxsat: Xarid (faqat koʻrish) yuklay olmaydi (UI da tugma yoʻq + API 403) → B filial sertifikatni koʻradi, qoldiq — oʻz filialiniki.
 * Ataylab: «Saqlash» ikki marta (UI) va ikki parallel soʻrov (API) — bitta sertifikat; nomi .pdf, mazmuni boshqa — rad; amal qilish
 * muddati berilgan sanadan oldin (UI va API) — rad; berilgan sana kelajakda — rad; forma oʻrtasida «Orqaga» — hech narsa saqlanmaydi.
 * Oxirida SOLISHTIRISH (API, tiyinigacha): qoldiq = jurnal (A, B, jami, /api/stock, sertifikatlar roʻyxatidagi partiya qoldigʻi),
 * mijoz qarzi = sotuv − toʻlov (ochiq hujjatlar, akt, qarz hisoboti). Kalit oxirida (yiqilsa ham) oldingi holatiga qaytariladi.
 *
 * Maʼlumot oʻzi yaratiladi (alohida mahsulot, mijoz, kassa, B xodimi); first-run (CEO, «Toshkent», «E2E Samarqand») va roles-chain
 * xodimlari (keeper.1, picker.1, marker.1, buyer.1) kerak.
 */
test.describe.configure({ mode: "serial" });

const BASE = process.env.E2E_BASE_URL ?? "http://localhost:3000";
const CEO_LOGIN = process.env.E2E_CEO_LOGIN ?? "ceo";
const CEO_PASSWORD = "Yangi-CEO-parol-2026";
const PASSWORD = "Rol-parol-2026";
const TEMP_PASSWORD = "Vaqtincha-parol-2026";
const KEY = "new_features";

const PRODUCT = "Ssenariy-11 Amoksitsillin 500 mg";
const CUSTOMER = "Ssenariy-11 Shifo Dorixona";
const CUSTOMER_TIN = "307711101";
const KASSA = "Ssenariy-11 kassa";
const B_NAME = "E2E Samarqand";
const KEEPER_B = { login: "keeper.s11", first: "Bahodir", last: "Oʻn-birinchiyev", role: "WAREHOUSE_MANAGER", phone: "918771101" };
const RECEIVER = "Sardor Sertifikatov";

const A = "S11-A";
const AB = "S11-A-B"; // bonus partiya (kirim qatoridagi bonus soni)
const C = "S11-C";
const D = "S11-D";
const CERT1 = "UZ-S11-0001"; // S11-C (UI, bitta partiya)
const CERT2 = "UZ-S11-0002"; // S11-A + S11-D (UI, bir nechta partiya)
const CERT3 = "UZ-S11-0003"; // muddati oʻtgan, S11-A-B tanlanadi → S11-A ga yoziladi (API)

// ===== Kutilgan raqamlar (tiyin / dona) =====
const IN_A = 40;
const BONUS = 4;
const IN_C = 20;
const IN_D = 10;
const FS_C = 8; // S11-C dan B filialga
const SOLD = 5; // FEFO: S11-A / S11-A-B (eng erta yaroqlilik) — muddati oʻtgan sertifikatli partiya
const COST = 1_200_000n; // 12 000,00 — faktura narxi
const PRICE = 1_500_050n; // 15 000,50 — sotuv narxi (bazaviy)
const SALE = PRICE * BigInt(SOLD); // 75 002,50
const PAY = 2_000_025n; // 20 000,25
const DEBT = SALE - PAY; // 55 002,25
const A_TOTAL = IN_A + BONUS + IN_C + IN_D - FS_C - SOLD; // 61
const B_TOTAL = FS_C; // 8

const PDF = Buffer.from("%PDF-1.4\n1 0 obj<<>>endobj\ntrailer<<>>\n%%EOF\n");
const PDF2 = Buffer.from("%PDF-1.4\n% Ssenariy-11 ikkinchi fayl\n1 0 obj<<>>endobj\ntrailer<<>>\n%%EOF\n");
const FAKE_PDF = Buffer.from("MZ\x90\x00 bu PDF emas — .exe nomi .pdf ga oʻzgartirilgan");
const PNG = Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==", "base64");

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

/** Toshkent sanasi + `days`, YYYY-MM-DD. */
function iso(days = 0): string {
  return new Date(Date.now() + 5 * 3_600_000 + days * 86_400_000).toISOString().slice(0, 10);
}
/** Toshkent sanasi + `days`, KK.OO.YYYY (UI). */
function uz(days = 0): string {
  const [y, m, d] = iso(days).split("-");
  return `${d}.${m}.${y}`;
}

function field(page: Page | Locator, label: string) {
  const escaped = label.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  return page.getByLabel(new RegExp(`^${escaped}\\s*\\*?$`));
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
  async function multipart(url: string, form: Multipart | FormData): Promise<Raw> {
    const p = await ctx.post(url, { headers: { "X-XSRF-TOKEN": await xsrf() }, multipart: form });
    return { status: p.status(), body: await p.text() };
  }
  return { get, rawGet, post, raw, multipart, dispose: () => ctx.dispose() };
}

type Api = Awaited<ReturnType<typeof as>>;
const ceo = () => as(CEO_LOGIN, CEO_PASSWORD);

const code = (r: Raw) => {
  try {
    return (JSON.parse(r.body) as { code?: string }).code ?? "";
  } catch {
    return "";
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
type Ids = {
  a: number;
  b: number;
  whA: number;
  whB: number;
  mainA: number;
  recvB: number;
  product: number;
  customer: number;
  kassa: number;
};

async function ids(api: Api): Promise<Ids> {
  const branches = await api.get<{ id: number; name: string }[]>("/api/branches");
  const a = branches.find((x) => /Toshkent/.test(x.name));
  const b = branches.find((x) => x.name === B_NAME);
  expect(a && b, "first-run «Toshkent» va «E2E Samarqand» filiallarini yaratadi").toBeTruthy();
  const whsA = await api.get<Warehouse[]>(`/api/warehouses?branchId=${a!.id}`);
  const whsB = await api.get<Warehouse[]>(`/api/warehouses?branchId=${b!.id}`);
  const whA = whsA.find((w) => /Markaziy ombor/.test(w.name));
  const whB = whsB.find((w) => /Samarqand ombori/.test(w.name));
  const products = await api.get<{ items: { id: number; name: string }[] }>(`/api/products?q=${encodeURIComponent("Ssenariy-11")}`);
  const cps = await api.get<{ items: { id: number; name: string }[] }>(
    `/api/counterparties?role=CUSTOMER&q=${encodeURIComponent("Ssenariy-11")}`,
  );
  const accounts = await api.get<{ id: number; name: string }[]>(`/api/money-accounts?branchId=${a!.id}`);
  const out = {
    a: a!.id,
    b: b!.id,
    whA: whA?.id,
    whB: whB?.id,
    mainA: whA?.zones.find((z) => z.type === "MAIN")?.id,
    recvB: whB?.zones.find((z) => z.type === "RECEIVING")?.id,
    product: products.items.find((p) => p.name === PRODUCT)?.id,
    customer: cps.items.find((c) => c.name === CUSTOMER)?.id,
    kassa: accounts.find((x) => x.name === KASSA)?.id,
  };
  for (const [k, v] of Object.entries(out)) expect(v, `tayyorlov: ${k}`).toBeTruthy();
  return out as Ids;
}

type Card = {
  total: number;
  lines: { branchId: number; batchId: number; batch: string; zoneType: string; qty: number }[];
  moves: { docType: string; docNumber: string; in: number; out: number }[];
};
type CertInfo = { id: number; number: string; issuer: string; issuedOn: string; validUntil: string; daysLeft: number; fileName: string };
type CertRow = {
  batchId: number;
  productId: number;
  batchNumber: string;
  bonus: boolean;
  qty: number;
  status: "NONE" | "EXPIRING" | "EXPIRED" | "OK";
  certificate?: CertInfo | null;
};
type CertPage = { items: CertRow[]; total: number; counts: { all: number; none: number; expiring: number; expired: number; ok: number } };
type CertCard = { row: CertRow; batches: string[]; history: { certificate: CertInfo; replacedAt: string; replacedBy: string }[] };
type Order = { id: number; number: string; status: string; total: string; lines: { id: number }[] };

const card = (api: Api, product: number, branch?: number) =>
  api.get<Card>(`/api/stock/product-card/${product}${branch ? `?branchId=${branch}` : ""}`);

/** Filial qoldigʻi: kartochka jami = jurnal (harakatlar) yigʻindisi — har chaqiruvda tekshiriladi. */
async function stockOf(api: Api, product: number, branch: number | undefined, what: string): Promise<number> {
  const c = await card(api, product, branch);
  expect(
    c.moves.reduce((s, m) => s + m.in - m.out, 0),
    `${what}: jurnal yigʻindisi = qoldiq`,
  ).toBe(c.total);
  return c.total;
}

/** Partiya → qoldiq (kartochka qatorlari, filial boʻyicha). */
async function batchQty(api: Api, product: number, branch: number): Promise<Map<string, number>> {
  const m = new Map<string, number>();
  for (const l of (await card(api, product, branch)).lines) m.set(l.batch, (m.get(l.batch) ?? 0) + l.qty);
  return m;
}

/** Sertifikatlar roʻyxati: shu mahsulot partiyalari (qoldigʻi 0 lar ham), raqami boʻyicha. */
async function certRows(api: Api, branch?: number): Promise<Map<string, CertRow>> {
  const p = await api.get<CertPage>(
    `/api/certificates?inStock=false&size=200&q=${encodeURIComponent("Ssenariy-11")}${branch ? `&branchId=${branch}` : ""}`,
  );
  return new Map(p.items.filter((r) => r.productId === st.product).map((r) => [r.batchNumber, r]));
}

const st: { flagBefore?: boolean; product: number; batch: Record<string, number>; cert1: number; order: number; sale?: string } = {
  product: 0,
  batch: {},
  cert1: 0,
  order: 0,
};

function certForm(f: {
  batchIds: number[];
  number: string;
  issuedOn: string;
  validUntil: string;
  file?: { name: string; type: string; data: Buffer };
  productId?: number;
}): FormData {
  const fd = new FormData();
  fd.append("productId", String(f.productId ?? st.product));
  for (const b of f.batchIds) fd.append("batchId", String(b));
  fd.append("number", f.number);
  fd.append("issuer", "Sinov markazi S11");
  fd.append("issuedOn", f.issuedOn);
  fd.append("validUntil", f.validUntil);
  const file = f.file ?? { name: "sertifikat.pdf", type: "application/pdf", data: PDF };
  fd.append("file", new File([new Uint8Array(file.data)], file.name, { type: file.type }));
  return fd;
}

// ===== UI yordamchilari =====

const rowOf = (page: Page, batch: string) => page.getByRole("row").filter({ has: page.getByText(batch, { exact: true }) });

async function openList(page: Page) {
  await page.goto("/certificates");
  await expect(page.getByRole("heading", { name: "Sertifikatlar", level: 1 }).first()).toBeVisible();
  await page.getByPlaceholder("Dori, partiya yoki sertifikat raqami").fill("Ssenariy-11");
  await expect(page).toHaveURL(/q=Ssenariy-11/);
  await expect(rowOf(page, A)).toHaveCount(1);
}

async function fillCert(dlg: Locator, number: string, issued: string, valid: string) {
  await field(dlg, "Sertifikat raqami").fill(number);
  await field(dlg, "Kim bergan").fill("Sinov markazi S11");
  await field(dlg, "Berilgan sana").fill(issued);
  await field(dlg, "Amal qilish muddati").fill(valid);
}

/** Sahifadagi sertifikat yuklash soʻrovlari (POST /api/certificates) holatlari. */
function trackUploads(page: Page): number[] {
  const statuses: number[] = [];
  page.on("response", (r) => {
    if (r.request().method() === "POST" && new URL(r.url()).pathname === "/api/certificates") statuses.push(r.status());
  });
  return statuses;
}

test.afterAll(async () => {
  // Yiqilsa ham: kalit ssenariydan oldingi holatiga qaytadi (nomaʼlum boʻlsa — standart, oʻchiq)
  try {
    const c = await ceo();
    try {
      await setFlag(c, st.flagBefore ?? false);
    } finally {
      await c.dispose();
    }
  } catch (e) {
    console.warn(`ssenariy-11 afterAll: «${KEY}» kaliti tiklanmadi —`, e);
  }
});

// ===== Kalit oʻchiq =====

test("Kalit OʻCHIQ: Ombor menyusida «Sertifikatlar» yoʻq, sahifa «Ruxsat yoʻq»; API (roʻyxat, yuklash) — 403 feature.off", async ({
  page,
}) => {
  const c = await ceo();
  st.flagBefore = (await c.get<FeatureRow[]>("/api/settings/features")).find((r) => r.key === KEY)?.enabled ?? false;
  await setFlag(c, false);
  const me = await c.get<{ modules: string[]; features: string[] }>("/api/auth/me");
  expect(me.modules, "farmatsevtika moduli (mod_pharma) yoqilgan").toContain("mod_pharma");
  expect(me.features).not.toContain(KEY);
  await c.dispose();

  await loginAs(page, "keeper.1", PASSWORD);
  await expect(page.locator('a[href="/stock"]').first()).toBeAttached();
  await expect(page.locator('a[href="/certificates"]')).toHaveCount(0);
  await page.goto("/certificates");
  await expect(page.getByText("Ruxsat yoʻq").first()).toBeVisible();
  await expect(page.getByRole("button", { name: "Sertifikat yuklash" })).toHaveCount(0);

  const k = await as("keeper.1", PASSWORD);
  for (const url of ["/api/certificates", "/api/certificates/options", "/api/certificates/products?q=Para"]) {
    const r = await k.rawGet(url);
    expect([r.status, code(r)], `kalit oʻchiq: GET ${url}`).toEqual([403, "feature.off"]);
  }
  const up = await k.multipart(
    "/api/certificates",
    certForm({ productId: 1, batchIds: [1], number: "X", issuedOn: iso(-1), validUntil: iso(30) }),
  );
  expect([up.status, code(up)], `kalit oʻchiq: yuklash (Ombor mudirida ruxsat bor): ${up.body}`).toEqual([403, "feature.off"]);
  await k.dispose();
});

// ===== Tayyorlov =====

test("Tayyorlov (CEO, API): kalit yoqiladi; mahsulot, kirim 4 partiya (bonus «-B» bilan), narx, mijoz, kassa, B xodimi; S11-C dan 8 dona B ga", async () => {
  test.setTimeout(150_000);
  const c = await ceo();
  await setFlag(c, true);
  expect((await c.get<{ features: string[] }>("/api/auth/me")).features, "kalit yoqildi").toContain(KEY);

  const branches = await c.get<{ id: number; name: string }[]>("/api/branches");
  const a = branches.find((x) => /Toshkent/.test(x.name))!.id;
  const b = branches.find((x) => x.name === B_NAME)!.id;
  const wh = (await c.get<Warehouse[]>(`/api/warehouses?branchId=${a}`)).find((w) => /Markaziy ombor/.test(w.name))!;
  const main = wh.zones.find((z) => z.type === "MAIN")!.id;

  const tpl = (await c.get<{ items: { id: number }[] }>(`/api/products?q=${encodeURIComponent("Paracetamol E2E")}`)).items[0];
  expect(tpl, "first-run mahsuloti").toBeTruthy();
  const t = await c.get<{ manufacturer?: { id: number } | null; unit: { id: number } }>(`/api/products/${tpl!.id}`);
  const product = await c.post<{ id: number }>("/api/products", {
    name: PRODUCT,
    manufacturerId: t.manufacturer?.id ?? null,
    unitId: t.unit.id,
    barcodes: ["4780011100017"],
    controlled: false,
    marked: false,
    prescription: false,
    vatRate: "12",
  });
  st.product = product.id;

  let suppliers = (await c.get<{ items: { id: number }[] }>("/api/counterparties?role=SUPPLIER&size=5")).items;
  if (suppliers.length === 0) {
    await c.post("/api/counterparties", { tin: "307711102", name: "Ssenariy-11 Yetkazib beruvchi", customer: false, supplier: true });
    suppliers = (await c.get<{ items: { id: number }[] }>("/api/counterparties?role=SUPPLIER&size=5")).items;
  }
  const line = (batchNumber: string, qty: number, bonusQty: number, years: number) => ({
    productId: product.id,
    batchNumber,
    expiryDate: iso(365 * years),
    zoneId: main,
    qty,
    bonusQty,
    price: plain(COST),
  });
  const kr = await c.post<{ id: number; lines: { id: number; qty: number }[] }>("/api/receipts", {
    warehouseId: wh.id,
    supplierId: suppliers[0]!.id,
    receiptDate: iso(),
    invoiceNumber: "SSN11-F-1",
    paymentType: "TRANSFER",
    prepaid: false,
    lines: [line(A, IN_A, BONUS, 2), line(C, IN_C, 0, 3), line(D, IN_D, 0, 3)],
  });
  await c.post(`/api/receipts/${kr.id}/accept`, { lines: kr.lines.map((l) => ({ lineId: l.id, receivedQty: l.qty, damagedQty: 0 })) });
  await c.post(`/api/receipts/${kr.id}/post`, { resolution: null });

  const base = (await c.get<{ id: number; base: boolean }[]>("/api/price-types")).find((x) => x.base)!;
  const no = await c.post<{ id: number }>("/api/price-changes", {
    branchId: a,
    effectiveFrom: iso(),
    note: "Ssenariy-11",
    lines: [{ productId: product.id, priceTypeId: base.id, newPrice: plain(PRICE) }],
  });
  await c.post(`/api/price-changes/${no.id}/submit`, {});
  await c.post("/api/counterparties", { tin: CUSTOMER_TIN, name: CUSTOMER, customer: true, supplier: false, kind: "PHARMACY" });
  await c.post("/api/money-accounts", { branchId: a, kind: "CASH", name: KASSA });

  // B ombor mudiri (birinchi kirish — API orqali doimiy parol)
  await c.post("/api/employees", {
    branchId: b,
    firstName: KEEPER_B.first,
    lastName: KEEPER_B.last,
    fullName: `${KEEPER_B.first} ${KEEPER_B.last}`,
    login: KEEPER_B.login,
    phone: KEEPER_B.phone,
    roleCode: KEEPER_B.role,
    temporaryPassword: TEMP_PASSWORD,
  });
  const u = await as(KEEPER_B.login, TEMP_PASSWORD);
  await u.post("/api/auth/password", { currentPassword: TEMP_PASSWORD, newPassword: PASSWORD });
  await u.dispose();

  const i = await ids(c);
  const cardA = await card(c, i.product, i.a);
  for (const l of cardA.lines) st.batch[l.batch] = l.batchId;
  expect(Object.keys(st.batch).sort(), "kirim — 4 partiya (bonus alohida «-B»)").toEqual([A, AB, C, D]);
  expect(Object.fromEntries(await batchQty(c, i.product, i.a))).toEqual({ [A]: IN_A, [AB]: BONUS, [C]: IN_C, [D]: IN_D });

  // FS: S11-C dan 8 dona B ga (CEO joʻnatadi, B ombor mudiri qabul qiladi)
  const fs = await c.post<{ id: number }>("/api/branch-sales", {
    fromZoneId: i.mainA,
    toWarehouseId: i.whB,
    lines: [{ batchId: st.batch[C], qty: FS_C }],
  });
  await c.post(`/api/branch-sales/${fs.id}/send`, {});
  const kb = await as(KEEPER_B.login, PASSWORD);
  await kb.post(`/api/branch-sales/${fs.id}/receive`, { toZoneId: i.recvB });
  await kb.dispose();
  expect(await stockOf(c, i.product, i.a, "A")).toBe(IN_A + BONUS + IN_C + IN_D - FS_C);
  expect(await stockOf(c, i.product, i.b, "B")).toBe(FS_C);
  await c.dispose();
});

// ===== Roʻyxat =====

test("Kalit YOQIQ (keeper.1, UI): menyuda «Sertifikatlar»; kirim partiyalari roʻyxatda «Sertifikat yoʻq», bonus belgisi; API — 4 ta, hammasi NONE", async ({
  page,
}) => {
  await loginAs(page, "keeper.1", PASSWORD);
  await expect(page.locator('a[href="/certificates"]').first()).toBeAttached();
  await openList(page);
  for (const b of [A, AB, C, D]) {
    await expect(rowOf(page, b)).toHaveCount(1);
    await expect(rowOf(page, b)).toContainText("Sertifikat yoʻq");
    await expect(rowOf(page, b).getByRole("button", { name: /^Yuklash/ })).toBeVisible();
  }
  await expect(rowOf(page, AB)).toContainText("Bonus");
  await expect(rowOf(page, C), "A filial qoldigʻi: 20 − 8").toContainText("12");

  const k = await as("keeper.1", PASSWORD);
  const rows = await certRows(k);
  expect([...rows.keys()].sort()).toEqual([A, AB, C, D]);
  for (const r of rows.values()) expect([r.batchNumber, r.status, r.certificate ?? null]).toEqual([r.batchNumber, "NONE", null]);
  expect(rows.get(AB)!.bonus).toBe(true);
  expect(rows.get(C)!.qty, "keeper.1 — faqat A filial qoldigʻi").toBe(IN_C - FS_C);
  await k.dispose();
});

// ===== Bitta partiya (UI) + ataylab xatolar =====

test("Bitta partiya (UI, S11-C): «Orqaga» forma oʻrtasida, sana tartibi, soxta PDF — rad; «Saqlash» ikki marta — bitta sertifikat", async ({
  page,
}) => {
  test.setTimeout(150_000);
  const uploads = trackUploads(page);
  await loginAs(page, "keeper.1", PASSWORD);
  await page.goto("/stock");
  await openList(page);

  // 1) Forma oʻrtasida brauzer «Orqaga» — oyna yopiladi, hech narsa yuborilmaydi
  await rowOf(page, C)
    .getByRole("button", { name: /^Yuklash/ })
    .click();
  let dlg = page.getByRole("dialog", { name: "Sertifikat yuklash" });
  await expect(dlg).toBeVisible();
  await field(dlg, "Sertifikat raqami").fill(CERT1);
  await field(dlg, "Kim bergan").fill("Yarim toʻldirildi");
  await page.goBack();
  await expect(page).toHaveURL(/\/stock/);
  await expect(page.getByRole("dialog", { name: "Sertifikat yuklash" })).toHaveCount(0);
  expect(uploads, "«Orqaga» — soʻrov yuborilmadi").toEqual([]);
  const k = await as("keeper.1", PASSWORD);
  expect((await certRows(k)).get(C)!.status, "«Orqaga» dan keyin — hali «Sertifikat yoʻq»").toBe("NONE");

  // 2) Qayta ochiladi — forma boʻsh (yarim maʼlumot saqlanib qolmagan)
  await openList(page);
  await rowOf(page, C)
    .getByRole("button", { name: /^Yuklash/ })
    .click();
  dlg = page.getByRole("dialog", { name: "Sertifikat yuklash" });
  await expect(field(dlg, "Sertifikat raqami")).toHaveValue("");
  await expect(dlg.getByText(C).first()).toBeVisible();

  // 3) Amal qilish muddati berilgan sanadan oldin — mijoz tomonida rad, soʻrov ketmaydi
  await fillCert(dlg, CERT1, uz(-30), uz(-40));
  await dlg.getByTestId("certificate-file").setInputFiles({ name: "sertifikat-c.pdf", mimeType: "application/pdf", buffer: PDF });
  await dlg.getByRole("button", { name: "Saqlash" }).click();
  await expect(dlg.getByText("Amal qilish muddati berilgan sanadan oldin. Sanalarni tekshiring.")).toBeVisible();
  // Berilgan sana kelajakda — ham rad
  await field(dlg, "Berilgan sana").fill(uz(5));
  await field(dlg, "Amal qilish muddati").fill(uz(400));
  await expect(dlg.getByText("Berilgan sana kelajakda. Sanani tekshiring.")).toBeVisible();
  expect(uploads, "notoʻgʻri sanalar — soʻrov yuborilmadi").toEqual([]);

  // 4) Nomi .pdf, mazmuni boshqa — server rad etadi, oyna ochiq qoladi
  await field(dlg, "Berilgan sana").fill(uz(-30));
  await dlg.getByTestId("certificate-file").setInputFiles({ name: "skaner.pdf", mimeType: "application/pdf", buffer: FAKE_PDF });
  const [bad] = await Promise.all([
    page.waitForResponse((r) => new URL(r.url()).pathname === "/api/certificates" && r.request().method() === "POST"),
    dlg.getByRole("button", { name: "Saqlash" }).click(),
  ]);
  expect(bad.status()).toBe(400);
  expect(((await bad.json()) as { code?: string }).code).toBe("certificate.fileType");
  await expect(dlg).toBeVisible();
  await expect(dlg.getByRole("button", { name: "Saqlash" })).toBeEnabled();
  expect((await certRows(k)).get(C)!.status, "soxta PDF — saqlanmadi").toBe("NONE");

  // 5) Toʻgʻri PDF, «Saqlash» ikki marta — bitta sertifikat
  await dlg.getByTestId("certificate-file").setInputFiles({ name: "sertifikat-c.pdf", mimeType: "application/pdf", buffer: PDF });
  await dlg.getByRole("button", { name: "Saqlash" }).dblclick();
  await expect(dlg).toBeHidden();
  await expect(rowOf(page, C)).toContainText(`№ ${CERT1}`);
  await expect(rowOf(page, C)).toContainText("Bor");
  expect(
    uploads.filter((s) => s === 201),
    `ikki marta bosish — bitta yaratildi: ${JSON.stringify(uploads)}`,
  ).toHaveLength(1);
  expect(Math.max(...uploads), "500 yoʻq").toBeLessThan(500);

  const cardC = await k.get<CertCard>(`/api/certificates/batches/${st.batch[C]}`);
  expect(cardC.row.certificate?.number).toBe(CERT1);
  expect(cardC.history, "takroriy sertifikat yoʻq — tarix boʻsh").toEqual([]);
  expect(cardC.batches).toEqual([C]);
  st.cert1 = cardC.row.certificate!.id;
  const rows = await certRows(k);
  expect(
    [A, AB, D].map((b) => rows.get(b)!.status),
    "boshqa partiyalarga tegilmadi",
  ).toEqual(["NONE", "NONE", "NONE"]);
  await k.dispose();
});

// ===== Bir nechta partiya (UI) + bonus =====

test("Bir nechta partiya (UI): S11-A + S11-D bitta sertifikat; bonus S11-A-B asl seriya sertifikatini oladi", async ({ page }) => {
  await loginAs(page, "keeper.1", PASSWORD);
  await openList(page);
  await rowOf(page, A)
    .getByRole("button", { name: /^Yuklash/ })
    .click();
  const dlg = page.getByRole("dialog", { name: "Sertifikat yuklash" });
  await expect(dlg).toBeVisible();
  const batches = dlg.getByRole("combobox", { name: /^Partiyalar/ });
  await batches.click();
  const option = (b: string) => page.getByRole("option").filter({ has: page.getByRole("checkbox", { name: b, exact: true }) });
  await expect(option(A)).toHaveAttribute("aria-selected", "true");
  await option(D).click();
  await expect(option(D)).toHaveAttribute("aria-selected", "true");
  await batches.click();
  await expect(dlg.getByText("Sertifikat tanlangan 2 ta partiyaga biriktiriladi")).toBeVisible();
  await fillCert(dlg, CERT2, uz(-60), uz(700));
  await dlg.getByTestId("certificate-file").setInputFiles({ name: "sertifikat-ad.pdf", mimeType: "application/pdf", buffer: PDF2 });
  await dlg.getByRole("button", { name: "Saqlash" }).click();
  await expect(dlg).toBeHidden();
  for (const b of [A, AB, D]) {
    await expect(rowOf(page, b)).toContainText(`№ ${CERT2}`);
    await expect(rowOf(page, b)).toContainText("Bor");
  }
  await expect(rowOf(page, C)).toContainText(`№ ${CERT1}`);

  const k = await as("keeper.1", PASSWORD);
  const rows = await certRows(k);
  expect(rows.get(A)!.certificate?.id, "A va D — bitta sertifikat").toBe(rows.get(D)!.certificate?.id);
  expect(rows.get(AB)!.certificate?.id, "bonus «-B» — asl seriya (S11-A) sertifikati").toBe(rows.get(A)!.certificate?.id);
  const cardA = await k.get<CertCard>(`/api/certificates/batches/${st.batch[A]}`);
  expect([...cardA.batches].sort(), "biriktirilgan partiyalar").toEqual([A, D]);
  // Bonus partiya kartasi ham shu sertifikatni koʻrsatadi
  expect((await k.get<CertCard>(`/api/certificates/batches/${st.batch[AB]}`)).row.certificate?.number).toBe(CERT2);
  await k.dispose();
});

// ===== Almashtirish (API) + ataylab xatolar =====

test("Almashtirish (API): sana tartibi, kelajak sana, soxta PDF — rad; bonus tanlab muddati oʻtgan sertifikat — asl S11-A ga, ikki parallel — bitta; eskisi tarixda", async () => {
  const k = await as("keeper.1", PASSWORD);
  const expired = { number: CERT3, issuedOn: iso(-400), validUntil: iso(-5) };
  const before = await certRows(k);

  const order = await k.multipart(
    "/api/certificates",
    certForm({ batchIds: [st.batch[AB]], number: CERT3, issuedOn: iso(-10), validUntil: iso(-20) }),
  );
  expect([order.status, code(order)], `amal qilish muddati berilgan sanadan oldin: ${order.body}`).toEqual([
    400,
    "certificate.validBeforeIssued",
  ]);
  const future = await k.multipart(
    "/api/certificates",
    certForm({ batchIds: [st.batch[AB]], number: CERT3, issuedOn: iso(3), validUntil: iso(400) }),
  );
  expect([future.status, code(future)], `berilgan sana kelajakda: ${future.body}`).toEqual([400, "certificate.issuedInFuture"]);
  const fake = await k.multipart(
    "/api/certificates",
    certForm({ batchIds: [st.batch[AB]], ...expired, file: { name: "sertifikat.pdf", type: "application/pdf", data: FAKE_PDF } }),
  );
  expect([fake.status, code(fake)], `soxta PDF: ${fake.body}`).toEqual([400, "certificate.fileType"]);
  const noBatch = await k.multipart("/api/certificates", certForm({ batchIds: [], ...expired }));
  expect([noBatch.status, code(noBatch)], `partiyasiz: ${noBatch.body}`).toEqual([400, "certificate.batchesRequired"]);
  const after = await certRows(k);
  for (const b of [A, AB, C, D])
    expect(after.get(b)!.certificate?.id, `rad etilganlar — ${b} oʻzgarmadi`).toBe(before.get(b)!.certificate?.id);

  // Ikki parallel bir xil soʻrov (ikki marta yuborish) — bittasi yaratadi, ikkinchisi 409 «allaqachon biriktirilgan»
  const [r1, r2] = await Promise.all([
    k.multipart("/api/certificates", certForm({ batchIds: [st.batch[AB]], ...expired })),
    k.multipart("/api/certificates", certForm({ batchIds: [st.batch[AB]], ...expired })),
  ]);
  expect([r1, r2].filter((r) => r.status === 201).length, `ikki parallel: ${r1.status} ${r1.body} | ${r2.status} ${r2.body}`).toBe(1);
  const lost = r1.status === 201 ? r2 : r1;
  expect([lost.status, code(lost)], lost.body).toEqual([409, "certificate.alreadyAttached"]);

  const rows = await certRows(k);
  expect(rows.get(A)!.certificate?.number, "bonus tanlandi — sertifikat asl S11-A ga yozildi").toBe(CERT3);
  expect(rows.get(AB)!.certificate?.number).toBe(CERT3);
  expect([rows.get(A)!.status, rows.get(AB)!.status], "muddati oʻtgan").toEqual(["EXPIRED", "EXPIRED"]);
  expect(rows.get(A)!.certificate!.daysLeft).toBe(-5);
  expect(rows.get(D)!.certificate?.number, "D — eski sertifikatda qoldi").toBe(CERT2);
  expect(rows.get(C)!.certificate?.number).toBe(CERT1);

  const cardA = await k.get<CertCard>(`/api/certificates/batches/${st.batch[A]}`);
  expect(
    cardA.history.map((h) => h.certificate.number),
    "eskisi tarixda (bitta, takrorsiz)",
  ).toEqual([CERT2]);
  expect(cardA.history[0].replacedBy).toMatch(/Omborov/);
  expect(cardA.batches).toEqual([A]);
  const cardAB = await k.get<CertCard>(`/api/certificates/batches/${st.batch[AB]}`);
  expect(cardAB.row.certificate?.number, "bonus kartasi — asl seriya sertifikati").toBe(CERT3);
  expect(
    cardAB.history.map((h) => h.certificate.number),
    "bonus kartasi — asl partiya tarixi (bitta, takrorsiz)",
  ).toEqual([CERT2]);
  const tabs = await k.get<CertPage>(`/api/certificates?tab=EXPIRED&q=${encodeURIComponent("Ssenariy-11")}`);
  expect(tabs.items.map((r) => r.batchNumber).sort(), "«Muddati oʻtgan» boʻlimi").toEqual([A, AB]);
  expect(tabs.counts, "boʻlim sonlari").toMatchObject({ all: 4, none: 0, expired: 2, ok: 2 });
  await k.dispose();
});

// ===== Muddati oʻtgan — belgi bor, savdo toʻxtamaydi =====

test("Muddati oʻtgan sertifikat: roʻyxatda belgi; buyurtma (5 dona, FEFO — S11-A) navbatga, topshiriladi — sotuv oʻtadi", async ({
  page,
}) => {
  test.setTimeout(180_000);
  await loginAs(page, "keeper.1", PASSWORD);
  await openList(page);
  await expect(rowOf(page, A)).toContainText("Muddati oʻtgan");
  await expect(rowOf(page, A)).toContainText(`№ ${CERT3}`);
  await expect(
    rowOf(page, A).getByRole("button", { name: /^Yuklash/ }),
    "muddati oʻtgan — yangisini yuklash taklif qilinadi",
  ).toBeVisible();
  await page.getByRole("tab", { name: /^Muddati oʻtgan/ }).click();
  await expect(rowOf(page, A)).toHaveCount(1);
  await expect(rowOf(page, AB)).toHaveCount(1);
  await expect(rowOf(page, D)).toHaveCount(0);

  const c = await ceo();
  const i = await ids(c);
  const draft = await c.post<Order>("/api/orders", {
    warehouseId: i.whA,
    customerId: i.customer,
    deliveryType: "PICKUP",
    paymentType: "TRANSFER",
    lines: [{ productId: i.product, qty: SOLD }],
  });
  expect(cents(draft.total), "5 × 15 000,50").toBe(SALE);
  const sub = await c.post<Order>(`/api/orders/${draft.id}/submit`, {});
  const queued = sub.status === "PENDING_APPROVAL" ? await c.post<Order>(`/api/orders/${draft.id}/approve`, {}) : sub;
  expect(queued.status, "sertifikat muddati oʻtgani buyurtmani toʻxtatmaydi").toBe("QUEUED");
  st.order = draft.id;

  const keeper = await as("keeper.1", PASSWORD);
  await keeper.post(`/api/orders/${draft.id}/time`, { pickMinutes: 15, markMinutes: 10 });
  const pickers = await keeper.get<{ id: number; name: string }[]>(`/api/orders/pickers?branchId=${i.a}`);
  const picker = pickers.find((p) => /Yigʻuvchiyev/.test(p.name));
  expect(picker, "picker.1 yigʻuvchilar roʻyxatida").toBeTruthy();
  await keeper.post(`/api/orders/${draft.id}/assign-picker`, { pickerId: picker!.id, reason: "Ssenariy-11 sinovi" });
  const pk = await as("picker.1", PASSWORD);
  const picking = await pk.post<Order>(`/api/orders/${draft.id}/pick/start`);
  await pk.post(`/api/orders/${draft.id}/pick/finish`, { lines: picking.lines.map((l) => ({ lineId: l.id })) });
  await pk.dispose();
  const after = await keeper.get<Order>(`/api/orders/${draft.id}`);
  if (after.status === "MARKING") {
    const mk = await as("marker.1", PASSWORD);
    const work = await mk.post<{ unmarkedLines: { lineId: number }[] }>(`/api/marking/orders/${draft.id}/start`);
    await mk.post(`/api/marking/orders/${draft.id}/confirm`, { lineIds: work.unmarkedLines.map((l) => l.lineId) });
    await mk.post(`/api/marking/orders/${draft.id}/finish`, { verified: false });
    await mk.dispose();
  }
  await keeper.post(`/api/orders/${draft.id}/check`, { checkedLines: after.lines.map((l) => l.id), places: 1 });
  await keeper.dispose();
  await c.post("/api/trips/pickup", { orderId: draft.id });
  // Kalit yoqiq — «Oʻzi olib ketadi» topshirish isbot (rasm + ism) bilan
  const h = await c.multipart(`/api/trips/pickup/${draft.id}/handover-proof`, {
    photos: { name: "topshirish.png", mimeType: "image/png", buffer: PNG },
    receiverName: RECEIVER,
  });
  expect(ok(h), `topshirish: ${h.status} ${h.body}`).toBeTruthy();
  st.sale = (JSON.parse(h.body) as { sale: string }).sale;
  const done = await c.get<Order>(`/api/orders/${draft.id}`);
  expect(done.status, "sotuv oʻtdi — «Yetkazildi»").toBe("DELIVERED");
  expect(cents(done.total)).toBe(SALE);

  // Sotilgan 5 dona — aynan muddati oʻtgan sertifikatli seriyadan (S11-A / S11-A-B); C va D ga tegilmagan
  const q = await batchQty(c, i.product, i.a);
  expect((q.get(A) ?? 0) + (q.get(AB) ?? 0), "S11-A + S11-A-B: 44 − 5").toBe(IN_A + BONUS - SOLD);
  expect([q.get(C), q.get(D)]).toEqual([IN_C - FS_C, IN_D]);
  // Sertifikat sotuvdan keyin ham oʻsha (sotuv sertifikatga tegmaydi)
  expect((await certRows(c, i.a)).get(A)!.certificate?.number).toBe(CERT3);
  await c.dispose();
});

// ===== Ruxsat =====

test("Ruxsat (buyer.1 — faqat koʻrish): roʻyxat va karta ochiq, «Yuklash» tugmalari yoʻq; API yuklash va partiya tanlash — 403", async ({
  page,
}) => {
  await loginAs(page, "buyer.1", PASSWORD);
  await openList(page);
  await expect(page.getByRole("button", { name: /yuklash/i })).toHaveCount(0);
  await expect(rowOf(page, A)).toContainText("Muddati oʻtgan");
  await rowOf(page, A)
    .getByRole("button", { name: /^Koʻrish/ })
    .click();
  const cardDlg = page.getByRole("dialog");
  await expect(cardDlg.getByText(CERT3, { exact: true }).first()).toBeVisible();
  await expect(cardDlg.getByText("Oldingi sertifikatlar")).toBeVisible();
  await expect(cardDlg.getByText(`№ ${CERT2}`).first()).toBeVisible();
  await expect(cardDlg.getByText(/^Almashtirdi: .*Omborov/)).toBeVisible();
  await expect(cardDlg.getByRole("button", { name: "Almashtirish" })).toHaveCount(0);

  const by = await as("buyer.1", PASSWORD);
  const before = await certRows(by);
  const up = await by.multipart(
    "/api/certificates",
    certForm({ batchIds: [st.batch[D]], number: "UZ-S11-BUYER", issuedOn: iso(-1), validUntil: iso(300) }),
  );
  expect(up.status, `buyer.1 yuklash: ${up.body}`).toBe(403);
  expect((await by.rawGet(`/api/certificates/products?q=Ssenariy-11`)).status).toBe(403);
  expect((await by.rawGet(`/api/certificates/products/${st.product}/batches`)).status).toBe(403);
  const file = await by.rawGet(`/api/certificates/${st.cert1}/file`);
  expect(file.status, "faylni koʻrish — ochiq").toBe(200);
  expect((await certRows(by)).get(D)!.certificate?.number, "rad etilgan — oʻzgarmadi").toBe(before.get(D)!.certificate?.number);
  await by.dispose();
});

// ===== Boshqa filial =====

test("B filial (keeper.s11): sertifikat koʻrinadi, qoldiq — faqat B niki; B ga kirmagan partiyalar koʻrinmaydi va ularga yuklab boʻlmaydi", async ({
  page,
}) => {
  const kb = await as(KEEPER_B.login, PASSWORD);
  const rows = await certRows(kb);
  expect([...rows.keys()], "B da faqat S11-C").toEqual([C]);
  expect(rows.get(C)!.qty, "B qoldigʻi — 8 (A dagi 12 emas)").toBe(FS_C);
  expect([rows.get(C)!.status, rows.get(C)!.certificate?.number], "A da yuklangan sertifikat B da ham").toEqual(["OK", CERT1]);
  const file = await kb.rawGet(`/api/certificates/${st.cert1}/file`);
  expect(file.status).toBe(200);
  const peek = await kb.rawGet(`/api/certificates/batches/${st.batch[A]}`);
  expect([403, 404], `B xodimi A partiyasi kartasi: ${peek.status}`).toContain(peek.status);
  const foreign = await kb.multipart(
    "/api/certificates",
    certForm({ batchIds: [st.batch[A]], number: "UZ-S11-B", issuedOn: iso(-1), validUntil: iso(300) }),
  );
  expect([foreign.status, code(foreign)], `B xodimi A partiyasiga: ${foreign.body}`).toEqual([404, "error.notFound"]);
  await kb.dispose();

  const c = await ceo();
  const i = await ids(c);
  const rowsA = await certRows(c, i.a);
  const rowsB = await certRows(c, i.b);
  expect([rowsA.get(C)!.qty, rowsB.get(C)!.qty], "CEO: filial boʻyicha qoldiq").toEqual([IN_C - FS_C, FS_C]);
  expect((await certRows(c)).get(C)!.qty, "CEO: barcha filiallar — jami").toBe(IN_C);
  expect((await certRows(c, i.a)).get(A)!.certificate?.number).toBe(CERT3);
  await c.dispose();

  await loginAs(page, KEEPER_B.login, PASSWORD);
  await page.goto("/certificates");
  await page.getByPlaceholder("Dori, partiya yoki sertifikat raqami").fill("Ssenariy-11");
  await expect(rowOf(page, C)).toHaveCount(1);
  await expect(rowOf(page, C)).toContainText(`№ ${CERT1}`);
  await expect(rowOf(page, C)).toContainText(String(FS_C));
  await expect(rowOf(page, A)).toHaveCount(0);
});

// ===== Solishtirish =====

test("SOLISHTIRISH (API, tiyinigacha): qoldiq = jurnal (A, B, jami, /api/stock, sertifikatlar roʻyxati); qarz = sotuv − toʻlov", async () => {
  const c = await ceo();
  const i = await ids(c);
  const d = iso();

  // Toʻlov 20 000,25 (kassa) — qarz = hujjatlar − toʻlovlar
  const pay = await c.post<{ id: number; amount: string }>("/api/payments/customer", {
    branchId: i.a,
    customerId: i.customer,
    accountId: i.kassa,
    amount: plain(PAY),
  });
  expect(cents(pay.amount)).toBe(PAY);
  await c.post(`/api/payments/customer/${pay.id}/post`, {});

  // 1) Qoldiq = jurnal
  const qa = await stockOf(c, i.product, i.a, "A");
  const qb = await stockOf(c, i.product, i.b, "B");
  expect([qa, qb], "A 61, B 8").toEqual([A_TOTAL, B_TOTAL]);
  const all = await stockOf(c, i.product, undefined, "jami");
  expect(all, "jami = kirim (bonus bilan) − sotuv; FS umumiy qoldiqni oʻzgartirmaydi").toBe(IN_A + BONUS + IN_C + IN_D - SOLD);
  expect(all).toBe(qa + qb);
  for (const [branch, qty] of [
    [i.a, qa],
    [i.b, qb],
  ]) {
    const stock = await c.get<{ items: { productId: number; qty: number }[] }>(
      `/api/stock?branchId=${branch}&q=${encodeURIComponent("Ssenariy-11")}&size=100`,
    );
    expect(
      stock.items.filter((r) => r.productId === i.product).reduce((s, r) => s + r.qty, 0),
      `/api/stock (${branch}) = kartochka`,
    ).toBe(qty);
  }
  // Sertifikatlar qoldiqqa tegmaydi: roʻyxatdagi partiya qoldigʻi = kartochka (har filial)
  for (const branch of [i.a, i.b]) {
    const fromCard = await batchQty(c, i.product, branch);
    const fromCert = await certRows(c, branch);
    for (const [b, q] of fromCard) if (q > 0) expect(fromCert.get(b)?.qty, `sertifikatlar roʻyxati ${b} (${branch})`).toBe(q);
    for (const [b, r] of fromCert) expect(fromCard.get(b) ?? 0, `kartochka ${b} (${branch})`).toBe(r.qty);
  }
  // Hujjat turi boʻyicha sof harakat: kirim +74, sotuv −5, FS (A −8, B +8) jami 0
  const card = await c.get<Card>(`/api/stock/product-card/${i.product}`);
  const net = new Map<string, number>();
  for (const m of card.moves) net.set(m.docType, (net.get(m.docType) ?? 0) + m.in - m.out);
  expect(net.get("KR"), `kirim: ${JSON.stringify([...net.entries()])}`).toBe(IN_A + BONUS + IN_C + IN_D);
  expect(
    [...net.values()].reduce((s, v) => s + v, 0),
    "hamma harakat = jami",
  ).toBe(all);

  // 2) Mijoz qarzi = sotuv − toʻlov
  const od = await c.get<{ debt: string; advance: string; docs: { open: string }[] }>(
    `/api/payments/customer/open-docs?branchId=${i.a}&customerId=${i.customer}`,
  );
  expect(cents(od.debt), "ochiq hujjatlar: 75 002,50 − 20 000,25").toBe(DEBT);
  expect(od.docs.reduce((s, x) => s + cents(x.open), 0n)).toBe(DEBT);
  type Act = { opening: string; closing: string; debitTotal: string; creditTotal: string; lines: { debit: string; credit: string }[] };
  const act = await c.get<Act>(`/api/debts/customers/${i.customer}/act?branchId=${i.a}&from=${RUN_DAY}&to=${d}`);
  expect(cents(act.opening)).toBe(0n);
  expect(
    act.lines.reduce((s, l) => s + cents(l.debit), 0n),
    "akt: debet qatorlari = jami",
  ).toBe(cents(act.debitTotal));
  expect(
    act.lines.reduce((s, l) => s + cents(l.credit), 0n),
    "akt: kredit qatorlari = jami",
  ).toBe(cents(act.creditTotal));
  expect([cents(act.debitTotal), cents(act.creditTotal), cents(act.closing)], "akt: sotuv, toʻlov, yakuniy").toEqual([SALE, PAY, DEBT]);
  type Debt = { rows: { counterpartyId: number; buckets: { debt: string; advance: string } }[] };
  const row = (await c.get<Debt>(`/api/debts/customers?branchId=${i.a}`)).rows.find((r) => r.counterpartyId === i.customer);
  expect([cents(row?.buckets.debt), cents(row?.buckets.advance)], "qarz hisoboti = akt").toEqual([DEBT, 0n]);
  type Statement = { income: string; expense: string; closing: string };
  const stm = await c.get<Statement>(`/api/money-accounts/${i.kassa}/statement?from=${RUN_DAY}&to=${d}`);
  expect([cents(stm.income), cents(stm.expense), cents(stm.closing)], "kassa: tushum − chiqim").toEqual([PAY, 0n, PAY]);
  await c.dispose();
});

// ===== Kalit qayta oʻchiriladi =====

test("Kalit qayta OʻCHIQ: sertifikatlar bor boʻlsa ham API yopiq, menyuda yoʻq; qoldiq va qarz oʻzgarmaydi", async ({ page }) => {
  const c = await ceo();
  await setFlag(c, false);
  const i = await ids(c);
  const k = await as("keeper.1", PASSWORD);
  for (const url of ["/api/certificates", `/api/certificates/batches/${st.batch[A]}`, `/api/certificates/${st.cert1}/file`]) {
    const r = await k.rawGet(url);
    expect([r.status, code(r)], `kalit oʻchiq: GET ${url}`).toEqual([403, "feature.off"]);
  }
  await k.dispose();
  expect(await stockOf(c, i.product, i.a, "A")).toBe(A_TOTAL);
  const od = await c.get<{ debt: string }>(`/api/payments/customer/open-docs?branchId=${i.a}&customerId=${i.customer}`);
  expect(cents(od.debt)).toBe(DEBT);
  await c.dispose();

  await loginAs(page, "keeper.1", PASSWORD);
  await expect(page.locator('a[href="/stock"]').first()).toBeAttached();
  await expect(page.locator('a[href="/certificates"]')).toHaveCount(0);
});
