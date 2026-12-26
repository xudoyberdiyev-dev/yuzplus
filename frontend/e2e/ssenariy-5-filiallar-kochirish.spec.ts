import { expect, request, test, type APIRequestContext, type Locator, type Page } from "@playwright/test";
import { RUN_DAY } from "./run-day";

/**
 * Sinovchi xodim — 5-ssenariy: filiallar orasida koʻchirish (FS — filiallararo savdo, SPEC 2 va 5: tannarxda, QQS ustiga,
 * «Qoralama → Yoʻlda → Qabul qilindi»). A — «Toshkent» (Markaziy ombor), B — «E2E Samarqand» (Samarqand ombori, first-run yaratadi).
 *
 * Zanjir: A ga kirim 100 dona (UI) → FS-1 40 dona (UI, «Joʻnatish» ikki marta) → B da qabuldan oldin sotish — rad →
 * ikki parallel qoralama (35 + 35 > boʻsh 60) — bittasi joʻnaydi → B qabul qiladi (ikki xodim bir vaqtda — bitta) →
 * Qabul zonasi sotuvga yopiq → ZK Asosiy saqlashga → B da 12 dona sotuv (oʻzi olib ketadi) → 5 dona qaytarish (QM).
 * Ataylab: 0, manfiy, qoldiqdan koʻp, oʻz filialiga FS, ortiqcha/izohsiz kamomadli qabul, filial devori (A xodimi B hujjatini
 * qabul qila olmaydi va B buyurtmasini ocha olmaydi; B xodimi A qoralamasini joʻnata/bekor qila olmaydi, tannarxni koʻrmaydi).
 * Oxirida SOLISHTIRISH (API, tiyinigacha): har filial qoldigʻi = jurnal yigʻindisi, A + B + yoʻldagi = kirim − sotuv + qaytarish,
 * tannarx B ga oʻzgarmay oʻtgan, FS summasi = tannarx × miqdor + QQS, filiallararo qarz = FS lar, savdo va qarz hisobotlari.
 * Kasr miqdor — alohida, oxirgi test (serial rejimda yiqilsa boshqalariga taʼsir qilmasin).
 */
test.describe.configure({ mode: "serial" });

const BASE = process.env.E2E_BASE_URL ?? "http://localhost:3000";
const CEO_LOGIN = process.env.E2E_CEO_LOGIN ?? "ceo";
const CEO_PASSWORD = "Yangi-CEO-parol-2026";
const PASSWORD = "Rol-parol-2026";
const TEMP_PASSWORD = "Vaqtincha-parol-2026";

const PRODUCT = "Ssenariy-5 Paratsetamol 500 mg";
const BATCH = "SSN-05A";
const CUSTOMER = "Ssenariy-5 Samarqand Dorixona";
const B_NAME = "E2E Samarqand";
const KEEPER_B = { login: "keeper.s5", first: "Botir", last: "Beshinchiyev", role: "WAREHOUSE_MANAGER", phone: "918775001" };
const PICKER_B = { login: "picker.s5", first: "Pulat", last: "Beshinchiyev", role: "PICKER", phone: "918775002" };
const MARKER_B = { login: "marker.s5", first: "Malika", last: "Beshinchiyeva", role: "MARKER", phone: "918775003" };

// ===== Kutilgan raqamlar (tiyin / dona) =====
const IN = 100;
const COST = 456_789n; // 4 567,89 — faktura narxi (partiya tannarxi)
const PRICE_B = 678_901n; // 6 789,01 — B filial narxi (QQS bilan)
const FS1 = 40; // UI
const FS2 = 35; // ikki parallel qoralamadan bittasi
const SOLD = 12;
const RET = 5;
const A_LEFT = IN - FS1 - FS2; // 25
const B_LEFT = FS1 + FS2 - SOLD + RET; // 68

/** «61728.35» → 6172835n (float ishlatilmaydi). */
function cents(s: string | null | undefined): bigint {
  const t = (s ?? "0").trim();
  const neg = t.startsWith("-");
  const [i, f = ""] = (neg ? t.slice(1) : t).split(".");
  const v = BigInt(i || "0") * 100n + BigInt((f + "00").slice(0, 2));
  return neg ? -v : v;
}

/** Musbat son uchun HALF_UP boʻlish. */
const divHalfUp = (n: bigint, d: bigint) => (2n * n + d) / (2n * d);

/** FsPricing: baza = tannarx × miqdor; QQS = baza × stavka / 100 (HALF_UP); summa = baza + QQS. */
function fsGross(qty: number, vatRate: bigint): bigint {
  const net = COST * BigInt(qty);
  return net + divHalfUp(net * vatRate, 100n);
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

async function searchPick(page: Page, label: string, q: string, option: RegExp) {
  await page.getByRole("combobox", { name: label, exact: true }).click();
  await page.getByPlaceholder("Qidirish").fill(q);
  await page.getByRole("option", { name: option }).first().click();
}

type Raw = { status: number; body: string };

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
  return { get, rawGet, post, raw, dispose: () => ctx.dispose() };
}

type Api = Awaited<ReturnType<typeof as>>;
const ceo = () => as(CEO_LOGIN, CEO_PASSWORD);

type Zone = { id: number; type: string; name: string; sellable: boolean };
type Warehouse = { id: number; branchId: number; name: string; zones: Zone[] };
type Branch = { id: number; name: string; vatPayer: boolean };
type Ids = {
  a: number;
  b: number;
  bVatPayer: boolean;
  whA: number;
  whB: number;
  mainA: number;
  recvB: number;
  mainB: number;
  product: number;
};

async function ids(api: Api): Promise<Ids> {
  const branches = await api.get<Branch[]>("/api/branches");
  const a = branches.find((x) => /Toshkent/.test(x.name));
  const b = branches.find((x) => x.name === B_NAME);
  expect(a && b, "first-run «Toshkent» va «E2E Samarqand» filiallarini yaratadi").toBeTruthy();
  const whsA = await api.get<Warehouse[]>(`/api/warehouses?branchId=${a!.id}`);
  const whsB = await api.get<Warehouse[]>(`/api/warehouses?branchId=${b!.id}`);
  const whA = whsA.find((w) => /Markaziy ombor/.test(w.name));
  const whB = whsB.find((w) => /Samarqand ombori/.test(w.name));
  expect(whA && whB, "Markaziy ombor va Samarqand ombori").toBeTruthy();
  const zone = (w: Warehouse, type: string) => w.zones.find((z) => z.type === type)?.id;
  const products = await api.get<{ items: { id: number; name: string }[] }>(`/api/products?q=${encodeURIComponent("Ssenariy-5")}`);
  const out = {
    a: a!.id,
    b: b!.id,
    bVatPayer: b!.vatPayer,
    whA: whA!.id,
    whB: whB!.id,
    mainA: zone(whA!, "MAIN"),
    recvB: zone(whB!, "RECEIVING"),
    mainB: zone(whB!, "MAIN"),
    product: products.items.find((p) => p.name === PRODUCT)?.id,
  };
  for (const [k, v] of Object.entries(out)) expect(v, `tayyorlov: ${k}`).not.toBeUndefined();
  return out as Ids;
}

type Card = {
  total: number;
  avgCost: string | null;
  lines: { branchId: number; batchId: number; batch: string; zoneType: string; cost: string | null; qty: number }[];
  moves: { docType: string; docNumber: string; in: number; out: number }[];
};
type FsLine = {
  id: number;
  batchId: number;
  qty: number;
  receivedQty: number | null;
  unitCost: string | null;
  amount: string | null;
  vatRate: string | null;
};
type Fs = {
  id: number;
  number: string;
  status: string;
  total: string | null;
  vatTotal: string | null;
  invoiceNumber: string | null;
  shortageQty: number;
  totalQty: number;
  lines: FsLine[];
};
type Order = { id: number; number: string; status: string; total: string; lines: { id: number }[] };
type Balance = { debtor: { id: number }; creditor: { id: number }; amount: string };

const card = (api: Api, product: number, branch?: number) =>
  api.get<Card>(`/api/stock/product-card/${product}${branch ? `?branchId=${branch}` : ""}`);

/** Filial qoldigʻi: kartochka jami = jurnal (harakatlar) yigʻindisi — har chaqiruvda tekshiriladi. */
async function stockOf(api: Api, product: number, branch: number, what: string): Promise<number> {
  const c = await card(api, product, branch);
  expect(
    c.moves.reduce((s, m) => s + m.in - m.out, 0),
    `${what}: jurnal yigʻindisi = qoldiq`,
  ).toBe(c.total);
  return c.total;
}

/** B → A filiallararo qarz (berilgan juftlik; yoʻq boʻlsa 0). */
async function owed(api: Api, debtor: number, creditor: number): Promise<bigint> {
  const rows = await api.get<Balance[]>("/api/branch-sales/balances");
  return rows.filter((r) => r.debtor.id === debtor && r.creditor.id === creditor).reduce((s, r) => s + cents(r.amount), 0n);
}

/** Shu ssenariy FS laridan «Yoʻlda» turgan miqdor. */
async function inTransit(api: Api, b: number): Promise<number> {
  const page = await api.get<{ items: { id: number; qty: number }[] }>(`/api/branch-sales?branchId=${b}&status=IN_TRANSIT&size=200`);
  return page.items.filter((x) => st.fs.includes(x.id)).reduce((s, x) => s + x.qty, 0);
}

const st: {
  batch: number;
  baseOwed: bigint;
  vatRate: bigint;
  fs: number[];
  fs1: number;
  fs2: number;
  fsLoser: number;
  order: number;
  zk: number;
} = { batch: 0, baseOwed: 0n, vatRate: 0n, fs: [], fs1: 0, fs2: 0, fsLoser: 0, order: 0, zk: 0 };

async function newEmployee(api: Api, branch: number, e: typeof KEEPER_B) {
  await api.post("/api/employees", {
    branchId: branch,
    firstName: e.first,
    lastName: e.last,
    fullName: `${e.first} ${e.last}`,
    login: e.login,
    phone: e.phone,
    roleCode: e.role,
    temporaryPassword: TEMP_PASSWORD,
  });
  // Birinchi kirish: vaqtinchalik parol → doimiy (API orqali)
  const u = await as(e.login, TEMP_PASSWORD);
  await u.post("/api/auth/password", { currentPassword: TEMP_PASSWORD, newPassword: PASSWORD });
  await u.dispose();
}

async function fsDraft(api: Api, i: Ids, qty: unknown, toWarehouse = i.whB): Promise<Raw> {
  return api.raw("/api/branch-sales", { fromZoneId: i.mainA, toWarehouseId: toWarehouse, lines: [{ batchId: st.batch, qty }] });
}

const code = (r: Raw) => {
  try {
    return (JSON.parse(r.body) as { code?: string }).code ?? "";
  } catch {
    return "";
  }
};
const detail = (r: Raw) => {
  try {
    return (JSON.parse(r.body) as { detail?: string }).detail ?? "";
  } catch {
    return "";
  }
};

// ===== Tayyorlov =====

test("Tayyorlov (CEO): mahsulot, kirim 100 dona «4 567,89» (UI); API — B narxi, B mijozi, B xodimlari", async ({ page }) => {
  test.setTimeout(180_000);
  await loginHome(page, CEO_LOGIN, CEO_PASSWORD);

  await page.goto("/products");
  await page.getByRole("button", { name: "Mahsulot qoʻshish" }).first().click();
  await field(page, "Mahsulot nomi").fill(PRODUCT);
  await field(page, "Shartnomadagi nomi").fill("Парацетамол таблетки 500 мг");
  await field(page, "Klassifikator nomi").fill("Paratsetamol");
  await choose(page, "Ishlab chiqaruvchi", /Nobel E2E/);
  await choose(page, "Kategoriya", /Analgetiklar E2E/);
  await field(page, "IKPU kodi").fill("03004001001000051");
  await field(page, "Farm ID").fill("FRM-SSN-0051");
  await field(page, "Shtrix-kodlar").fill("4780000000076");
  await field(page, "Shtrix-kodlar").press("Enter");
  await page.getByRole("button", { name: "Saqlash", exact: true }).click();
  await expect(page.getByText("Mahsulot saqlandi")).toBeVisible();

  // Kirim (A): qoralama → qabul → oʻtkazish
  await page.goto("/receipts");
  await page.getByRole("button", { name: "Yangi kirim" }).first().click();
  await choose(page, "Ombor", /Markaziy ombor/);
  await searchPick(page, "Yetkazib beruvchi", "Pharm", /Pharm Supply E2E/);
  await field(page, "Yetkazib beruvchi nakladnoyi raqami").fill("SSN-NAK-5A");
  await searchPick(page, "Mahsulot", "Ssenariy-5", /Ssenariy-5 Paratsetamol/);
  await choose(page, "Zona", /Asosiy saqlash/);
  await field(page, "Partiya").fill(BATCH);
  await field(page, "Yaroqlilik").fill("31.12.2029");
  await field(page, "Soni").fill(String(IN));
  await field(page, "Faktura narxi (1 dona)").fill("4 567,89");
  await page.getByRole("button", { name: "Qator qoʻshish" }).click();
  await page.getByRole("button", { name: "Qoralamani saqlash" }).click();
  await expect(page.getByText("Qoralama saqlandi")).toBeVisible();
  await page.getByRole("button", { name: "Qabul qilish" }).click();
  const accept = page.getByRole("dialog", { name: "Tovarni qabul qilish" });
  await accept.getByLabel(/^Yaroqli\s*\*?$/).fill(String(IN));
  await accept.getByRole("button", { name: "Qabulni tasdiqlash" }).click();
  await expect(page.getByText("Tovar Qabul zonasida — sotuvga yopiq")).toBeVisible();
  await page.getByRole("button", { name: "Oʻtkazish", exact: true }).first().click();
  const postDialog = page.getByRole("dialog", { name: "Kirimni oʻtkazish" });
  if (await postDialog.isVisible().catch(() => false)) await postDialog.getByRole("button", { name: "Oʻtkazish" }).click();
  await expect(page.getByText("Kirim oʻtkazildi").first()).toBeVisible();

  const c = await ceo();
  const i = await ids(c);
  const cardA = await card(c, i.product, i.a);
  const line = cardA.lines.find((l) => l.batch === BATCH && l.qty > 0);
  expect(line, "kirim partiyasi A kartochkasida").toBeTruthy();
  st.batch = line!.batchId;
  expect(cents(line!.cost), "partiya tannarxi «4 567,89»").toBe(COST);
  expect(line!.zoneType, "oʻtkazilgan kirim — Asosiy saqlashda").toBe("MAIN");
  expect(await stockOf(c, i.product, i.a, "A")).toBe(IN);
  expect(await stockOf(c, i.product, i.b, "B")).toBe(0);

  // B narxi (bazaviy narx turi), B mijozi (zonasiz), B xodimlari
  const types = await c.get<{ id: number; code: string; base: boolean }[]>("/api/price-types");
  const base = types.find((t) => t.base);
  expect(base, "bazaviy narx turi").toBeTruthy();
  const no = await c.post<{ id: number }>("/api/price-changes", {
    branchId: i.b,
    effectiveFrom: today(),
    note: "Ssenariy-5",
    lines: [{ productId: i.product, priceTypeId: base!.id, newPrice: "6789.01" }],
  });
  await c.post(`/api/price-changes/${no.id}/submit`, {});
  await c.post("/api/counterparties", { tin: "307775001", name: CUSTOMER, customer: true, supplier: false, kind: "PHARMACY" });
  for (const e of [KEEPER_B, PICKER_B, MARKER_B]) await newEmployee(c, i.b, e);

  st.baseOwed = await owed(c, i.b, i.a);
  await c.dispose();
});

// ===== Ataylab: notoʻgʻri FS =====

test("Ataylab (API): FS 0, manfiy, qoldiqdan koʻp (101), oʻz filialiga — rad, aniq xato; qoralama yaratilmaydi", async () => {
  const c = await ceo();
  const i = await ids(c);
  const before = (await c.get<{ total: number }>(`/api/branch-sales?branchId=${i.a}&size=1`)).total;

  for (const qty of [0, -5]) {
    const r = await fsDraft(c, i, qty);
    expect(r.status, `miqdor ${qty}: ${r.body}`).toBe(400);
    expect(code(r), `miqdor ${qty}`).toBe("validation.failed");
  }
  const over = await fsDraft(c, i, IN + 1);
  expect(over.status, over.body).toBe(409);
  expect(code(over)).toBe("transfer.zk.notEnough");
  expect(detail(over), "xato nima yetmasligini aytadi").toMatch(new RegExp(`${BATCH}.*boʻsh ${IN} \\(zahirada 0\\), kerak ${IN + 1}`));

  const same = await fsDraft(c, i, 1, i.whA);
  expect(same.status, same.body).toBe(400);
  expect(code(same)).toBe("transfer.fs.sameBranch");

  expect((await c.get<{ total: number }>(`/api/branch-sales?branchId=${i.a}&size=1`)).total, "yangi FS yoʻq").toBe(before);
  expect(await stockOf(c, i.product, i.a, "A")).toBe(IN);
  await c.dispose();
});

// ===== FS-1 (UI) =====

test("FS-1 (UI, CEO): 40 dona → «Joʻnatish» ikki marta — bitta chiqim; A 60, yoʻlda 40, B 0; summa = tannarx + QQS", async ({ page }) => {
  await loginHome(page, CEO_LOGIN, CEO_PASSWORD);
  await page.goto("/branch-sales/new");
  await expect(page.getByRole("heading", { name: "Yangi filiallararo savdo" })).toBeVisible();
  await choose(page, "Qaysi ombordan", /Markaziy ombor/);
  await choose(page, "Zona", /Asosiy saqlash/);
  await choose(page, "Xaridor ombori", /Samarqand ombori/);
  await page.getByLabel(new RegExp(`${BATCH} — joʻnatish soni`)).fill(String(FS1));
  await expect(page).toHaveURL(/\/branch-sales\/\d+$/);
  await expect(page.getByRole("main").getByText(/^Saqlandi · /)).toBeVisible();
  st.fs1 = Number(/\/branch-sales\/(\d+)$/.exec(page.url())![1]);
  st.fs.push(st.fs1);
  await page.getByRole("button", { name: "Joʻnatish", exact: true }).click();
  await page.getByRole("dialog").last().getByRole("button", { name: "Joʻnatish", exact: true }).dblclick();
  // Ikkinchi bosish muvaffaqiyat xabarini almashtirishi mumkin — holat sahifadagi bosqich va izohdan tekshiriladi
  await expect(page.getByRole("main").getByText(/^Joʻnatildi · \d{2}\.\d{2}\.\d{4}/)).toBeVisible();
  await expect(page.getByRole("button", { name: "Qabul qilish", exact: true })).toBeVisible();
  await expect(page.getByText(/HF-[A-Z]{3}-\d{6}/).first()).toBeVisible();

  const c = await ceo();
  const i = await ids(c);
  const fs = await c.get<Fs>(`/api/branch-sales/${st.fs1}`);
  expect(fs.status).toBe("IN_TRANSIT");
  expect(fs.totalQty).toBe(FS1);
  expect(fs.invoiceNumber).toMatch(/^HF-[A-Z]{3}-\d{6}$/);
  const l = fs.lines[0];
  expect(cents(l.unitCost), "FS narxi = partiya tannarxi").toBe(COST);
  expect(l.vatRate, "QQS stavkasi butun son").toMatch(/^\d+$/);
  st.vatRate = BigInt(l.vatRate!);
  expect(cents(fs.total), "FS summasi = tannarx × 40 + QQS").toBe(fsGross(FS1, st.vatRate));
  expect(cents(fs.vatTotal)).toBe(fsGross(FS1, st.vatRate) - COST * BigInt(FS1));

  const cardA = await card(c, i.product, i.a);
  const outs = cardA.moves.filter((m) => m.docType === "FS");
  expect(
    outs.map((m) => m.out),
    "ikki marta bosish — bitta FS chiqimi",
  ).toEqual([FS1]);
  const a = await stockOf(c, i.product, i.a, "A");
  const b = await stockOf(c, i.product, i.b, "B");
  const transit = await inTransit(c, i.b);
  expect([a, b, transit]).toEqual([IN - FS1, 0, FS1]);
  expect(a + b + transit, "A + B + yoʻldagi = kirim").toBe(IN);
  expect((await card(c, i.product)).total, "umumiy kartochka = A + B (yoʻldagi hech qayerda emas)").toBe(a + b);
  expect((await owed(c, i.b, i.a)) - st.baseOwed, "B ning A ga qarzi = FS-1").toBe(fsGross(FS1, st.vatRate));

  // B ombor mudiri tannarxni koʻrmaydi (API da ham)
  const kb = await as(KEEPER_B.login, PASSWORD);
  const seen = await kb.get<Fs>(`/api/branch-sales/${st.fs1}`);
  expect(seen.total, "keeper.s5: FS summasi yuborilmaydi").toBeNull();
  expect(seen.lines[0].unitCost, "keeper.s5: tannarx yuborilmaydi").toBeNull();
  expect(seen.lines[0].amount).toBeNull();
  await kb.dispose();
  await c.dispose();
});

// ===== Filial devori va qabuldan oldin sotish =====

test("Filial devori: A xodimi B ga qabul qila olmaydi; B xodimi FS yarata olmaydi; qabuldan oldin B da sotib boʻlmaydi", async () => {
  const c = await ceo();
  const i = await ids(c);

  const ka = await as("keeper.1", PASSWORD);
  const recv = await ka.raw(`/api/branch-sales/${st.fs1}/receive`, { toZoneId: i.recvB });
  expect(recv.status, `keeper.1 B ga qabul: ${recv.body}`).toBe(404);

  const kb = await as(KEEPER_B.login, PASSWORD);
  const create = await kb.raw("/api/branch-sales", { fromZoneId: i.mainA, toWarehouseId: i.whB, lines: [{ batchId: st.batch, qty: 1 }] });
  expect([400, 403, 404], `keeper.s5 A zonasidan FS: ${create.status} ${create.body}`).toContain(create.status);
  await kb.dispose();

  // B buyurtmasi: qoralama → yuborish rad (qoldiq yoʻq — tovar hali yoʻlda)
  const customers = await c.get<{ items: { id: number; name: string }[] }>(
    `/api/counterparties?role=CUSTOMER&q=${encodeURIComponent("Ssenariy-5")}`,
  );
  const customer = customers.items.find((x) => x.name === CUSTOMER)?.id;
  expect(customer, "B mijozi").toBeTruthy();
  const draft = await c.post<Order>("/api/orders", {
    warehouseId: i.whB,
    customerId: customer,
    deliveryType: "PICKUP",
    paymentType: "TRANSFER",
    lines: [{ productId: i.product, qty: SOLD }],
  });
  st.order = draft.id;
  expect(cents(draft.total), "buyurtma = B narxi × 12").toBe(PRICE_B * BigInt(SOLD));
  const sub = await c.raw(`/api/orders/${draft.id}/submit`, {});
  expect(sub.status, sub.body).toBe(400);
  expect(code(sub)).toBe("order.hasErrors");
  expect(detail(sub)).toMatch(new RegExp(`qoldiq yetmaydi: mavjud 0, kerak ${SOLD}`));

  // A xodimi B buyurtmasini ocha olmaydi
  const peek = await ka.rawGet(`/api/orders/${draft.id}`);
  expect([403, 404], `keeper.1 B buyurtmasi: ${peek.status} ${peek.body}`).toContain(peek.status);
  await ka.dispose();

  expect(await stockOf(c, i.product, i.b, "B")).toBe(0);
  expect((await c.get<Fs>(`/api/branch-sales/${st.fs1}`)).status).toBe("IN_TRANSIT");
  await c.dispose();
});

// ===== Ikki parallel qoralama =====

test("Ikki xodim bir vaqtda: 35 + 35 > boʻsh 60 — bittasi joʻnaydi; B xodimi A qoralamasini joʻnata/bekor qila olmaydi", async () => {
  const c = await ceo();
  const c2 = await ceo();
  const i = await ids(c);
  const d1 = JSON.parse((await fsDraft(c, i, FS2)).body) as Fs;
  const d2 = JSON.parse((await fsDraft(c2, i, FS2)).body) as Fs;
  expect(d1.id && d2.id, "ikkala qoralama (har biri boʻsh qoldiqdan kam)").toBeTruthy();
  expect([d1.status, d2.status]).toEqual(["DRAFT", "DRAFT"]);

  const kb = await as(KEEPER_B.login, PASSWORD);
  for (const action of ["send", "cancel"]) {
    const r = await kb.raw(`/api/branch-sales/${d1.id}/${action}`, {});
    expect([403, 404], `keeper.s5 ${action}: ${r.status} ${r.body}`).toContain(r.status);
  }
  await kb.dispose();
  expect((await c.get<Fs>(`/api/branch-sales/${d1.id}`)).status, "B xodimidan keyin ham qoralama").toBe("DRAFT");

  const [r1, r2] = await Promise.all([c.raw(`/api/branch-sales/${d1.id}/send`, {}), c2.raw(`/api/branch-sales/${d2.id}/send`, {})]);
  const ok = [r1, r2].filter((r) => r.status === 200);
  expect(ok.length, `${r1.status} ${r1.body} | ${r2.status} ${r2.body}`).toBe(1);
  const lost = r1.status === 200 ? r2 : r1;
  expect(lost.status, lost.body).toBe(409);
  expect(code(lost)).toBe("transfer.zk.notEnough");
  st.fs2 = r1.status === 200 ? d1.id : d2.id;
  st.fsLoser = r1.status === 200 ? d2.id : d1.id;
  st.fs.push(st.fs2);

  // Joʻnatilganini yana joʻnatish — holat xatosi; yutqazgani — qoralama, bekor qilinadi
  const again = await c.raw(`/api/branch-sales/${st.fs2}/send`, {});
  expect(again.status, again.body).toBe(409);
  expect(code(again)).toBe("transfer.ok.badStatus");
  expect((await c.get<Fs>(`/api/branch-sales/${st.fsLoser}`)).status).toBe("DRAFT");
  expect((await c.post<Fs>(`/api/branch-sales/${st.fsLoser}/cancel`, {})).status).toBe("CANCELLED");

  const fs2 = await c.get<Fs>(`/api/branch-sales/${st.fs2}`);
  expect(cents(fs2.total)).toBe(fsGross(FS2, st.vatRate));
  const outs = (await card(c, i.product, i.a)).moves.filter((m) => m.docType === "FS").map((m) => m.out);
  expect(outs.sort((x, y) => x - y)).toEqual([FS2, FS1]);
  const a = await stockOf(c, i.product, i.a, "A");
  const transit = await inTransit(c, i.b);
  expect([a, transit]).toEqual([A_LEFT, FS1 + FS2]);
  expect(a + (await stockOf(c, i.product, i.b, "B")) + transit, "A + B + yoʻldagi = kirim").toBe(IN);
  expect((await owed(c, i.b, i.a)) - st.baseOwed).toBe(fsGross(FS1, st.vatRate) + fsGross(FS2, st.vatRate));
  await c.dispose();
  await c2.dispose();
});

// ===== B da qabul =====

test("B qabul qiladi: ortiqcha va izohsiz kamomad — rad; ikki xodim bir vaqtda — bitta; Qabul zonasi sotuvga yopiq → ZK", async () => {
  const c = await ceo();
  const i = await ids(c);
  const kb = await as(KEEPER_B.login, PASSWORD);
  const fs1 = await c.get<Fs>(`/api/branch-sales/${st.fs1}`);
  const lineId = fs1.lines[0].id;

  const surplus = await kb.raw(`/api/branch-sales/${st.fs1}/receive`, { toZoneId: i.recvB, lines: [{ lineId, receivedQty: FS1 + 1 }] });
  expect(surplus.status, surplus.body).toBe(400);
  expect(code(surplus)).toBe("transfer.ok.surplus");
  const neg = await kb.raw(`/api/branch-sales/${st.fs1}/receive`, { toZoneId: i.recvB, lines: [{ lineId, receivedQty: -1 }] });
  expect(neg.status, neg.body).toBe(400);
  expect(code(neg)).toBe("validation.failed");
  const noNote = await kb.raw(`/api/branch-sales/${st.fs1}/receive`, { toZoneId: i.recvB, lines: [{ lineId, receivedQty: FS1 - 1 }] });
  expect(noNote.status, noNote.body).toBe(400);
  expect(code(noNote)).toBe("transfer.ok.shortageNote");
  expect(await stockOf(c, i.product, i.b, "B")).toBe(0);

  // Ikki xodim bir vaqtda «Qabul qilish» — bitta kirim
  const [r1, r2] = await Promise.all([
    kb.raw(`/api/branch-sales/${st.fs1}/receive`, { toZoneId: i.recvB }),
    c.raw(`/api/branch-sales/${st.fs1}/receive`, { toZoneId: i.recvB }),
  ]);
  expect([r1, r2].filter((r) => r.status === 200).length, `${r1.status} ${r1.body} | ${r2.status} ${r2.body}`).toBe(1);
  expect(Math.max(r1.status, r2.status), "ikkinchisi — 4xx, 500 emas").toBeLessThan(500);
  await kb.post(`/api/branch-sales/${st.fs2}/receive`, { toZoneId: i.recvB });

  for (const id of [st.fs1, st.fs2]) {
    const d = await c.get<Fs>(`/api/branch-sales/${id}`);
    expect(d.status).toBe("RECEIVED");
    expect(d.shortageQty).toBe(0);
  }
  const cardB = await card(c, i.product, i.b);
  expect(
    cardB.moves.filter((m) => m.docType === "FS").reduce((s, m) => s + m.in, 0),
    "B ga FS kirimi — bir martadan",
  ).toBe(FS1 + FS2);
  expect(
    cardB.lines.filter((l) => l.qty > 0).map((l) => l.zoneType),
    "B da hammasi Qabul zonasida",
  ).toEqual(["RECEIVING"]);
  expect(await stockOf(c, i.product, i.b, "B")).toBe(FS1 + FS2);
  expect(await inTransit(c, i.b)).toBe(0);

  // Qabul zonasi sotuvga yopiq — buyurtma hali ham rad
  const sub = await c.raw(`/api/orders/${st.order}/submit`, {});
  expect(sub.status, sub.body).toBe(400);
  expect(detail(sub)).toMatch(new RegExp(`qoldiq yetmaydi: mavjud 0, kerak ${SOLD}`));

  // ZK: Qabul → Asosiy saqlash (B ombor mudiri)
  const zk = await kb.post<{ id: number; status: string }>("/api/zone-transfers", {
    fromZoneId: i.recvB,
    toZoneId: i.mainB,
    lines: [{ batchId: st.batch, qty: FS1 + FS2 }],
  });
  expect(zk.status).toBe("POSTED");
  st.zk = zk.id;
  await kb.dispose();
  const ka = await as("keeper.1", PASSWORD);
  const peek = await ka.rawGet(`/api/zone-transfers/${zk.id}`);
  expect([403, 404], `keeper.1 B ning ZK si: ${peek.status} ${peek.body}`).toContain(peek.status);
  await ka.dispose();
  expect(await stockOf(c, i.product, i.b, "B")).toBe(FS1 + FS2);
  await c.dispose();
});

// ===== B da sotuv va qaytarish =====

test("B da sotuv: 12 dona (oʻzi olib ketadi) → 5 dona qaytarish (CEO — darhol qabul); qayta «Qabul qilish» ikki xodimdan — rad", async () => {
  test.setTimeout(180_000);
  const c = await ceo();
  const i = await ids(c);
  const o = await c.post<Order>(`/api/orders/${st.order}/submit`, {});
  const queued = o.status === "PENDING_APPROVAL" ? await c.post<Order>(`/api/orders/${st.order}/approve`, {}) : o;
  expect(queued.status).toBe("QUEUED");

  const kb = await as(KEEPER_B.login, PASSWORD);
  await kb.post(`/api/orders/${o.id}/time`, { pickMinutes: 15, markMinutes: 10 });
  const pickers = await kb.get<{ id: number; name: string }[]>(`/api/orders/pickers?branchId=${i.b}`);
  const picker = pickers.find((p) => p.name.includes(PICKER_B.first) && p.name.includes(PICKER_B.last));
  expect(picker, "picker.s5 B yigʻuvchilari roʻyxatida").toBeTruthy();
  await kb.post(`/api/orders/${o.id}/assign-picker`, { pickerId: picker!.id, reason: "Ssenariy-5 sinovi" });
  const pk = await as(PICKER_B.login, PASSWORD);
  const picking = await pk.post<Order>(`/api/orders/${o.id}/pick/start`);
  await pk.post(`/api/orders/${o.id}/pick/finish`, { lines: picking.lines.map((l) => ({ lineId: l.id })) });
  await pk.dispose();
  const after = await kb.get<Order>(`/api/orders/${o.id}`);
  if (after.status === "MARKING") {
    const mk = await as(MARKER_B.login, PASSWORD);
    const work = await mk.post<{ unmarkedLines: { lineId: number }[] }>(`/api/marking/orders/${o.id}/start`);
    await mk.post(`/api/marking/orders/${o.id}/confirm`, { lineIds: work.unmarkedLines.map((l) => l.lineId) });
    await mk.post(`/api/marking/orders/${o.id}/finish`, { verified: false });
    await mk.dispose();
  }
  await kb.post(`/api/orders/${o.id}/check`, { checkedLines: o.lines.map((l) => l.id), places: 1 });
  await c.post("/api/trips/pickup", { orderId: o.id });
  await c.post(`/api/trips/pickup/${o.id}/handover`);
  const done = await c.get<Order>(`/api/orders/${o.id}`);
  expect(done.status).toBe("DELIVERED");
  expect(cents(done.total)).toBe(PRICE_B * BigInt(SOLD));
  expect(await stockOf(c, i.product, i.b, "B")).toBe(FS1 + FS2 - SOLD);

  // QM: 5 dona
  const customers = await c.get<{ items: { id: number; name: string }[] }>(
    `/api/counterparties?role=CUSTOMER&q=${encodeURIComponent("Ssenariy-5")}`,
  );
  const customer = customers.items.find((x) => x.name === CUSTOMER)!.id;
  const sales = await c.get<{ id: number; number: string }[]>(`/api/customer-returns/sales?customerId=${customer}`);
  expect(sales, "B dagi bitta sotuv").toHaveLength(1);
  const lines = await c.get<{ saleLineId: number; sold: number }[]>(`/api/customer-returns/sales/${sales[0].id}/lines`);
  expect(lines[0].sold).toBe(SOLD);
  const qm = await c.post<{ id: number; total: string }>("/api/customer-returns", {
    saleId: sales[0].id,
    lines: [{ saleLineId: lines[0].saleLineId, qty: RET, reason: "REFUSED" }],
  });
  expect(cents(qm.total), "QM = 5 × B narxi").toBe(PRICE_B * BigInt(RET));
  // CEO da qm.approve bor — QM darhol qabul qilinadi; keyin ikki xodim bir vaqtda yana «Qabul qilish» — ikkalasi rad, tovar bir marta kiradi
  const [x1, x2] = await Promise.all([
    kb.raw(`/api/customer-returns/${qm.id}/approve`, {}),
    c.raw(`/api/customer-returns/${qm.id}/approve`, {}),
  ]);
  for (const x of [x1, x2]) {
    expect(x.status, x.body).toBe(409);
    expect(code(x)).toBe("qm.notPending");
  }
  await kb.dispose();
  expect(await stockOf(c, i.product, i.b, "B")).toBe(B_LEFT);
  await c.dispose();
});

// ===== Solishtirish =====

test("SOLISHTIRISH (API, tiyinigacha): qoldiq = jurnal har filialda; A + B = kirim − sotuv + qaytarish; tannarx, qarz, hisobotlar", async () => {
  const a = await ceo();
  const i = await ids(a);
  const d = today();

  // 1) Qoldiq = jurnal, har filial va umumiy
  const qa = await stockOf(a, i.product, i.a, "A");
  const qb = await stockOf(a, i.product, i.b, "B");
  expect([qa, qb], "A 25, B 68").toEqual([A_LEFT, B_LEFT]);
  const all = await card(a, i.product);
  expect(all.total, "umumiy = A + B").toBe(qa + qb);
  expect(all.total, "kirim − sotuv + qaytarish (koʻchirish umumiy qoldiqni oʻzgartirmaydi)").toBe(IN - SOLD + RET);
  expect(all.moves.reduce((s, m) => s + m.in - m.out, 0)).toBe(all.total);
  for (const [branch, qty] of [
    [i.a, qa],
    [i.b, qb],
  ]) {
    const stock = await a.get<{ items: { productId: number; qty: number }[] }>(
      `/api/stock?branchId=${branch}&q=${encodeURIComponent("Ssenariy-5")}&size=100`,
    );
    expect(
      stock.items.filter((r) => r.productId === i.product).reduce((s, r) => s + r.qty, 0),
      `/api/stock (${branch}) = kartochka`,
    ).toBe(qty);
  }
  expect(await inTransit(a, i.b), "yoʻlda hech narsa yoʻq").toBe(0);

  // 2) Tannarx oʻzgarmay oʻtgan: B dagi har partiya qatori va oʻrtacha tannarx = A tannarxi
  const cardB = await card(a, i.product, i.b);
  expect(cardB.lines.filter((l) => l.qty > 0).length).toBeGreaterThan(0);
  for (const l of cardB.lines.filter((x) => x.qty > 0)) {
    expect(l.batchId, "B da aynan oʻsha partiya").toBe(st.batch);
    expect(cents(l.cost), `B tannarxi (${l.zoneType})`).toBe(COST);
  }
  expect(cents(cardB.avgCost), "B oʻrtacha tannarxi").toBe(COST);
  expect(cents((await card(a, i.product, i.a)).avgCost), "A oʻrtacha tannarxi").toBe(COST);

  // 3) FS hujjatlari va filiallararo qarz
  let fsSum = 0n;
  for (const [id, qty] of [
    [st.fs1, FS1],
    [st.fs2, FS2],
  ]) {
    const fs = await a.get<Fs>(`/api/branch-sales/${id}`);
    expect(fs.status).toBe("RECEIVED");
    expect(fs.lines.map((l) => [l.qty, l.receivedQty])).toEqual([[qty, qty]]);
    expect(cents(fs.lines[0].unitCost)).toBe(COST);
    expect(cents(fs.lines[0].amount), "qator summasi = jami").toBe(cents(fs.total));
    expect(cents(fs.total)).toBe(fsGross(qty, st.vatRate));
    fsSum += cents(fs.total);
  }
  expect((await a.get<Fs>(`/api/branch-sales/${st.fsLoser}`)).status).toBe("CANCELLED");
  expect((await owed(a, i.b, i.a)) - st.baseOwed, "B → A qarz = FS-1 + FS-2 (bekor qilingani yoʻq)").toBe(fsSum);

  // 4) B mijozi qarzi = sotuv − qaytarish; akt, qarz va savdo hisobotlari
  const sale = PRICE_B * BigInt(SOLD);
  const ret = PRICE_B * BigInt(RET);
  const customers = await a.get<{ items: { id: number; name: string }[] }>(
    `/api/counterparties?role=CUSTOMER&q=${encodeURIComponent("Ssenariy-5")}`,
  );
  const customer = customers.items.find((x) => x.name === CUSTOMER)!.id;
  const od = await a.get<{ debt: string; advance: string; docs: { open: string }[] }>(
    `/api/payments/customer/open-docs?branchId=${i.b}&customerId=${customer}`,
  );
  expect(cents(od.debt), "B mijozi qarzi = 12 × narx − 5 × narx").toBe(sale - ret);
  expect(od.docs.reduce((s, x) => s + cents(x.open), 0n)).toBe(sale - ret);
  const aOpen = await a.get<{ debt: string }>(`/api/payments/customer/open-docs?branchId=${i.a}&customerId=${customer}`);
  expect(cents(aOpen.debt), "A filialda bu mijozning qarzi yoʻq").toBe(0n);

  type Act = { opening: string; closing: string; lines: { docType: string; debit: string; credit: string }[] };
  const act = await a.get<Act>(`/api/debts/customers/${customer}/act?branchId=${i.b}&from=${RUN_DAY}&to=${d}`);
  const sum = (t: string, k: "debit" | "credit") => act.lines.filter((l) => l.docType === t).reduce((s, l) => s + cents(l[k]), 0n);
  expect(sum("SV", "debit"), "akt: sotuv").toBe(sale);
  expect(sum("QM", "credit"), "akt: qaytarish").toBe(ret);
  expect(cents(act.closing), "akt = qarz").toBe(sale - ret);

  const debtRows = (await a.get<{ rows: { counterpartyId: number; buckets: { debt: string } }[] }>(`/api/debts/customers?branchId=${i.b}`))
    .rows;
  expect(cents(debtRows.find((r) => r.counterpartyId === customer)?.buckets.debt), "qarz hisoboti (B)").toBe(sale - ret);

  type Row = { name: string; sales: string; returns: string; net: string; cost: string | null };
  const salesRows = (await a.get<{ rows: Row[] }>(`/api/reports/sales?branchId=${i.b}&from=${RUN_DAY}&to=${d}&groupBy=CUSTOMER`)).rows;
  const row = salesRows.find((r) => r.name === CUSTOMER);
  expect(row, "savdo hisobotida (B)").toBeTruthy();
  expect(cents(row!.sales)).toBe(sale);
  expect(cents(row!.returns)).toBe(ret);
  expect(cents(row!.net)).toBe(sale - ret);
  // Sotuv tannarxi = A dan kelgan partiya tannarxi (QQS toʻlovchi filialda — QQSsiz, qator boʻyicha yaxlitlanadi)
  const costOf = (q: number) => (i.bVatPayer ? divHalfUp(COST * BigInt(q) * 100n, 100n + st.vatRate) : COST * BigInt(q));
  expect(cents(row!.cost), "savdo hisoboti — tannarx = 12 − 5 dona × A tannarxi").toBe(costOf(SOLD) - costOf(RET));
  const aRows = (await a.get<{ rows: Row[] }>(`/api/reports/sales?branchId=${i.a}&from=${RUN_DAY}&to=${d}&groupBy=CUSTOMER`)).rows;
  expect(
    aRows.find((r) => r.name === CUSTOMER),
    "FS savdo hisobotiga (A) mijoz sotuvi boʻlib tushmaydi",
  ).toBeUndefined();
  await a.dispose();
});

// ===== Ataylab: kasr miqdor (oxirida — serial rejimda boshqalarini toʻxtatmasin) =====

test("Ataylab (API): kasr miqdor 1.5 va «1,5» — FS qoralamasida rad etiladi (dona butun son)", async () => {
  const c = await ceo();
  const i = await ids(c);
  const created: number[] = [];
  const results: string[] = [];
  for (const qty of [1.5, "1,5", "1.5"]) {
    const r = await fsDraft(c, i, qty);
    if (r.status === 201) created.push((JSON.parse(r.body) as Fs).id);
    results.push(`${JSON.stringify(qty)} → ${r.status}${r.status === 201 ? ` (qty ${(JSON.parse(r.body) as Fs).totalQty})` : ""}`);
  }
  // Kasr bilan yaratilgan qoralama boʻlsa — bekor qilinadi (qoldiqqa taʼsir qilmasin), keyin xato koʻrsatiladi
  for (const id of created) await c.post(`/api/branch-sales/${id}/cancel`, {});
  expect(created, `kasr miqdorli FS qoralamasi yaratilmasligi kerak: ${results.join("; ")}`).toEqual([]);
  expect(await stockOf(c, i.product, i.a, "A")).toBe(A_LEFT);
  await c.dispose();
});
