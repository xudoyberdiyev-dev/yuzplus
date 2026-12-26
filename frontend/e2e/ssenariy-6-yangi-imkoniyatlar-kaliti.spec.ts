import { expect, request, test, type APIRequestContext, type Page } from "@playwright/test";

/**
 * Sinovchi xodim — 6-ssenariy: «Yangi imkoniyatlar» kaliti (SA0-1, `company_feature.new_features`; Sozlamalar → «Yangi
 * imkoniyatlar») yoqib-oʻchirish. Kalit kompaniya boʻyicha, standart oʻchiq; faqat Direktor (settings.edit) oʻzgartiradi.
 *
 * Zanjir: kalit oʻchiq — eski menyu, kalit ortidagi sahifa «Ruxsat yoʻq», API — 403 `feature.off`, eski API ishlaydi →
 * ruxsatsiz rollar (Bosh admin — koʻradi, oʻzgartira olmaydi; Kassir — koʻrmaydi ham), nomaʼlum kalit va modul kaliti (faqat
 * super admin) — rad → Direktor UI’da yoqadi («Yoqish» ikki marta bosiladi; ikkinchi tab eski holatda, yangilangach yangi) →
 * yangi imkoniyatlar ishlaydi (harorat nuqtasi + oʻlchov, inventar buyumi xodimga topshiriladi, mijozga masʼul menejer,
 * qoʻngʻiroq roʻyxati, buxgalteriya, kodlar qoldigʻi) → yarim yoʻlda oʻchiriladi (ikki tab: ikkinchisi eski holatdan yana oʻchiradi)
 * → kalit ortidagi API aniq xabar bilan yopiladi, maʼlumot yoʻqolmaydi → ikki parallel «yoqish» — audit bitta → maʼlumot joyida.
 * Oxirida SOLISHTIRISH (API, tiyinigacha): qoldiq = jurnal, mijoz/yetkazib beruvchi qarzi, kassa va hisoblar qoldigʻi kalit
 * almashtirishdan oldin va keyin bir xil; audit — har haqiqiy oʻzgarish bitta yozuv.
 *
 * Boshqa kompaniyaga taʼsir: CI’da super admin kaliti (YUZPLUS_PLATFORM_SECRET_KEY) yoʻq — ikkinchi kompaniya yaratib boʻlmaydi;
 * kompaniyalar devori backend’da TenantIsolationIT bilan sinaladi. Bu yerda — modul kalitlari (shu jadvaldagi boshqa yozuvlar) oʻzgarmaydi.
 * Kalit oxirida (va yiqilsa ham, afterAll) OʻCHIRIB qoʻyiladi — keyingi e2e fayllari eski koʻrinishni kutadi.
 */
test.describe.configure({ mode: "serial" });

const BASE = process.env.E2E_BASE_URL ?? "http://localhost:3000";
const CEO_LOGIN = process.env.E2E_CEO_LOGIN ?? "ceo";
const CEO_PASSWORD = "Yangi-CEO-parol-2026";
const PASSWORD = "Rol-parol-2026";
const TEMP_PASSWORD = "Vaqtincha-parol-2026";
const KEY = "new_features";

const ADMIN = { login: "admin.s6", first: "Akmal", last: "Oltinchiyev", role: "ADMIN", phone: "918776001" };
const CASHIER = { login: "kassir.s6", first: "Kamola", last: "Oltinchiyeva", role: "CASHIER", phone: "918776002" };
const POINT = "Ssenariy-6 Sovutkich 1";
const ASSET_INV = "SSN6-INV-0001";

/** «61728.35» → 6172835n (float ishlatilmaydi). */
function cents(s: string | null | undefined): bigint {
  const t = (s ?? "0").trim();
  const neg = t.startsWith("-");
  const [i, f = ""] = (neg ? t.slice(1) : t).split(".");
  const v = BigInt(i || "0") * 100n + BigInt((f + "00").slice(0, 2));
  return neg ? -v : v;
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

const json = (r: Raw): { code?: string; detail?: string } => {
  try {
    return JSON.parse(r.body) as { code?: string; detail?: string };
  } catch {
    return {};
  }
};

type FeatureRow = { key: string; enabled: boolean; updatedAt: string | null; updatedBy: string | null };
type Me = { id: number; features: string[]; modules: string[]; permissions: string[] };
type AuditRow = {
  id: number;
  action: string;
  entityId: string | null;
  employeeName: string | null;
  newValue: string | null;
  oldValue: string | null;
};

async function flag(api: Api): Promise<boolean> {
  const rows = await api.get<FeatureRow[]>("/api/settings/features");
  const row = rows.find((r) => r.key === KEY);
  expect(row, "«new_features» kalitlar roʻyxatida").toBeTruthy();
  return row!.enabled;
}

async function setFlag(api: Api, enabled: boolean) {
  await api.post(`/api/settings/features/${KEY}`, { enabled }, "put");
}

/** «Yangi imkoniyatlar» kalitining audit yozuvlari (eskisi birinchi). */
async function featureAudit(api: Api): Promise<AuditRow[]> {
  const page = await api.get<{ items: AuditRow[] }>("/api/audit?entityType=company_feature&size=100");
  return page.items.filter((r) => r.action === "settings.feature" && r.entityId === KEY).sort((a, b) => a.id - b.id);
}

/**
 * Kalit ortidagi API (develop’dagi `features.require(NEW_FEATURES)`): oʻchiq — 403 `feature.off` (ruxsat xatosi emas). Faqat
 * CEO’da ruxsati bor endpoint’lar tekshiriladi (aks holda 403 ruxsatdan boʻlardi).
 */
const GATED: { url: string; perm: string }[] = [
  { url: "/api/temperature/points", perm: "temp.log" },
  { url: "/api/assets", perm: "assets.view" },
  { url: "/api/lapsed-customers", perm: "clients.lapsed" },
  { url: "/api/accounting/summary", perm: "invoices.view" },
  { url: "/api/marking/code-balance", perm: "stock.view" },
];

/** Kalitga bogʻliq boʻlmagan (eski) API — har doim 200. */
const OLD = ["/api/branches", "/api/debts/customers", "/api/debts/suppliers", "/api/products?q=Ssenariy", "/api/settings"];

type Branch = { id: number; name: string };
type Card = { total: number; moves: { in: number; out: number }[] };
type DebtReport = { totals: { debt: string; advance: string; overdue: string }; groupDebt: string; noManager: boolean };

/**
 * Pul va qoldiq surati (tiyin / dona): har filial — mijoz va YB qarzi (jami, avans, muddati oʻtgan, guruh ichidagi), har hisob
 * (kassa, bank) qoldigʻi; «Ssenariy» mahsulotlari — har filial va jami qoldiq, har birida jurnal yigʻindisi = qoldiq.
 */
async function snapshot(api: Api): Promise<Record<string, string>> {
  const out: Record<string, string> = {};
  const branches = await api.get<Branch[]>("/api/branches");
  for (const side of ["customers", "suppliers"]) {
    const all = await api.get<DebtReport>(`/api/debts/${side}`);
    out[`${side}:jami`] = `${cents(all.totals.debt)}/${cents(all.totals.advance)}/${cents(all.totals.overdue)}/${cents(all.groupDebt)}`;
  }
  const products = await api.get<{ items: { id: number; name: string }[] }>("/api/products?q=Ssenariy&size=200");
  for (const b of branches) {
    for (const side of ["customers", "suppliers"]) {
      const r = await api.get<DebtReport>(`/api/debts/${side}?branchId=${b.id}`);
      out[`${side}:${b.name}`] = `${cents(r.totals.debt)}/${cents(r.totals.advance)}/${cents(r.totals.overdue)}/${cents(r.groupDebt)}`;
    }
    const accounts = await api.get<{ id: number; name: string; balance: string }[]>(`/api/money-accounts?branchId=${b.id}`);
    for (const a of accounts) out[`hisob:${b.name}:${a.id}:${a.name}`] = String(cents(a.balance));
    for (const p of products.items) {
      const c = await api.get<Card>(`/api/stock/product-card/${p.id}?branchId=${b.id}`);
      expect(
        c.moves.reduce((s, m) => s + m.in - m.out, 0),
        `${p.name} / ${b.name}: jurnal yigʻindisi = qoldiq`,
      ).toBe(c.total);
      out[`qoldiq:${b.name}:${p.name}`] = String(c.total);
    }
  }
  for (const p of products.items) {
    const c = await api.get<Card>(`/api/stock/product-card/${p.id}`);
    expect(
      c.moves.reduce((s, m) => s + m.in - m.out, 0),
      `${p.name}: jurnal yigʻindisi = qoldiq (barcha filiallar)`,
    ).toBe(c.total);
    out[`qoldiq:jami:${p.name}`] = String(c.total);
  }
  return out;
}

async function newEmployee(api: Api, branch: number, e: typeof ADMIN) {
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
  const u = await as(e.login, TEMP_PASSWORD);
  await u.post("/api/auth/password", { currentPassword: TEMP_PASSWORD, newPassword: PASSWORD });
  await u.dispose();
}

type TempPoint = { id: number; name: string; today: { id: number; valueC: string }[] };
type TempPoints = { warehouseId: number | null; points: TempPoint[] };
type AssetCard = { asset: { id: number; invNumber: string; holderId: number | null; status: string; version: number } };
type Detail = { id: number; manager: { id: number } | null };

const st: {
  before: Record<string, string>;
  audit0: number;
  modules: string[];
  branch: number;
  adminId: number;
  ceoPerms: string[];
  warehouse: number;
  point: number;
  reading: number;
  asset: number;
  customer: number;
} = { before: {}, audit0: 0, modules: [], branch: 0, adminId: 0, ceoPerms: [], warehouse: 0, point: 0, reading: 0, asset: 0, customer: 0 };

test.afterAll(async () => {
  // Yiqilsa ham: kalit oʻchiq qolsin (keyingi e2e fayllari eski koʻrinishni kutadi)
  const c = await ceo();
  if (await flag(c)) await setFlag(c, false);
  await c.dispose();
});

// ===== Tayyorlov =====

test("Tayyorlov (CEO, API): kalit oʻchiq, pul/qoldiq surati, Bosh admin va Kassir", async () => {
  const c = await ceo();
  if (await flag(c)) await setFlag(c, false); // mahalliy qayta ishga tushirish uchun
  expect(await flag(c), "standart — oʻchiq").toBe(false);
  const me = await c.get<Me>("/api/auth/me");
  expect(me.features, "/me → features: kalit yoʻq").not.toContain(KEY);
  st.modules = [...me.modules].sort();
  st.ceoPerms = me.permissions;
  st.audit0 = (await featureAudit(c)).length;
  st.before = await snapshot(c);

  const branches = await c.get<Branch[]>("/api/branches");
  const a = branches.find((x) => /Toshkent/.test(x.name));
  expect(a, "first-run «Toshkent» filialini yaratadi").toBeTruthy();
  st.branch = a!.id;
  await newEmployee(c, st.branch, ADMIN);
  await newEmployee(c, st.branch, CASHIER);
  const adm = await as(ADMIN.login, PASSWORD);
  st.adminId = (await adm.get<Me>("/api/auth/me")).id;
  await adm.dispose();

  const cps = await c.get<{ items: { id: number; name: string }[] }>(
    `/api/counterparties?role=CUSTOMER&q=${encodeURIComponent("Ssenariy")}`,
  );
  expect(cps.items.length, "oldingi ssenariylar mijozi bor").toBeGreaterThan(0);
  st.customer = cps.items[0]!.id;
  await c.dispose();
});

// ===== Kalit oʻchiq — eski koʻrinish =====

test("Kalit oʻchiq: kalit ortidagi API — 403 «feature.off», eski API ishlaydi, menejer filtri eʼtiborsiz; UI — eski menyu", async ({
  page,
}) => {
  const c = await ceo();
  for (const g of GATED.filter((x) => st.ceoPerms.includes(x.perm))) {
    const r = await c.rawGet(g.url);
    expect(r.status, `${g.url}: kalit oʻchiq — yopiq`).toBe(403);
    expect(json(r).code, `${g.url}: sabab — kalit (ruxsat emas)`).toBe("feature.off");
    expect(json(r).detail, `${g.url}: aniq xabar`).toMatch(/Yangi imkoniyatlar/);
  }
  for (const url of OLD) expect((await c.rawGet(url)).status, `${url}: eski API`).toBe(200);
  // Yozish ham yopiq: menejer biriktirish, harorat nuqtasi
  const mgr = await c.raw(`/api/counterparties/${st.customer}/manager`, { employeeId: st.adminId }, "put");
  expect([mgr.status, json(mgr).code], "masʼul menejer — kalit oʻchiq").toEqual([403, "feature.off"]);
  const detail = await c.get<Detail>(`/api/counterparties/${st.customer}`);
  expect(detail.manager, "kalit oʻchiq — kartochkada masʼul yoʻq").toBeNull();
  const dr = await c.get<DebtReport>("/api/debts/customers?noManager=true");
  expect(dr.noManager, "«Masʼuli yoʻq» filtri kalit oʻchiqda eʼtiborsiz").toBe(false);
  expect(`${cents(dr.totals.debt)}`, "filtr eʼtiborsiz — jami oʻzgarmaydi").toBe(st.before["customers:jami"]!.split("/")[0]);
  await c.dispose();

  await loginHome(page, CEO_LOGIN, CEO_PASSWORD);
  await expect(page.locator('a[href="/stock"]').first(), "menyu yuklandi").toBeAttached();
  for (const href of ["/temperature", "/assets", "/lapsed-customers", "/accounting"]) {
    await expect(page.locator(`a[href="${href}"]`), `${href}: eski menyuda yoʻq`).toHaveCount(0);
  }
  await page.goto("/temperature");
  await expect(page.getByText("Ruxsat yoʻq")).toBeVisible();
  await expect(page.getByRole("heading", { name: "Harorat jurnali", level: 1 })).toHaveCount(0);
});

// ===== Ruxsat =====

test("Ruxsat: Bosh admin koʻradi, oʻzgartira olmaydi; Kassir koʻrmaydi; nomaʼlum va modul kaliti — 404; auditga yozilmaydi", async () => {
  const adm = await as(ADMIN.login, PASSWORD);
  expect(await flag(adm), "Bosh admin holatni koʻradi").toBe(false);
  const r1 = await adm.raw(`/api/settings/features/${KEY}`, { enabled: true }, "put");
  expect(r1.status, "Bosh admin yoqa olmaydi").toBe(403);
  await adm.dispose();

  const cs = await as(CASHIER.login, PASSWORD);
  expect((await cs.rawGet("/api/settings/features")).status, "Kassir koʻrmaydi").toBe(403);
  expect((await cs.raw(`/api/settings/features/${KEY}`, { enabled: true }, "put")).status, "Kassir yoqa olmaydi").toBe(403);
  await cs.dispose();

  const c = await ceo();
  expect((await c.raw("/api/settings/features/nope", { enabled: true }, "put")).status, "nomaʼlum kalit").toBe(404);
  const mod = st.modules[0] ?? "mod_pharma";
  expect((await c.raw(`/api/settings/features/${mod}`, { enabled: false }, "put")).status, "modul kaliti — faqat super admin").toBe(404);
  expect((await c.raw(`/api/settings/features/${KEY}`, { enabled: null }, "put")).status, "qiymatsiz soʻrov").toBe(400);
  expect((await c.raw(`/api/settings/features/${KEY}`, { enabled: "ha" }, "put")).status, "notoʻgʻri qiymat").toBe(400);
  expect(await flag(c), "rad etilganlardan keyin — oʻchiq").toBe(false);
  expect([...(await c.get<Me>("/api/auth/me")).modules].sort(), "modullar oʻzgarmadi").toEqual(st.modules);
  expect((await featureAudit(c)).length, "rad etilgan urinishlar auditga yozilmaydi").toBe(st.audit0);
  await c.dispose();
});

// ===== Yoqish (UI): ikki marta bosish, ikkinchi tab, yangilash =====

/** Kalit tugmasi: input koʻrinmas (opacity 0), foydalanuvchi uning yorligʻini (label) bosadi. «new_features» — roʻyxatda birinchi (keyin «ai_assistant»). */
async function toggle(page: Page) {
  await page
    .locator("label", { has: page.getByRole("switch", { name: "Yoqish" }) })
    .first()
    .click();
}

async function openFeatures(page: Page) {
  await page.goto("/settings");
  await expect(page.getByRole("heading", { name: "Sozlamalar", level: 1 })).toBeVisible();
  await page.getByRole("button", { name: "Yangi imkoniyatlar", exact: true }).click();
  await expect(page.getByText("Yangi imkoniyatlar (V2)")).toBeVisible();
}

test("Yoqish (UI): «Yoqish» ikki marta — bitta audit; ikkinchi tab eski holatda, yangilangach yangi menyu va sahifa", async ({ page }) => {
  await loginHome(page, CEO_LOGIN, CEO_PASSWORD);
  const tab2 = await page.context().newPage();
  await tab2.goto("/temperature");
  await expect(tab2.getByText("Ruxsat yoʻq")).toBeVisible();

  await openFeatures(page);
  await expect(page.getByText("Oʻchiq", { exact: true }).first()).toBeVisible();
  await toggle(page);
  const dlg = page.getByRole("dialog", { name: "Yangi imkoniyatlarni yoqasizmi?" });
  await expect(dlg.getByText("Oʻzgarish audit jurnaliga yoziladi.")).toBeVisible();
  await dlg.getByRole("button", { name: "Yoqish", exact: true }).dblclick();
  await expect(page.getByText("Yangi imkoniyatlar yoqildi").first()).toBeVisible();
  await expect(dlg).toBeHidden();
  await expect(page.getByText("Yoqilgan", { exact: true }).first()).toBeVisible();
  // Shu tab: /me yangilandi — yangi menyu bandlari paydo boʻldi
  await expect(page.locator('a[href="/temperature"]').first()).toBeAttached();
  await expect(page.locator('a[href="/assets"]').first()).toBeAttached();

  // Ikkinchi tab — yangilangach yangi sahifa ochiladi
  await tab2.reload();
  await expect(tab2.getByRole("heading", { name: "Harorat jurnali", level: 1 }).first()).toBeVisible();
  await expect(tab2.getByText("Ruxsat yoʻq")).toHaveCount(0);
  await tab2.close();

  const c = await ceo();
  expect(await flag(c)).toBe(true);
  expect((await c.get<Me>("/api/auth/me")).features).toContain(KEY);
  const audit = await featureAudit(c);
  expect(audit.length, "ikki marta bosish — bitta audit yozuvi").toBe(st.audit0 + 1);
  const last = audit.at(-1)!;
  expect(last.newValue ?? "", "audit: yangi qiymat").toMatch(/"enabled"\s*:\s*"true"/);
  expect(last.oldValue ?? "", "audit: eski qiymat").toMatch(/"enabled"\s*:\s*"false"/);
  expect(last.employeeName ?? "", "audit: kim yoqdi — Direktor").not.toBe("");
  const row = (await c.get<FeatureRow[]>("/api/settings/features")).find((r) => r.key === KEY)!;
  expect(row.updatedBy, "kim oʻzgartirgani koʻrinadi").toBeTruthy();
  await c.dispose();
});

// ===== Yangi imkoniyatlar ishlaydi =====

test("Kalit yoqiq: harorat, inventar, masʼul menejer, qoʻngʻiroq roʻyxati, buxgalteriya, kodlar qoldigʻi ishlaydi (ikki marta yuborish — bitta)", async () => {
  const c = await ceo();
  for (const g of GATED.filter((x) => st.ceoPerms.includes(x.perm))) {
    expect((await c.rawGet(g.url)).status, `${g.url}: kalit yoqiq — ochiq`).toBe(200);
  }

  // Harorat: nuqta (ikki parallel — bittasi), oʻlchov
  const pts = await c.get<TempPoints>("/api/temperature/points");
  expect(pts.warehouseId, "xodim filialining ombori").not.toBeNull();
  st.warehouse = pts.warehouseId!;
  const body = { warehouseId: st.warehouse, name: POINT, minC: "2.0", maxC: "8.0" };
  const [p1, p2] = await Promise.all([c.raw("/api/temperature/points", body), c.raw("/api/temperature/points", body)]);
  // Ikkinchisining javob kodi (409 boʻlishi kerak) — alohida, oxirgi testda; bu yerda faqat «bitta yozildi»
  const okPoints = [p1, p2].filter((r) => r.status === 200 || r.status === 201);
  expect(okPoints.length, `ikki parallel nuqta — bittasi: ${p1.status} ${p2.status}`).toBe(1);
  const again1 = await c.raw("/api/temperature/points", body);
  expect([again1.status, json(again1).code], "ketma-ket takror — nom band").toEqual([409, "temp.nameTaken"]);
  st.point = (JSON.parse(okPoints[0]!.body) as { id: number }).id;
  const rd = await c.post<{ id: number; valueC: string; outOfRange: boolean }>(`/api/temperature/points/${st.point}/readings`, {
    valueC: "4,5",
  });
  expect([rd.valueC, rd.outOfRange], "oʻlchov «4,5» → 4.5, meʼyorda").toEqual(["4.5", false]);
  st.reading = rd.id;
  const bad = await c.raw(`/api/temperature/points/${st.point}/readings`, { valueC: "12" });
  expect(bad.status, "meʼyordan tashqarida sababsiz — rad").toBeGreaterThanOrEqual(400);

  // Inventar: buyum (ikki parallel bir xil raqam — bittasi), Bosh adminga topshirish
  const asset = { invNumber: ASSET_INV, name: "Ssenariy-6 Noutbuk", category: "Texnika", cost: "1 250 000,50", branchId: st.branch };
  const [a1, a2] = await Promise.all([c.raw("/api/assets", asset), c.raw("/api/assets", asset)]);
  const okAssets = [a1, a2].filter((r) => r.status === 200 || r.status === 201);
  expect(okAssets.length, `ikki parallel buyum — bittasi: ${a1.status} ${a2.status}`).toBe(1);
  const loser = [a1, a2].find((r) => r.status !== 200 && r.status !== 201)!;
  expect([loser.status, json(loser).code], "ikkinchisi — tushunarli 409").toEqual([409, "assets.numberTaken"]);
  const card = JSON.parse(okAssets[0]!.body) as AssetCard;
  st.asset = card.asset.id;
  const issued = await c.post<AssetCard>(`/api/assets/${st.asset}/issue`, { employeeId: st.adminId, version: card.asset.version });
  expect(issued.asset.holderId, "buyum Bosh adminda").toBe(st.adminId);
  const again = await c.raw(`/api/assets/${st.asset}/issue`, { employeeId: st.adminId, version: card.asset.version });
  expect(again.status, "eski version bilan qayta topshirish — rad").toBeGreaterThanOrEqual(400);

  // Masʼul menejer
  const d = await c.post<Detail>(`/api/counterparties/${st.customer}/manager`, { employeeId: st.adminId }, "put");
  expect(d.manager?.id, "mijozga masʼul biriktirildi").toBe(st.adminId);
  const dr = await c.get<DebtReport>("/api/debts/customers?noManager=true");
  expect(dr.noManager, "kalit yoqiq — «Masʼuli yoʻq» filtri qoʻllanadi").toBe(true);

  // Pul va qoldiq kalit yoqilganda oʻzgarmadi
  expect(await snapshot(c), "kalit yoqilgach pul/qoldiq — avvalgidek").toEqual(st.before);
  await c.dispose();
});

// ===== Yarim yoʻlda oʻchirish =====

test("Yarim yoʻlda oʻchirish (UI, ikki tab): ikkinchi tab eski holatdan yana oʻchiradi — bitta audit; API aniq xabar bilan yopiladi", async ({
  page,
}) => {
  await loginHome(page, CEO_LOGIN, CEO_PASSWORD);
  const tab2 = await page.context().newPage();
  await openFeatures(tab2);
  await expect(tab2.getByText("Yoqilgan", { exact: true }).first()).toBeVisible();

  await openFeatures(page);
  await toggle(page);
  const dlg = page.getByRole("dialog", { name: "Yangi imkoniyatlarni oʻchirasizmi?" });
  await expect(dlg.getByText("Kiritilgan maʼlumot oʻchirilmaydi.", { exact: false })).toBeVisible();
  await dlg.getByRole("button", { name: "Oʻchirish", exact: true }).click();
  await expect(page.getByText("Yangi imkoniyatlar oʻchirildi").first()).toBeVisible();
  await expect(page.locator('a[href="/temperature"]')).toHaveCount(0);

  // Ikkinchi tab hali «Yoqilgan» deb koʻrsatadi (yangilanmagan) — yana oʻchiradi: server oʻzgarishsiz qabul qiladi, audit qoʻshilmaydi
  await expect(tab2.getByText("Yoqilgan", { exact: true }).first(), "ikkinchi tab — eski holat").toBeVisible();
  await toggle(tab2);
  const dlg2 = tab2.getByRole("dialog", { name: "Yangi imkoniyatlarni oʻchirasizmi?" });
  await dlg2.getByRole("button", { name: "Oʻchirish", exact: true }).click();
  await expect(tab2.getByText("Oʻchiq", { exact: true }).first()).toBeVisible();
  await tab2.goto("/temperature");
  await expect(tab2.getByText("Ruxsat yoʻq")).toBeVisible();
  await tab2.close();

  const c = await ceo();
  expect(await flag(c)).toBe(false);
  expect((await featureAudit(c)).length, "ikki tabdan oʻchirish — bitta audit").toBe(st.audit0 + 2);

  // Boshlangan hujjatlar: kalit ortidagi amallar aniq xabar bilan yopiladi
  const checks: [string, Promise<Raw>][] = [
    ["oʻlchov yozish", c.raw(`/api/temperature/points/${st.point}/readings`, { valueC: "5.0" })],
    ["buyumni qaytarish", c.raw(`/api/assets/${st.asset}/return`, { version: 0 })],
    ["masʼulni almashtirish", c.raw(`/api/counterparties/${st.customer}/manager`, { employeeId: null }, "put")],
    ["harorat jurnali", c.rawGet(`/api/temperature/readings?warehouseId=${st.warehouse}`)],
    ["buyum kartasi", c.rawGet(`/api/assets/${st.asset}`)],
  ];
  for (const [what, p] of checks) {
    const r = await p;
    expect([r.status, json(r).code], `${what}: kalit oʻchiq`).toEqual([403, "feature.off"]);
    expect(json(r).detail ?? "", `${what}: aniq xabar`).toMatch(/Sozlamalar/);
  }
  expect((await c.get<Detail>(`/api/counterparties/${st.customer}`)).manager, "kalit oʻchiq — masʼul yashirin").toBeNull();
  expect(await snapshot(c), "kalit oʻchirilgach pul/qoldiq — avvalgidek").toEqual(st.before);
  await c.dispose();
});

test("Qayta yoqish (ikki parallel soʻrov — bitta audit): oʻchiq paytda maʼlumot yoʻqolmagan; tozalab yana oʻchiriladi", async () => {
  const c = await ceo();
  const [r1, r2] = await Promise.all([
    c.raw(`/api/settings/features/${KEY}`, { enabled: true }, "put"),
    c.raw(`/api/settings/features/${KEY}`, { enabled: true }, "put"),
  ]);
  expect([r1.status, r2.status], "ikkalasi ham qabul qilinadi (bir xil qiymat)").toEqual([200, 200]);
  expect((await featureAudit(c)).length, "ikki parallel yoqish — bitta audit").toBe(st.audit0 + 3);

  // Maʼlumot joyida
  const pts = await c.get<TempPoints>(`/api/temperature/points?warehouseId=${st.warehouse}`);
  const p = pts.points.find((x) => x.id === st.point);
  expect(p?.name, "harorat nuqtasi saqlangan").toBe(POINT);
  expect(
    p?.today.map((x) => x.id),
    "oʻlchov saqlangan (va bittagina)",
  ).toEqual([st.reading]);
  const card = await c.get<AssetCard>(`/api/assets/${st.asset}`);
  expect([card.asset.invNumber, card.asset.holderId], "buyum va masʼuli saqlangan").toEqual([ASSET_INV, st.adminId]);
  const list = await c.get<{ rows: { invNumber: string }[] }>(`/api/assets?q=${ASSET_INV}`);
  expect(
    list.rows.filter((x) => x.invNumber === ASSET_INV),
    "buyum bitta",
  ).toHaveLength(1);
  expect((await c.get<Detail>(`/api/counterparties/${st.customer}`)).manager?.id, "masʼul menejer saqlangan").toBe(st.adminId);

  // Boshlangan ish yangi oqimda yakunlanadi: buyum qaytariladi, masʼul olib tashlanadi
  const back = await c.post<AssetCard>(`/api/assets/${st.asset}/return`, { version: card.asset.version });
  expect(back.asset.holderId, "buyum qaytarildi").toBeNull();
  await c.post(`/api/counterparties/${st.customer}/manager`, { employeeId: null }, "put");

  await setFlag(c, false);
  const audit = await featureAudit(c);
  expect(audit.length, "jami 4 ta haqiqiy oʻzgarish — 4 ta audit").toBe(st.audit0 + 4);
  expect(
    audit.slice(st.audit0).map((a) => /"enabled"\s*:\s*"true"/.test(a.newValue ?? "")),
    "audit ketma-ketligi: yoqildi → oʻchirildi → yoqildi → oʻchirildi",
  ).toEqual([true, false, true, false]);
  await c.dispose();
});

// ===== SOLISHTIRISH =====

test("SOLISHTIRISH: qoldiq = jurnal; qarz, kassa va hisoblar kalit almashtirishdan oldin va keyin bir xil — tiyinigacha", async () => {
  const c = await ceo();
  expect(await flag(c), "oxirida kalit oʻchiq").toBe(false);
  const after = await snapshot(c);
  expect(Object.keys(after).length, "surat boʻsh emas").toBeGreaterThan(0);
  expect(after, "pul va qoldiq — tiyinigacha bir xil").toEqual(st.before);
  expect([...(await c.get<Me>("/api/auth/me")).modules].sort(), "modullar oʻzgarmadi").toEqual(st.modules);
  await c.dispose();
});

// ===== Parallel soʻrov (serial rejimda oxirgi, boshqalariga taʼsir qilmaydi) =====

test("harorat nuqtasini ikki marta bosish (5 parallel) — bittasi yoziladi, qolganlari 409 «temp.nameTaken»", async () => {
  const c = await ceo();
  await setFlag(c, true);
  try {
    const body = { warehouseId: st.warehouse, name: "Ssenariy-6 Sovutkich 2", minC: "2.0", maxC: "8.0" };
    const rs = await Promise.all(Array.from({ length: 5 }, () => c.raw("/api/temperature/points", body)));
    const ok = rs.filter((r) => r.status === 200 || r.status === 201);
    expect(ok.length, "bittasi yoziladi").toBe(1);
    const losers = rs.filter((r) => !ok.includes(r)).map((r) => `${r.status} ${json(r).code ?? ""}`);
    expect(losers, "qolgan 4 tasi — tushunarli 409").toEqual(Array(4).fill("409 temp.nameTaken"));
  } finally {
    await setFlag(c, false);
    await c.dispose();
  }
});
