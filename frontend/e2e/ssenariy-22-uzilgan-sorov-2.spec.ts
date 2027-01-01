import { randomUUID } from "node:crypto";
import { expect, test, type Page, type Route } from "@playwright/test";
import { as, CEO_LOGIN, CEO_PASSWORD, ceo, cents, ean13, flag, plain, problem, today, type Api, type Raw } from "./kochirish";
import { loginAs } from "./login";
import { RUN_DAY } from "./run-day";

/**
 * Sinovchi xodim — 22-ssenariy: «Uzilgan soʻrov, 2-qism» (20-ssenariyda qolgan hujjatlar). Soʻrov serverda BAJARILDI, javob esa
 * yoʻlda yoʻqoldi — xodim qayta yuboradi: hujjat bitta boʻlishi kerak.
 *
 *  UI (Playwright `route` javobni uzadi):
 *  1. Hisobdan chiqarish (HC) — qayta bosish: bitta HC, tovar bir marta chiqadi.
 *  2. Zona koʻchirish qoralamasi (ZK, avtosaqlash) — uzilish paytida miqdor ham oʻzgaradi: bitta qoralama, oxirgi miqdor bilan;
 *     «Koʻchirish» javobi ham yoʻqoladi — tovar bir marta koʻchadi.
 *  3. Taʼminotchiga qaytarish (QY) — qayta bosish: bitta QY, YB qarzi bir marta kamayadi.
 *  API (oʻsha `clientRequestId` bilan takror → oʻsha hujjat; mazmun boshqa → 409 `request.changed`):
 *  4. Reys avansi va haydovchi xarajati, reys puli qabuli (hisob-kitobdan keyin ham avans takrori yangi KO yozmaydi).
 *  5. Avans hisobi (AH; begona xodim — 409 `request.keyReused`). 6. Kamomadni qaytarish. 7. Filial toʻlovi.
 *  8. SOLISHTIRISH (tiyinigacha): qoldiq = jurnal = /api/stock; qarzlar; kassa = koʻchirma.
 *
 * Testlar «serial» emas, tartib — fayldagidek (workers: 1). Kalit «Yangi imkoniyatlar» OʻCHIQ. Faqat `first-run` kerak — CI da «boshqa»
 * guruhida (playwright.config.ts). Nomlar «Zz-22 …», filiallari alohida.
 */

const PASSWORD = "Rol-parol-2026";
const TEMP_PASSWORD = "Vaqtincha-parol-2026";
const A = { code: "ZZG", name: "Zz-22 Uzilish filiali", tin: "310229990", wh: "Zz-22 ombor", kassa: "Zz-22 kassa" };
const B = { code: "ZZH", name: "Zz-22 Xaridor filiali", tin: "310229991", wh: "Zz-22 xaridor ombori", kassa: "Zz-22 xaridor kassasi" };
const KEEPER = { login: "keeper.s22", first: "Botir", last: "Takrorov", roleCode: "WAREHOUSE_MANAGER", phone: "918770221" };
const PICKER = { login: "picker.s22", first: "Sardor", last: "Takrorov", roleCode: "PICKER", phone: "918770222" };
const MARKER = { login: "marker.s22", first: "Zarina", last: "Takrorova", roleCode: "MARKER", phone: "918770223" };
const OPERATOR = { login: "operator.s22", first: "Olim", last: "Takrorov", roleCode: "OPERATOR", phone: "918770224" };
const CASHIER = { login: "cashier.s22", first: "Kamola", last: "Takrorova", roleCode: "CASHIER", phone: "918770225" };
const DRIVER = { login: "driver.s22", first: "Sobir", last: "Takrorov", roleCode: "DRIVER", phone: "918770226" };
const PLATE = "01 Z 022 ZZ";

const PRODUCT = { name: "Zz-22 Kapsula 250 mg", barcode: ean13("478022000001") };
const customer = { tin: "310220001", name: "Zz-22 Dorixona" };
const supplier = { tin: "310220011", name: "Zz-22 Taʼminotchi" };
const BATCH = "Z22-1";
/** 1×1 PNG — yetkazish rasmi uchun. */
const PNG = Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==", "base64");

// ===== Kutilgan raqamlar (tiyin / dona) =====
const IN = 20;
const COST = 650_025n; // 6 500,25
const HC = 1;
const ZK_FIRST = 1; // uzilishdan oldin kiritilgan
const ZK = 3; // uzilish paytida oʻzgartirilgan
const QY = 2;
const SOLD = 7;
const FS = 2;
const MAIN_END = IN - HC - ZK - QY - SOLD - FS; // 5
const PRICE = 987_654n; // 9 876,54
const SALE = PRICE * BigInt(SOLD); // 69 135,78
const PAY = 2_000_000n; // 20 000,00 — oldindan toʻlov (avans)
const COLLECTED = 3_000_000n; // 30 000,00 — haydovchi yigʻgan naqd
const TRIP_ADVANCE = 1_000_000n; // 10 000,00
const EXPENSE = 200_050n; // 2 000,50
const SHORT = 199_950n; // 1 999,50 — haydovchi kamomadi
const HANDED = COLLECTED + TRIP_ADVANCE - EXPENSE - SHORT; // 36 000,00
const REPAID = 100_025n; // 1 000,25
const IO = 500_005n; // 5 000,05 — filial toʻlovi
const B_IN = 1_000_000n; // 10 000,00 — xaridor kassasiga kirim
const DEBT_END = SALE - PAY - COLLECTED; // 19 135,78
const SUPPLIER_END = COST * BigInt(IN - QY); // 117 004,50
const CASH_END = PAY - TRIP_ADVANCE + HANDED + REPAID + IO; // 52 000,30

const escape = (s: string) => s.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");

// ===== UI yordamchilari =====
async function choose(page: Page, label: string, option: RegExp) {
  await page.getByRole("main").getByRole("combobox", { name: label, exact: true }).click();
  await page.getByRole("option", { name: option }).first().click();
}
const waitFor = (page: Page, method: string, path: RegExp) =>
  page.waitForResponse((r) => r.request().method() === method && path.test(new URL(r.url()).pathname));

/** «Internet uzildi»: keyingi mos soʻrov serverda bajariladi (`route.fetch`), javobi brauzerga bermaydi; keyingilari odatdagidek. */
async function loseNextResponse(page: Page, method: string, path: RegExp) {
  const lost: Raw[] = [];
  let armed = true;
  const handler = async (route: Route) => {
    const req = route.request();
    if (!armed || req.method() !== method || !path.test(new URL(req.url()).pathname)) return route.fallback();
    armed = false;
    const r = await route.fetch();
    lost.push({ status: r.status(), body: await r.text() });
    await route.abort("internetdisconnected");
  };
  await page.route("**/api/**", handler);
  return async (what: string) => {
    await expect.poll(() => lost.length, `${what}: soʻrov serverga yetdi`).toBe(1);
    expect(lost[0]!.status, `${what}: serverda bajarildi — ${lost[0]!.body.slice(0, 300)}`).toBeLessThan(300);
    await expect(page.getByText(/Server bilan aloqa yoʻq/).first(), `${what}: xodimga «aloqa yoʻq» koʻrsatildi`).toBeVisible();
    await page.unroute("**/api/**", handler);
    return JSON.parse(lost[0]!.body) as { id: number };
  };
}

// ===== API yordamchilari =====
type Zone = { id: number; type: string };
type Place = { branch: number; wh: number; kassa: number; zone: (type: string) => number };
async function place(a: Api, p: typeof A): Promise<Place> {
  const branch = (await a.get<{ id: number; name: string }[]>("/api/branches")).find((b) => b.name === p.name)?.id;
  expect(branch, p.name).toBeTruthy();
  const wh = (await a.get<{ id: number; name: string; zones: Zone[] }[]>(`/api/warehouses?branchId=${branch}`)).find(
    (w) => w.name === p.wh,
  )!;
  const acc = await a.get<{ id: number; name: string }[]>(`/api/money-accounts?branchId=${branch}`);
  return {
    branch: branch!,
    wh: wh.id,
    kassa: acc.find((x) => x.name === p.kassa)!.id,
    zone: (type) => wh.zones.find((z) => z.type === type)!.id,
  };
}
type Ids = Place & { product: number; customer: number; supplier: number };
async function ids(a: Api): Promise<Ids> {
  const cp = async (role: string, tin: string) =>
    (await a.get<{ items: { id: number; tin: string }[] }>(`/api/counterparties?role=${role}&q=Zz-22&size=50`)).items.find(
      (x) => x.tin === tin,
    )!.id;
  const ps = (await a.get<{ items: { id: number; name: string }[] }>(`/api/products?q=${encodeURIComponent(PRODUCT.name)}`)).items;
  return {
    ...(await place(a, A)),
    product: ps.find((x) => x.name === PRODUCT.name)!.id,
    customer: await cp("CUSTOMER", customer.tin),
    supplier: await cp("SUPPLIER", supplier.tin),
  };
}

type Card = {
  total: number;
  lines: { zoneType: string; batchId: number; qty: number; reserved: number }[];
  moves: { docType: string; in: number; out: number }[];
};
const card = (a: Api, product: number, branch: number) => a.get<Card>(`/api/stock/product-card/${product}?branchId=${branch}`);
/** Zona boʻyicha qoldiq. */
async function inZone(a: Api, i: Ids, type: string): Promise<number> {
  return (await card(a, i.product, i.branch)).lines.filter((l) => l.zoneType === type).reduce((s, l) => s + l.qty, 0);
}
async function debtOf(a: Api, side: "customers" | "suppliers", i: Ids, id: number): Promise<bigint> {
  type Report = { rows: { counterpartyId: number; buckets: { debt: string; advance: string } }[] };
  const b = (await a.get<Report>(`/api/debts/${side}?branchId=${i.branch}`)).rows.find((r) => r.counterpartyId === id)?.buckets;
  return cents(b?.debt) - cents(b?.advance);
}
async function balance(a: Api, p: Place): Promise<bigint> {
  const acc = await a.get<{ id: number; balance: string }[]>(`/api/money-accounts?branchId=${p.branch}`);
  return cents(acc.find((x) => x.id === p.kassa)?.balance);
}
type Doc = { id: number; status: string; qty: number };
const docs = async (a: Api, path: string, i: Ids) => (await a.get<{ items: Doc[] }>(`${path}?branchId=${i.branch}&size=100`)).items;
type BranchBalance = { debtor: { id: number }; creditor: { id: number }; amount: string };
const owed = async (a: Api, debtor: number, creditor: number) =>
  (await a.get<BranchBalance[]>("/api/branch-sales/balances"))
    .filter((r) => r.debtor.id === debtor && r.creditor.id === creditor)
    .reduce((s, r) => s + cents(r.amount), 0n);
type Shortage = { balances: { balance: string }[]; entries: { kind: string; amount: string; cashOp: string | null }[] };
const shortages = (a: Api, i: Ids) => a.get<Shortage>(`/api/shortages?branchId=${i.branch}`);

function refused(r: Raw, code: string, what: string) {
  expect([r.status, problem(r).code], `${what}: ${r.body.slice(0, 300)}`).toEqual([409, code]);
}
/** Javob yoʻqoldi: aynan oʻsha soʻrov yana yuboriladi (2xx), keyin oʻsha kalit bilan boshqa mazmun — 409. Qaytaradi: ikki javob. */
async function sendAgain<T>(a: Api, url: string, body: object, changed: object, what: string, key = "clientRequestId"): Promise<[T, T]> {
  const sent = { ...body, [key]: randomUUID() };
  const first = await a.post<T>(url, sent);
  const again = await a.post<T>(url, sent);
  refused(await a.raw(url, { ...sent, ...changed }), "request.changed", `${what}: kalit oʻsha, mazmun boshqa`);
  return [first, again];
}

type Order = { id: number; status: string; total: string; lines: { id: number }[] };
/** Buyurtma (naqd, yetkazish) → yigʻish → (markirovka) → tekshiruv: reysga tayyor. */
async function readyOrder(c: Api, i: Ids): Promise<number> {
  const op = await as(OPERATOR.login, PASSWORD);
  const d = await op.post<Order>("/api/orders", {
    warehouseId: i.wh,
    customerId: i.customer,
    deliveryType: "DELIVERY",
    paymentType: "CASH",
    lines: [{ productId: i.product, qty: SOLD }],
  });
  expect(cents(d.total), "buyurtma summasi").toBe(SALE);
  const url = `/api/orders/${d.id}`;
  const sent = await op.post<Order>(`${url}/submit`, {});
  if (sent.status === "PENDING_APPROVAL") await c.post(`${url}/approve`, {});
  await op.dispose();
  const k = await as(KEEPER.login, PASSWORD);
  await k.post(`${url}/time`, { pickMinutes: 15, markMinutes: 10 });
  const picker = (await k.get<{ id: number; name: string }[]>(`/api/orders/pickers?branchId=${i.branch}`)).find((p) =>
    p.name.includes(PICKER.first),
  );
  expect(picker, "yigʻuvchi roʻyxatda").toBeTruthy();
  await k.post(`${url}/assign-picker`, { pickerId: picker!.id, reason: "Ssenariy-22" });
  const pk = await as(PICKER.login, PASSWORD);
  const picking = await pk.post<Order>(`${url}/pick/start`);
  await pk.post(`${url}/pick/finish`, { lines: picking.lines.map((l) => ({ lineId: l.id })) });
  await pk.dispose();
  const after = await k.get<Order>(url);
  if (after.status === "MARKING") {
    const mk = await as(MARKER.login, PASSWORD);
    const work = await mk.post<{ unmarkedLines: { lineId: number }[] }>(`/api/marking/orders/${d.id}/start`);
    await mk.post(`/api/marking/orders/${d.id}/confirm`, { lineIds: work.unmarkedLines.map((l) => l.lineId) });
    await mk.post(`/api/marking/orders/${d.id}/finish`, { verified: false });
    await mk.dispose();
  }
  await k.post(`${url}/check`, { checkedLines: after.lines.map((l) => l.id), places: 1 });
  await k.dispose();
  return d.id;
}

// =====================================================================================================================

test("Tayyorlov (CEO, API): ikki filial, xodimlar, mashina, mahsulot, mijoz, YB, narx, kirim 20 dona; kalit oʻchiq", async () => {
  test.setTimeout(180_000);
  const c = await ceo();
  expect(await flag(c), "«Yangi imkoniyatlar» — oʻchiq (standart)").toBe(false);
  const made: { branch: number; kassa: number }[] = [];
  for (const p of [A, B]) {
    const address = "Sinov koʻchasi 22";
    const b = await c.post<{ id: number }>("/api/branches", {
      code: p.code,
      name: p.name,
      legalName: `${p.name} MChJ`,
      tin: p.tin,
      address,
    });
    await c.post("/api/warehouses", { branchId: b.id, name: p.wh, address });
    const k = await c.post<{ id: number }>("/api/money-accounts", { branchId: b.id, kind: "CASH", name: p.kassa });
    made.push({ branch: b.id, kassa: k.id });
  }
  const { branch, kassa } = made[0]!;
  const emp: Record<string, number> = {};
  for (const { first, last, ...e } of [KEEPER, PICKER, MARKER, OPERATOR, CASHIER, DRIVER]) {
    const r = await c.post<{ id: number }>("/api/employees", {
      ...e,
      branchId: branch,
      firstName: first,
      lastName: last,
      fullName: `${first} ${last}`,
      temporaryPassword: TEMP_PASSWORD,
      ...(e.roleCode === "CASHIER" ? { cashAccountIds: [kassa] } : {}),
    });
    emp[e.login] = r.id;
    const u = await as(e.login, TEMP_PASSWORD);
    await u.post("/api/auth/password", { currentPassword: TEMP_PASSWORD, newPassword: PASSWORD });
    await u.dispose();
  }
  await c.post(`/api/money-accounts/${kassa}/cashier`, { cashierId: emp[CASHIER.login] }, "put");
  await c.post("/api/vehicles", { branchId: branch, plateNumber: PLATE, model: "Labo", hasRefrigerator: false });
  const zone = await c.post<{ id: number }>("/api/sales-zones", { branchId: branch, name: "Zz-22 zona" });
  await c.post(`/api/sales-zones/${zone.id}/owner`, { employeeId: emp[OPERATOR.login] });

  const tpl = (await c.get<{ items: { id: number }[] }>(`/api/products?q=${encodeURIComponent("Paracetamol E2E")}`)).items[0];
  expect(tpl, "first-run mahsuloti").toBeTruthy();
  const t = await c.get<{ manufacturer?: { id: number } | null; unit: { id: number } }>(`/api/products/${tpl!.id}`);
  await c.post("/api/products", {
    name: PRODUCT.name,
    manufacturerId: t.manufacturer?.id ?? null,
    unitId: t.unit.id,
    barcodes: [PRODUCT.barcode],
    controlled: false,
    marked: false,
    prescription: false,
    vatRate: "12",
  });
  await c.post("/api/counterparties", { ...customer, customer: true, supplier: false, kind: "PHARMACY" });
  await c.post("/api/counterparties", { ...supplier, customer: false, supplier: true });
  const i = await ids(c);
  await c.post(
    `/api/counterparties/${i.customer}/terms/${i.branch}`,
    { creditLimit: "10000000.00", paymentDays: 10, salesZoneId: zone.id },
    "put",
  );
  const base = (await c.get<{ id: number; base: boolean }[]>("/api/price-types")).find((x) => x.base)!.id;
  const no = await c.post<{ id: number }>("/api/price-changes", {
    branchId: i.branch,
    effectiveFrom: today(),
    note: "Ssenariy-22",
    lines: [{ productId: i.product, priceTypeId: base, newPrice: plain(PRICE) }],
  });
  await c.post(`/api/price-changes/${no.id}/submit`, {});
  const kr = await c.post<{ id: number; lines: { id: number }[] }>("/api/receipts", {
    warehouseId: i.wh,
    supplierId: i.supplier,
    receiptDate: today(),
    invoiceNumber: "Z22-F-1",
    paymentType: "TRANSFER",
    prepaid: false,
    lines: [
      {
        productId: i.product,
        batchNumber: BATCH,
        expiryDate: "2030-06-30",
        zoneId: i.zone("MAIN"),
        qty: IN,
        bonusQty: 0,
        price: plain(COST),
      },
    ],
  });
  await c.post(`/api/receipts/${kr.id}/accept`, { lines: kr.lines.map((l) => ({ lineId: l.id, receivedQty: IN, damagedQty: 0 })) });
  await c.post(`/api/receipts/${kr.id}/post`, { resolution: null });
  expect(await inZone(c, i, "MAIN"), "kirim oʻtdi").toBe(IN);
  await c.dispose();
});

test("Hisobdan chiqarish (UI): javob yoʻqoldi → qayta bosish — BITTA HC, tovar bir marta chiqadi", async ({ page }) => {
  const c = await ceo();
  const i = await ids(c);
  const before = await inZone(c, i, "MAIN");
  await loginAs(page, CEO_LOGIN, CEO_PASSWORD);
  await page.goto("/write-offs/new");
  await choose(page, "Ombor", new RegExp(escape(A.wh)));
  await choose(page, "Zona", /Asosiy saqlash/);
  await choose(page, "Sabab", /Shikastlangan/);
  const qty = page.getByLabel(new RegExp(`${BATCH} — hisobdan chiqarish soni`));
  await qty.fill(String(HC));
  const path = /^\/api\/write-offs$/;
  const cut = await loseNextResponse(page, "POST", path);
  const send = page.getByRole("main").getByRole("button", { name: "Hisobdan chiqarish", exact: true });
  await send.click();
  const doc = await cut("HC");
  await expect(qty, "kiritilgan miqdor formada qoldi").toHaveValue(String(HC));

  const again = waitFor(page, "POST", path);
  await send.click();
  const r = await again;
  expect(r.status(), `qayta yuborish oʻtdi: ${(await r.text()).slice(0, 300)}`).toBeLessThan(300);
  await expect(page, "oʻsha hujjat ochildi").toHaveURL(new RegExp(`/write-offs/${doc.id}$`));
  expect(
    (await docs(c, "/api/write-offs", i)).map((d) => [d.id, d.status, d.qty]),
    "bitta HC",
  ).toEqual([[doc.id, "POSTED", HC]]);
  expect(await inZone(c, i, "MAIN"), "tovar bir marta chiqdi").toBe(before - HC);
  await c.dispose();
});

test("Zona koʻchirish (UI, avtosaqlash): javob yoʻqoldi va miqdor oʻzgardi → BITTA qoralama, oxirgi miqdor; «Koʻchirish» ham bir marta", async ({
  page,
}) => {
  const c = await ceo();
  const i = await ids(c);
  const before = await inZone(c, i, "MAIN");
  await loginAs(page, CEO_LOGIN, CEO_PASSWORD);
  await page.goto("/zone-transfers/new");
  await choose(page, "Ombor", new RegExp(escape(A.wh)));
  await choose(page, "Qayerdan", /Asosiy saqlash/);
  await choose(page, "Qayerga", /Karantin/);

  // Birinchi saqlash serverda bajariladi, keyingilari tarmoq tiklanguncha serverga yetmaydi (forma oʻzi qayta urinadi)
  let offline = true;
  const reached: Raw[] = [];
  const tried: string[] = [];
  await page.route("**/api/zone-transfers/**", async (route) => {
    const req = route.request();
    if (req.method() === "GET" || !offline) return route.fallback();
    tried.push(req.postData() ?? "");
    if (tried.length === 1) {
      const r = await route.fetch();
      reached.push({ status: r.status(), body: await r.text() });
    }
    await route.abort("internetdisconnected");
  });
  const qty = page.getByLabel(new RegExp(`${BATCH} — koʻchirish soni`));
  await qty.fill(String(ZK_FIRST));
  await expect.poll(() => reached.length, "birinchi saqlash serverga yetdi").toBe(1);
  expect(reached[0]!.status, reached[0]!.body.slice(0, 300)).toBe(201);
  const draft = JSON.parse(reached[0]!.body) as { id: number };
  await qty.fill(String(ZK));
  await expect.poll(() => tried.at(-1), "forma yangi miqdor bilan qayta urindi").toContain(`"qty":${ZK}`);
  offline = false;
  await expect(page, "oʻsha qoralama ochildi").toHaveURL(new RegExp(`/zone-transfers/${draft.id}$`));
  await expect(page.getByRole("main").getByText(/^Saqlandi · /)).toBeVisible();
  expect(
    (await docs(c, "/api/zone-transfers", i)).map((d) => [d.id, d.status, d.qty]),
    "bitta qoralama, oxirgi miqdor",
  ).toEqual([[draft.id, "DRAFT", ZK]]);
  expect(await inZone(c, i, "MAIN"), "qoralama tovarni koʻchirmaydi").toBe(before);

  const path = new RegExp(`^/api/zone-transfers/${draft.id}/submit$`);
  const cut = await loseNextResponse(page, "POST", path);
  const move = async () => {
    await page.getByRole("main").getByRole("button", { name: "Koʻchirish", exact: true }).first().click();
    await page.getByRole("dialog", { name: "Koʻchirasizmi?" }).getByRole("button", { name: "Koʻchirish", exact: true }).click();
  };
  await move();
  await cut("ZK «Koʻchirish»");
  const again = waitFor(page, "POST", path);
  await move();
  const r = await again;
  expect(r.status(), `qayta «Koʻchirish» — tushunarli javob: ${(await r.text()).slice(0, 300)}`).toBeLessThan(500);
  await page.reload();
  await expect(page.getByRole("main").getByRole("button", { name: "Koʻchirish", exact: true })).toHaveCount(0);
  expect(
    (await docs(c, "/api/zone-transfers", i)).map((d) => [d.id, d.status, d.qty]),
    "bitta ZK oʻtkazildi",
  ).toEqual([[draft.id, "POSTED", ZK]]);
  expect([await inZone(c, i, "MAIN"), await inZone(c, i, "QUARANTINE")], "tovar bir marta koʻchdi").toEqual([before - ZK, ZK]);
  await c.dispose();
});

test("Taʼminotchiga qaytarish (UI): javob yoʻqoldi → qayta bosish — BITTA QY, YB qarzi bir marta kamayadi", async ({ page }) => {
  const c = await ceo();
  const i = await ids(c);
  const before = await inZone(c, i, "MAIN");
  await loginAs(page, CEO_LOGIN, CEO_PASSWORD);
  await page.goto("/supplier-returns/new");
  const main = page.getByRole("main");
  await main.getByRole("combobox", { name: "Yetkazib beruvchi", exact: true }).click();
  await page.getByPlaceholder("Qidirish").fill(supplier.name);
  await page.getByRole("option", { name: new RegExp(escape(supplier.name)) }).click();
  await choose(page, "Kirim", /KR-/);
  await choose(page, "Zona", /Asosiy saqlash/);
  await choose(page, "Sabab", /Ortiqcha/);
  const qty = page.getByLabel(new RegExp(`${BATCH} — qaytarish soni`));
  await qty.fill(String(QY));
  const path = /^\/api\/supplier-returns$/;
  const cut = await loseNextResponse(page, "POST", path);
  const send = main.getByRole("button", { name: "Qaytarish", exact: true });
  await send.click();
  const doc = await cut("QY");
  await expect(qty, "kiritilgan miqdor formada qoldi").toHaveValue(String(QY));

  const again = waitFor(page, "POST", path);
  await send.click();
  const r = await again;
  expect(r.status(), `qayta yuborish oʻtdi: ${(await r.text()).slice(0, 300)}`).toBeLessThan(300);
  await expect(page, "oʻsha hujjat ochildi").toHaveURL(new RegExp(`/supplier-returns/${doc.id}$`));
  expect(
    (await docs(c, "/api/supplier-returns", i)).map((d) => [d.id, d.status, d.qty]),
    "bitta QY",
  ).toEqual([[doc.id, "POSTED", QY]]);
  expect(await inZone(c, i, "MAIN"), "tovar bir marta chiqdi").toBe(before - QY);
  expect(await debtOf(c, "suppliers", i, i.supplier), "YB qarzi = kirim − bitta qaytarish").toBe(SUPPLIER_END);
  await c.dispose();
});

test("Reys (API): avans va haydovchi xarajati takror yuborildi — bittadan; pul qabuli takrori — 4xx, kassa bir marta", async () => {
  test.setTimeout(240_000);
  const c = await ceo();
  const i = await ids(c);
  const cs = await as(CASHIER.login, PASSWORD);
  // Oldindan toʻlov — avans (keyingi testda AH) va kassadagi pul
  const mt = await cs.post<{ id: number }>("/api/payments/customer", {
    branchId: i.branch,
    customerId: i.customer,
    accountId: i.kassa,
    amount: plain(PAY),
  });
  await cs.post(`/api/payments/customer/${mt.id}/post`, {});
  const order = await readyOrder(c, i);
  const opts = await c.get<{ vehicles: { id: number; plateNumber: string }[]; drivers: { id: number; fullName: string }[] }>(
    `/api/trips/options?branchId=${i.branch}`,
  );
  const vehicle = opts.vehicles.find((v) => v.plateNumber === PLATE);
  const driver = opts.drivers.find((d) => d.fullName.includes(DRIVER.first) && d.fullName.includes(DRIVER.last));
  expect(vehicle && driver, "haydovchi va mashina boʻsh").toBeTruthy();
  const trip = await c.post<{ id: number; stops: { id: number }[] }>("/api/trips", {
    vehicleId: vehicle!.id,
    driverId: driver!.id,
    tripDate: today(),
    orderIds: [order],
  });
  const url = `/api/trips/${trip.id}`;

  type TripMoney = { advances: { id: number; amount: string }[]; expenses: { id: number; amount: string; status: string }[] };
  const advance = { accountId: i.kassa, amount: plain(TRIP_ADVANCE), note: "Yoʻlga", clientRequestId: randomUUID() };
  await cs.post(`${url}/advances`, advance);
  const seen = await cs.post<TripMoney>(`${url}/advances`, advance);
  expect(
    seen.advances.map((x) => cents(x.amount)),
    "takror — bitta avans",
  ).toEqual([TRIP_ADVANCE]);
  refused(await cs.raw(`${url}/advances`, { ...advance, amount: plain(TRIP_ADVANCE + 1n) }), "request.changed", "avans summasi boshqa");
  expect(await balance(c, i), "kassadan bir marta chiqdi").toBe(PAY - TRIP_ADVANCE);

  const dr = await as(DRIVER.login, PASSWORD);
  await dr.post(`${url}/load-all`);
  await dr.post(`${url}/start`);
  const [e1, e2] = await sendAgain<{ id: number }>(
    dr,
    `${url}/expenses`,
    { kind: "OTHER", amount: plain(EXPENSE), source: "ADVANCE", note: "Toʻxtash joyi" },
    { amount: plain(EXPENSE + 1n) },
    "xarajat",
    "clientUuid",
  );
  expect(e2.id, "takror — oʻsha xarajat").toBe(e1.id);
  const stop = trip.stops[0]!.id;
  const form = new FormData();
  form.append("file", new File([new Uint8Array(PNG)], "yetkazildi.png", { type: "image/png" }));
  const photo = await dr.multipart(`${url}/stops/${stop}/photos`, form);
  expect(photo.status, photo.body).toBeLessThan(300);
  await dr.post(`${url}/stops/${stop}/deliver`, { cash: plain(COLLECTED) });
  await dr.post(`${url}/finish`);
  await dr.dispose();

  const money = await cs.get<TripMoney>(`${url}/money`);
  expect(
    money.expenses.map((x) => [x.id, cents(x.amount)]),
    "bitta xarajat",
  ).toEqual([[e1.id, EXPENSE]]);
  const accept = {
    accountId: i.kassa,
    received: plain(HANDED),
    note: "Haydovchi kam topshirdi",
    shortage: plain(SHORT),
    expenses: [{ expenseId: e1.id, approve: true }],
  };
  await cs.post(`${url}/cash/accept`, accept);
  const twice = await cs.raw(`${url}/cash/accept`, accept);
  expect(twice.status, `qabul takrori rad: ${twice.body.slice(0, 300)}`).toBeGreaterThanOrEqual(400);
  expect(twice.status, `qabul takrori 500 emas: ${twice.body.slice(0, 300)}`).toBeLessThan(500);
  // Avans javobi juda kech takrorlandi — hisob-kitobdan keyin ham ikkinchi avans yoʻq
  const late = await cs.post<TripMoney>(`${url}/advances`, advance);
  expect(late.advances, "hisob-kitobdan keyin ham bitta avans").toHaveLength(1);
  expect(await balance(c, i), "kassa = toʻlov − avans + topshirilgan").toBe(PAY - TRIP_ADVANCE + HANDED);
  const sh = await shortages(c, i);
  expect(
    sh.entries.map((e) => [e.kind, cents(e.amount)]),
    "bitta kamomad",
  ).toEqual([["SHORTAGE", SHORT]]);
  await cs.dispose();
  await c.dispose();
});

test("Avans hisobi (API): takror — BITTA AH 20 000,00; summa boshqa yoki begona xodim — 409", async () => {
  const c = await ceo();
  const i = await ids(c);
  const cs = await as(CASHIER.login, PASSWORD);
  const before = await debtOf(c, "customers", i, i.customer);
  const url = "/api/advance-offsets/customer";
  const body = { branchId: i.branch, counterpartyId: i.customer, amount: plain(PAY), note: "Ssenariy-22", clientRequestId: randomUUID() };
  const first = await cs.post<{ id: number; amount: string }>(url, body);
  const again = await cs.post<{ id: number }>(url, body);
  expect([again.id, cents(first.amount)], "takror — oʻsha AH").toEqual([first.id, PAY]);
  refused(await cs.raw(url, { ...body, amount: plain(PAY - 1n) }), "request.changed", "AH summasi boshqa");
  refused(await c.raw(url, body), "request.keyReused", "begona xodim oʻsha kalit bilan");
  const list = await c.get<{ id: number; counterpartyId: number; amount: string }[]>(`${url}?branchId=${i.branch}`);
  expect(
    list.filter((o) => o.counterpartyId === i.customer).map((o) => [o.id, cents(o.amount)]),
    "bitta AH",
  ).toEqual([[first.id, PAY]]);
  expect(await debtOf(c, "customers", i, i.customer), "AH sof qarzni oʻzgartirmaydi").toBe(before);
  await cs.dispose();
  await c.dispose();
});

test("Kamomad qaytarish (API): takror — BITTA KO 1 000,25, kamomad va kassa bir marta; summa boshqa — 409", async () => {
  const c = await ceo();
  const i = await ids(c);
  const cs = await as(CASHIER.login, PASSWORD);
  const before = await balance(c, i);
  const drivers = (await c.get<{ balances: { employeeId: number; employee: string }[] }>(`/api/shortages?branchId=${i.branch}`)).balances;
  const driver = drivers.find((d) => d.employee.includes(DRIVER.last));
  expect(driver, "haydovchi kamomadi bor").toBeTruthy();
  const [first, again] = await sendAgain<{ cashOp: string }>(
    cs,
    "/api/shortages/repay",
    { branchId: i.branch, employeeId: driver!.employeeId, accountId: i.kassa, amount: plain(REPAID) },
    { amount: plain(REPAID - 1n) },
    "kamomad qaytarish",
  );
  expect(again.cashOp, "takror — oʻsha KO").toBe(first.cashOp);
  const sh = await shortages(c, i);
  expect(
    sh.entries.filter((e) => e.kind === "REPAID").map((e) => [e.cashOp, cents(e.amount)]),
    "bitta qaytarish yozuvi",
  ).toEqual([[first.cashOp, REPAID]]);
  expect(
    sh.balances.map((b) => cents(b.balance)),
    "kamomad qoldigʻi",
  ).toEqual([SHORT - REPAID]);
  expect(await balance(c, i), "kassaga bir marta tushdi").toBe(before + REPAID);
  await cs.dispose();
  await c.dispose();
});

test("Filial toʻlovi (API): filiallararo savdodan keyin takror — BITTA IO 5 000,05; summa boshqa — 409", async () => {
  const c = await ceo();
  const i = await ids(c);
  const b = await place(c, B);
  const batch = (await card(c, i.product, i.branch)).lines.find((l) => l.zoneType === "MAIN" && l.qty > 0)!.batchId;
  const fs = await c.post<{ id: number }>("/api/branch-sales", {
    fromZoneId: i.zone("MAIN"),
    toWarehouseId: b.wh,
    lines: [{ batchId: batch, qty: FS }],
  });
  await c.post(`/api/branch-sales/${fs.id}/send`, {});
  await c.post(`/api/branch-sales/${fs.id}/receive`, { toZoneId: b.zone("RECEIVING") });
  const debt = await owed(c, b.branch, i.branch);
  expect(debt, "xaridor filial qarzi toʻlovdan katta").toBeGreaterThan(IO);

  type Item = { id: number; direction: string; system: boolean; active: boolean };
  const income = (await c.get<Item[]>("/api/expense-items")).filter((x) => x.active && x.direction === "INCOME");
  const item = income.find((x) => !x.system) ?? income[0];
  expect(item, "kirim moddasi").toBeTruthy();
  await c.post("/api/cash-ops", { branchId: b.branch, accountId: b.kassa, direction: "IN", itemId: item!.id, amount: plain(B_IN) });
  const [cashA, cashB] = [await balance(c, i), await balance(c, b)];

  const [first, again] = await sendAgain<{ id: number }>(
    c,
    "/api/branch-payments",
    { payerBranchId: b.branch, payeeBranchId: i.branch, fromAccountId: b.kassa, toAccountId: i.kassa, amount: plain(IO) },
    { amount: plain(IO + 1n) },
    "filial toʻlovi",
  );
  expect(again.id, "takror — oʻsha IO").toBe(first.id);
  expect(
    (await c.get<{ id: number; amount: string }[]>(`/api/branch-payments?branchId=${b.branch}`)).map((x) => [x.id, cents(x.amount)]),
    "bitta filial toʻlovi",
  ).toEqual([[first.id, IO]]);
  expect(await owed(c, b.branch, i.branch), "filial qarzi bir marta kamaydi").toBe(debt - IO);
  expect([await balance(c, i), await balance(c, b)], "pul bir marta oʻtdi").toEqual([cashA + IO, cashB - IO]);
  await c.dispose();
});

test("SOLISHTIRISH (tiyinigacha): qoldiq = jurnal = /api/stock; mijoz va YB qarzi; kassa = koʻchirma — har amal bir marta", async () => {
  const c = await ceo();
  const i = await ids(c);
  const b = await place(c, B);

  // 1) Qoldiq = jurnal = /api/stock, osilib qolgan zahira yoʻq (ikkala filial)
  for (const [branch, total] of [
    [i.branch, MAIN_END + ZK],
    [b.branch, FS],
  ] as const) {
    const k = await card(c, i.product, branch);
    const rows = (await c.get<{ items: { qty: number; reserved: number }[] }>(`/api/stock?branchId=${branch}&size=200`)).items;
    expect(
      [
        k.total,
        k.moves.reduce((s, m) => s + m.in - m.out, 0),
        rows.reduce((s, r) => s + r.qty, 0),
        rows.reduce((s, r) => s + r.reserved, 0),
      ],
      "[qoldiq, jurnal, /api/stock, zahira]",
    ).toEqual([total, total, total, 0]);
  }
  expect([await inZone(c, i, "MAIN"), await inZone(c, i, "QUARANTINE")], "zonalar boʻyicha").toEqual([MAIN_END, ZK]);

  // 2) Mijoz: akt = hisobot = sotuv − toʻlovlar; YB = kirim − qaytarish
  type Act = { closing: string; lines: { debit: string; credit: string }[] };
  const act = await c.get<Act>(`/api/debts/customers/${i.customer}/act?branchId=${i.branch}&from=${RUN_DAY}&to=${today()}`);
  expect(cents(act.closing), "akt = sotuv − toʻlov − haydovchi puli").toBe(DEBT_END);
  expect(
    act.lines.reduce((s, l) => s + cents(l.debit) - cents(l.credit), 0n),
    "akt qatorlari = yakuni",
  ).toBe(DEBT_END);
  expect(await debtOf(c, "customers", i, i.customer), "qarz hisoboti = akt").toBe(DEBT_END);
  expect(await debtOf(c, "suppliers", i, i.supplier), "YB qarzi = kirim − bitta qaytarish").toBe(SUPPLIER_END);

  // 3) Kassa = koʻchirma = harakatlar (ikkala filial)
  for (const [p, total] of [
    [i, CASH_END],
    [b, B_IN - IO],
  ] as const) {
    type Statement = { opening: string; income: string; expense: string; closing: string; moves: { amount: string }[] };
    const s = await c.get<Statement>(`/api/money-accounts/${p.kassa}/statement?from=${RUN_DAY}&to=${today()}`);
    expect(
      [
        cents(s.opening) + cents(s.income) - cents(s.expense),
        cents(s.closing),
        s.moves.reduce((x, m) => x + cents(m.amount), 0n),
        await balance(c, p),
      ],
      "[tushum − chiqim, yakun, harakatlar, kassa qoldigʻi]",
    ).toEqual([total, total, total, total]);
  }
  await c.dispose();
});
