import { expect, test } from "@playwright/test";
import { as, ceo, cents, ean13, flag, plain, problem, today, type Api, type Raw } from "./kochirish";
import { loginAs } from "./login";
import { RUN_DAY } from "./run-day";

/**
 * Sinovchi xodim — 19-ssenariy: «Ikki xodim bir vaqtda» — 3-yanvardan keyingi birinchi ish kunlarida bir filialda bir nechta
 * xodim bir vaqtda ishlaydi. Har qadamda ikki soʻrov PARALLEL yuboriladi (ikki xodim yoki bitta xodimning ikki oynasi):
 *
 *  1. Kirimni ikki Direktor oynasidan bir vaqtda «Oʻtkazish» — qoldiq va YB qarzi bir marta.
 *  2. Ikki operator (har biri oʻz zonasidagi mijozga) oxirgi qoldiqni talashadi: qoldiq 10, ikkalasi 7 tadan — faqat bittasi
 *     navbatga oʻtadi, ikkinchisi qoralamada tushunarli xato bilan qoladi (UI: «qoldiq yetmaydi», «Navbatga oʻtkazish» yoʻq).
 *  3. Boʻsh qolgan 3 dona: operator buyurtmasi (3) va Direktor hisobdan chiqarishi (3) bir vaqtda — faqat bittasi; zahira
 *     qoldiqdan oshmaydi, qoldiq manfiy boʻlmaydi.
 *  4. «Oʻzi olib ketadi» — topshirish ikki oynadan bir vaqtda: bitta sotuv.
 *  5. Qaytarish: Operator (tasdiq kutadi) va Direktor (darhol qabul) bir sotuvdan 5 tadan (7 sotilgan) bir vaqtda — bittasi;
 *     qabul qilish Ombor mudiri va Direktordan bir vaqtda — bitta.
 *  6. Bir mijozga ikki xodim (Kassir va Direktor) bir vaqtda qolgan qarzning TOʻLIQ summasini qabul qiladi — qarz yopiladi,
 *     ortigʻi avans; sotuvga taqsimlangan jami = qarz (ikki marta yopilmaydi).
 *  7. Kassadan ikki xodim bir vaqtda chiqim — ikkalasi birga kassadagidan koʻp: bittasi, kassa manfiy boʻlmaydi.
 *  8. SOLISHTIRISH (tiyinigacha): qoldiq = jurnal = /api/stock, zahira 0; mijoz qarzi = hujjatlar − toʻlovlar = akt = hisobot;
 *     YB qarzi = kirim; kassa = tushum − chiqim = koʻchirma; savdo hisoboti.
 *
 * Parallel poygada kim yutishi oldindan maʼlum emas — test ikkala natijani ham qabul qiladi, lekin «ikkalasi ham oʻtdi» yoki
 * 500 ni qabul qilmaydi; kutilgan raqamlar yutgan tomonga qarab hisoblanadi. «Yangi imkoniyatlar» kaliti OʻCHIQ (standart).
 * Faqat `first-run` kerak (CEO, «Paracetamol E2E») — CI da «boshqa» guruhida (playwright.config.ts). Nomlar «Zz-19 …», filiali alohida.
 */
test.describe.configure({ mode: "serial" });

const PASSWORD = "Rol-parol-2026";
const TEMP_PASSWORD = "Vaqtincha-parol-2026";
const BRANCH = { code: "ZZP", name: "Zz-19 Parallel filiali", tin: "310199990" };
const WH = "Zz-19 ombor";
const KASSA = "Zz-19 kassa";
const KEEPER = { login: "keeper.s19", first: "Botir", last: "Parallelov", roleCode: "WAREHOUSE_MANAGER", phone: "918770191" };
const PICKER = { login: "picker.s19", first: "Sardor", last: "Parallelov", roleCode: "PICKER", phone: "918770192" };
const MARKER = { login: "marker.s19", first: "Zarina", last: "Parallelova", roleCode: "MARKER", phone: "918770196" };
const OP_A = { login: "operator.s19a", first: "Anvar", last: "Parallelov", roleCode: "OPERATOR", phone: "918770193" };
const OP_B = { login: "operator.s19b", first: "Bekzod", last: "Parallelov", roleCode: "OPERATOR", phone: "918770194" };
const CASHIER = { login: "cashier.s19", first: "Kamola", last: "Parallelova", roleCode: "CASHIER", phone: "918770195" };

const PRODUCT = { name: "Zz-19 Tabletka 500 mg", barcode: ean13("478019000001") };
const customers = [
  { tin: "310190001", name: "Zz-19 Dorixona A" }, // A operatorining zonasi
  { tin: "310190002", name: "Zz-19 Dorixona B" }, // B operatorining zonasi
];
const supplier = { tin: "310190011", name: "Zz-19 Taʼminotchi" };
const BATCH = "Z19-1";

// ===== Kutilgan raqamlar (tiyin / dona) =====
const IN = 10;
const COST = 800_015n; // 8 000,15
const RECEIPT = COST * BigInt(IN); // 80 001,50
const PRICE = 1_234_567n; // 12 345,67
const Q_RACE = 7; // ikki operator 7 tadan — 7 + 7 > 10
const Q_LAST = IN - Q_RACE; // 3 — boʻsh qolgani: buyurtma yoki hisobdan chiqarish
const RET = 5; // qaytarish (7 sotilgandan) — ikkita 5 > 7
const SALE_A = PRICE * BigInt(Q_RACE); // 86 419,69
const SALE_LAST = PRICE * BigInt(Q_LAST); // 37 037,01
const RET_SUM = PRICE * BigInt(RET); // 61 728,35
const DEBT_A = SALE_A - RET_SUM; // 24 691,34 — yutgan mijozning toʻlovdan oldingi qarzi
const CASH_IN = DEBT_A * 2n; // ikki toʻlov — 49 382,68
const KO = 3_000_000n; // 30 000,00 — ikkitasi 60 000,00 > kassa
const CASH_END = CASH_IN - KO; // 19 382,68

// ===== API yordamchilari =====
type Ids = { branch: number; wh: number; zone: number; kassa: number; product: number; customers: number[]; supplier: number };
type Warehouse = { id: number; name: string; zones: { id: number; type: string }[] };
async function ids(a: Api): Promise<Ids> {
  const branch = (await a.get<{ id: number; name: string }[]>("/api/branches")).find((b) => b.name === BRANCH.name)?.id;
  expect(branch, "ssenariy-19 filiali").toBeTruthy();
  const wh = (await a.get<Warehouse[]>(`/api/warehouses?branchId=${branch}`)).find((w) => w.name === WH)!;
  const acc = await a.get<{ id: number; name: string }[]>(`/api/money-accounts?branchId=${branch}`);
  const cps = async (role: string) =>
    (await a.get<{ items: { id: number; tin: string }[] }>(`/api/counterparties?role=${role}&q=Zz-19&size=50`)).items;
  const cs = await cps("CUSTOMER");
  const p = (await a.get<{ items: { id: number; name: string }[] }>(`/api/products?q=${encodeURIComponent(PRODUCT.name)}`)).items;
  return {
    branch: branch!,
    wh: wh.id,
    zone: wh.zones.find((z) => z.type === "MAIN")!.id,
    kassa: acc.find((x) => x.name === KASSA)!.id,
    product: p.find((x) => x.name === PRODUCT.name)!.id,
    customers: customers.map((c) => cs.find((x) => x.tin === c.tin)!.id),
    supplier: (await cps("SUPPLIER")).find((x) => x.tin === supplier.tin)!.id,
  };
}

type StockRow = { batchId: number; zoneId: number; zoneType: string; batchNumber: string; qty: number; reserved: number };
async function stock(a: Api, i: Ids): Promise<StockRow[]> {
  return (await a.get<{ items: StockRow[] }>(`/api/stock?branchId=${i.branch}&size=200`)).items.filter(
    (r) => r.qty !== 0 || r.reserved !== 0,
  );
}
type Card = { total: number; moves: { docType: string; in: number; out: number }[] };
const card = (a: Api, i: Ids) => a.get<Card>(`/api/stock/product-card/${i.product}?branchId=${i.branch}`);

type Buckets = { debt: string; advance: string };
type DebtReport = { rows: { counterpartyId: number; buckets: Buckets }[] };
/** Hisobotdagi sof qarz (qatori yoʻq — 0); avans — manfiy. */
async function debtOf(a: Api, side: "customers" | "suppliers", i: Ids, id: number) {
  const b = (await a.get<DebtReport>(`/api/debts/${side}?branchId=${i.branch}`)).rows.find((r) => r.counterpartyId === id)?.buckets;
  return cents(b?.debt) - cents(b?.advance);
}
const balance = async (a: Api, i: Ids) =>
  cents(
    (await a.get<{ id: number; balance: string }[]>(`/api/money-accounts?branchId=${i.branch}`)).find((x) => x.id === i.kassa)?.balance,
  );

type Order = {
  id: number;
  number: string;
  status: string;
  total: string;
  lines: { id: number }[];
  documents?: { saleNumber: string | null };
};
const ordersOf = async (a: Api, i: Ids, customer: number) =>
  (await a.get<{ items: { id: number; number: string; status: string }[] }>(`/api/orders?branchId=${i.branch}&customerId=${customer}`))
    .items;
type Qm = { id: number; status: string; customerId: number; total: string };
const returnsOf = async (a: Api, i: Ids, customer: number) =>
  (await a.get<{ items: Qm[] }>(`/api/customer-returns?branchId=${i.branch}&size=100`)).items.filter((q) => q.customerId === customer);
type Payment = { id: number; number: string; amount: string; status: string };
const paymentsOf = (a: Api, i: Ids, customer: number) =>
  a.get<Payment[]>(`/api/payments/customer?branchId=${i.branch}&customerId=${customer}`);

const ok = (r: Raw) => r.status === 200 || r.status === 201;
/** Parallel juftlik: aniq bittasi oʻtdi, ikkinchisi tushunarli 4xx (500 emas). */
function exactlyOne(pair: Raw[], what: string): { win: number; lose: Raw } {
  const info = pair.map((r) => `${r.status} ${r.body.slice(0, 300)}`).join(" | ");
  expect(pair.filter(ok).length, `${what}: aniq bittasi oʻtishi kerak — ${info}`).toBe(1);
  const lose = pair.find((r) => !ok(r))!;
  expect(lose.status, `${what}: ikkinchisi 4xx — ${info}`).toBeGreaterThanOrEqual(400);
  expect(lose.status, `${what}: ikkinchisi 500 emas — ${info}`).toBeLessThan(500);
  return { win: pair.findIndex(ok), lose };
}
/** Bir xil amal ikki marta (takror bosish): kamida bittasi oʻtdi, hech biri 500 emas. */
function atLeastOne(pair: Raw[], what: string) {
  const info = pair.map((r) => `${r.status} ${r.body.slice(0, 300)}`).join(" | ");
  expect(pair.filter(ok).length, `${what}: kamida bittasi — ${info}`).toBeGreaterThanOrEqual(1);
  expect(Math.max(...pair.map((r) => r.status)), `${what}: 500 emas — ${info}`).toBeLessThan(500);
}

/** Har zona/partiya satrida zahira ≤ qoldiq va qoldiq ≥ 0. */
function noOverReserve(rows: StockRow[], what: string) {
  for (const r of rows) {
    expect(r.qty, `${what}: ${r.batchNumber} ${r.zoneType} qoldiq manfiy emas`).toBeGreaterThanOrEqual(0);
    expect(r.reserved, `${what}: ${r.batchNumber} ${r.zoneType} zahira (${r.reserved}) ≤ qoldiq (${r.qty})`).toBeLessThanOrEqual(r.qty);
  }
}

const orderDraft = (op: Api, i: Ids, customer: number, qty: number) =>
  op.post<Order>("/api/orders", {
    warehouseId: i.wh,
    customerId: customer,
    deliveryType: "PICKUP",
    paymentType: "TRANSFER",
    lines: [{ productId: i.product, qty }],
  });

/** Navbatdagi «Oʻzi olib ketadi» buyurtma: vaqt → yigʻish → (markirovka) → tekshiruv → yuk xati; topshirish — ikki Direktor oynasidan bir vaqtda. */
async function pickupDeliver(orderId: number) {
  const c = await ceo();
  const i = await ids(c);
  const url = `/api/orders/${orderId}`;
  const k = await as(KEEPER.login, PASSWORD);
  await k.post(`${url}/time`, { pickMinutes: 15, markMinutes: 10 });
  const picker = (await k.get<{ id: number; name: string }[]>(`/api/orders/pickers?branchId=${i.branch}`)).find((p) =>
    p.name.includes(PICKER.first),
  );
  expect(picker, "yigʻuvchi roʻyxatda").toBeTruthy();
  await k.post(`${url}/assign-picker`, { pickerId: picker!.id, reason: "Ssenariy-19" });
  const pk = await as(PICKER.login, PASSWORD);
  const picking = await pk.post<Order>(`${url}/pick/start`);
  await pk.post(`${url}/pick/finish`, { lines: picking.lines.map((l) => ({ lineId: l.id })) });
  await pk.dispose();
  const after = await k.get<Order>(url);
  if (after.status === "MARKING") {
    const mk = await as(MARKER.login, PASSWORD);
    const work = await mk.post<{ unmarkedLines: { lineId: number }[] }>(`/api/marking/orders/${orderId}/start`);
    await mk.post(`/api/marking/orders/${orderId}/confirm`, { lineIds: work.unmarkedLines.map((l) => l.lineId) });
    await mk.post(`/api/marking/orders/${orderId}/finish`, { verified: false });
    await mk.dispose();
  }
  await k.post(`${url}/check`, { checkedLines: after.lines.map((l) => l.id), places: 1 });
  await k.dispose();
  await c.post("/api/trips/pickup", { orderId });
  const c2 = await ceo();
  const pair = await Promise.all([c.raw(`/api/trips/pickup/${orderId}/handover`), c2.raw(`/api/trips/pickup/${orderId}/handover`)]);
  atLeastOne(pair, "ikki oynadan «Topshirish»");
  await c2.dispose();
  const done = await c.get<Order>(url);
  expect(done.status, "«Yetkazildi»").toBe("DELIVERED");
  expect(done.documents?.saleNumber, "sotuv hujjati").toMatch(/^SV-/);
  await c.dispose();
  return done.documents!.saleNumber!;
}

const st: { winner?: number; loser?: number; loserIdx?: number; loserOrder?: number; lastOrderWon?: boolean; saleA?: string } = {};

// =====================================================================================================================

test("Tayyorlov (CEO, API): filial, ombor, kassa, xodimlar (2 operator — 2 zona), mahsulot, 2 mijoz, YB, narx; kalit oʻchiq", async () => {
  test.setTimeout(180_000);
  const c = await ceo();
  expect(await flag(c), "«Yangi imkoniyatlar» — oʻchiq (standart)").toBe(false);
  const branch = (
    await c.post<{ id: number }>("/api/branches", {
      code: BRANCH.code,
      name: BRANCH.name,
      legalName: "Zz-19 Parallel MChJ",
      tin: BRANCH.tin,
      address: "Sinov koʻchasi 19",
    })
  ).id;
  await c.post("/api/warehouses", { branchId: branch, name: WH, address: "Sinov koʻchasi 19" });
  const kassa = await c.post<{ id: number }>("/api/money-accounts", { branchId: branch, kind: "CASH", name: KASSA });
  const emp: Record<string, number> = {};
  for (const { first, last, ...e } of [KEEPER, PICKER, MARKER, OP_A, OP_B, CASHIER]) {
    const r = await c.post<{ id: number }>("/api/employees", {
      ...e,
      branchId: branch,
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
  await c.post(`/api/money-accounts/${kassa.id}/cashier`, { cashierId: emp[CASHIER.login] }, "put");
  const zones: number[] = [];
  for (const [n, op] of [
    ["A", OP_A],
    ["B", OP_B],
  ] as const) {
    const z = await c.post<{ id: number }>("/api/sales-zones", { branchId: branch, name: `Zz-19 zona ${n}` });
    await c.post(`/api/sales-zones/${z.id}/owner`, { employeeId: emp[op.login] });
    zones.push(z.id);
  }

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
  for (const cu of customers) await c.post("/api/counterparties", { ...cu, customer: true, supplier: false, kind: "PHARMACY" });
  await c.post("/api/counterparties", { ...supplier, customer: false, supplier: true });
  const i = await ids(c);
  for (const [n, id] of i.customers.entries())
    await c.post(
      `/api/counterparties/${id}/terms/${i.branch}`,
      { creditLimit: "10000000.00", paymentDays: 10, salesZoneId: zones[n] },
      "put",
    );
  const base = (await c.get<{ id: number; base: boolean }[]>("/api/price-types")).find((x) => x.base)!.id;
  const no = await c.post<{ id: number }>("/api/price-changes", {
    branchId: i.branch,
    effectiveFrom: today(),
    note: "Ssenariy-19",
    lines: [{ productId: i.product, priceTypeId: base, newPrice: plain(PRICE) }],
  });
  await c.post(`/api/price-changes/${no.id}/submit`, {});
  expect(await stock(c, i), "yangi filial — qoldiq yoʻq").toHaveLength(0);
  await c.dispose();
});

test("Kirim: ikki Direktor oynasidan bir vaqtda «Oʻtkazish» — qoldiq 10 va YB qarzi 80 001,50 bir marta", async () => {
  const c = await ceo();
  const c2 = await ceo();
  const i = await ids(c);
  const kr = await c.post<{ id: number; lines: { id: number }[] }>("/api/receipts", {
    warehouseId: i.wh,
    supplierId: i.supplier,
    receiptDate: today(),
    invoiceNumber: "Z19-F-1",
    paymentType: "TRANSFER",
    prepaid: false,
    lines: [
      { productId: i.product, batchNumber: BATCH, expiryDate: "2030-06-30", zoneId: i.zone, qty: IN, bonusQty: 0, price: plain(COST) },
    ],
  });
  await c.post(`/api/receipts/${kr.id}/accept`, { lines: kr.lines.map((l) => ({ lineId: l.id, receivedQty: IN, damagedQty: 0 })) });
  const pair = await Promise.all([
    c.raw(`/api/receipts/${kr.id}/post`, { resolution: null }),
    c2.raw(`/api/receipts/${kr.id}/post`, { resolution: null }),
  ]);
  atLeastOne(pair, "kirim ikki marta «Oʻtkazish»");
  const k = await card(c, i);
  expect(k.total, "qoldiq 10 (ikki baravar emas)").toBe(IN);
  expect(
    k.moves.reduce((s, m) => s + m.in - m.out, 0),
    "jurnal = qoldiq",
  ).toBe(IN);
  expect(await debtOf(c, "suppliers", i, i.supplier), "YB qarzi = kirim (bir marta)").toBe(RECEIPT);
  await c.dispose();
  await c2.dispose();
});

test("Ikki operator bir vaqtda: qoldiq 10, ikkalasi 7 tadan «Navbatga» — bittasi; ikkinchisi qoralamada, tushunarli xato; zahira 7", async () => {
  const c = await ceo();
  const i = await ids(c);
  const a = await as(OP_A.login, PASSWORD);
  const b = await as(OP_B.login, PASSWORD);
  const da = await orderDraft(a, i, i.customers[0], Q_RACE);
  const db = await orderDraft(b, i, i.customers[1], Q_RACE);
  expect([cents(da.total), cents(db.total)], "qoralama summalari").toEqual([SALE_A, SALE_A]);
  const pair = await Promise.all([a.raw(`/api/orders/${da.id}/submit`, {}), b.raw(`/api/orders/${db.id}/submit`, {})]);
  const { win, lose } = exactlyOne(pair, "ikki operator oxirgi qoldiqqa");
  expect(problem(lose).code ?? "", `yutqazgan — qoldiq yetmasligi haqida: ${lose.body.slice(0, 300)}`).toMatch(
    /^(stock\.reserveInsufficient|order\.hasErrors)$/,
  );
  expect(problem(lose).detail ?? "", "nima boʻldi + nima qilish kerak").toMatch(/yetmaydi/);
  st.winner = i.customers[win];
  st.loser = i.customers[1 - win];
  st.loserIdx = 1 - win;
  st.loserOrder = [da.id, db.id][1 - win];
  const w = await c.get<Order>(`/api/orders/${[da.id, db.id][win]}`);
  const l = await c.get<Order>(`/api/orders/${st.loserOrder}`);
  expect([w.status, l.status], "yutgan — navbatda, yutqazgan — qoralamada").toEqual(["QUEUED", "DRAFT"]);

  // Yutqazgan qayta yuboradi — yana rad (boʻsh 3 < 7), 500 emas
  const again = await [a, b][1 - win].raw(`/api/orders/${st.loserOrder}/submit`, {});
  expect(again.status, again.body.slice(0, 300)).toBeGreaterThanOrEqual(400);
  expect(again.status, again.body.slice(0, 300)).toBeLessThan(500);
  const rows = await stock(c, i);
  noOverReserve(rows, "poygadan keyin");
  expect(
    rows.map((r) => [r.zoneType, r.qty, r.reserved]),
    "qoldiq 10, zahira faqat 7",
  ).toEqual([["MAIN", IN, Q_RACE]]);
  for (const x of [a, b, c]) await x.dispose();
});

test("UI (yutqazgan operator): qoralamada «qoldiq yetmaydi: mavjud 3, kerak 7», «Navbatga oʻtkazish» yoʻq", async ({ page }) => {
  expect(st.loserIdx, "oldingi test yutqazgan operatorni aniqladi").toBeDefined();
  const op = [OP_A, OP_B][st.loserIdx!]!;
  await loginAs(page, op.login, PASSWORD);
  await page.goto(`/orders/${st.loserOrder}`);
  await expect(page.getByText(/qoldiq yetmaydi: mavjud 3, kerak 7/).first()).toBeVisible({ timeout: 20_000 });
  await expect(page.getByText("Yuborib boʻlmaydi — avval xatolarni tuzating").first()).toBeVisible();
  await expect(page.getByRole("button", { name: "Navbatga oʻtkazish" })).toHaveCount(0);
});

test("Boʻsh 3 dona: operator buyurtmasi (3) va Direktor hisobdan chiqarishi (3) bir vaqtda — bittasi; zahira ≤ qoldiq", async () => {
  const c = await ceo();
  const i = await ids(c);
  const lo = i.customers.indexOf(st.loser!);
  const op = await as([OP_A, OP_B][lo]!.login, PASSWORD);
  const d = await orderDraft(op, i, st.loser!, Q_LAST);
  const batch = (await stock(c, i)).find((r) => r.zoneType === "MAIN")!.batchId;
  const pair = await Promise.all([
    op.raw(`/api/orders/${d.id}/submit`, {}),
    c.raw("/api/write-offs", { zoneId: i.zone, reason: "DAMAGED", note: "Ssenariy-19: singan", lines: [{ batchId: batch, qty: Q_LAST }] }),
  ]);
  const { win, lose } = exactlyOne(pair, "buyurtma va hisobdan chiqarish bir qoldiqqa");
  expect(problem(lose).detail ?? "", `yutqazgan — tushunarli: ${lose.body.slice(0, 300)}`).toMatch(/yetmaydi/);
  st.lastOrderWon = win === 0;
  if (st.lastOrderWon) {
    expect((await c.get<Order>(`/api/orders/${d.id}`)).status, "buyurtma navbatda").toBe("QUEUED");
    const wo = await c.get<{ items: { status: string }[] }>(`/api/write-offs?branchId=${i.branch}`);
    expect(
      wo.items.filter((x) => x.status === "POSTED"),
      "hisobdan chiqarish yozilmagan",
    ).toHaveLength(0);
  } else {
    expect((await c.get<Order>(`/api/orders/${d.id}`)).status, "buyurtma qoralamada qoldi").toBe("DRAFT");
    const wo = JSON.parse(pair[1].body) as { status: string };
    expect(wo.status, "hisobdan chiqarish oʻtkazildi").toBe("POSTED");
  }
  const rows = await stock(c, i);
  noOverReserve(rows, "ikkinchi poygadan keyin");
  const qty = rows.reduce((s, r) => s + r.qty, 0);
  const reserved = rows.reduce((s, r) => s + r.reserved, 0);
  expect([qty, reserved], "qoldiq va zahira").toEqual(st.lastOrderWon ? [IN, IN] : [IN - Q_LAST, Q_RACE]);
  await op.dispose();
  await c.dispose();
});

test("«Oʻzi olib ketadi»: yigʻish → tekshiruv → topshirish (ikki oynadan bir vaqtda) — har buyurtmaga bitta sotuv", async () => {
  test.setTimeout(180_000);
  const c = await ceo();
  const i = await ids(c);
  const wo = (await ordersOf(c, i, st.winner!)).find((o) => o.status === "QUEUED")!;
  st.saleA = await pickupDeliver(wo.id);
  if (st.lastOrderWon) {
    const lo = (await ordersOf(c, i, st.loser!)).find((o) => o.status === "QUEUED")!;
    await pickupDeliver(lo.id);
  }
  const sales = await c.get<{ number: string; total: string }[]>(`/api/customer-returns/sales?customerId=${st.winner}`);
  expect(
    sales.map((s) => [s.number, cents(s.total)]),
    "yutgan mijozga bitta sotuv",
  ).toEqual([[st.saleA, SALE_A]]);
  expect(await debtOf(c, "customers", i, st.winner!), "qarz = sotuv").toBe(SALE_A);
  expect(await debtOf(c, "customers", i, st.loser!), "ikkinchi mijoz qarzi").toBe(st.lastOrderWon ? SALE_LAST : 0n);
  const rows = await stock(c, i);
  expect(
    rows.reduce((s, r) => s + r.reserved, 0),
    "zahira yechildi",
  ).toBe(0);
  expect(
    rows.reduce((s, r) => s + r.qty, 0),
    "qoldiq 0",
  ).toBe(0);
  await c.dispose();
});

test("Qaytarish: Operator va Direktor bir sotuvdan 5 tadan bir vaqtda (7 sotilgan) — bittasi; qabul Ombor mudiri + Direktor bir vaqtda — bitta", async () => {
  const c = await ceo();
  const i = await ids(c);
  const wi = i.customers.indexOf(st.winner!);
  const op = await as([OP_A, OP_B][wi]!.login, PASSWORD);
  const sale = (await op.get<{ id: number; number: string }[]>(`/api/customer-returns/sales?customerId=${st.winner}`)).find(
    (s) => s.number === st.saleA,
  )!;
  const line = (await op.get<{ saleLineId: number; sold: number; left: number }[]>(`/api/customer-returns/sales/${sale.id}/lines`))[0]!;
  expect([line.sold, line.left]).toEqual([Q_RACE, Q_RACE]);
  const body = { saleId: sale.id, lines: [{ saleLineId: line.saleLineId, qty: RET, reason: "REFUSED" }] };
  const pair = await Promise.all([op.raw("/api/customer-returns", body), c.raw("/api/customer-returns", body)]);
  exactlyOne(pair, "ikki xodim bir sotuvdan qaytarish (5 + 5 > 7)");
  const qms = await returnsOf(c, i, st.winner!);
  expect(qms.filter((q) => q.status !== "REJECTED" && q.status !== "CANCELLED").length, "bitta faol qaytarish").toBe(1);
  const qm = qms.find((q) => q.status === "PENDING" || q.status === "POSTED")!;
  expect(cents(qm.total), "qaytarish summasi").toBe(RET_SUM);
  if (qm.status === "PENDING") {
    const k = await as(KEEPER.login, PASSWORD);
    const ap = await Promise.all([k.raw(`/api/customer-returns/${qm.id}/approve`), c.raw(`/api/customer-returns/${qm.id}/approve`)]);
    atLeastOne(ap, "qabul — Ombor mudiri va Direktor bir vaqtda");
    await k.dispose();
  }
  const after = await returnsOf(c, i, st.winner!);
  expect(
    after.filter((q) => q.status === "POSTED").map((q) => cents(q.total)),
    "bitta oʻtkazilgan qaytarish",
  ).toEqual([RET_SUM]);
  const left = (await op.get<{ left: number }[]>(`/api/customer-returns/sales/${sale.id}/lines`))[0]!;
  expect(left.left, "qaytarishga qolgan 2").toBe(Q_RACE - RET);
  const rows = await stock(c, i);
  expect(
    rows.map((r) => [r.zoneType, r.qty]),
    "Karantinga 5 dona (bir marta)",
  ).toEqual([["QUARANTINE", RET]]);
  expect(await debtOf(c, "customers", i, st.winner!), "qarz = sotuv − qaytarish").toBe(DEBT_A);
  await op.dispose();
  await c.dispose();
});

test("Bir mijozga ikki xodim bir vaqtda toʻliq qarz summasini oladi (Kassir + Direktor) — qarz yopiladi, ortigʻi avans; sotuvga jami = qarz", async () => {
  const c = await ceo();
  const i = await ids(c);
  const cs = await as(CASHIER.login, PASSWORD);
  const body = { branchId: i.branch, customerId: st.winner, accountId: i.kassa, amount: "24 691,34" };
  const p1 = await cs.post<Payment>("/api/payments/customer", body);
  const p2 = await c.post<Payment>("/api/payments/customer", { ...body, amount: "24691.34" });
  expect([cents(p1.amount), cents(p2.amount)], "summa «24 691,34» va «24691.34»").toEqual([DEBT_A, DEBT_A]);
  const pair = await Promise.all([cs.raw(`/api/payments/customer/${p1.id}/post`, {}), c.raw(`/api/payments/customer/${p2.id}/post`, {})]);
  const info = pair.map((r) => `${r.status} ${r.body.slice(0, 200)}`).join(" | ");
  expect(pair.every(ok), `ikki alohida toʻlov — ikkalasi oʻtadi: ${info}`).toBe(true);
  const list = await paymentsOf(c, i, st.winner!);
  expect(
    list.filter((p) => p.status === "POSTED").map((p) => cents(p.amount)),
    "ikki oʻtkazilgan MT",
  ).toEqual([DEBT_A, DEBT_A]);
  let toSale = 0n;
  let advance = 0n;
  for (const p of [p1, p2]) {
    const d = await c.get<{ advance: string | null; allocations: { docNumber: string; amount: string }[] }>(
      `/api/payments/customer/${p.id}`,
    );
    for (const x of d.allocations) {
      expect(x.docNumber, "faqat shu sotuvga taqsimlanadi").toBe(st.saleA);
      toSale += cents(x.amount);
    }
    advance += cents(d.advance);
    expect(d.allocations.reduce((s, x) => s + cents(x.amount), 0n) + cents(d.advance), `${p.number}: taqsimot + avans = toʻlov`).toBe(
      DEBT_A,
    );
  }
  expect([toSale, advance], "sotuvga jami = qolgan qarz (ikki marta yopilmaydi), ortigʻi avans").toEqual([DEBT_A, DEBT_A]);
  expect(await debtOf(c, "customers", i, st.winner!), "qarz yopildi, avans 24 691,34").toBe(-DEBT_A);
  expect(await balance(c, i), "kassa = ikki toʻlov").toBe(CASH_IN);
  await cs.dispose();
  await c.dispose();
});

test("Kassa chiqimi: Kassir va Direktor bir vaqtda 30 000,00 dan (kassada 49 382,68) — bittasi; kassa manfiy emas", async () => {
  const c = await ceo();
  const i = await ids(c);
  const cs = await as(CASHIER.login, PASSWORD);
  const items = await c.get<{ id: number; direction: string; system: boolean; active: boolean }[]>("/api/expense-items");
  const out = items.filter((x) => x.active && x.direction === "EXPENSE");
  const item = out.find((x) => !x.system) ?? out[0];
  expect(item, "xarajat moddasi").toBeTruthy();
  const body = { branchId: i.branch, accountId: i.kassa, direction: "OUT", itemId: item!.id, note: "Ssenariy-19" };
  const pair = await Promise.all([
    cs.raw("/api/cash-ops", { ...body, amount: "30 000,00" }),
    c.raw("/api/cash-ops", { ...body, amount: "30000" }),
  ]);
  const { lose } = exactlyOne(pair, "ikki chiqim birga kassadagidan koʻp");
  expect(problem(lose).code, lose.body.slice(0, 300)).toBe("money.insufficient");
  expect(await balance(c, i), "kassa = tushum − bitta chiqim").toBe(CASH_END);
  await cs.dispose();
  await c.dispose();
});

test("SOLISHTIRISH (tiyinigacha): qoldiq = jurnal = /api/stock; qarz = hujjatlar − toʻlovlar = akt = hisobot; YB; kassa; savdo", async () => {
  const c = await ceo();
  const i = await ids(c);
  const d = today();

  // 1) Qoldiq = jurnal: 10 kirim − 7 sotuv − 3 (sotuv yoki hisobdan chiqarish) + 5 qaytarish
  const k = await card(c, i);
  expect(
    k.moves.reduce((s, m) => s + m.in - m.out, 0),
    "jurnal yigʻindisi = qoldiq",
  ).toBe(k.total);
  expect(k.total, "qoldiq = 5 (Karantin)").toBe(IN - Q_RACE - Q_LAST + RET);
  const rows = await stock(c, i);
  expect(
    rows.reduce((s, r) => s + r.qty, 0),
    "/api/stock = kartochka",
  ).toBe(k.total);
  expect(
    rows.reduce((s, r) => s + r.reserved, 0),
    "osilib qolgan zahira yoʻq",
  ).toBe(0);
  const net = new Map<string, number>();
  for (const m of k.moves) net.set(m.docType, (net.get(m.docType) ?? 0) + m.in - m.out);
  const nonZero = [...net.values()].filter((v) => v !== 0).sort((x, y) => x - y);
  const expected = (st.lastOrderWon ? [-(Q_RACE + Q_LAST), RET, IN] : [-Q_RACE, -Q_LAST, RET, IN]).sort((x, y) => x - y);
  expect(nonZero, `hujjat turlari boʻyicha sof harakat: ${JSON.stringify([...net.entries()])}`).toEqual(expected);

  // 2) Mijozlar: akt = hujjatlar − toʻlovlar = qarz hisoboti
  type Act = { opening: string; closing: string; debitTotal: string; creditTotal: string; lines: { debit: string; credit: string }[] };
  const act = async (id: number) => c.get<Act>(`/api/debts/customers/${id}/act?branchId=${i.branch}&from=${RUN_DAY}&to=${d}`);
  const aw = await act(st.winner!);
  expect(
    [aw.lines.reduce((s, l) => s + cents(l.debit), 0n), aw.lines.reduce((s, l) => s + cents(l.credit), 0n)],
    "akt qatorlari = jami",
  ).toEqual([cents(aw.debitTotal), cents(aw.creditTotal)]);
  expect(
    [cents(aw.opening), cents(aw.debitTotal), cents(aw.creditTotal), cents(aw.closing)],
    "yutgan mijoz akti: 0 + sotuv − (qaytarish + 2 toʻlov)",
  ).toEqual([0n, SALE_A, RET_SUM + CASH_IN, SALE_A - RET_SUM - CASH_IN]);
  expect(await debtOf(c, "customers", i, st.winner!), "hisobot = akt (avans)").toBe(cents(aw.closing));
  const al = await act(st.loser!);
  const lastDebt = st.lastOrderWon ? SALE_LAST : 0n;
  expect([cents(al.debitTotal), cents(al.creditTotal), cents(al.closing)], "ikkinchi mijoz akti").toEqual([lastDebt, 0n, lastDebt]);
  expect(await debtOf(c, "customers", i, st.loser!), "hisobot = akt").toBe(lastDebt);

  // 3) YB qarzi = kirim (bir marta)
  expect(await debtOf(c, "suppliers", i, i.supplier), "YB qarzi = kirim").toBe(RECEIPT);

  // 4) Kassa = tushum − chiqim = koʻchirma
  type Statement = { opening: string; income: string; expense: string; closing: string; moves: { amount: string }[] };
  const stm = await c.get<Statement>(`/api/money-accounts/${i.kassa}/statement?from=${RUN_DAY}&to=${d}`);
  expect([cents(stm.opening), cents(stm.income), cents(stm.expense), cents(stm.closing)], "kassa koʻchirmasi").toEqual([
    0n,
    CASH_IN,
    KO,
    CASH_END,
  ]);
  expect(
    stm.moves.reduce((s, m) => s + cents(m.amount), 0n),
    "harakatlar = tushum − chiqim",
  ).toBe(CASH_END);
  expect(await balance(c, i), "kassa qoldigʻi = koʻchirma").toBe(CASH_END);

  // 5) Savdo hisoboti
  type Row = { name: string; sales: string; returns: string; net: string };
  const sales = await c.get<{ rows: Row[] }>(`/api/reports/sales?branchId=${i.branch}&from=${RUN_DAY}&to=${d}&groupBy=CUSTOMER`);
  const name = (id: number) => customers[i.customers.indexOf(id)]!.name;
  const sw = sales.rows.find((r) => r.name === name(st.winner!));
  expect(sw, "savdo hisobotida yutgan mijoz").toBeTruthy();
  expect([cents(sw!.sales), cents(sw!.returns), cents(sw!.net)], "savdo = sotuv − qaytarish").toEqual([SALE_A, RET_SUM, SALE_A - RET_SUM]);
  const sl = sales.rows.find((r) => r.name === name(st.loser!));
  if (st.lastOrderWon) expect([cents(sl?.sales), cents(sl?.net)], "ikkinchi mijoz savdosi").toEqual([SALE_LAST, SALE_LAST]);
  else expect(sl === undefined || cents(sl.sales) === 0n, "ikkinchi mijozga savdo yoʻq").toBe(true);
  await c.dispose();
});
