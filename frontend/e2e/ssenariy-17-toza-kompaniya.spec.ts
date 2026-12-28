import { createHmac } from "node:crypto";
import { expect, test, type Locator, type Page } from "@playwright/test";
import { as, cents, ean13, plain, problem, today, type Api } from "./kochirish";
import { loginAs, submitLogin } from "./login";
import { RUN_DAY } from "./run-day";
import { saveToza } from "./toza";

/**
 * Sinovchi xodim — 17-ssenariy «Toza kompaniya» (1-qism). Hozirgacha hamma ssenariy 1-kompaniyada (`public`) yurgan; bu yerda
 * 2.01 dagi «top-toza start» yoʻli: qatʼiy rejim (`YUZPLUS_TENANT_STRICT=true`) va kompaniya baza rollari
 * (`YUZPLUS_TENANT_DB_ROLES=true`) yoqilgan BOʻSH bazada 1-kompaniya texnik (xodimsiz, roʻyxatda yoʻq); bootstrap hisobi faqat
 * platforma egasi (aʼzoliksiz, ERP’ga kira olmaydi). Super admin env paroli bilan kiradi va darhol 2FA ulaydi → «Yangi kompaniya» →
 * yangi kompaniya Direktori birinchi marta kiradi (vaqtinchalik parol → doimiy) → sozlash ustasi (filial, ombor, rollar, xodim) →
 * kassa, xodimlar, mashina, mahsulot, mijoz, narx → tovar BQ (Ombor mudiri UI, Direktor oʻtkazadi) → mijoz qarzi va kassa BQ →
 * buyurtma (Operator UI) → yigʻish → reys → yetkazildi → toʻlov (Kassir UI) → SOLISHTIRISH tiyinigacha.
 *
 * Ataylab: «Kompaniyani yaratish», «Oʻtkazish», «Navbatga oʻtkazish», «Tasdiqlash» ikki marta; BQ «oʻtkazish» parallel ikki marta;
 * «Yetkazildi» parallel ikki marta; summa nuqta/vergul/boʻsh joy bilan ( «8.000,15», «100 000,25», «100000.25», «100.000,25» ).
 *
 * CI: alohida «E2E (toza)» job’i (oʻz bazasi, strict + rollar, texnik 1-kompaniya, vaqtinchalik super admin kaliti; `.github/workflows/ci.yml`).
 * Boshqa guruhlarda (`zanjir`) bu fayl oʻtkazib yuboriladi — u yerda super admin kaliti yoʻq va 1-kompaniya maʼlumoti bor.
 * 2-qism: mijoz qaytarishi (Operator → Ombor mudiri, Karantin) va kassa kunini yopish (Kassir → Direktor, yopilgan kunga MT rad).
 * 3-qism — `ssenariy-17c-toza-qolgan.spec.ts` (shu kompaniyada: Koʻchish ustasi, kalit, Sertifikatlar, chop etish/Excel/PDF, chat,
 * Telegram, haydovchi ilovasi API, platformada parol almashtirish); holat `e2e/toza.ts` orqali.
 */
test.describe.configure({ mode: "serial" });
test.skip(process.env.E2E_TOZA !== "1", "faqat «E2E (toza)» job’ida (strict + rollar + super admin kaliti)");

const PLATFORM_LOGIN = process.env.E2E_PLATFORM_LOGIN ?? "ceo";
/** Bootstrap env paroli — texnik rejimda darhol amalda (`must_change_password=false`), platforma siyosati: ≥ 12 belgi, oson emas. */
const PLATFORM_PASSWORD = process.env.E2E_PLATFORM_PASSWORD ?? "Toza-Platforma-Egasi-2026";

const COMPANY = { name: "Zz-17 Toza Dori", tin: "317170001", director: "Toza Direktorov" };
const DIR_PASSWORD = "Direktor-parol-2026";
const PASSWORD = "Rol-parol-2026";
const TEMP_PASSWORD = "Vaqtincha-parol-2026";
const BRANCH = { name: "Toza Samarqand", legal: "Zz-17 Toza Dori MChJ", tin: "317170002" };
const WH = "Toza ombor";
const KASSA = "Toza kassa";
const PLATE = "30 T 017 TA";
const OPERATOR = { login: "operator.s17", first: "Olim", last: "Tozayev" };
const KEEPER = { login: "keeper.s17", first: "Bobur", last: "Tozayev", roleCode: "WAREHOUSE_MANAGER", phone: "918770171" };
const PICKER = { login: "picker.s17", first: "Sanjar", last: "Tozayev", roleCode: "PICKER", phone: "918770172" };
const MARKER = { login: "marker.s17", first: "Zarina", last: "Tozayeva", roleCode: "MARKER", phone: "918770173" };
const DRIVER = { login: "driver.s17", first: "Dilmurod", last: "Tozayev", roleCode: "DRIVER", phone: "918770174" };
const CASHIER = { login: "cashier.s17", first: "Kamola", last: "Tozayeva", roleCode: "CASHIER", phone: "918770175" };
const PRODUCT = { name: "Zz-17 Sirop 100 ml", barcode: ean13("478017000001") };
const CUSTOMER = { tin: "317170011", name: "Zz-17 Dorixona" };

// ===== Kutilgan raqamlar (tiyin / dona) =====
const LOT = { batch: "Z17-1", expiry: "2029-06-30", qty: 40, qtyTyped: "40", cost: 800_015n, costTyped: "8.000,15" };
const PRICE = 1_234_567n; // 12 345,67
const SOLD = 7;
const SALE = PRICE * BigInt(SOLD); // 86 419,69
const DEBT0 = 15_000_050n; // mijoz qarzi BQ: 150 000,50
const CASH0 = 125_000_050n; // kassa BQ: 1 250 000,50
const PAY = 10_000_025n; // 100 000,25 — BQ qarzi (150 000,50) dan kam: hammasi BQ ga
const DEBT_PAID = DEBT0 + SALE - PAY; // 136 419,94 — toʻlovdan keyin
const RET = PRICE; // mijoz 1 dona qaytaradi: 12 345,67
const DEBT_END = DEBT_PAID - RET; // 124 074,27
const CASH_END = CASH0 + PAY; // 1 350 000,75

/** Testlar ketma-ket (serial, workers: 1) — 1-testda super admin bergan Direktor logini. */
const st = { director: "", directorTemp: "", operatorTemp: "", companyId: 0 };
const director = () => as(st.director, DIR_PASSWORD);

const PNG = Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==", "base64");
const uz = (iso: string) => iso.split("-").reverse().join(".");
function money(c: bigint): string {
  const a = c < 0n ? -c : c;
  const int = (a / 100n).toString().replace(/\B(?=(\d{3})+(?!\d))/g, "\u00a0");
  return `${c < 0n ? "-" : ""}${int},${(a % 100n).toString().padStart(2, "0")}`;
}

/** RFC 6238 (SHA-1, 30 s, 6 xona) — telefon ilovasi oʻrniga. */
function totp(secret: string, at = Date.now()): string {
  const alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
  let bits = "";
  for (const ch of secret.replace(/[\s=]/g, "").toUpperCase()) bits += alphabet.indexOf(ch).toString(2).padStart(5, "0");
  const key = Buffer.from((bits.match(/.{8}/g) ?? []).map((b) => parseInt(b, 2)));
  const counter = Buffer.alloc(8);
  counter.writeBigUInt64BE(BigInt(Math.floor(at / 1000 / 30)));
  const h = createHmac("sha1", key).update(counter).digest();
  const o = h[h.length - 1] & 0xf;
  return String((h.readUInt32BE(o) & 0x7fffffff) % 1_000_000).padStart(6, "0");
}

// ===== UI yordamchilari =====
function field(page: Page | Locator, label: string) {
  const escaped = label.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  return page.getByLabel(new RegExp(`^${escaped}\\s*\\*?$`));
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

// ===== API yordamchilari =====
type Ids = { branch: number; wh: number; zone: number; kassa: number; product: number; customer: number };
type Warehouse = { id: number; name: string; zones: { id: number; type: string }[] };
async function ids(a: Api): Promise<Ids> {
  const branches = await a.get<{ id: number; name: string }[]>("/api/branches");
  const branch = branches.find((b) => b.name === BRANCH.name)?.id;
  expect(branch, "ustada ochilgan filial").toBeTruthy();
  const wh = (await a.get<Warehouse[]>(`/api/warehouses?branchId=${branch}`)).find((w) => w.name === WH)!;
  const acc = await a.get<{ id: number; name: string }[]>(`/api/money-accounts?branchId=${branch}`);
  const p = (await a.get<{ items: { id: number; name: string }[] }>(`/api/products?q=${encodeURIComponent(PRODUCT.name)}`)).items;
  const cs = (await a.get<{ items: { id: number; tin: string }[] }>(`/api/counterparties?role=CUSTOMER&q=Zz-17&size=50`)).items;
  return {
    branch: branch!,
    wh: wh.id,
    zone: wh.zones.find((z) => z.type === "MAIN")!.id,
    kassa: acc.find((x) => x.name === KASSA)?.id ?? 0,
    product: p.find((x) => x.name === PRODUCT.name)?.id ?? 0,
    customer: cs.find((x) => x.tin === CUSTOMER.tin)?.id ?? 0,
  };
}
type StockRow = { batchId: number; zoneId: number; zoneType: string; batchNumber: string; qty: number; reserved: number; costSum: string };
const stock = async (a: Api, i: Ids) =>
  (await a.get<{ items: StockRow[] }>(`/api/stock?branchId=${i.branch}&size=200`)).items.filter((r) => r.qty !== 0);
const stockMap = (rows: StockRow[]) => rows.map((r) => `${r.batchNumber} ${r.zoneType} ${r.qty}`).sort();
type Buckets = { debt: string; advance: string; overdue: string };
type DebtReport = { rows: { counterpartyId: number; buckets: Buckets }[]; totals: Buckets };
const debtReport = (a: Api, i: Ids) => a.get<DebtReport>(`/api/debts/customers?branchId=${i.branch}`);
async function debtOf(a: Api, i: Ids) {
  const b = (await debtReport(a, i)).rows.find((r) => r.counterpartyId === i.customer)?.buckets;
  return cents(b?.debt) - cents(b?.advance);
}
const balance = async (a: Api, i: Ids) =>
  cents(
    (await a.get<{ id: number; balance: string }[]>(`/api/money-accounts?branchId=${i.branch}`)).find((x) => x.id === i.kassa)?.balance,
  );
type Fin = { id: number; number: string; kind: string; status: string; total: string };
const finDocs = (a: Api, branch: number) => a.get<Fin[]>(`/api/opening-finance?branchId=${branch}`);
type Order = {
  id: number;
  number: string;
  status: string;
  total: string;
  lines: { id: number }[];
  documents?: { saleNumber: string | null };
};
async function orderId(a: Api, i: Ids): Promise<number> {
  const list = (await a.get<{ items: { id: number }[] }>(`/api/orders?branchId=${i.branch}&customerId=${i.customer}`)).items;
  expect(list, "bitta buyurtma").toHaveLength(1);
  return list[0].id;
}
type Payment = { id: number; number: string; amount: string; status: string };
const payments = (a: Api, i: Ids) => a.get<Payment[]>(`/api/payments/customer?branchId=${i.branch}&customerId=${i.customer}`);

// =====================================================================================================================

test("Super admin: platformaga kirish (2FA ulash) → «Yangi kompaniya» (yaratish ikki marta bosiladi → bitta)", async ({ page }) => {
  // Bootstrap hisobi — faqat platforma: ERP kirishi rad etiladi (texnik 1-kompaniyada xodim yoʻq)
  await submitLogin(page, PLATFORM_LOGIN, PLATFORM_PASSWORD);
  await expect(page.getByText("Login yoki parol notoʻgʻri")).toBeVisible({ timeout: 20_000 });
  await expect(page).toHaveURL(/\/login/);
  expect((await page.request.get("/api/auth/me")).status(), "ERP sessiyasi yoʻq").toBe(401);

  await page.context().clearCookies();
  await page.goto("/admin/login");
  await expect(page.getByRole("heading", { name: "Platformaga kirish" })).toBeVisible();
  await expect(page.locator("input:focus")).toHaveCount(1);
  await field(page, "Login").fill(PLATFORM_LOGIN);
  await field(page, "Parol").fill(PLATFORM_PASSWORD);
  await expect(field(page, "Login")).toHaveValue(PLATFORM_LOGIN);
  await page.getByRole("button", { name: "Kirish", exact: true }).click();
  // Birinchi kirish — telefon ilovasini ulash (QR + qoʻlda kalit)
  await expect(page.getByText("QR kodni skanerlay olmasangiz, kalitni qoʻlda kiriting:")).toBeVisible({ timeout: 20_000 });
  const secret = ((await page.locator("code").first().textContent()) ?? "").trim();
  expect(secret, "qoʻlda kiritiladigan kalit (Base32)").toMatch(/^[A-Z2-7 ]{16,}$/);
  saveToza({ platformSecret: secret, platformPassword: PLATFORM_PASSWORD }); // 3-qism (17c): platformada parol almashtirish
  await field(page, "Kod").fill(totp(secret));
  await page.getByRole("button", { name: "Tasdiqlash", exact: true }).click();
  await expect(page.getByRole("heading", { name: "Zaxira kodlar" })).toBeVisible({ timeout: 20_000 });
  await page.getByRole("checkbox", { name: "Kodlarni xavfsiz joyga saqladim" }).check();
  await page.getByRole("button", { name: "Davom etish", exact: true }).click();
  await expect(page).not.toHaveURL(/\/admin\/login/, { timeout: 20_000 });

  await page.goto("/admin/companies/new");
  await expect(page.getByRole("heading", { name: "Yangi kompaniya" }).first()).toBeVisible({ timeout: 20_000 });
  await field(page, "STIR").fill(COMPANY.tin);
  await field(page, "Kompaniya nomi").fill(COMPANY.name);
  await page.getByRole("button", { name: "Davom etish", exact: true }).click();
  await expect(page.getByText("2 / 4 qadam")).toBeVisible();
  await page.getByRole("button", { name: "Davom etish", exact: true }).click();
  await field(page, "Direktorning ismi va familiyasi").fill(COMPANY.director);
  await page.getByRole("button", { name: "Davom etish", exact: true }).click();
  await expect(page.getByText("4 / 4 qadam")).toBeVisible();
  await page.getByRole("main").getByRole("checkbox").first().check();
  await page.getByRole("button", { name: "Kompaniyani yaratish", exact: true }).dblclick();
  await expect(page.getByText(`${COMPANY.name} yaratildi`)).toBeVisible({ timeout: 60_000 });
  const secrets = page.locator("code[data-sensitive]");
  st.director = ((await secrets.nth(0).textContent()) ?? "").trim();
  st.directorTemp = ((await secrets.nth(1).textContent()) ?? "").trim();
  expect(st.director, "Direktor logini").toMatch(/^direktor\d+$/);
  expect(st.directorTemp.length, "vaqtinchalik parol").toBeGreaterThanOrEqual(8);
  st.companyId = Number(st.director.replace("direktor", ""));
  saveToza({ director: st.director });

  // Ikki marta bosish — bitta kompaniya (STIR boʻyicha ham ikkinchisi rad etiladi)
  const list = await page.request.get("/api/platform/companies?size=100");
  expect(list.ok(), `kompaniyalar roʻyxati: ${list.status()}`).toBeTruthy();
  const companies = ((await list.json()) as { companies: { id: number; name: string }[] }).companies;
  expect(
    companies.map((c) => [c.id, c.name]),
    "«Kompaniyani yaratish» ikki marta — bitta kompaniya; texnik 1-kompaniya roʻyxatda yoʻq",
  ).toEqual([[st.companyId, COMPANY.name]]);
});

test("Direktor birinchi kirishi: vaqtinchalik parol → doimiy → sozlash ustasi (filial, ombor, rollar, xodim) → ishga tushirish", async ({
  page,
}) => {
  test.setTimeout(180_000);
  expect(st.director, "1-test Direktor loginini bergan").not.toBe("");
  await submitLogin(page, st.director, st.directorTemp);
  await expect(page).toHaveURL(/\/password/, { timeout: 20_000 });
  await field(page, "Yangi parol").fill(DIR_PASSWORD);
  await field(page, "Yangi parolni takrorlang").fill(DIR_PASSWORD);
  await page.getByRole("button", { name: "Parolni saqlash" }).click();
  await expect(page.getByRole("heading", { name: "Parol saqlandi" })).toBeVisible();
  await page.getByRole("button", { name: "Davom etish" }).click();
  await expect(page).toHaveURL(/\/setup$/, { timeout: 20_000 });

  // 1. Kompaniya — super admin nomini kiritgan: usta darhol 2-qadamdan (filial) ochiladi, nom yon panelda
  await expect(page.getByRole("heading", { name: "Filiallar", level: 1 })).toBeVisible({ timeout: 20_000 });
  await expect(page.getByRole("heading", { name: "Kompaniya maʼlumotlari" })).toHaveCount(0);
  await expect(page.getByRole("complementary").getByText(COMPANY.name)).toBeVisible();

  // 2. Filial
  await page.getByRole("button", { name: "Birinchi filialni qoʻshish" }).click();
  await field(page, "Filial nomi").fill(BRANCH.name);
  await field(page, "Yuridik nomi").fill(BRANCH.legal);
  await field(page, "STIR").fill(BRANCH.tin);
  await choose(page, "Viloyat / shahar", /Samarqand/);
  await field(page, "Yuridik manzil").fill("Registon koʻchasi 17");
  await choose(page, "Bank", /Kapitalbank/);
  await field(page, "Hisob raqami").fill("20208000900100001717");
  await page.getByRole("button", { name: "Filialni saqlash" }).click();
  await expect(page.getByText(BRANCH.legal)).toBeVisible();
  await page.getByRole("button", { name: "Keyingi qadam" }).click();

  // 3. Ombor
  await expect(page.getByRole("heading", { name: "Omborlar va zonalar" })).toBeVisible();
  await page.getByRole("button", { name: "Ombor qoʻshish" }).first().click();
  await field(page, "Ombor nomi").fill(WH);
  await page.getByRole("button", { name: "Omborni saqlash" }).click();
  await expect(page.getByRole("button", { name: new RegExp(WH) })).toBeVisible();
  await page.getByRole("button", { name: "Keyingi qadam" }).click();

  // 4. Rollar — standart matritsa
  await expect(page.getByTestId("roles-matrix")).toBeVisible();
  await page.getByRole("button", { name: "Saqlash va davom etish" }).click();

  // 5. Xodim — Operator
  await expect(page.getByText("Hozircha faqat siz")).toBeVisible({ timeout: 20_000 });
  await page.getByRole("button", { name: "Xodim qoʻshish" }).first().click();
  const panel = page.getByRole("dialog", { name: "Yangi xodim" });
  await field(panel, "Familiya").fill(OPERATOR.last);
  await field(panel, "Ism").fill(OPERATOR.first);
  await field(panel, "Telefon").fill("918770170");
  await panel.getByRole("combobox", { name: "Rol", exact: true }).click();
  await page.getByRole("option", { name: /^Operator$/ }).click();
  await panel.getByRole("combobox", { name: "Filial", exact: true }).click();
  await page.getByRole("option", { name: new RegExp(BRANCH.name) }).click();
  await field(panel, "Login").fill(OPERATOR.login);
  await panel.getByRole("button", { name: "Saqlash", exact: true }).click();
  const creds = page.getByRole("dialog", { name: "Kirish maʼlumotlari" });
  await expect(creds.getByText(OPERATOR.login, { exact: true })).toBeVisible();
  st.operatorTemp = ((await creds.locator(".font-mono").nth(1).textContent()) ?? "").trim();
  expect(st.operatorTemp).toMatch(/^[A-Za-z0-9]{10}$/);
  await creds.getByRole("button", { name: "Tayyor" }).click();
  await page.getByRole("button", { name: "Keyingi qadam" }).click();

  // 6. Yakun
  await expect(page.getByText("Tizimni ishga tushirishga tayyorlik")).toBeVisible();
  await page.getByRole("button", { name: "Tizimni ishga tushirish" }).click();
  const launch = page.getByRole("dialog", { name: "Tizim ishga tushirilsinmi?" });
  // Operator hali kirmagan — ogohlantirish bilan
  await launch.getByRole("button", { name: "Baribir davom etish", exact: true }).click();
  await expect(page.getByText("Tizim ishga tushirildi")).toBeVisible();
  await page.getByRole("button", { name: "Bosh sahifaga oʻtish" }).click();
  await expect(page).toHaveURL(/\/$/);

  // Direktor sessiyasi — super admin ochgan kompaniyada, yagona aʼzolik (kompaniya tanlash yoʻq); katalog boʻsh
  const d = await director();
  const me = await d.get<{ company: { id: number; name: string }; companies: number; mustChangePassword: boolean }>("/api/auth/me");
  expect([me.company.id, me.company.name, me.companies, me.mustChangePassword]).toEqual([st.companyId, COMPANY.name, 1, false]);
  expect((await d.get<{ items: unknown[] }>("/api/products?q=")).items, "boʻsh katalog").toHaveLength(0);
  await d.dispose();
});

test("Tayyorlov (Direktor, API): kassa, xodimlar, mashina, zona, mahsulot, mijoz, narx", async () => {
  test.setTimeout(180_000);
  const d = await director();
  let i = await ids(d);
  const kassa = await d.post<{ id: number }>("/api/money-accounts", { branchId: i.branch, kind: "CASH", name: KASSA });
  const op = await as(OPERATOR.login, st.operatorTemp);
  await op.post("/api/auth/password", { currentPassword: st.operatorTemp, newPassword: PASSWORD });
  await op.dispose();
  const opMe = await as(OPERATOR.login, PASSWORD);
  const operatorId = (await opMe.get<{ id: number }>("/api/auth/me")).id;
  await opMe.dispose();
  const emp: Record<string, number> = {};
  for (const { first, last, ...e } of [KEEPER, PICKER, MARKER, DRIVER, CASHIER]) {
    const r = await d.post<{ id: number }>("/api/employees", {
      ...e,
      branchId: i.branch,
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
  await d.post(`/api/money-accounts/${kassa.id}/cashier`, { cashierId: emp[CASHIER.login] }, "put");
  await d.post("/api/vehicles", { branchId: i.branch, plateNumber: PLATE, model: "Labo", hasRefrigerator: false });
  const zone = await d.post<{ id: number }>("/api/sales-zones", { branchId: i.branch, name: "Zz-17 zona" });
  await d.post(`/api/sales-zones/${zone.id}/owner`, { employeeId: operatorId });

  const units = await d.get<{ id: number; name: string }[]>("/api/dictionaries/UNIT");
  const unit = units.find((u) => u.name === "Dona") ?? units[0];
  expect(unit, "yangi kompaniyada oʻlchov birliklari bor").toBeTruthy();
  await d.post("/api/products", {
    name: PRODUCT.name,
    manufacturerId: null,
    unitId: unit!.id,
    barcodes: [PRODUCT.barcode],
    controlled: false,
    marked: false,
    prescription: false,
    vatRate: "12",
  });
  await d.post("/api/counterparties", { ...CUSTOMER, customer: true, supplier: false, kind: "PHARMACY" });
  i = await ids(d);
  await d.post(
    `/api/counterparties/${i.customer}/terms/${i.branch}`,
    { creditLimit: "10000000.00", paymentDays: 10, salesZoneId: zone.id },
    "put",
  );
  const base = (await d.get<{ id: number; base: boolean }[]>("/api/price-types")).find((x) => x.base);
  expect(base, "yangi kompaniyada asosiy narx turi bor").toBeTruthy();
  const no = await d.post<{ id: number }>("/api/price-changes", {
    branchId: i.branch,
    effectiveFrom: today(),
    note: "Ssenariy-17",
    lines: [{ productId: i.product, priceTypeId: base!.id, newPrice: plain(PRICE) }],
  });
  await d.post(`/api/price-changes/${no.id}/submit`, {});
  expect(await stock(d, i), "yangi kompaniya — qoldiq yoʻq").toHaveLength(0);
  expect(await balance(d, i), "yangi kassa — 0").toBe(0n);
  await d.dispose();
});

test("Tovar BQ: Ombor mudiri «8.000,15» × 40 kiritadi (UI) → Direktor «Oʻtkazish» ikki marta → bir marta", async ({ page }) => {
  const d = await director();
  const i = await ids(d);
  await loginAs(page, KEEPER.login, PASSWORD);
  await page.goto("/opening/goods/new");
  await choose(page, "Ombor", new RegExp(WH));
  // Standart sana — bugun (tun yarmida RUN_DAY dan keyingi kun ham boʻlishi mumkin)
  await expect(field(page, "Qoldiq sanasi")).toHaveValue(new RegExp(`^(${uz(RUN_DAY)}|${uz(today())})$`));
  await choose(page, "Zona", /Asosiy saqlash/);
  await searchPick(page, "Mahsulot", "Zz-17", new RegExp(PRODUCT.name));
  await field(page, "Partiya").fill(LOT.batch);
  await field(page, "Yaroqlilik").fill(uz(LOT.expiry));
  await field(page, "Soni").fill(LOT.qtyTyped);
  await field(page, "Tannarx (1 dona)").fill(LOT.costTyped);
  await page.getByRole("button", { name: "Qator qoʻshish" }).click();
  await expect(page.getByText("Qatorlar · 1")).toBeVisible();
  await page.getByRole("button", { name: "Qoralamani saqlash" }).click();
  await expect(page).toHaveURL(/\/opening\/goods\/\d+$/, { timeout: 20_000 });
  const goods = Number(page.url().split("/").pop());

  await loginAs(page, st.director, DIR_PASSWORD);
  await page.goto(`/opening/goods/${goods}`);
  await expect(page.getByText("Qatorlar · 1")).toBeVisible({ timeout: 20_000 });
  await expect(page.getByRole("row", { name: new RegExp(LOT.batch) })).toContainText(money(LOT.cost));
  await page.getByRole("button", { name: "Oʻtkazish", exact: true }).dblclick();
  await expect(page.getByRole("status").getByText("Qoldiq omborga kirdi").first()).toBeVisible({ timeout: 30_000 });
  const doc = await d.get<{ status: string; lines: { cost: string | null; qty: number }[] }>(`/api/opening-balances/${goods}`);
  expect([doc.status, doc.lines.map((l) => [cents(l.cost), l.qty])]).toEqual(["POSTED", [[LOT.cost, LOT.qty]]]);
  expect(stockMap(await stock(d, i)), "qoldiq = BQ (bir marta)").toEqual([`${LOT.batch} MAIN ${LOT.qty}`]);
  await d.dispose();
});

test("Mijoz qarzi va kassa BQ (Direktor, API): «oʻtkazish» parallel ikki marta → bitta; ikkinchi BQ rad", async () => {
  const d = await director();
  const i = await ids(d);
  for (const [kind, line] of [
    ["CUSTOMER_DEBT", { counterpartyId: i.customer, amount: plain(DEBT0) }],
    ["MONEY", { accountId: i.kassa, amount: plain(CASH0) }],
  ] as const) {
    const doc = await d.post<Fin>("/api/opening-finance", { kind, branchId: i.branch, cutoffDate: today(), lines: [line] });
    const [x, y] = await Promise.all([d.raw(`/api/opening-finance/${doc.id}/post`), d.raw(`/api/opening-finance/${doc.id}/post`)]);
    expect([x.status, y.status], `${kind}: ${x.body.slice(0, 200)} | ${y.body.slice(0, 200)}`).toContain(200);
    expect(Math.max(x.status, y.status), `${kind}: ikkinchisi — 500 emas`).toBeLessThan(500);
    const again = await d.post<Fin>("/api/opening-finance", { kind, branchId: i.branch, cutoffDate: today(), lines: [line] });
    const r = await d.raw(`/api/opening-finance/${again.id}/post`);
    expect([r.status, problem(r).code], `${kind}: ikkinchi BQ`).toEqual([409, "opening.fin.alreadyPosted"]);
    await d.post(`/api/opening-finance/${again.id}/cancel`, { reason: "Ssenariy-17: takror" });
  }
  const posted = (await finDocs(d, i.branch)).filter((f) => f.status === "POSTED").map((f) => [f.kind, cents(f.total)]);
  expect(posted.sort()).toEqual([
    ["CUSTOMER_DEBT", DEBT0],
    ["MONEY", CASH0],
  ]);
  expect(await debtOf(d, i)).toBe(DEBT0);
  expect(await balance(d, i)).toBe(CASH0);
  await d.dispose();
});

test("Buyurtma (Operator, UI): 7 dona = 86 419,69 — «Navbatga oʻtkazish» ikki marta, orqaga → bitta, zahira 7", async ({ page }) => {
  const d = await director();
  const i = await ids(d);
  await loginAs(page, OPERATOR.login, PASSWORD);
  await page.goto("/orders");
  await page.getByRole("button", { name: "Yangi buyurtma" }).first().click();
  await searchPick(page, "Mijoz", CUSTOMER.name, new RegExp(CUSTOMER.name));
  await choose(page, "Joʻnatiladigan ombor", new RegExp(WH));
  await choose(page, "Toʻlov turi", /^Perechisleniye/);
  await searchPick(page, "Mahsulot", "Zz-17", new RegExp(PRODUCT.name));
  await field(page, "Miqdor").first().fill(String(SOLD));
  await page.getByRole("button", { name: "Qator qoʻshish" }).click();
  await page.getByRole("button", { name: "Qoralamani saqlash" }).click();
  await expect(page.getByText("Qoralama saqlandi")).toBeVisible();
  await expect(page).toHaveURL(/\/orders\/\d+/);
  await expect(page.locator(`dl[aria-label="Jami"]`).getByText(money(SALE), { exact: true }).last()).toBeVisible();
  await page.getByRole("button", { name: "Navbatga oʻtkazish" }).dblclick();
  await expect(page.getByText("Buyurtma navbatga yuborildi").first()).toBeVisible();
  await page.goBack();
  await page.goForward();

  const o = await d.get<Order>(`/api/orders/${await orderId(d, i)}`);
  expect([o.status, cents(o.total)]).toEqual(["QUEUED", SALE]);
  expect((await stock(d, i)).map((r) => `${r.batchNumber} ${r.reserved}`)).toEqual([`${LOT.batch} ${SOLD}`]);
  expect(await debtOf(d, i), "yetkazilmaguncha qarz oʻzgarmaydi").toBe(DEBT0);
  await d.dispose();
});

test("Yigʻish → tekshiruv → reys → yetkazildi (har qadam oʻz roli, API; rasm, «Yetkazildi» parallel ikki marta)", async () => {
  test.setTimeout(180_000);
  const d = await director();
  const i = await ids(d);
  const order = await orderId(d, i);
  const url = `/api/orders/${order}`;
  const k = await as(KEEPER.login, PASSWORD);
  await k.post(`${url}/time`, { pickMinutes: 15, markMinutes: 10 });
  const picker = (await k.get<{ id: number; name: string }[]>(`/api/orders/pickers?branchId=${i.branch}`)).find((p) =>
    p.name.includes(PICKER.first),
  );
  expect(picker, "yigʻuvchi roʻyxatda").toBeTruthy();
  await k.post(`${url}/assign-picker`, { pickerId: picker!.id, reason: "Ssenariy-17" });
  const pk = await as(PICKER.login, PASSWORD);
  const picking = await pk.post<Order>(`${url}/pick/start`);
  await pk.post(`${url}/pick/finish`, { lines: picking.lines.map((l) => ({ lineId: l.id })) });
  await pk.dispose();
  const after = await k.get<Order>(url);
  // «Biznes» tarifida markirovka moduli yoqilgan — yigʻishdan keyin doim markirovka bosqichi (OrderPicking: modul boʻyicha, mahsulot boʻyicha emas);
  // markirovkasiz mahsulotda markirovkachi kodsiz tasdiqlaydi
  expect(after.status, "markirovka moduli yoqilgan — markirovka bosqichi").toBe("MARKING");
  const mk = await as(MARKER.login, PASSWORD);
  const work = await mk.post<{ unmarkedLines: { lineId: number }[] }>(`/api/marking/orders/${order}/start`);
  await mk.post(`/api/marking/orders/${order}/confirm`, { lineIds: work.unmarkedLines.map((l) => l.lineId) });
  await mk.post(`/api/marking/orders/${order}/finish`, { verified: false });
  await mk.dispose();
  await k.post(`${url}/check`, { checkedLines: after.lines.map((l) => l.id), places: 1 });
  await k.dispose();

  const opts = await d.get<{ vehicles: { id: number; plateNumber: string }[]; drivers: { id: number; fullName: string }[] }>(
    `/api/trips/options?branchId=${i.branch}`,
  );
  const trip = await d.post<{ id: number; stops: { id: number; orderId: number }[] }>("/api/trips", {
    vehicleId: opts.vehicles.find((v) => v.plateNumber === PLATE)!.id,
    driverId: opts.drivers.find((x) => x.fullName.includes(DRIVER.first))!.id,
    tripDate: today(),
    orderIds: [order],
  });
  const stop = `/api/trips/${trip.id}/stops/${trip.stops.find((s) => s.orderId === order)!.id}`;
  const dr = await as(DRIVER.login, PASSWORD);
  await dr.post(`/api/trips/${trip.id}/load-all`);
  await dr.post(`/api/trips/${trip.id}/start`);
  // «Yetkazildi» faqat rasm bilan — fayl yangi kompaniya omborida (strict) saqlanadi
  const photo = new FormData();
  photo.append("file", new File([new Uint8Array(PNG)], "yetkazildi.png", { type: "image/png" }));
  const up = await dr.multipart(`${stop}/photos`, photo);
  expect([200, 201], up.body.slice(0, 300)).toContain(up.status);
  const [x, y] = await Promise.all([dr.raw(`${stop}/deliver`, { cash: null }), dr.raw(`${stop}/deliver`, { cash: null })]);
  expect([x.status, y.status], `${x.body.slice(0, 200)} | ${y.body.slice(0, 200)}`).toContain(200);
  expect(Math.max(x.status, y.status), "ikkinchisi — 500 emas").toBeLessThan(500);
  await dr.post(`/api/trips/${trip.id}/finish`);
  await dr.dispose();

  const done = await d.get<Order>(url);
  expect(done.status).toBe("DELIVERED");
  expect(done.documents?.saleNumber, "sotuv hujjati").toMatch(/^SV-/);
  expect(stockMap(await stock(d, i))).toEqual([`${LOT.batch} MAIN ${LOT.qty - SOLD}`]);
  expect(await debtOf(d, i), "qarz = BQ + sotuv").toBe(DEBT0 + SALE);
  await d.dispose();
});

test("Kassir (UI): toʻlov «100 000,25» / «100000.25» / «100.000,25» — «Tasdiqlash» ikki marta, orqaga → bitta MT", async ({ page }) => {
  const d = await director();
  const i = await ids(d);
  await loginAs(page, CASHIER.login, PASSWORD);
  await page.goto("/payments/mt/new");
  await searchPick(page, "Mijoz", CUSTOMER.name, new RegExp(CUSTOMER.name));
  await choose(page, "Kassa", new RegExp(KASSA));
  const sum = field(page, "Summa");
  for (const typed of ["100 000,25", "100000.25", "100.000,25"]) {
    await sum.fill(typed);
    await sum.press("Tab");
    await expect(sum, `«${typed}»`).toHaveValue(money(PAY));
  }
  await page.getByRole("button", { name: "Tasdiqlash", exact: true }).first().click();
  const dlg = page.getByRole("dialog", { name: "Toʻlovni tasdiqlaysizmi?" });
  await expect(dlg.getByText(`${money(DEBT0 + SALE)} → ${money(DEBT_PAID)}`)).toBeVisible();
  await dlg.getByRole("button", { name: "Tasdiqlash", exact: true }).dblclick();
  await expect(page).toHaveURL(/\/payments\/mt\/\d+$/);
  await expect(page.getByText(/Tasdiqlangan toʻlov tahrirlanmaydi/)).toBeVisible();
  await page.goBack();
  await page.goForward();
  await expect(page.getByText(/Tasdiqlangan toʻlov tahrirlanmaydi/)).toBeVisible();

  const list = await payments(d, i);
  expect(
    list.map((p) => [p.status, cents(p.amount)]),
    "bitta oʻtkazilgan MT",
  ).toEqual([["POSTED", PAY]]);
  const mt = await d.get<{ advance: string | null; allocations: { docNumber: string; amount: string }[] }>(
    `/api/payments/customer/${list[0].id}`,
  );
  const bq = (await finDocs(d, i.branch)).find((f) => f.kind === "CUSTOMER_DEBT" && f.status === "POSTED")!;
  expect(
    mt.allocations.map((a) => [a.docNumber, cents(a.amount)]),
    "eng eski hujjat — BQ qarzi",
  ).toEqual([[bq.number, PAY]]);
  expect(cents(mt.advance), "avans yoʻq").toBe(0n);
  expect(await balance(d, i), "kassa = BQ + toʻlov").toBe(CASH_END);
  await d.dispose();
});

// ===== 2-qism: qaytarish va kassa kunini yopish =====

test("Mijoz qaytarishi: Operator (UI) 1 dona → «Qabul qilishga yuborish» ikki marta → Ombor mudiri qabul qiladi (ikki marta) → Karantin", async ({
  page,
}) => {
  const d = await director();
  const i = await ids(d);
  const sale = (await d.get<Order>(`/api/orders/${await orderId(d, i)}`)).documents?.saleNumber ?? "";
  expect(sale).toMatch(/^SV-/);
  await loginAs(page, OPERATOR.login, PASSWORD);
  await page.goto("/customer-returns/new");
  const main = page.getByRole("main");
  await main.getByRole("combobox", { name: "Mijoz", exact: true }).click();
  await page.getByPlaceholder("Qidirish").fill(CUSTOMER.name);
  await page.getByRole("option", { name: new RegExp(CUSTOMER.name) }).click();
  await main.getByRole("combobox", { name: "Asos — sotuv hujjati", exact: true }).click();
  await page
    .getByRole("option", { name: new RegExp(sale) })
    .first()
    .click();
  await main.getByLabel(new RegExp(`${PRODUCT.name}, ${LOT.batch}: qaytarilayotgan miqdor`)).fill("1");
  await main
    .getByRole("combobox", { name: new RegExp(`${PRODUCT.name}.*: sabab`) })
    .first()
    .click();
  await page.getByRole("option", { name: "Mijoz rad etdi" }).click();
  await main.getByRole("button", { name: "Qabul qilishga yuborish" }).dblclick();
  await expect(page.getByText("Hujjat ombor mudiriga yuborildi").first()).toBeVisible();
  expect(await debtOf(d, i), "qabulgacha qarz oʻzgarmaydi").toBe(DEBT_PAID);

  await loginAs(page, KEEPER.login, PASSWORD);
  await page.goto("/customer-returns");
  const rows = page.getByRole("row", { name: /QM-/ }).filter({ hasText: CUSTOMER.name });
  await expect(rows, "ikki marta yuborishda ham bitta QM").toHaveCount(1);
  await rows.first().click();
  await expect(page).toHaveURL(/\/customer-returns\/\d+$/);
  await page.getByRole("button", { name: "Qabul qilish va tasdiqlash" }).click();
  await page
    .getByRole("dialog", { name: "Qaytarishni tasdiqlaysizmi?" })
    .getByRole("button", { name: "Qabul qilish va tasdiqlash" })
    .dblclick();
  await expect(page.getByText("Hujjat tasdiqlangan").first()).toBeVisible();

  expect(stockMap(await stock(d, i)), "qaytgan tovar — oʻz partiyasida, Karantinda").toEqual(STOCK_END);
  expect(await debtOf(d, i), "qarz = BQ + sotuv − toʻlov − qaytarish").toBe(DEBT_END);
  await d.dispose();
});

const STOCK_END = [`${LOT.batch} MAIN ${LOT.qty - SOLD}`, `${LOT.batch} QUARANTINE 1`].sort();

test("Kassa kunini yopish (UI): «1.350.000,75» = BQ + toʻlov — «Kunni yopish» ikki marta → Direktor tasdiqlaydi; yopilgan kunga MT rad", async ({
  page,
}) => {
  const d = await director();
  const i = await ids(d);
  await loginAs(page, CASHIER.login, PASSWORD);
  await page.goto(`/cash/close?acct=${i.kassa}`);
  await expect(page.getByRole("heading", { name: "Kassa kunini yopish" })).toBeVisible();
  await page.getByRole("radio", { name: "Jami summa" }).click();
  await field(page, "Sanoq jami").fill("1.350.000,75");
  await field(page, "Sanoq jami").press("Tab");
  await expect(page.getByText("Mos keldi — sanoq tizim qoldigʻiga teng")).toBeVisible();
  await page.getByRole("button", { name: "Kunni yopish" }).last().click();
  await page.getByRole("dialog").getByRole("button", { name: "Kunni yopish" }).dblclick();
  await expect(page.getByText(/tasdiqqa yuborildi/).first()).toBeVisible();

  await loginAs(page, st.director, DIR_PASSWORD);
  await page.goto(`/cash/close?acct=${i.kassa}`);
  await page.getByRole("button", { name: "Tasdiqlash", exact: true }).click();
  await expect(page.getByText(/kassa kuni yopildi/).first()).toBeVisible();
  type Close = { status: string; counted: string; expected: string; diff: string };
  const closes = await d.get<Close[]>(`/api/cash-close?branchId=${i.branch}&accountId=${i.kassa}`);
  expect(
    closes.map((x) => [x.status, cents(x.expected), cents(x.counted), cents(x.diff)]),
    "bitta yopilgan kun, farq 0",
  ).toEqual([["CLOSED", CASH_END, CASH_END, 0n]]);

  const late = await d.raw("/api/payments/customer", {
    branchId: i.branch,
    customerId: i.customer,
    accountId: i.kassa,
    amount: "1 000,00",
  });
  const r = late.status < 300 ? await d.raw(`/api/payments/customer/${(JSON.parse(late.body) as { id: number }).id}/post`) : late;
  expect(r.status, `yopilgan kunga MT: ${r.body.slice(0, 200)}`).toBeGreaterThanOrEqual(400);
  expect(r.status).toBeLessThan(500);
  expect(await balance(d, i)).toBe(CASH_END);
  await d.dispose();
});

test("SOLISHTIRISH (tiyinigacha): qoldiq = jurnal; mijoz qarzi = BQ + sotuv − toʻlov − qaytarish; kassa = BQ + tushum; hisobotlar", async () => {
  const d = await director();
  const i = await ids(d);
  // Tovar
  const rows = await stock(d, i);
  expect(stockMap(rows)).toEqual(STOCK_END);
  type Move = { qty: number };
  for (const r of rows) {
    const b = await d.get<{ qty: number; moves: Move[] }>(`/api/stock/batch?batchId=${r.batchId}&zoneId=${r.zoneId}`);
    expect(
      b.moves.reduce((s, m) => s + m.qty, 0),
      "jurnal yigʻindisi = qoldiq",
    ).toBe(r.qty);
    expect(r.reserved, "zahira qolmagan").toBe(0);
  }
  type Card = { total: number; moves: { docType: string; in: number; out: number }[] };
  const card = await d.get<Card>(`/api/stock/product-card/${i.product}?branchId=${i.branch}`);
  const by = (t: string) => card.moves.filter((m) => m.docType === t).reduce((s, m) => s + m.in - m.out, 0);
  expect({ BQ: by("BQ"), SV: by("SV"), QM: by("QM") }).toEqual({ BQ: LOT.qty, SV: -SOLD, QM: 1 });
  expect(
    card.moves.reduce((t, m) => t + m.in - m.out, 0),
    "jurnal = kartochka",
  ).toBe(card.total);
  expect(card.total).toBe(LOT.qty - SOLD + 1);
  const value = LOT.cost * BigInt(LOT.qty - SOLD + 1);
  expect(
    rows.reduce((s, r) => s + cents(r.costSum), 0n),
    "partiya tannarxi",
  ).toBe(value);
  expect(cents((await d.get<{ value: string }>(`/api/stock/summary?branchId=${i.branch}`)).value), "«Qoldiqlar» jami").toBe(value);

  // Mijoz qarzi — akt sverka va hisobot
  type Act = {
    opening: string;
    closing: string;
    debitTotal: string;
    creditTotal: string;
    lines: { docType: string; debit: string; credit: string }[];
  };
  const a = await d.get<Act>(`/api/debts/customers/${i.customer}/act?branchId=${i.branch}&from=${RUN_DAY}&to=${today()}`);
  const net = (t: string) => a.lines.filter((l) => l.docType === t).reduce((s, l) => s + cents(l.debit) - cents(l.credit), 0n);
  expect({ BQ: net("BQ"), SV: net("SV"), MT: net("MT"), QM: net("QM") }, JSON.stringify(a.lines)).toEqual({
    BQ: DEBT0,
    SV: SALE,
    MT: -PAY,
    QM: -RET,
  });
  expect(
    a.lines.every((l) => ["BQ", "SV", "MT", "QM"].includes(l.docType)),
    "ortiqcha hujjat yoʻq",
  ).toBe(true);
  expect(cents(a.closing)).toBe(DEBT_END);
  expect(cents(a.opening) + cents(a.debitTotal) - cents(a.creditTotal), "akt arifmetikasi").toBe(DEBT_END);
  expect(await debtOf(d, i), "qarzlar hisoboti").toBe(DEBT_END);
  const report = await debtReport(d, i);
  expect([cents(report.totals.debt), cents(report.totals.advance)], "hisobot jami").toEqual([DEBT_END, 0n]);

  // Kassa
  type Statement = { opening: string; income: string; expense: string; closing: string; moves: { amount: string }[] };
  const s = await d.get<Statement>(`/api/money-accounts/${i.kassa}/statement?from=${RUN_DAY}&to=${today()}`);
  expect([cents(s.opening), cents(s.income), cents(s.expense), cents(s.closing)], "koʻchirma").toEqual([0n, CASH0 + PAY, 0n, CASH_END]);
  expect(
    s.moves.reduce((t, m) => t + cents(m.amount), 0n),
    "harakatlar yigʻindisi",
  ).toBe(CASH_END);
  expect(await balance(d, i), "kassa qoldigʻi = koʻchirma").toBe(CASH_END);
  type Panel = { balances: { cash: string }; flows: { customerPayments: string } };
  const panel = await d.get<Panel>(`/api/cash-panel?branchId=${i.branch}&from=${RUN_DAY}&to=${today()}`);
  expect([cents(panel.balances.cash), cents(panel.flows.customerPayments)], "kassa paneli").toEqual([CASH_END, PAY]);

  // Savdo hisoboti
  const sales = (
    await d.get<{ total: { sales: string; returns: string } }>(
      `/api/reports/sales?branchId=${i.branch}&from=${RUN_DAY}&to=${today()}&groupBy=CUSTOMER`,
    )
  ).total;
  expect([cents(sales.sales), cents(sales.returns)], "savdo hisoboti").toEqual([SALE, RET]);
  await d.dispose();
});
