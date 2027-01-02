import { expect, test } from "@playwright/test";
import { as, ceo, cents, ean13, flag, plain, problem, shift, today, type Api, type Raw } from "./kochirish";
import { loginAs } from "./login";
import { RUN_DAY } from "./run-day";

/**
 * Sinovchi xodim — 25-ssenariy: «Yaroqlilik muddati va partiyalar».
 *
 * Bitta mahsulotga turli muddatli 4 partiya kiradi (kirim, API):
 *  - Z25-UZOQ — 2 yil, Asosiy saqlash, 10 dona;
 *  - Z25-YAQIN — 40 kun, Asosiy saqlash, 6 dona (muddati eng yaqin sotiladigani);
 *  - Z25-KARANTIN — 20 kun (eng yaqin!), Karantin zonasi, 3 dona (sotuvga yopiq zona, SPEC 66);
 *  - Z25-OTGAN — muddati 10 kun oldin oʻtgan, Asosiy saqlash, 4 dona (alohida kirim — qabul qilinadi, SPEC 301: sotilmaydi).
 *
 * Kun: barcha sanalar Tayyorlovdagi kundan (`st.day`) hisoblanadi — tungi CI yarim tundan oshsa ham kutilgan muddatlar oʻzgarmaydi;
 * backend «bugun»ga nisbatan hisoblaydigan qiymat (`daysLeft`) kun almashgani (`lag()`) bilan aniq tuzatiladi.
 *
 * Qoidalar (SPEC 301–302, 304): muddati oʻtgan va sotuvga yopiq zonadagi tovar buyurtmaga tushmaydi; «Navbatda»ga oʻtganda FEFO —
 * muddati eng yaqin partiya zahiraga qoʻyiladi, mijozning minimal muddat talabi hisobga olinadi; yigʻuvchi muddati oʻtgan yoki karantindagi
 * partiyani «boshqa partiya» qilib ololmaydi; mijozdan qaytgan tovar Karantinga tushadi.
 *
 * Zanjir: B mijoz (minimal muddat 60 kun) 3 dona → faqat UZOQ; A mijoz (talabsiz) 8 dona → YAQIN 6 + UZOQ 2 → «Oʻzi olib ketadi» →
 * OTGAN 4 dona hisobdan chiqariladi (HC, «Muddati oʻtgan») → A dan 1 dona YAQIN qaytadi (QM → Karantin) → KARANTIN 2 dona
 * taʼminotchiga qaytariladi (QY) → B qisman toʻlaydi (MT).
 * Oxirida SOLISHTIRISH (tiyinigacha): qoldiq = jurnal (har partiya × zona va partiya boʻyicha), mijoz qarzi = hujjatlar − toʻlovlar
 * (akt, qarz hisoboti), YB qarzi, kassa, savdo hisoboti (savdo, qaytarish, FEFO tannarxi), HC tannarxi, ombor qiymati.
 * Ataylab: miqdor 0 / manfiy / juda katta (kirim, buyurtma, HC, QM), yetmaydigan miqdor, «ikki marta bosish» (bir xil
 * clientRequestId yoki parallel soʻrov) — ikkinchi soʻrov yangi hujjat yaratmaydi va qoldiq ikki marta oʻzgarmaydi.
 *
 * «zanjir» guruhida: first-run (CEO, «Toshkent», «Markaziy ombor», «Paracetamol E2E») va roles-chain (keeper.1, picker.1, marker.1) kerak.
 * Nomlar «Zz-25 …» — oʻz mahsuloti, mijozlari, YB va kassasi. «Yangi imkoniyatlar» kaliti OʻCHIQ (standart).
 */
test.describe.configure({ mode: "serial" });

const PASSWORD = "Rol-parol-2026";
const PRODUCT = { name: "Zz-25 Amoksitsillin 500 mg", barcode: ean13("478025000001") };
const CUST_A = { tin: "310250001", name: "Zz-25 Alfa Dorixona" };
const CUST_B = { tin: "310250002", name: "Zz-25 Beta Dorixona (60 kun)" };
const SUPPLIER = { tin: "310250011", name: "Zz-25 Taʼminotchi" };
const KASSA = "Zz-25 kassa";
const MIN_SHELF_B = 60;

const B_FAR = "Z25-UZOQ";
const B_NEAR = "Z25-YAQIN";
const B_QUAR = "Z25-KARANTIN";
const B_EXP = "Z25-OTGAN";

// ===== Kutilgan raqamlar (tiyin / dona) =====
const Q_FAR = 10;
const Q_NEAR = 6;
const Q_QUAR = 3;
const Q_EXP = 4;
const C_FAR = 500_017n; // 5 000,17
const C_NEAR = 480_033n; // 4 800,33
const C_QUAR = 470_009n; // 4 700,09
const C_EXP = 450_005n; // 4 500,05
const PRICE = 777_777n; // 7 777,77 — bazaviy narx (QQS bilan)
const SOLD_B = 3; // UZOQ dan
const SOLD_A = 8; // YAQIN 6 + UZOQ 2
const RET_A = 1; // YAQIN → Karantin
const QY_QTY = 2; // KARANTIN → YB
const PAY_B = 1_000_005n; // «10 000,05»
const SALE_A = PRICE * BigInt(SOLD_A); // 62 222,16
const SALE_B = PRICE * BigInt(SOLD_B); // 23 333,31
const RET_SUM = PRICE * BigInt(RET_A); // 7 777,77
const DEBT_A = SALE_A - RET_SUM; // 54 444,39
const DEBT_B = SALE_B - PAY_B; // 13 333,26
const RECEIPT_1 = C_FAR * BigInt(Q_FAR) + C_NEAR * BigInt(Q_NEAR) + C_QUAR * BigInt(Q_QUAR);
const RECEIPT_2 = C_EXP * BigInt(Q_EXP);
const QY_SUM = C_QUAR * BigInt(QY_QTY);
/** Yakuniy qoldiq: partiya|zona → dona. */
const FINAL: Record<string, number> = {
  [`${B_FAR}|MAIN`]: Q_FAR - SOLD_B - (SOLD_A - Q_NEAR),
  [`${B_NEAR}|QUARANTINE`]: RET_A,
  [`${B_QUAR}|QUARANTINE`]: Q_QUAR - QY_QTY,
};

function money(c: bigint): string {
  const a = c < 0n ? -c : c;
  const int = (a / 100n).toString().replace(/\B(?=(\d{3})+(?!\d))/g, "\u00a0");
  return `${c < 0n ? "-" : ""}${int},${(a % 100n).toString().padStart(2, "0")}`;
}
/** QQSsiz (12 %), HALF_UP, tiyinda — savdo hisobotidagi tannarx (QQS toʻlovchi filial). */
const exVat = (c: bigint) => (c * 100n + 56n) / 112n;

// ===== API yordamchilari =====
type Warehouse = { id: number; name: string; zones: { id: number; type: string }[] };
type Ids = {
  branch: number;
  vatPayer: boolean;
  wh: number;
  zones: Record<string, number>;
  product: number;
  a: number;
  b: number;
  supplier: number;
  kassa: number;
};
async function ids(c: Api): Promise<Ids> {
  const bs = await c.get<{ id: number; name: string; vatPayer: boolean }[]>("/api/branches");
  const br = bs.find((b) => /Toshkent/.test(b.name));
  expect(br, "first-run «Toshkent» filiali").toBeTruthy();
  const wh = (await c.get<Warehouse[]>(`/api/warehouses?branchId=${br!.id}`)).find((w) => /Markaziy ombor/.test(w.name));
  expect(wh, "«Markaziy ombor»").toBeTruthy();
  const zones: Record<string, number> = {};
  for (const z of wh!.zones) zones[z.type] ??= z.id;
  const cp = async (role: string, tin: string) =>
    (await c.get<{ items: { id: number; tin: string }[] }>(`/api/counterparties?role=${role}&q=Zz-25&size=50`)).items.find(
      (x) => x.tin === tin,
    )?.id;
  const p = (await c.get<{ items: { id: number; name: string }[] }>(`/api/products?q=${encodeURIComponent(PRODUCT.name)}`)).items;
  const kassa = (await c.get<{ id: number; name: string }[]>(`/api/money-accounts?branchId=${br!.id}`)).find((x) => x.name === KASSA)?.id;
  const out = {
    branch: br!.id,
    wh: wh!.id,
    zones,
    product: p.find((x) => x.name === PRODUCT.name)?.id,
    a: await cp("CUSTOMER", CUST_A.tin),
    b: await cp("CUSTOMER", CUST_B.tin),
    supplier: await cp("SUPPLIER", SUPPLIER.tin),
    kassa,
  };
  for (const [k, v] of Object.entries(out)) expect(v, `tayyorlov: ${k}`).toBeDefined();
  for (const t of ["MAIN", "QUARANTINE", "RECEIVING", "SHIPPING"]) expect(zones[t], `ombor zonasi ${t}`).toBeTruthy();
  return { ...out, vatPayer: br!.vatPayer === true } as Ids;
}

type StockRow = {
  productId: number;
  batchId: number;
  batchNumber: string;
  expiryDate: string;
  daysLeft: number;
  zoneId: number;
  zoneType: string;
  sellable: boolean;
  qty: number;
  reserved: number;
  cost: string | null;
  costSum: string | null;
};
async function stock(c: Api, i: Ids, extra = ""): Promise<StockRow[]> {
  const r = await c.get<{ items: StockRow[] }>(`/api/stock?branchId=${i.branch}&q=${encodeURIComponent(PRODUCT.name)}&size=200${extra}`);
  return r.items.filter((x) => x.productId === i.product && x.qty > 0);
}
const byKey = (rows: StockRow[]) => Object.fromEntries(rows.map((r) => [`${r.batchNumber}|${r.zoneType}`, r.qty]));

type Card = {
  total: number;
  reserved: number;
  available: number;
  moves: { docType: string; docNumber: string; in: number; out: number }[];
};
const card = (c: Api, i: Ids) => c.get<Card>(`/api/stock/product-card/${i.product}?branchId=${i.branch}`);
type BatchCard = {
  qty: number;
  reserved: number;
  available: number;
  expired: boolean;
  moves: { docNumber: string; qty: number; balance: number }[];
};

type Issue = { level: string; code: string; message: string };
type Line = { id: number; qty: number; available: number; nearestExpiry: string | null; reserved: { batch: string; qty: number }[] };
type Order = {
  id: number;
  number: string;
  status: string;
  total: string;
  issues: Issue[];
  fefoDeviation: boolean;
  lines: Line[];
  documents?: { saleNumber: string | null; saleId: number | null };
};
type Receipt = { id: number; number: string; status: string; lines: { id: number; qty: number }[] };
type Buckets = { debt: string; advance: string };
async function debtOf(c: Api, side: "customers" | "suppliers", i: Ids, id: number) {
  const rows = (await c.get<{ rows: { counterpartyId: number; buckets: Buckets }[] }>(`/api/debts/${side}?branchId=${i.branch}`)).rows;
  const b = rows.find((r) => r.counterpartyId === id)?.buckets;
  return cents(b?.debt) - cents(b?.advance);
}
const ordersOf = async (c: Api, i: Ids, customer: number) =>
  (await c.get<{ items: { id: number; status: string }[] }>(`/api/orders?branchId=${i.branch}&customerId=${customer}&size=100`)).items;
const receiptsOf = async (c: Api, i: Ids) =>
  (await c.get<{ items: { id: number }[] }>(`/api/receipts?branchId=${i.branch}&supplierId=${i.supplier}&size=100`)).items;
const writeOffs = async (c: Api, i: Ids) =>
  (await c.get<{ items: { id: number }[]; total: number }>(`/api/write-offs?branchId=${i.branch}&warehouseId=${i.wh}&size=200`)).total;
type Qm = { id: number; status: string; customerId: number; total: string };
const returnsOf = async (c: Api, i: Ids, customer: number) =>
  (await c.get<{ items: Qm[] }>(`/api/customer-returns?branchId=${i.branch}&size=200`)).items.filter((q) => q.customerId === customer);
type Qy = { id: number; number: string; status: string; supplierId: number; totalAmount: string | null };
const supplierReturns = async (c: Api, i: Ids) =>
  (await c.get<{ items: Qy[] }>(`/api/supplier-returns?branchId=${i.branch}&size=200`)).items.filter((q) => q.supplierId === i.supplier);

const ok = (r: Raw) => r.status >= 200 && r.status < 300;
const info = (rs: Raw[]) => rs.map((r) => `${r.status} ${r.body.slice(0, 300)}`).join(" | ");
/** Takror bosish / parallel juftlik: kamida bittasi oʻtdi, hech biri 500 emas. */
function atLeastOne(pair: Raw[], what: string) {
  expect(pair.filter(ok).length, `${what}: kamida bittasi — ${info(pair)}`).toBeGreaterThanOrEqual(1);
  expect(Math.max(...pair.map((r) => r.status)), `${what}: 500 emas — ${info(pair)}`).toBeLessThan(500);
}
/** Ataylab notoʻgʻri qiymat: 4xx (500 emas). */
function rejected(r: Raw, what: string, statuses = [400]) {
  expect(statuses, `${what}: ${statuses.join("/")} kutilgan — ${info([r])}`).toContain(r.status);
}
const uuid = () => crypto.randomUUID();

const orderBody = (i: Ids, customer: number, qty: number) => ({
  warehouseId: i.wh,
  customerId: customer,
  deliveryType: "PICKUP",
  paymentType: "TRANSFER",
  lines: [{ productId: i.product, qty }],
});

/** Navbatdagi «Oʻzi olib ketadi» buyurtma: vaqt → yigʻish (keeper.1 → picker.1) → (markirovka, marker.1) → tekshiruv → yuk xati → topshirish (ikki oynadan). */
async function pickupDeliver(c: Api, i: Ids, orderId: number, duringPick?: (pk: Api, picking: Order) => Promise<void>): Promise<Order> {
  const url = `/api/orders/${orderId}`;
  const k = await as("keeper.1", PASSWORD);
  await k.post(`${url}/time`, { pickMinutes: 15, markMinutes: 10 });
  const picker = (await k.get<{ id: number; name: string }[]>(`/api/orders/pickers?branchId=${i.branch}`)).find((p) =>
    /Yigʻuvchiyev/.test(p.name),
  );
  expect(picker, "picker.1 yigʻuvchilar roʻyxatida").toBeTruthy();
  await k.post(`${url}/assign-picker`, { pickerId: picker!.id, reason: "Ssenariy-25" });
  const pk = await as("picker.1", PASSWORD);
  const picking = await pk.post<Order>(`${url}/pick/start`);
  if (duringPick) await duringPick(pk, picking);
  await pk.post(`${url}/pick/finish`, { lines: picking.lines.map((l) => ({ lineId: l.id })) });
  await pk.dispose();
  const after = await k.get<Order>(url);
  if (after.status === "MARKING") {
    // Markirovkasiz qatorlar ham markirovkachi tasdigʻidan oʻtadi (1- va 7-ssenariy bilan bir xil)
    const mk = await as("marker.1", PASSWORD);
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
  return done;
}

type SaleLine = {
  saleLineId: number;
  batchNumber: string;
  expiryDate: string;
  sold: number;
  returned: number;
  left: number;
  price: string;
};
async function saleLines(c: Api, customer: number, saleNumber: string): Promise<{ saleId: number; lines: SaleLine[] }> {
  const sale = (await c.get<{ id: number; number: string }[]>(`/api/customer-returns/sales?customerId=${customer}`)).find(
    (s) => s.number === saleNumber,
  );
  expect(sale, `sotuv ${saleNumber} qaytarish roʻyxatida`).toBeTruthy();
  return { saleId: sale!.id, lines: await c.get<SaleLine[]>(`/api/customer-returns/sales/${sale!.id}/lines`) };
}
const perBatch = (lines: SaleLine[]) =>
  lines
    .map((l) => [l.batchNumber, l.sold] as const)
    .sort((x, y) => x[0].localeCompare(y[0]))
    .map(([b, q]) => `${b}:${q}`);

/** Testlar orasidagi holat (serial). */
const st: {
  /** Tayyorlov kuni (Asia/Tashkent) — kirim, narx va muddatlar shu kundan. */
  day: string;
  batch: Record<string, number>;
  orderA?: number;
  orderB?: number;
  saleA?: string;
  saleB?: string;
  hc?: string;
  qm?: string;
  qy?: string;
  cardAvailable?: number;
} = { day: "", batch: {} };

/** Tayyorlovdan beri necha kun oʻtdi (tungi CI yarim tundan oshsa — 1). */
function lag(): number {
  expect(st.day, "Tayyorlov oʻtgan").not.toBe("");
  return Math.round((Date.parse(`${today()}T00:00:00Z`) - Date.parse(`${st.day}T00:00:00Z`)) / 86_400_000);
}

// =====================================================================================================================

test("Tayyorlov (CEO, API): mahsulot, 2 mijoz (B — minimal muddat 60 kun), YB, kassa, narx; kirim 3 partiya («Saqlash» ikki marta — bitta), muddati oʻtgan partiya", async () => {
  test.setTimeout(180_000);
  st.day = today();
  const c = await ceo();
  expect(await flag(c), "«Yangi imkoniyatlar» — oʻchiq (standart)").toBe(false);
  const branch = (await c.get<{ id: number; name: string }[]>("/api/branches")).find((b) => /Toshkent/.test(b.name))!.id;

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
  for (const cu of [CUST_A, CUST_B]) await c.post("/api/counterparties", { ...cu, customer: true, supplier: false, kind: "PHARMACY" });
  await c.post("/api/counterparties", { ...SUPPLIER, customer: false, supplier: true });
  await c.post("/api/money-accounts", { branchId: branch, kind: "CASH", name: KASSA });
  const i = await ids(c);

  // Filial shartlari: savdo zonasi (filialda zona boʻlsa — majburiy), limit; B — yaroqlilikka kamida 60 kun qolgan tovar oladi
  const zones = await c.get<{ id: number; name: string; active: boolean }[]>(`/api/sales-zones?branchId=${i.branch}&activeOnly=true`);
  const zone = (zones.find((z) => z.name === "Markaz E2E") ?? zones[0])?.id ?? null;
  for (const [id, minShelf] of [
    [i.a, null],
    [i.b, MIN_SHELF_B],
  ] as const) {
    await c.post(
      `/api/counterparties/${id}/terms/${i.branch}`,
      { creditLimit: "10000000.00", paymentDays: 10, salesZoneId: zone, minShelfLifeDays: minShelf },
      "put",
    );
  }
  const base = (await c.get<{ id: number; base: boolean }[]>("/api/price-types")).find((x) => x.base)!.id;
  const no = await c.post<{ id: number }>("/api/price-changes", {
    branchId: i.branch,
    effectiveFrom: st.day,
    note: "Ssenariy-25",
    lines: [{ productId: i.product, priceTypeId: base, newPrice: plain(PRICE) }],
  });
  await c.post(`/api/price-changes/${no.id}/submit`, {});

  // KR-1: UZOQ + YAQIN (Asosiy) + KARANTIN (Karantin zonasi). Ataylab: «Saqlash» ikki marta (bir xil clientRequestId, parallel)
  const d = st.day;
  const line = (batch: string, days: number, zone: number, qty: number, cost: bigint) => ({
    productId: i.product,
    batchNumber: batch,
    producedOn: shift(d, -200),
    expiryDate: shift(d, days),
    zoneId: zone,
    qty,
    bonusQty: 0,
    price: plain(cost),
  });
  const kr1Body = {
    warehouseId: i.wh,
    supplierId: i.supplier,
    receiptDate: d,
    invoiceNumber: "Z25-F-1",
    paymentType: "TRANSFER",
    prepaid: false,
    lines: [
      line(B_FAR, 730, i.zones.MAIN!, Q_FAR, C_FAR),
      line(B_NEAR, 40, i.zones.MAIN!, Q_NEAR, C_NEAR),
      line(B_QUAR, 20, i.zones.QUARANTINE!, Q_QUAR, C_QUAR),
    ],
    clientRequestId: uuid(),
  };
  const twice = await Promise.all([c.raw("/api/receipts", kr1Body), c.raw("/api/receipts", kr1Body)]);
  atLeastOne(twice, "kirim qoralamasi ikki marta");
  expect((await receiptsOf(c, i)).length, "bitta kirim qoralamasi (ikkinchi soʻrov yangi hujjat yaratmadi)").toBe(1);
  const kr1 = JSON.parse(twice.find(ok)!.body) as Receipt;
  await c.post(`/api/receipts/${kr1.id}/accept`, { lines: kr1.lines.map((l) => ({ lineId: l.id, receivedQty: l.qty, damagedQty: 0 })) });
  const posts = await Promise.all([
    c.raw(`/api/receipts/${kr1.id}/post`, { resolution: null }),
    c.raw(`/api/receipts/${kr1.id}/post`, { resolution: null }),
  ]);
  atLeastOne(posts, "«Oʻtkazish» ikki marta");
  expect((await c.get<Receipt>(`/api/receipts/${kr1.id}`)).status).toBe("POSTED");

  // KR-2: muddati oʻtgan partiya — kirim qabul qilinadi va qoldiqqa kiradi (sotilmasligi keyingi testlarda, hisobdan chiqarish — HC)
  const kr2 = await c.raw("/api/receipts", {
    ...kr1Body,
    invoiceNumber: "Z25-F-2",
    lines: [line(B_EXP, -10, i.zones.MAIN!, Q_EXP, C_EXP)],
    clientRequestId: uuid(),
  });
  expect(ok(kr2), `muddati oʻtgan partiya kirimi qabul qilinadi: ${info([kr2])}`).toBe(true);
  const r2 = JSON.parse(kr2.body) as Receipt;
  await c.post(`/api/receipts/${r2.id}/accept`, { lines: r2.lines.map((l) => ({ lineId: l.id, receivedQty: l.qty, damagedQty: 0 })) });
  await c.post(`/api/receipts/${r2.id}/post`, { resolution: null });
  expect((await c.get<Receipt>(`/api/receipts/${r2.id}`)).status, "muddati oʻtgan partiya kirimi oʻtkazildi").toBe("POSTED");

  const rows = await stock(c, i);
  for (const r of rows) st.batch[r.batchNumber] = r.batchId;
  expect(byKey(rows), "qoldiq: har partiya oʻz zonasida, bir marta").toEqual({
    [`${B_FAR}|MAIN`]: Q_FAR,
    [`${B_NEAR}|MAIN`]: Q_NEAR,
    [`${B_QUAR}|QUARANTINE`]: Q_QUAR,
    [`${B_EXP}|MAIN`]: Q_EXP,
  });
  const cost = Object.fromEntries(rows.map((r) => [r.batchNumber, cents(r.cost)]));
  expect(cost, "partiya tannarxlari — tiyinigacha").toEqual({
    [B_FAR]: C_FAR,
    [B_NEAR]: C_NEAR,
    [B_QUAR]: C_QUAR,
    [B_EXP]: C_EXP,
  });
  expect(rows.find((r) => r.batchNumber === B_QUAR)?.sellable, "Karantin — sotuvga yopiq").toBe(false);
  const expired = await stock(c, i, "&expiringWithinDays=-1");
  expect(
    expired.map((r) => [r.batchNumber, r.qty]),
    "«muddati oʻtganlar» filtri — faqat OTGAN",
  ).toEqual([[B_EXP, Q_EXP]]);
  expect(expired[0]!.daysLeft, "muddatiga −10 kun (yarim tundan oshgan boʻlsa −11)").toBe(-10 - lag());
  const k = await card(c, i);
  expect(k.total).toBe(Q_FAR + Q_NEAR + Q_QUAR + Q_EXP);
  // Mahsulot kartasidagi «Mavjud» — oxirgi testda tekshiriladi (yiqilsa ham zanjir toʻxtamasin)
  st.cardAvailable = k.available;
  expect(await debtOf(c, "suppliers", i, i.supplier), "YB qarzi = kirimlar (bir marta)").toBe(RECEIPT_1 + RECEIPT_2);
  await c.dispose();
});

test("Ataylab: kirim va buyurtmada miqdor 0 / manfiy / juda katta — 400, hujjat yaratilmaydi", async () => {
  const c = await ceo();
  const i = await ids(c);
  const receiptsBefore = (await receiptsOf(c, i)).length;
  const bad = (qty: number, price = plain(C_FAR)) => ({
    warehouseId: i.wh,
    supplierId: i.supplier,
    receiptDate: st.day,
    invoiceNumber: "Z25-F-X",
    paymentType: "TRANSFER",
    prepaid: false,
    lines: [{ productId: i.product, batchNumber: "Z25-X", expiryDate: shift(st.day, 365), zoneId: i.zones.MAIN, qty, bonusQty: 0, price }],
  });
  for (const q of [0, -5, 10_000_001, 99_999_999_999]) rejected(await c.raw("/api/receipts", bad(q)), `kirim: miqdor ${q}`);
  rejected(await c.raw("/api/receipts", bad(1, "99999999999999999999.99")), "kirim: juda katta narx");
  rejected(await c.raw("/api/receipts", bad(1, "-1.00")), "kirim: manfiy narx");
  expect((await receiptsOf(c, i)).length, "kirim hujjati yaratilmadi").toBe(receiptsBefore);

  const ordersBefore = (await ordersOf(c, i, i.a)).length;
  for (const q of [0, -1, 1_000_001, 99_999_999_999]) rejected(await c.raw("/api/orders", orderBody(i, i.a, q)), `buyurtma: miqdor ${q}`);
  expect((await ordersOf(c, i, i.a)).length, "buyurtma yaratilmadi").toBe(ordersBefore);
  expect((await card(c, i)).reserved, "zahira yoʻq").toBe(0);
  await c.dispose();
});

test("Mavjudlik: B (60 kun) uchun faqat UZOQ (10), A uchun UZOQ + YAQIN (16) — muddati oʻtgan va Karantin hisobga olinmaydi; koʻpiga yuborilmaydi", async () => {
  const c = await ceo();
  const i = await ids(c);
  // B: 11 dona — YAQIN (40 kun < 60) va KARANTIN chiqarib tashlanadi → 10 dan koʻp
  const b = await c.post<Order>("/api/orders", orderBody(i, i.b, Q_FAR + 1));
  st.orderB = b.id;
  expect(b.lines[0]!.available, "B: mavjud — faqat UZOQ").toBe(Q_FAR);
  expect(b.lines[0]!.nearestExpiry, "B: eng yaqin muddat — UZOQ").toBe(shift(st.day, 730));
  expect(
    b.issues.map((x) => [x.level, x.code]),
    "B: «qoldiq yetmaydi» xatosi",
  ).toContainEqual(["ERROR", "order.insufficient"]);
  const sb = await c.raw(`/api/orders/${b.id}/submit`, {});
  rejected(sb, "B: 11 dona yuborish");
  expect(problem(sb).code).toBe("order.hasErrors");

  // A: 17 dona — jami qoldiq 23 (muddati oʻtgan bilan), lekin sotuvga 16
  const a = await c.post<Order>("/api/orders", orderBody(i, i.a, Q_FAR + Q_NEAR + 1));
  st.orderA = a.id;
  expect(a.lines[0]!.available, "A: mavjud — UZOQ + YAQIN").toBe(Q_FAR + Q_NEAR);
  expect(a.lines[0]!.nearestExpiry, "A: eng yaqin sotiladigan muddat — YAQIN (KARANTIN va OTGAN emas)").toBe(shift(st.day, 40));
  const sa = await c.raw(`/api/orders/${a.id}/submit`, {});
  rejected(sa, "A: 17 dona yuborish");
  expect(problem(sa).code).toBe("order.hasErrors");
  for (const o of [a, b]) expect((await c.get<Order>(`/api/orders/${o.id}`)).status, "qoralama qoldi").toBe("DRAFT");
  expect((await card(c, i)).reserved, "rad etilgan yuborish zahira qoʻymadi").toBe(0);
  await c.dispose();
});

test("FEFO: B 3 dona → UZOQ 3 («Yuborish» ikki marta — bitta zahira); A 8 dona → YAQIN 6 + UZOQ 2", async () => {
  const c = await ceo();
  const i = await ids(c);
  const queue = async (id: number, customer: number, qty: number) => {
    await c.post(`/api/orders/${id}`, orderBody(i, customer, qty), "put");
    const pair = await Promise.all([c.raw(`/api/orders/${id}/submit`, {}), c.raw(`/api/orders/${id}/submit`, {})]);
    atLeastOne(pair, "«Yuborish» ikki marta");
    let o = await c.get<Order>(`/api/orders/${id}`);
    if (o.status === "PENDING_APPROVAL") o = await c.post<Order>(`/api/orders/${id}/approve`, {});
    expect(o.status, "navbatda").toBe("QUEUED");
    return o;
  };
  const reserved = (o: Order) =>
    o.lines
      .flatMap((l) => l.reserved)
      .map((r) => `${r.batch}:${r.qty}`)
      .sort();

  const b = await queue(st.orderB!, i.b, SOLD_B);
  expect(cents(b.total)).toBe(SALE_B);
  expect(reserved(b), "B: minimal muddat 60 kun — YAQIN emas, faqat UZOQ").toEqual([`${B_FAR}:${SOLD_B}`]);
  const a = await queue(st.orderA!, i.a, SOLD_A);
  expect(cents(a.total)).toBe(SALE_A);
  expect(reserved(a), "A: FEFO — avval YAQIN (6), qolgani UZOQ (2); KARANTIN va OTGAN yoʻq").toEqual(
    [`${B_FAR}:${SOLD_A - Q_NEAR}`, `${B_NEAR}:${Q_NEAR}`].sort(),
  );
  const rows = await stock(c, i);
  const res = Object.fromEntries(rows.filter((r) => r.reserved > 0).map((r) => [`${r.batchNumber}|${r.zoneType}`, r.reserved]));
  expect(res, "zahira ikki baravar emas: UZOQ 5, YAQIN 6").toEqual({
    [`${B_FAR}|MAIN`]: SOLD_B + SOLD_A - Q_NEAR,
    [`${B_NEAR}|MAIN`]: Q_NEAR,
  });
  const k = await card(c, i);
  expect(k.reserved).toBe(SOLD_A + SOLD_B);
  const free = rows.filter((r) => r.sellable && r.daysLeft >= 0).reduce((n, r) => n + r.qty - r.reserved, 0);
  expect(free, "sotuvga qoldi — UZOQ 5 (muddati oʻtgan va Karantin sanalmaydi)").toBe(Q_FAR + Q_NEAR - SOLD_A - SOLD_B);
  await c.dispose();
});

test("Yigʻish va topshirish: yigʻuvchi OTGAN / KARANTIN partiyani ololmaydi; sotuv partiyalari = FEFO zahirasi", async () => {
  test.setTimeout(180_000);
  const c = await ceo();
  const i = await ids(c);
  const b = await pickupDeliver(c, i, st.orderB!);
  st.saleB = b.documents!.saleNumber!;

  const a = await pickupDeliver(c, i, st.orderA!, async (pk, picking) => {
    const lineId = picking.lines[0]!.id;
    const opts = await pk.get<{ batchId: number; number: string; free: number }[]>(`/api/orders/${st.orderA}/pick/lines/${lineId}/batches`);
    const names = opts.map((x) => x.number);
    expect(names, "«Boshqa partiya» roʻyxatida muddati oʻtgan partiya yoʻq").not.toContain(B_EXP);
    expect(names, "«Boshqa partiya» roʻyxatida Karantindagi partiya yoʻq").not.toContain(B_QUAR);
    for (const bad of [B_EXP, B_QUAR]) {
      const id = st.batch[bad];
      expect(id, `${bad} partiyasi id`).toBeDefined();
      const r = await pk.raw(`/api/orders/${st.orderA}/pick/finish`, { lines: [{ lineId, batchId: id }] });
      rejected(r, `yigʻuvchi ${bad} partiyasidan oldim deydi`, [400, 409]);
    }
    const mid = byKey(await stock(c, i));
    expect(mid[`${B_NEAR}|MAIN`], "rad etilgan yigʻish qoldiqni oʻzgartirmadi").toBe(Q_NEAR);
    expect(mid[`${B_EXP}|MAIN`]).toBe(Q_EXP);
    expect(mid[`${B_QUAR}|QUARANTINE`]).toBe(Q_QUAR);
  });
  st.saleA = a.documents!.saleNumber!;
  expect(a.fefoDeviation, "FEFO dan chetlanish yoʻq").toBe(false);

  expect(perBatch((await saleLines(c, i.b, st.saleB)).lines), "B sotuvi — UZOQ 3").toEqual([`${B_FAR}:${SOLD_B}`]);
  expect(perBatch((await saleLines(c, i.a, st.saleA)).lines), "A sotuvi — UZOQ 2, YAQIN 6").toEqual([
    `${B_FAR}:${SOLD_A - Q_NEAR}`,
    `${B_NEAR}:${Q_NEAR}`,
  ]);
  const k = await card(c, i);
  expect(k.reserved, "zahira yechildi").toBe(0);
  expect(byKey(await stock(c, i)), "yigʻilgan tovar chiqdi").toEqual({
    [`${B_FAR}|MAIN`]: Q_FAR - SOLD_B - (SOLD_A - Q_NEAR),
    [`${B_QUAR}|QUARANTINE`]: Q_QUAR,
    [`${B_EXP}|MAIN`]: Q_EXP,
  });
  expect(await debtOf(c, "customers", i, i.a), "A qarzi = sotuv").toBe(SALE_A);
  expect(await debtOf(c, "customers", i, i.b), "B qarzi = sotuv").toBe(SALE_B);
  await c.dispose();
});

test("Hisobdan chiqarish (HC, «Muddati oʻtgan»): OTGAN 4 dona — ikki marta yuborish bitta hujjat; 0 / koʻp / juda katta — rad", async () => {
  expect(st.batch[B_EXP], "OTGAN partiyasi qoldiqda (Tayyorlov)").toBeDefined();
  const c = await ceo();
  const i = await ids(c);
  const before = await writeOffs(c, i);
  const body = (qty: number, crid?: string) => ({
    zoneId: i.zones.MAIN,
    reason: "EXPIRED",
    actNo: "Z25-AKT-1",
    commission: "Ssenariy-25 komissiyasi",
    note: "Ssenariy-25: muddati oʻtgan",
    lines: [{ batchId: st.batch[B_EXP], qty }],
    ...(crid ? { clientRequestId: crid } : {}),
  });
  for (const q of [0, -1, 99_999_999_999]) rejected(await c.raw("/api/write-offs", body(q)), `HC: miqdor ${q}`);
  rejected(await c.raw("/api/write-offs", body(Q_EXP + 1)), "HC: qoldiqdan koʻp", [400, 409]);
  expect(await writeOffs(c, i), "notoʻgʻri HC yaratilmadi").toBe(before);

  const crid = uuid();
  const pair = await Promise.all([c.raw("/api/write-offs", body(Q_EXP, crid)), c.raw("/api/write-offs", body(Q_EXP, crid))]);
  atLeastOne(pair, "HC ikki marta");
  expect(await writeOffs(c, i), "bitta HC").toBe(before + 1);
  let hc = JSON.parse(pair.find(ok)!.body) as { id: number; number: string; status: string; totalCost: string | null };
  if (hc.status === "PENDING") hc = await c.post<typeof hc>(`/api/write-offs/${hc.id}/approve`);
  expect(hc.status, "CEO — darhol oʻtkazildi").toBe("POSTED");
  expect(cents(hc.totalCost), "HC tannarxi = 4 × 4 500,05").toBe(RECEIPT_2);
  st.hc = hc.number;
  expect(await stock(c, i, "&expiringWithinDays=-1"), "muddati oʻtgan qoldiq qolmadi").toEqual([]);
  expect(byKey(await stock(c, i))[`${B_EXP}|MAIN`], "OTGAN — 0 (bir marta chiqdi)").toBeUndefined();
  await c.dispose();
});

test("Qaytarish (QM): A dan YAQIN 1 dona → Karantin (ikki marta yuborish va tasdiq — bitta); sotuvga qaytmaydi; 0 va koʻp — rad", async () => {
  const c = await ceo();
  const i = await ids(c);
  const { saleId, lines } = await saleLines(c, i.a, st.saleA!);
  const near = lines.find((l) => l.batchNumber === B_NEAR)!;
  expect(near.left).toBe(Q_NEAR);
  const before = (await returnsOf(c, i, i.a)).length;
  const body = (qty: number, crid?: string) => ({
    saleId,
    note: "Ssenariy-25: muddati yaqin",
    lines: [{ saleLineId: near.saleLineId, qty, reason: "EXPIRING" }],
    ...(crid ? { clientRequestId: crid } : {}),
  });
  rejected(await c.raw("/api/customer-returns", body(0)), "QM: miqdor 0");
  rejected(await c.raw("/api/customer-returns", body(-1)), "QM: manfiy miqdor");
  rejected(await c.raw("/api/customer-returns", body(Q_NEAR + 1)), "QM: sotilgandan koʻp", [400, 409]);
  expect((await returnsOf(c, i, i.a)).length, "notoʻgʻri QM yaratilmadi").toBe(before);

  const crid = uuid();
  const pair = await Promise.all([c.raw("/api/customer-returns", body(RET_A, crid)), c.raw("/api/customer-returns", body(RET_A, crid))]);
  atLeastOne(pair, "QM ikki marta");
  const qms = (await returnsOf(c, i, i.a)).filter((q) => q.status !== "REJECTED" && q.status !== "CANCELLED");
  expect(qms.length, "bitta QM").toBe(before + 1);
  const qm = qms.find((q) => q.status === "PENDING" || q.status === "POSTED")!;
  if (qm.status === "PENDING") {
    const c2 = await ceo();
    atLeastOne(
      await Promise.all([c.raw(`/api/customer-returns/${qm.id}/approve`), c2.raw(`/api/customer-returns/${qm.id}/approve`)]),
      "QM tasdiq ikki marta",
    );
    await c2.dispose();
  }
  const posted = (await returnsOf(c, i, i.a)).filter((q) => q.status === "POSTED");
  expect(
    posted.map((q) => cents(q.total)),
    "bitta oʻtkazilgan QM — sotuv narxida",
  ).toEqual([RET_SUM]);
  st.qm = (await c.get<{ number: string }>(`/api/customer-returns/${posted[0]!.id}`)).number;
  const rows = byKey(await stock(c, i));
  expect(rows[`${B_NEAR}|QUARANTINE`], "qaytgan YAQIN — Karantinda, 1 dona (bir marta)").toBe(RET_A);
  expect(rows[`${B_NEAR}|MAIN`], "Asosiy zonaga qaytmadi").toBeUndefined();
  const sellable = await stock(c, i, "&sellableOnly=true");
  expect(
    sellable.map((r) => `${r.batchNumber}|${r.zoneType}`),
    "sotuvga ochiq — faqat UZOQ",
  ).toEqual([`${B_FAR}|MAIN`]);
  expect((await card(c, i)).available, "qaytgan tovar sotuvga mavjud emas").toBe(FINAL[`${B_FAR}|MAIN`]);
  expect((await saleLines(c, i.a, st.saleA!)).lines.find((l) => l.batchNumber === B_NEAR)?.left, "qaytarishga qoldi 5").toBe(
    Q_NEAR - RET_A,
  );
  expect(await debtOf(c, "customers", i, i.a), "A qarzi = sotuv − qaytarish").toBe(DEBT_A);
  await c.dispose();
});

test("Taʼminotchiga qaytarish (QY): Karantindan KARANTIN 2 dona (ikki marta — bitta), YB qarzi kamayadi; B qisman toʻlaydi (ikki marta — bitta)", async () => {
  const c = await ceo();
  const i = await ids(c);
  const receipts = await receiptsOf(c, i);
  const receiptId = (
    await Promise.all(
      receipts.map(async (r) => ({
        r,
        rows: await c.get<{ batchNumber: string }[]>(`/api/supplier-returns/receipt-stock?receiptId=${r.id}`),
      })),
    )
  ).find((x) => x.rows.some((y) => y.batchNumber === B_QUAR))?.r.id;
  expect(receiptId, "KARANTIN partiyasi kirimi").toBeTruthy();
  const before = (await supplierReturns(c, i)).length;
  const body = (qty: number, crid?: string) => ({
    receiptId,
    zoneId: i.zones.QUARANTINE,
    reason: "EXPIRING",
    note: "Ssenariy-25",
    lines: [{ batchId: st.batch[B_QUAR], qty }],
    ...(crid ? { clientRequestId: crid } : {}),
  });
  rejected(await c.raw("/api/supplier-returns", body(0)), "QY: miqdor 0");
  rejected(await c.raw("/api/supplier-returns", body(Q_QUAR + 1)), "QY: qoldiqdan koʻp", [400, 409]);
  expect((await supplierReturns(c, i)).length, "notoʻgʻri QY yaratilmadi").toBe(before);
  const crid = uuid();
  atLeastOne(
    await Promise.all([c.raw("/api/supplier-returns", body(QY_QTY, crid)), c.raw("/api/supplier-returns", body(QY_QTY, crid))]),
    "QY ikki marta",
  );
  const qys = await supplierReturns(c, i);
  expect(qys.length, "bitta QY").toBe(before + 1);
  const found = qys.find((q) => q.status !== "REJECTED" && q.status !== "CANCELLED");
  expect(found, `yangi QY — ${JSON.stringify(qys)}`).toBeTruthy();
  let qy = found!;
  if (qy.status === "PENDING") qy = await c.post<Qy>(`/api/supplier-returns/${qy.id}/approve`);
  expect(qy.status).toBe("POSTED");
  expect(cents(qy.totalAmount), "QY summasi — kirim narxida").toBe(QY_SUM);
  st.qy = qy.number;
  expect(byKey(await stock(c, i))[`${B_QUAR}|QUARANTINE`], "Karantinda 1 dona qoldi").toBe(Q_QUAR - QY_QTY);

  // B toʻlovi: «10 000,05» — boʻsh joy va vergul bilan; «Oʻtkazish» ikki marta (parallel)
  const pay = await c.post<{ id: number; amount: string }>("/api/payments/customer", {
    branchId: i.branch,
    customerId: i.b,
    accountId: i.kassa,
    amount: "10 000,05",
  });
  expect(cents(pay.amount)).toBe(PAY_B);
  atLeastOne(
    await Promise.all([c.raw(`/api/payments/customer/${pay.id}/post`, {}), c.raw(`/api/payments/customer/${pay.id}/post`, {})]),
    "MT «Oʻtkazish» ikki marta",
  );
  await c.dispose();
});

test("SOLISHTIRISH (API, tiyinigacha): qoldiq = jurnal (partiya × zona, partiya, mahsulot), qarzlar = hujjatlar − toʻlovlar = akt = hisobot, kassa, savdo va tannarx", async () => {
  test.setTimeout(180_000);
  const c = await ceo();
  const i = await ids(c);
  const d = today();

  // 1) Qoldiq: /api/stock = yakuniy kutilgan
  const rows = await stock(c, i);
  expect(byKey(rows), "yakuniy qoldiq (partiya × zona)").toEqual(FINAL);
  expect(
    rows.reduce((s, r) => s + r.reserved, 0),
    "zahira qolmadi",
  ).toBe(0);

  // 2) Har partiya × zona: partiya kartasi qoldigʻi = jurnal yigʻindisi = oxirgi «qoldiq»; partiya boʻyicha — barcha zonalar.
  // Harakat boʻlgan juftliklar: qabul → RECEIVING, oʻtkazish → MAIN/QUARANTINE, yigʻish → SHIPPING, QM → QUARANTINE. 404 — xato.
  const touched: Record<string, string[]> = {
    [B_FAR]: ["RECEIVING", "MAIN", "SHIPPING"],
    [B_NEAR]: ["RECEIVING", "MAIN", "SHIPPING", "QUARANTINE"],
    [B_QUAR]: ["RECEIVING", "QUARANTINE"],
    [B_EXP]: ["RECEIVING", "MAIN"],
  };
  expect(Object.keys(st.batch).sort(), "Tayyorlovdagi partiyalar").toEqual(Object.keys(touched).sort());
  const perBatchJournal: Record<string, number> = {};
  const docs: Record<string, string[]> = {};
  for (const [batch, types] of Object.entries(touched)) {
    for (const type of types) {
      const r = await c.rawGet(`/api/stock/batch?batchId=${st.batch[batch]}&zoneId=${i.zones[type]}`);
      expect(r.status, `partiya kartasi ${batch}|${type}: ${info([r])}`).toBe(200);
      const bc = JSON.parse(r.body) as BatchCard;
      const sum = bc.moves.reduce((s, m) => s + m.qty, 0);
      expect(sum, `${batch}|${type}: jurnal yigʻindisi = qoldiq`).toBe(bc.qty);
      if (bc.moves.length) expect(bc.moves[0]!.balance, `${batch}|${type}: oxirgi harakatdagi qoldiq`).toBe(bc.qty);
      expect(bc.qty, `${batch}|${type}: /api/stock bilan teng`).toBe(FINAL[`${batch}|${type}`] ?? 0);
      expect(bc.reserved).toBe(0);
      if (type === "QUARANTINE" || bc.expired) expect(bc.available, `${batch}|${type}: sotuvga yopiq`).toBe(0);
      perBatchJournal[batch] = (perBatchJournal[batch] ?? 0) + sum;
      for (const m of bc.moves) (docs[`${batch}|${type}`] ??= []).push(`${m.docNumber}:${m.qty}`);
    }
  }
  expect(perBatchJournal, "partiya boʻyicha jurnal = yakuniy qoldiq").toEqual({
    [B_FAR]: FINAL[`${B_FAR}|MAIN`],
    [B_NEAR]: RET_A,
    [B_QUAR]: Q_QUAR - QY_QTY,
    [B_EXP]: 0,
  });
  expect(st.hc, "HC oʻtgan").toBeDefined();
  expect(docs[`${B_EXP}|MAIN`], "OTGAN: HC jurnalda bir marta (−4)").toContain(`${st.hc}:${-Q_EXP}`);
  expect(docs[`${B_NEAR}|QUARANTINE`], "YAQIN: QM Karantinga +1").toContain(`${st.qm}:${RET_A}`);
  expect(docs[`${B_QUAR}|QUARANTINE`], "KARANTIN: QY −2").toContain(`${st.qy}:${-QY_QTY}`);
  for (const [k, list] of Object.entries(docs)) {
    const uniq = new Set(list);
    expect(uniq.size, `${k}: har hujjat jurnalga bir marta — ${list.join(", ")}`).toBe(list.length);
  }

  // 3) Mahsulot kartasi: jami = harakatlar yigʻindisi = /api/stock
  const k = await card(c, i);
  const total = Object.values(FINAL).reduce((s, q) => s + q, 0);
  expect(k.total, "kartochka jami").toBe(total);
  expect(
    k.moves.reduce((s, m) => s + m.in - m.out, 0),
    "kartochka: jurnal yigʻindisi",
  ).toBe(k.total);
  expect(k.available, "sotuvga mavjud — faqat UZOQ").toBe(FINAL[`${B_FAR}|MAIN`]);

  // 4) Ombor qiymati (tannarxda) = Σ qoldiq × partiya tannarxi
  const value = rows.reduce((s, r) => s + cents(r.costSum), 0n);
  expect(value, "ombor qiymati").toBe(C_FAR * BigInt(FINAL[`${B_FAR}|MAIN`]!) + C_NEAR * BigInt(RET_A) + C_QUAR * BigInt(Q_QUAR - QY_QTY));

  // 5) Mijoz qarzi = hujjatlar − toʻlovlar: akt sverka = qarz hisoboti
  type Act = { opening: string; closing: string; debitTotal: string; creditTotal: string; lines: { debit: string; credit: string }[] };
  for (const [id, sale, credit, debt, name] of [
    [i.a, SALE_A, RET_SUM, DEBT_A, "A"],
    [i.b, SALE_B, PAY_B, DEBT_B, "B"],
  ] as const) {
    const act = await c.get<Act>(`/api/debts/customers/${id}/act?branchId=${i.branch}&from=${RUN_DAY}&to=${d}`);
    const dr = act.lines.reduce((s, l) => s + cents(l.debit), 0n);
    const cr = act.lines.reduce((s, l) => s + cents(l.credit), 0n);
    expect(cents(act.opening), `${name}: boshlangʻich`).toBe(0n);
    expect(dr, `${name}: akt debet qatorlari = jami`).toBe(cents(act.debitTotal));
    expect(cr, `${name}: akt kredit qatorlari = jami`).toBe(cents(act.creditTotal));
    expect(cents(act.debitTotal), `${name}: sotuv`).toBe(sale);
    expect(cents(act.creditTotal), `${name}: qaytarish / toʻlov`).toBe(credit);
    expect(cents(act.closing), `${name}: yakuniy = debet − kredit`).toBe(dr - cr);
    expect(cents(act.closing), `${name}: qarz`).toBe(debt);
    expect(await debtOf(c, "customers", i, id), `${name}: qarz hisoboti = akt`).toBe(debt);
  }

  // 6) YB qarzi = kirimlar − QY
  expect(await debtOf(c, "suppliers", i, i.supplier), "YB qarzi").toBe(RECEIPT_1 + RECEIPT_2 - QY_SUM);

  // 7) Kassa = tushum − chiqim
  type Statement = { opening: string; income: string; expense: string; closing: string; moves: { amount: string }[] };
  const stt = await c.get<Statement>(`/api/money-accounts/${i.kassa}/statement?from=${RUN_DAY}&to=${d}`);
  expect(cents(stt.income), "kassa tushumi — bitta MT").toBe(PAY_B);
  expect(cents(stt.expense)).toBe(0n);
  expect(stt.moves.length, "MT kassaga bir marta").toBe(1);
  expect(cents(stt.closing)).toBe(cents(stt.opening) + PAY_B - 0n);
  const bal = (await c.get<{ id: number; balance: string }[]>(`/api/money-accounts?branchId=${i.branch}`)).find((x) => x.id === i.kassa);
  expect(cents(bal?.balance), "kassa qoldigʻi = koʻchirma").toBe(cents(stt.closing));

  // 8) Savdo hisoboti: savdo, qaytarish, sof; tannarx — FEFO partiyalari boʻyicha (QQS toʻlovchi filialda QQSsiz, qator boʻyicha)
  type Row = { name: string; sales: string; returns: string; net: string; cost: string | null };
  const rep = await c.get<{ rows: Row[] }>(`/api/reports/sales?branchId=${i.branch}&from=${RUN_DAY}&to=${d}&groupBy=CUSTOMER`);
  const lineCost = (cost: bigint, qty: number) => (i.vatPayer ? exVat(cost * BigInt(qty)) : cost * BigInt(qty));
  for (const [name, sale, ret, cost] of [
    [CUST_A.name, SALE_A, RET_SUM, lineCost(C_NEAR, Q_NEAR) + lineCost(C_FAR, SOLD_A - Q_NEAR) - lineCost(C_NEAR, RET_A)],
    [CUST_B.name, SALE_B, 0n, lineCost(C_FAR, SOLD_B)],
  ] as const) {
    const r = rep.rows.find((x) => x.name === name);
    expect(r, `savdo hisobotida ${name}`).toBeTruthy();
    expect(cents(r!.sales), `${name}: savdo`).toBe(sale);
    expect(cents(r!.returns), `${name}: qaytarish`).toBe(ret);
    expect(cents(r!.net), `${name}: sof savdo`).toBe(sale - ret);
    expect(cents(r!.cost), `${name}: tannarx — FEFO partiyalari narxida`).toBe(cost);
  }
  await c.dispose();
});

test("UI: «Mijozlar qarzi» sahifasida A va B qarzi — hujjatlar bilan bir xil", async ({ page }) => {
  await loginAs(page, process.env.E2E_CEO_LOGIN ?? "ceo", "Yangi-CEO-parol-2026");
  await page.goto("/debts/customers");
  await page.getByRole("main").getByRole("searchbox", { name: "Qidirish" }).fill("Zz-25");
  for (const [name, debt] of [
    [CUST_A.name, DEBT_A],
    [CUST_B.name, DEBT_B],
  ] as const) {
    await expect(page.getByRole("row").filter({ hasText: name }).first(), name).toContainText(money(debt));
  }
});

test("Mahsulot kartasi: «Mavjud» = sotsa boʻladigan qoldiq (muddati oʻtgan va Karantin sanalmaydi) — buyurtma va partiya kartasi bilan bir xil", async () => {
  expect(st.cardAvailable, "Tayyorlov oʻtgan").toBeDefined();
  // Kirimdan keyin: UZOQ 10 + YAQIN 6 sotuvga ochiq; KARANTIN 3 (yopiq zona) va OTGAN 4 (muddati oʻtgan, SPEC 301) — sotilmaydi.
  // Buyurtma (line.available) 16 koʻrsatadi, partiya kartasi (/api/stock/batch) OTGAN uchun available = 0 — kartochka ham shunday boʻlishi kerak.
  expect(st.cardAvailable, "/api/stock/product-card «available» — muddati oʻtgan partiyasiz").toBe(Q_FAR + Q_NEAR);
});
