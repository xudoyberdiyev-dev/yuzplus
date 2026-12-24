import { expect, test, type Locator, type Page } from "@playwright/test";

/**
 * Sinovchi xodim — 1-ssenariy: toʻliq savdo zanjiri, har qadam oʻz roli bilan va UI orqali.
 * Kirim (YB) → narx (NO) → buyurtma → vaqt + yigʻish → markirovka → hisobdan oʻtkazish + reys → yetkazish (qisman naqd)
 * → kassir haydovchi pulini qabul qiladi → mijozdan qaytarish (QM) → kassir mijozdan toʻlov (MT) → kassa kunini yopish.
 * Oxirida SOLISHTIRISH (API, tiyinigacha): qoldiq = jurnal yigʻindisi, mijoz qarzi = hujjatlar − toʻlovlar,
 * kassa = tushum − chiqim, savdo va qarz hisobotlari shu raqamlarga teng.
 * Ataylab xatolar: «Oʻtkazish»/«Tasdiqlash»/«Pulni qabul qilish» ikki marta bosiladi (bitta hujjat), summa
 * «1 250 000,50» / «1250000.5» / boʻsh joy bilan, 0, boʻsh va juda katta son.
 *
 * Alohida maʼlumot (keyingi spec’larga taʼsir qilmaslik uchun): oʻz mahsuloti, mijozi, kassasi, kassiri, haydovchisi va mashinasi.
 * `first-run.spec.ts` va `roles-chain.spec.ts` dan keyin ishlaydi (CEO, operator.1, keeper.1, picker.1, marker.1,
 * «Markaz E2E» savdo zonasi, «Pharm Supply E2E», «Nobel E2E», «Analgetiklar E2E»).
 */
test.describe.configure({ mode: "serial" });

const CEO_LOGIN = process.env.E2E_CEO_LOGIN ?? "ceo";
const CEO_PASSWORD = "Yangi-CEO-parol-2026";
const OPERATOR_PASSWORD = "Operator-parol-2026";
const PASSWORD = "Rol-parol-2026";
const TEMP_PASSWORD = "Vaqtincha-parol-2026";
const OP_ZONE = "Markaz E2E";

const CUSTOMER = "Ssenariy-1 Dorixona";
const PRODUCT = "Ssenariy-1 Ibuprofen 400 mg";
const BARCODE = "4780000000021";
const BATCH = "SSN-01";
const mark = (serial: string) => `(01)0${BARCODE}(21)${serial}(17)291231(10)${BATCH}(91)D`;
const KASSA = "Ssenariy-1 kassa";
const PLATE = "01 S 501 SA";
const CASHIER = { login: "cashier.s1", first: "Sanobar", last: "Ssenariyeva" };
const DRIVER = { login: "driver.s1", first: "Sobir", last: "Ssenariyev" };

// ===== Kutilgan raqamlar (tiyin) =====
const PRICE = 1_234_567n; // 12 345,67 (QQS bilan)
const COST = 700_025n; // 7 000,25 (faktura narxi)
const RECEIVED = 10;
const SOLD = 5;
const RETURNED = 1;
const ORDER_SUM = PRICE * BigInt(SOLD); // 61 728,35
const DRIVER_CASH = 3_000_050n; // 30 000,50
const MT_SUM = 1_000_000n; // 10 000,00
const RETURN_SUM = PRICE * BigInt(RETURNED); // 12 345,67
const DEBT = ORDER_SUM - DRIVER_CASH - RETURN_SUM - MT_SUM; // 9 382,18
const CASH = DRIVER_CASH + MT_SUM; // 40 000,50

/** 1×1 PNG — yetkazish rasmi uchun. */
const PNG = Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==", "base64");

/** «61728.35» → 6172835n (float ishlatilmaydi). */
function cents(s: string | null | undefined): bigint {
  const t = (s ?? "0").trim();
  const neg = t.startsWith("-");
  const [i, f = ""] = (neg ? t.slice(1) : t).split(".");
  const v = BigInt(i || "0") * 100n + BigInt((f + "00").slice(0, 2));
  return neg ? -v : v;
}

/** 6172835n → «61 728,35» (U+00A0) — ekrandagi koʻrinish. */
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

/** Birinchi kirish: vaqtinchalik parol → doimiy parol. */
async function firstLogin(page: Page, user: string) {
  await login(page, user, TEMP_PASSWORD);
  await expect(page).toHaveURL(/\/password/);
  await field(page, "Yangi parol").fill(PASSWORD);
  await field(page, "Yangi parolni takrorlang").fill(PASSWORD);
  await page.getByRole("button", { name: "Parolni saqlash" }).click();
  await page.getByRole("button", { name: "Davom etish" }).click();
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

/** Brauzer sessiyasi bilan API (CSRF bilan). */
async function api(page: Page) {
  await page.request.get("/api/auth/csrf");
  const xsrf = decodeURIComponent((await page.context().cookies()).find((c) => c.name === "XSRF-TOKEN")?.value ?? "");
  const headers = { "X-XSRF-TOKEN": xsrf };
  async function get<T>(url: string): Promise<T> {
    const r = await page.request.get(url);
    expect(r.status(), `GET ${url}: ${await r.text()}`).toBe(200);
    return (await r.json()) as T;
  }
  async function send<T>(method: "post" | "put", url: string, data: unknown, status = [200, 201]): Promise<T> {
    const r = await page.request[method](url, { headers, data });
    expect(status, `${method.toUpperCase()} ${url}: ${r.status()} ${await r.text()}`).toContain(r.status());
    const text = await r.text();
    return (text ? JSON.parse(text) : null) as T;
  }
  return { get, post: <T>(u: string, d: unknown) => send<T>("post", u, d), put: <T>(u: string, d: unknown) => send<T>("put", u, d) };
}

type Api = Awaited<ReturnType<typeof api>>;

/** Kassir va boshqa rollarda katalog/hisobot API yopiq — tekshiruv alohida CEO sessiyasida (shu brauzer sessiyasiga tegmaydi). */
async function ceoApi(page: Page): Promise<Api> {
  const ctx = await page
    .context()
    .browser()!
    .newContext({ baseURL: process.env.E2E_BASE_URL ?? "http://localhost:3000" });
  const p = await ctx.newPage();
  await loginHome(p, CEO_LOGIN, CEO_PASSWORD);
  return api(p);
}

async function branchId(a: Api): Promise<number> {
  const list = await a.get<{ id: number; name: string }[]>("/api/branches");
  const tsh = list.find((b) => /Toshkent/.test(b.name));
  expect(tsh, "first-run «Toshkent» filialini yaratadi").toBeTruthy();
  return tsh!.id;
}

async function ids(a: Api) {
  const branch = await branchId(a);
  const products = await a.get<{ items: { id: number; name: string }[] }>(`/api/products?q=${encodeURIComponent("Ssenariy-1")}`);
  const product = products.items.find((p) => p.name === PRODUCT);
  expect(product, "mahsulot yaratilgan").toBeTruthy();
  const cps = await a.get<{ items: { id: number; name: string }[] }>(
    `/api/counterparties?role=CUSTOMER&q=${encodeURIComponent("Ssenariy-1")}`,
  );
  const customer = cps.items.find((c) => c.name === CUSTOMER);
  expect(customer, "mijoz yaratilgan").toBeTruthy();
  const accounts = await a.get<{ id: number; name: string; balance: string }[]>(`/api/money-accounts?branchId=${branch}`);
  const kassa = accounts.find((x) => x.name === KASSA);
  expect(kassa, "kassa yaratilgan").toBeTruthy();
  return { branch, product: product!.id, customer: customer!.id, kassa: kassa!.id };
}

type Card = { total: number; avgCost: string; moves: { docType: string; docNumber: string; in: number; out: number; balance: number }[] };
type Statement = {
  opening: string;
  income: string;
  expense: string;
  closing: string;
  moves: { amount: string; docType: string; docNumber: string }[];
};
type Payment = { id: number; number: string; amount: string; status: string; source: string; customerId: number };

// =====================================================================================================================

test("Tayyorlov (CEO): mahsulot, narx, mijoz; API — kassa, kassir, haydovchi, mashina", async ({ page }) => {
  await loginHome(page, CEO_LOGIN, CEO_PASSWORD);

  // Markirovkali mahsulot
  await page.goto("/products");
  await page.getByRole("button", { name: "Mahsulot qoʻshish" }).first().click();
  await field(page, "Mahsulot nomi").fill(PRODUCT);
  await field(page, "Shartnomadagi nomi").fill("Ибупрофен таблетки 400 мг");
  await field(page, "Klassifikator nomi").fill("Ibuprofen");
  await choose(page, "Ishlab chiqaruvchi", /Nobel E2E/);
  await choose(page, "Kategoriya", /Analgetiklar E2E/);
  await field(page, "IKPU kodi").fill("03004001001000009");
  await field(page, "Farm ID").fill("FRM-SSN-0001");
  await field(page, "Shtrix-kodlar").fill(BARCODE);
  await field(page, "Shtrix-kodlar").press("Enter");
  await page.getByRole("switch", { name: "Markirovka majburiy" }).click();
  await page.getByRole("button", { name: "Saqlash", exact: true }).click();
  await expect(page.getByText("Mahsulot saqlandi")).toBeVisible();

  // Narx (NO): boʻsh joy va vergul bilan — «12 345,67»
  await page.goto("/prices");
  await page.getByRole("button", { name: "Narx oʻrnatish" }).click();
  await expect(page).toHaveURL(/\/prices\/set/);
  await page.getByRole("searchbox", { name: "Qidiruv" }).fill("Ssenariy-1");
  await page.getByRole("textbox", { name: /Yangi narx \(QQS bilan\) — Ssenariy-1 Ibuprofen/ }).fill("12 345,67");
  await page.getByRole("button", { name: "Saqlash" }).first().click();
  await page.getByRole("dialog", { name: "Narxlarni saqlash" }).getByRole("button", { name: "Saqlash" }).click();
  await expect(page.getByText(/Saqlandi: NO-[A-Z]{3}-\d{6} — 1 ta narx/)).toBeVisible();

  // Mijoz — operator.1 zonasida
  await page.goto("/customers");
  await page.getByRole("button", { name: "Mijoz qoʻshish" }).first().click();
  await field(page, "STIR").fill("307771001");
  await field(page, "Qisqa nomi").fill(CUSTOMER);
  await choose(page, "Turi", /Dorixona/);
  await field(page, "Litsenziya raqami").fill("FA-SSN-1");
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

  // Oʻz kassasi (boshqa spec’lar «Kassa 2» ga yozadi — uni yopmaymiz), kassir, haydovchi, mashina
  const a = await api(page);
  const branch = await branchId(a);
  const kassa = await a.post<{ id: number }>("/api/money-accounts", { branchId: branch, kind: "CASH", name: KASSA });
  const cashier = await a.post<{ id: number }>("/api/employees", {
    branchId: branch,
    firstName: CASHIER.first,
    lastName: CASHIER.last,
    fullName: `${CASHIER.first} ${CASHIER.last}`,
    login: CASHIER.login,
    phone: "918770001",
    roleCode: "CASHIER",
    temporaryPassword: TEMP_PASSWORD,
    cashAccountIds: [kassa.id],
  });
  await a.put(`/api/money-accounts/${kassa.id}/cashier`, { cashierId: cashier.id });
  await a.post("/api/employees", {
    branchId: branch,
    firstName: DRIVER.first,
    lastName: DRIVER.last,
    fullName: `${DRIVER.first} ${DRIVER.last}`,
    login: DRIVER.login,
    phone: "918770002",
    roleCode: "DRIVER",
    temporaryPassword: TEMP_PASSWORD,
  });
  await a.post("/api/vehicles", { branchId: branch, plateNumber: PLATE, model: "Labo", hasRefrigerator: false });
});

test("Kirim (CEO): qoralama → qabul → «Oʻtkazish» ikki marta bosiladi — bitta oʻtkazish", async ({ page }) => {
  await loginHome(page, CEO_LOGIN, CEO_PASSWORD);
  await page.goto("/receipts");
  await page.getByRole("button", { name: "Yangi kirim" }).first().click();
  await choose(page, "Ombor", /Markaziy ombor/);
  await searchPick(page, "Yetkazib beruvchi", "Pharm", /Pharm Supply E2E/);
  await field(page, "Yetkazib beruvchi nakladnoyi raqami").fill("SSN-NAK-1");
  await searchPick(page, "Mahsulot", "Ssenariy-1", /Ssenariy-1 Ibuprofen/);
  await choose(page, "Zona", /Asosiy saqlash/);
  await field(page, "Partiya").fill(BATCH);
  await field(page, "Yaroqlilik").fill("31.12.2029");
  await field(page, "Soni").fill(String(RECEIVED));
  await field(page, "Faktura narxi (1 dona)").fill("7.000,25");
  await page.getByRole("button", { name: "Qator qoʻshish" }).click();
  await page.getByRole("button", { name: "Qoralamani saqlash" }).click();
  await expect(page.getByText("Qoralama saqlandi")).toBeVisible();

  await page.getByRole("button", { name: "Qabul qilish" }).click();
  const accept = page.getByRole("dialog", { name: "Tovarni qabul qilish" });
  await accept.getByLabel(/^Yaroqli\s*\*?$/).fill(String(RECEIVED));
  await accept.getByRole("button", { name: "Qabulni tasdiqlash" }).click();
  await expect(page.getByText("Tovar Qabul zonasida — sotuvga yopiq")).toBeVisible();

  // Ataylab: «Oʻtkazish» ikki marta
  await page.getByRole("button", { name: "Oʻtkazish", exact: true }).first().dblclick();
  const postDialog = page.getByRole("dialog", { name: "Kirimni oʻtkazish" });
  if (await postDialog.isVisible().catch(() => false)) await postDialog.getByRole("button", { name: "Oʻtkazish" }).dblclick();
  await expect(page.getByText("Kirim oʻtkazildi").first()).toBeVisible();

  const a = await api(page);
  const { product } = await ids(a);
  const card = await a.get<Card>(`/api/stock/product-card/${product}`);
  const ins = card.moves.filter((m) => m.in > 0);
  expect(ins, "kirim jurnalga bir marta yozilgan").toHaveLength(1);
  expect(card.total).toBe(RECEIVED);
});

test("Buyurtma (operator.1): 5 dona, naqd — jami 61 728,35, navbatga", async ({ page }) => {
  await loginHome(page, "operator.1", OPERATOR_PASSWORD);
  await page.goto("/orders");
  await page.getByRole("button", { name: "Yangi buyurtma" }).first().click();
  await searchPick(page, "Mijoz", "Ssenariy-1", new RegExp(CUSTOMER));
  await choose(page, "Joʻnatiladigan ombor", /Markaziy ombor/);
  await choose(page, "Toʻlov turi", /^Naqd/);
  await searchPick(page, "Mahsulot", "Ssenariy-1", /Ssenariy-1 Ibuprofen/);
  await field(page, "Miqdor").first().fill(String(SOLD));
  await page.getByRole("button", { name: "Qator qoʻshish" }).click();
  await page.getByRole("button", { name: "Qoralamani saqlash" }).click();
  await expect(page.getByText("Qoralama saqlandi")).toBeVisible();
  await expect(page).toHaveURL(/\/orders\/\d+/);
  await expect(page.locator(`dl[aria-label="Jami"]`).getByText(money(ORDER_SUM), { exact: true }).last()).toBeVisible();
  await page.getByRole("button", { name: "Navbatga oʻtkazish" }).click();
  await expect(page.getByText("Buyurtma navbatga yuborildi")).toBeVisible();
});

test("Ombor: vaqt → yigʻish (picker.1) → markirovka 5 kod (marker.1) → hisobdan oʻtkazish → reys", async ({ page }) => {
  await loginHome(page, "keeper.1", PASSWORD);
  await page.goto("/warehouse");
  await page.getByRole("tab", { name: /^Vaqt berish/ }).click();
  await page.getByRole("list", { name: "Vaqt berilmagan buyurtmalar" }).getByText(CUSTOMER).click();
  await field(page, "Yigʻish vaqti").fill("15");
  const markTime = field(page, "Markirovka vaqti");
  if (await markTime.count()) await markTime.fill("10");
  await page.getByRole("button", { name: "Vaqt berish" }).click();
  await expect(page.getByRole("status").getByText("Vaqt berildi", { exact: true })).toBeVisible();
  const queuePanel = page.getByRole("region", { name: "Navbat holati" });
  await queuePanel.getByRole("button", { name: "Navbatsiz berish" }).click();
  const assign = page.getByRole("dialog").last();
  await assign.getByRole("combobox", { name: "Yigʻuvchi", exact: true }).click();
  await page
    .getByRole("option", { name: /Yusuf Yigʻuvchiyev/ })
    .first()
    .click();
  await field(assign, "Sabab").fill("Ssenariy-1 sinovi");
  await assign.getByRole("button", { name: "Navbatsiz berish" }).click();
  await expect(page.getByRole("status").getByText("Buyurtma yigʻuvchiga navbatsiz berildi")).toBeVisible();

  const other = await page
    .context()
    .browser()!
    .newPage({ baseURL: process.env.E2E_BASE_URL ?? "http://localhost:3000" });
  await loginHome(other, "picker.1", PASSWORD);
  await other.goto("/picking");
  await other.getByRole("button", { name: "Keyingisini olish" }).click();
  await expect(other.getByRole("timer")).toBeVisible();
  await expect(other.getByText(PRODUCT).first()).toBeVisible();
  for (const c of await other.getByRole("checkbox", { name: /^Olindi/ }).all()) await c.click();
  await other.getByRole("button", { name: "Yigʻishni yakunlash" }).click();
  await expect(other.getByText("Yigʻish yakunlandi")).toBeVisible();

  await loginHome(other, "marker.1", PASSWORD);
  await other.goto("/marking");
  await other.getByRole("tab", { name: /Navbat/ }).click();
  await other
    .locator("article")
    .filter({ hasText: CUSTOMER })
    .first()
    .getByRole("button", { name: /Markirovkani boshlash/ })
    .click();
  const scan = other.getByLabel("Markirovka kodi");
  await expect(scan).toBeFocused();
  for (const serial of ["SSN1", "SSN2", "SSN3", "SSN4", "SSN5"]) {
    await scan.fill(mark(serial));
    await scan.press("Enter");
  }
  await expect(other.getByText(`${SOLD} / ${SOLD}`).first()).toBeVisible();
  const finish = other.getByRole("button", { name: "Saplaynʼda tekshirildi — yakunlash" });
  const download = other.waitForEvent("download");
  await other.getByRole("button", { name: "Excelʼga chiqarish" }).click();
  await download;
  await other.getByRole("checkbox", { name: /Saplaynʼda tekshirdim/ }).check();
  await finish.click();
  await expect(other.getByText("Markirovka yakunlandi").first()).toBeVisible();
  await other.close();

  await page.goto("/warehouse");
  await page.getByRole("region", { name: "Hisobdan oʻtkazilmoqda" }).getByText(CUSTOMER).click();
  await expect(page.getByRole("heading", { name: "Hisobdan oʻtkazish" })).toBeVisible();
  for (const c of await page.getByText("Tekshirildi", { exact: true }).all()) await c.click();
  await field(page, "Joylar soni").fill("1");
  await page.getByRole("button", { name: "Hisobdan oʻtkazish" }).click();
  await expect(page.getByText("Hisobdan oʻtkazildi — hujjatlashtirishga")).toBeVisible();
  await page.keyboard.press("Escape");

  await page.goto("/warehouse?tab=docs");
  await page
    .getByRole("region", { name: "Joʻnatishga tayyor" })
    .getByRole("listitem")
    .filter({ hasText: CUSTOMER })
    .getByText("Reysga")
    .click();
  await choose(page, "Mashina", new RegExp(PLATE));
  await choose(page, "Haydovchi", new RegExp(`${DRIVER.first} ${DRIVER.last}|${DRIVER.last} ${DRIVER.first}`));
  await page.getByRole("button", { name: "Reysni rejalashtirish" }).click();
  await expect(page.getByText(/^Reys RS-.* rejalashtirildi$/).first()).toBeVisible();
});

test("Haydovchi (driver.s1): yetkazadi, qisman naqd 30 000,50, qolgani qarzga", async ({ page }) => {
  await firstLogin(page, DRIVER.login);
  await page.goto("/driver");
  await page.getByRole("button", { name: `${CUSTOMER}: 1 joy — toʻgʻri` }).click();
  await page.getByRole("button", { name: "Yuklab boʻlindi — reysni boshlash" }).click();
  await expect(page.getByText("Reys boshlandi").first()).toBeVisible();
  await page.getByLabel(`Rasm: ${CUSTOMER}`).setInputFiles({ name: "yetkazildi.png", mimeType: "image/png", buffer: PNG });
  await expect(page.getByText("Rasm: 1")).toBeVisible();
  await page.getByRole("button", { name: "Yetkazildi", exact: true }).click();
  const modal = page.getByRole("dialog", { name: `Yetkazildi · ${CUSTOMER}` });
  await expect(modal.getByText(`Buyurtma: ${money(ORDER_SUM)} soʻm`)).toBeVisible();
  await modal.getByRole("radio", { name: "Qisman toʻlov" }).click();
  const cash = modal.getByLabel(/^Naqd summa\s*\*?$/);
  // Ataylab: buyurtmadan koʻp — xato
  await cash.fill("70 000");
  await cash.press("Tab");
  await expect(modal.getByText("Toʻlov buyurtma summasidan koʻp boʻlishi mumkin emas.")).toBeVisible();
  await cash.fill("30 000,50");
  await cash.press("Tab");
  await expect(cash).toHaveValue(money(DRIVER_CASH));
  await expect(modal.getByText(money(ORDER_SUM - DRIVER_CASH)).first()).toBeVisible();
  await modal.getByRole("button", { name: "Yetkazildi deb belgilash" }).click();
  await expect(modal).toBeHidden();
  await page.getByRole("button", { name: "Reysni yakunlash" }).click();
  await expect(page.getByText("Reys yakunlandi").first()).toBeVisible();
});

test("Kassir (cashier.s1): haydovchi pulini qabul qiladi — «Pulni qabul qilish» ikki marta, bitta kirim", async ({ page }) => {
  await firstLogin(page, CASHIER.login);
  await page.goto("/cash");
  await expect(page.getByRole("heading", { name: "Haydovchilardan kutilayotgan pul" })).toBeVisible();
  const row = page.getByText(CUSTOMER).first();
  await expect(row).toBeVisible();
  await page.getByRole("button", { name: "Qabul qilish", exact: true }).first().click();
  await expect(page.getByRole("combobox", { name: "Qabul qilinadigan kassa", exact: true })).toHaveText(new RegExp(KASSA));
  await page.getByRole("button", { name: "Pulni qabul qilish" }).dblclick();
  await expect(page.getByText("Pul qabul qilindi").first()).toBeVisible();

  const a = await ceoApi(page);
  const { kassa } = await ids(a);
  const st = await a.get<Statement>(`/api/money-accounts/${kassa}/statement?from=${today()}&to=${today()}`);
  expect(st.moves, "haydovchi puli kassaga bir marta kirgan").toHaveLength(1);
  expect(cents(st.closing)).toBe(DRIVER_CASH);
});

test("Qaytarish: operator.1 QM (1 dona) → keeper.1 qabul qiladi (ikki marta bosish)", async ({ page }) => {
  await loginHome(page, "operator.1", OPERATOR_PASSWORD);
  await page.goto("/customer-returns");
  await page.getByRole("button", { name: "Yangi qaytarish" }).first().click();
  await expect(page).toHaveURL(/\/customer-returns\/new$/);
  const main = page.getByRole("main");
  await main.getByRole("combobox", { name: "Mijoz", exact: true }).click();
  await page.getByPlaceholder("Qidirish").fill("Ssenariy-1");
  await page.getByRole("option", { name: new RegExp(CUSTOMER) }).click();
  await main.getByRole("combobox", { name: "Asos — sotuv hujjati", exact: true }).click();
  await page.getByRole("option", { name: /SV-/ }).first().click();
  await main
    .getByLabel(/Ssenariy-1 Ibuprofen.*qaytarilayotgan miqdor/)
    .first()
    .fill(String(RETURNED));
  await main
    .getByRole("combobox", { name: /Ssenariy-1 Ibuprofen.*: sabab/ })
    .first()
    .click();
  await page.getByRole("option", { name: "Mijoz rad etdi" }).click();
  await main.getByRole("button", { name: "Qabul qilishga yuborish" }).click();
  await expect(page.getByText("Hujjat ombor mudiriga yuborildi").first()).toBeVisible();

  await loginHome(page, "keeper.1", PASSWORD);
  await page.goto("/customer-returns");
  const row = page.getByRole("row", { name: /QM-/ }).filter({ hasText: "Qabul kutilmoqda" }).filter({ hasText: CUSTOMER }).first();
  await row.click();
  await expect(page).toHaveURL(/\/customer-returns\/\d+$/);
  await page.getByRole("button", { name: "Qabul qilish va tasdiqlash" }).click();
  const confirm = page.getByRole("dialog", { name: "Qaytarishni tasdiqlaysizmi?" });
  await confirm.getByRole("button", { name: "Qabul qilish va tasdiqlash" }).dblclick();
  // Ikki marta bosilganda bildirishnomalar ustma-ust tushadi — holat hujjatning oʻzidan va jurnaldan tekshiriladi
  await expect(page.getByText("Hujjat tasdiqlangan").first()).toBeVisible();
  const a = await ceoApi(page);
  const { product } = await ids(a);
  const card = await a.get<Card>(`/api/stock/product-card/${product}`);
  const back = card.moves.filter((m) => m.in > 0 && /^QM-/.test(m.docNumber));
  expect(back, "qaytarish jurnalga bir marta yozilgan").toHaveLength(1);
  expect(back[0].in).toBe(RETURNED);
});

test("Kassir: mijozdan toʻlov (MT) — 0 va boʻsh summa xatolari, «Tasdiqlash» ikki marta", async ({ page }) => {
  await loginHome(page, CASHIER.login, PASSWORD);
  await page.goto("/payments/mt/new");
  await searchPick(page, "Mijoz", "Ssenariy-1", new RegExp(CUSTOMER));
  await choose(page, "Kassa", new RegExp(KASSA));
  const sum = field(page, "Summa");

  const header = page.getByRole("button", { name: "Tasdiqlash", exact: true }).first();
  const problems = page.getByRole("dialog", { name: /^Tasdiqlab boʻlmaydi: \d+ ta muammo$/ });
  // 0
  await sum.fill("0");
  await sum.press("Tab");
  await header.click();
  await expect(problems.getByText("Summa 0 dan katta boʻlishi kerak")).toBeVisible();
  await problems.getByRole("button", { name: "Yopish", exact: true }).last().click();
  // Boʻsh
  await sum.fill("");
  await sum.press("Tab");
  await header.click();
  await expect(problems.getByText("Summa kiritilmagan")).toBeVisible();
  await problems.getByRole("button", { name: "Yopish", exact: true }).last().click();

  // Haqiqiy toʻlov: 10 000,00 — tasdiq oynasida ikki marta bosish
  await sum.fill("10 000");
  await sum.press("Tab");
  await expect(sum).toHaveValue(money(MT_SUM));
  await header.click();
  const dlg = page.getByRole("dialog", { name: "Toʻlovni tasdiqlaysizmi?" });
  await expect(dlg.getByText(`${money(ORDER_SUM - DRIVER_CASH - RETURN_SUM)} → ${money(DEBT)}`)).toBeVisible();
  await dlg.getByRole("button", { name: "Tasdiqlash", exact: true }).dblclick();
  await expect(page).toHaveURL(/\/payments\/mt\/\d+$/);
  await expect(page.getByText(/Tasdiqlangan toʻlov tahrirlanmaydi/)).toBeVisible();

  const a = await ceoApi(page);
  const { customer, branch } = await ids(a);
  const pays = await a.get<Payment[]>(`/api/payments/customer?branchId=${branch}&customerId=${customer}`);
  const live = pays.filter((p) => p.status !== "CANCELLED");
  expect(
    live.map((p) => p.amount),
    "ikki toʻlov: haydovchidan va kassada",
  ).toHaveLength(2);
  expect(live.reduce((s, p) => s + cents(p.amount), 0n)).toBe(CASH);
});

test("Kassa kunini yopish: kassir «Jami summa» 40 000,50 → tasdiqqa, CEO tasdiqlaydi", async ({ page }) => {
  await loginHome(page, CASHIER.login, PASSWORD);
  const a = await ceoApi(page);
  const { kassa } = await ids(a);
  await page.goto(`/cash/close?acct=${kassa}`);
  await expect(page.getByRole("heading", { name: "Kassa kunini yopish" })).toBeVisible();
  await page.getByRole("radio", { name: "Jami summa" }).click();
  // Ataylab: 1 tiyin kam — kamomad koʻrinadi
  await field(page, "Sanoq jami").fill("40 000,49");
  await field(page, "Sanoq jami").press("Tab");
  await expect(page.getByText(/Kamomad: −?-?0,01 soʻm/).first()).toBeVisible();
  await field(page, "Sanoq jami").fill("40 000,50");
  await field(page, "Sanoq jami").press("Tab");
  await expect(page.getByText("Mos keldi — sanoq tizim qoldigʻiga teng")).toBeVisible();
  await page.getByRole("button", { name: "Kunni yopish" }).last().click();
  await page.getByRole("dialog").getByRole("button", { name: "Kunni yopish" }).click();
  await expect(page.getByText(/tasdiqqa yuborildi/).first()).toBeVisible();

  await loginHome(page, CEO_LOGIN, CEO_PASSWORD);
  await page.goto(`/cash/close?acct=${kassa}`);
  await page.getByRole("button", { name: "Tasdiqlash", exact: true }).click();
  await expect(page.getByText(/kassa kuni yopildi/).first()).toBeVisible();
});

test("SOLISHTIRISH (API, tiyinigacha): qoldiq, qarz, kassa, savdo va qarz hisobotlari", async ({ page }) => {
  await loginHome(page, CEO_LOGIN, CEO_PASSWORD);
  const a = await api(page);
  const { branch, product, customer, kassa } = await ids(a);
  const d = today();

  // 1) Qoldiq = jurnal yigʻindisi
  const card = await a.get<Card>(`/api/stock/product-card/${product}`);
  const journal = card.moves.reduce((s, m) => s + m.in - m.out, 0);
  expect(journal, "qoldiq jurnali yigʻindisi").toBe(card.total);
  expect(card.total, "10 kirim − 5 sotuv + 1 qaytarish").toBe(RECEIVED - SOLD + RETURNED);
  const stock = await a.get<{ items: { productId: number; qty: number }[] }>(
    `/api/stock?branchId=${branch}&q=${encodeURIComponent("Ssenariy-1")}&size=100`,
  );
  const stockQty = stock.items.filter((r) => r.productId === product).reduce((s, r) => s + r.qty, 0);
  expect(stockQty, "/api/stock partiyalari yigʻindisi = kartochka").toBe(card.total);
  expect(cents(card.avgCost), "tannarx «7.000,25» — tiyinigacha").toBe(COST);

  // 2) Mijoz qarzi = hujjatlar − toʻlovlar (akt sverka)
  type Act = { opening: string; closing: string; debitTotal: string; creditTotal: string; lines: { debit: string; credit: string }[] };
  const act = await a.get<Act>(`/api/debts/customers/${customer}/act?branchId=${branch}&from=${d}&to=${d}`);
  const debit = act.lines.reduce((s, l) => s + cents(l.debit), 0n);
  const credit = act.lines.reduce((s, l) => s + cents(l.credit), 0n);
  expect(cents(act.opening)).toBe(0n);
  expect(debit, "akt: debet qatorlari = debet jami").toBe(cents(act.debitTotal));
  expect(credit, "akt: kredit qatorlari = kredit jami").toBe(cents(act.creditTotal));
  expect(cents(act.closing), "akt: yakuniy = debet − kredit").toBe(debit - credit);
  expect(cents(act.debitTotal), "akt: sotuv").toBe(ORDER_SUM);
  expect(cents(act.creditTotal), "akt: toʻlovlar + qaytarish").toBe(DRIVER_CASH + MT_SUM + RETURN_SUM);
  expect(cents(act.closing), "mijoz qarzi").toBe(DEBT);

  // 3) Qarz hisoboti
  type Debt = { rows: { counterpartyId: number; buckets: { debt: string; advance: string } }[] };
  const debts = await a.get<Debt>(`/api/debts/customers?branchId=${branch}`);
  const drow = debts.rows.find((r) => r.counterpartyId === customer);
  expect(drow, "qarz hisobotida mijoz bor").toBeTruthy();
  expect(cents(drow!.buckets.debt), "qarz hisoboti = akt").toBe(DEBT);
  expect(cents(drow!.buckets.advance)).toBe(0n);

  // 4) Kassa = tushum − chiqim
  const st = await a.get<Statement>(`/api/money-accounts/${kassa}/statement?from=${d}&to=${d}`);
  const movesSum = st.moves.reduce((s, m) => s + cents(m.amount), 0n);
  expect(cents(st.opening)).toBe(0n);
  expect(cents(st.income), "kassa tushumi").toBe(CASH);
  expect(cents(st.expense), "kassa chiqimi").toBe(0n);
  expect(movesSum, "harakatlar yigʻindisi = tushum − chiqim").toBe(cents(st.income) - cents(st.expense));
  expect(cents(st.closing), "yakuniy = boshlangʻich + tushum − chiqim").toBe(cents(st.opening) + cents(st.income) - cents(st.expense));
  const accounts = await a.get<{ id: number; balance: string }[]>(`/api/money-accounts?branchId=${branch}`);
  expect(cents(accounts.find((x) => x.id === kassa)?.balance), "kassa qoldigʻi = koʻchirma").toBe(cents(st.closing));
  type Close = { accountId: number; closeDate: string; status: string; counted: string; expected: string; diff: string };
  const closes = await a.get<Close[]>(`/api/cash-close?branchId=${branch}&accountId=${kassa}`);
  const close = closes.find((c) => c.closeDate === d);
  expect(close, "kassa kuni yopilgan").toBeTruthy();
  expect(cents(close!.expected)).toBe(CASH);
  expect(cents(close!.counted)).toBe(CASH);
  expect(cents(close!.diff)).toBe(0n);

  // 5) Savdo hisoboti — mijoz qatori
  type Row = { name: string; sales: string; returns: string; net: string; orders: number };
  const sales = await a.get<{ rows: Row[] }>(`/api/reports/sales?branchId=${branch}&from=${d}&to=${d}&groupBy=CUSTOMER`);
  const srow = sales.rows.find((r) => r.name === CUSTOMER);
  expect(srow, "savdo hisobotida mijoz bor").toBeTruthy();
  expect(cents(srow!.sales), "savdo").toBe(ORDER_SUM);
  expect(cents(srow!.returns), "qaytarish").toBe(RETURN_SUM);
  expect(cents(srow!.net), "sof savdo = savdo − qaytarish").toBe(ORDER_SUM - RETURN_SUM);

  // 6) UI: qarz hisobotida ham shu raqam
  await page.goto("/debts/customers");
  await expect(page.getByRole("row").filter({ hasText: CUSTOMER }).first()).toContainText(money(DEBT));
});

// ===== Ataylab xatolar (zanjirdan keyin — yiqilsa ham solishtirish natijasi saqlanadi) =====

test("Ataylab: summa formatlari — «1 250 000,50», «1250000.5», boʻsh joy, nuqtali minglar; notoʻgʻri yozuv xatosi", async ({ page }) => {
  await loginHome(page, CEO_LOGIN, CEO_PASSWORD);
  await page.goto("/payments/mt/new");
  await searchPick(page, "Mijoz", "Ssenariy-1", new RegExp(CUSTOMER));
  const sum = field(page, "Summa");
  // Hammasi bitta qiymat — 1 250 000,50 (saqlanmaydi, faqat maydon tahlili)
  for (const typed of ["1 250 000,50", "1250000.5", "1250000,5", "1 250 000.50", "1\u00a0250\u00a0000,5", "1.250.000,50"]) {
    await sum.fill(typed);
    await sum.press("Tab");
    await expect(sum, `«${typed}» → 1 250 000,50`).toHaveValue("1\u00a0250\u00a0000,50");
  }
  // Notoʻgʻri yozuv — xato matni (nima boʻldi + namuna)
  await sum.fill("12,5,0");
  await sum.press("Tab");
  await expect(page.getByText("Summa notoʻgʻri. Masalan: 1 250 000,50.")).toBeVisible();
});

async function hugePayment(page: Page) {
  await loginHome(page, CEO_LOGIN, CEO_PASSWORD);
  const a = await api(page);
  const { customer, branch } = await ids(a);
  // «Ssenariy-1 kassa» kuni yopilgan — yopilmagan «Kassa 2» (roles-chain) bilan; hujjat yaratilmasligi kerak
  const accounts = await a.get<{ id: number; name: string }[]>(`/api/money-accounts?branchId=${branch}`);
  const kassa = accounts.find((x) => x.name === "Kassa 2")?.id;
  expect(kassa, "roles-chain «Kassa 2» ni yaratadi").toBeTruthy();
  const before = await a.get<Payment[]>(`/api/payments/customer?branchId=${branch}&customerId=${customer}`);
  const r = await page.request.post("/api/payments/customer", {
    headers: {
      "X-XSRF-TOKEN": decodeURIComponent((await page.context().cookies()).find((c) => c.name === "XSRF-TOKEN")?.value ?? ""),
    },
    data: { branchId: branch, customerId: customer, accountId: kassa, amount: "99999999999999999999.99" },
  });
  const after = await a.get<Payment[]>(`/api/payments/customer?branchId=${branch}&customerId=${customer}`);
  return { status: r.status(), body: await r.text(), created: after.length - before.length };
}

test("Ataylab: juda katta summa (NUMERIC(18,2) dan katta) — rad etiladi, hujjat yaratilmaydi", async ({ page }) => {
  const res = await hugePayment(page);
  expect(res.status, res.body).toBeGreaterThanOrEqual(400);
  expect(res.created, "hujjat yaratilmagan").toBe(0);
});

// XATO (sinovchi, 24.12.2026): server 400 + «Summa notoʻgʻri» oʻrniga 500 «Soʻrov bajarilmadi» qaytaradi
// (PostgreSQL «numeric field overflow»). Tuzatilgach bu test «unexpectedly passed» boʻladi — `test.fail` ni olib tashlang.
test.fail("Ataylab: juda katta summa — 400 va tushunarli xato «Summa notoʻgʻri» (hozir 500)", async ({ page }) => {
  const res = await hugePayment(page);
  expect(res.status, res.body).toBe(400);
  expect(res.body).toMatch(/Summa notoʻgʻri/);
});
