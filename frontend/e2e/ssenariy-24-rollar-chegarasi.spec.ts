import { expect, test, type Locator, type Page } from "@playwright/test";
import { as, ceo, cents, ean13, flag, plain, today, type Api, type Raw } from "./kochirish";
import { loginAs } from "./login";
import { RUN_DAY } from "./run-day";

/**
 * Sinovchi xodim — 24-ssenariy: «Rollar chegarasi — birinchi ish kuni». 3-yanvardan xodimlar haqiqiy rollarida ishlaydi:
 * har asosiy rol (Xarid, Ombor mudiri, Yigʻuvchi, Markirovkachi, Operator, Haydovchi, Kassir, Buxgalter, Filial rahbari)
 *
 *  (a) oʻz ishini bajaradi — zanjir: kirim (Xarid → Ombor mudiri qabul → Buxgalter oʻtkazadi) → buyurtma (Operator) → yigʻish →
 *      reys (Ombor mudiri) → yetkazish (Haydovchi, naqd) → haydovchidan pul (Kassir, mijoz qisman toʻlamagan) → toʻlov (Kassir)
 *      → chiqim → kassa kunini yopish (Kassir, UI, «Kunni yopish» ikki marta) → tasdiq (Direktor);
 *  (b) oʻziga tegishli boʻlmagan amalni API da qila OLMAYDI — 403 (operator kassani yopa olmaydi, kassir narx hujjatini
 *      tasdiqlay olmaydi, Filial rahbari va Buxgalter kassa yopilishini tasdiqlay olmaydi…); tannarx huquqi yoʻqlarga
 *      (Haydovchi, Ombor mudiri, Operator) javobda tannarx yoʻq;
 *  (c) boshqa filial hujjatini id bilan ocha va oʻzgartira olmaydi (kirim, buyurtma, toʻlov, kassa koʻchirmasi, roʻyxatlar);
 *  (d) ruxsatsiz sahifa URL bilan ochilsa — UI «Ruxsat yoʻq»;
 *  (e) SOLISHTIRISH (tiyinigacha): qoldiq = jurnal; mijoz qarzi = hujjatlar − toʻlovlar = akt = hisobot; kassa = tushum − chiqim.
 *
 * Kutilgan ruxsatlar — standart «Rollar matritsasi» (migratsiyalar). «Yangi imkoniyatlar» kaliti OʻCHIQ (standart).
 * Faqat `first-run` kerak (CEO, «Paracetamol E2E») — CI da «pul» guruhida (xodimlar chegarasi, playwright.config.ts).
 * Nomlar «Zz-24 …», ikki alohida filial (oʻz va «begona»).
 */
test.describe.configure({ mode: "serial" });

const PASSWORD = "Rol-parol-2026";
const TEMP_PASSWORD = "Vaqtincha-parol-2026";
const BRANCH = { code: "ZZR", name: "Zz-24 Rollar filiali", tin: "310249990" };
const OTHER = { code: "ZZB", name: "Zz-24 Begona filiali", tin: "310249991" };
const WH = "Zz-24 ombor";
const WH_O = "Zz-24 begona ombor";
const KASSA = "Zz-24 kassa";
const KASSA_O = "Zz-24 begona kassa";
const PLATE = "01 S 524 SA";

type Person = { login: string; first: string; last: string; roleCode: string; phone: string };
const BUYER: Person = { login: "buyer.s24", first: "Xurshid", last: "Rolov", roleCode: "PURCHASER", phone: "918770241" };
const KEEPER: Person = { login: "keeper.s24", first: "Bahrom", last: "Rolov", roleCode: "WAREHOUSE_MANAGER", phone: "918770242" };
const PICKER: Person = { login: "picker.s24", first: "Sanjar", last: "Rolov", roleCode: "PICKER", phone: "918770243" };
const MARKER: Person = { login: "marker.s24", first: "Zilola", last: "Rolova", roleCode: "MARKER", phone: "918770244" };
const OPERATOR: Person = { login: "operator.s24", first: "Olim", last: "Rolov", roleCode: "OPERATOR", phone: "918770245" };
const DRIVER: Person = { login: "driver.s24", first: "Dilshod", last: "Rolov", roleCode: "DRIVER", phone: "918770246" };
const CASHIER: Person = { login: "cashier.s24", first: "Kamola", last: "Rolova", roleCode: "CASHIER", phone: "918770247" };
const ACCOUNTANT: Person = { login: "accountant.s24", first: "Barno", last: "Rolova", roleCode: "ACCOUNTANT", phone: "918770248" };
const MANAGER: Person = { login: "manager.s24", first: "Farhod", last: "Rolov", roleCode: "BRANCH_MANAGER", phone: "918770249" };
const STAFF = [BUYER, KEEPER, PICKER, MARKER, OPERATOR, DRIVER, CASHIER, ACCOUNTANT, MANAGER];

const PRODUCT = { name: "Zz-24 Kapsula 250 mg", barcode: ean13("478024000001") };
const CUSTOMER = { tin: "310240001", name: "Zz-24 Dorixona" };
const SUPPLIER = { tin: "310240011", name: "Zz-24 Taʼminotchi" };
const BATCH = "Z24-1";
const BATCH_O = "Z24-O";

// ===== Kutilgan raqamlar (tiyin / dona) =====
const IN = 20;
const COST = 654_321n; // 6 543,21 — tannarx (huquqsizlarga koʻrinmasligi kerak)
const RECEIPT = COST * BigInt(IN); // 130 864,20
const PRICE = 987_655n; // 9 876,55
const SOLD = 7;
const SALE = PRICE * BigInt(SOLD); // 69 135,85 — haydovchi naqd olgan
const UNPAID = 1_000_005n; // 10 000,05 — kassirga kam topshirildi: mijoz toʻlamagan
const MT_TRIP = SALE - UNPAID; // 59 135,80 — haydovchidan kassaga
const PAY = 600_003n; // 6 000,03 — mijoz kassaga qisman toʻlaydi
const EXPENSE = 123_456n; // 1 234,56 — kassa chiqimi
const DEBT_END = UNPAID - PAY; // 4 000,02
const CASH_IN = MT_TRIP + PAY; // 65 135,83
const CASH_END = CASH_IN - EXPENSE; // 63 901,27

const PNG = Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==", "base64");

function money(c: bigint): string {
  const a = c < 0n ? -c : c;
  const int = (a / 100n).toString().replace(/\B(?=(\d{3})+(?!\d))/g, "\u00a0");
  return `${c < 0n ? "-" : ""}${int},${(a % 100n).toString().padStart(2, "0")}`;
}
function field(page: Page | Locator, label: string) {
  const escaped = label.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  return page.getByLabel(new RegExp(`^${escaped}\\s*\\*?$`));
}

// ===== API yordamchilari =====
type Ids = {
  branch: number;
  other: number;
  wh: number;
  zone: number;
  whO: number;
  zoneO: number;
  kassa: number;
  kassaO: number;
  product: number;
  customer: number;
  supplier: number;
};
type Warehouse = { id: number; name: string; zones: { id: number; type: string }[] };
async function ids(a: Api): Promise<Ids> {
  const bs = await a.get<{ id: number; name: string }[]>("/api/branches");
  const branch = bs.find((b) => b.name === BRANCH.name)?.id;
  const other = bs.find((b) => b.name === OTHER.name)?.id;
  expect(branch && other, "ssenariy-24 filiallari").toBeTruthy();
  const wh = (await a.get<Warehouse[]>(`/api/warehouses?branchId=${branch}`)).find((w) => w.name === WH)!;
  const whO = (await a.get<Warehouse[]>(`/api/warehouses?branchId=${other}`)).find((w) => w.name === WH_O)!;
  const acc = async (b: number, name: string) =>
    (await a.get<{ id: number; name: string }[]>(`/api/money-accounts?branchId=${b}`)).find((x) => x.name === name)!.id;
  const cps = async (role: string, tin: string) =>
    (await a.get<{ items: { id: number; tin: string }[] }>(`/api/counterparties?role=${role}&q=Zz-24&size=50`)).items.find(
      (x) => x.tin === tin,
    )!.id;
  const p = (await a.get<{ items: { id: number; name: string }[] }>(`/api/products?q=${encodeURIComponent(PRODUCT.name)}`)).items;
  return {
    branch: branch!,
    other: other!,
    wh: wh.id,
    zone: wh.zones.find((z) => z.type === "MAIN")!.id,
    whO: whO.id,
    zoneO: whO.zones.find((z) => z.type === "MAIN")!.id,
    kassa: await acc(branch!, KASSA),
    kassaO: await acc(other!, KASSA_O),
    product: p.find((x) => x.name === PRODUCT.name)!.id,
    customer: await cps("CUSTOMER", CUSTOMER.tin),
    supplier: await cps("SUPPLIER", SUPPLIER.tin),
  };
}

type Order = { id: number; number: string; status: string; total: string; lines: { id: number }[] };
type Receipt = { id: number; number: string; status: string; lines: { id: number }[] };
type Payment = { id: number; number: string; amount: string; status: string };
type StockRow = { batchNumber: string; warehouse?: string; qty: number; reserved: number; cost: string | null; costSum?: string | null };

const ok = (r: Raw) => r.status >= 200 && r.status < 300;
const info = (r: Raw) => `${r.status} ${r.body.slice(0, 300)}`;

/** Rol ruxsatlari (xato matnida koʻrsatish uchun). */
async function perms(a: Api): Promise<string> {
  const me = await a.get<{ role: { code: string }; permissions: string[] }>("/api/auth/me");
  return `${me.role.code}: ${me.permissions.join(" ")}`;
}

/** (b) Ruxsatsiz amal — aniq 403 (boshqa 4xx ham emas: ruxsat tekshiruvi holatdan oldin). */
function forbidden(r: Raw, what: string, role: string) {
  expect(r.status, `${what} — 403 boʻlishi kerak: ${info(r)} | ${role}`).toBe(403);
}
/**
 * (c) Begona filial hujjati — faqat 403 yoki 404 (boshqa 4xx — holat/tana xatosi, devor emas: soʻrov oʻz filialida muvaffaqiyatli
 * boʻladigan holatdagi hujjatga toʻliq tana bilan yuboriladi); javobda hujjat raqami yoʻq.
 */
function walled(r: Raw, what: string, secret?: string) {
  expect([403, 404], `${what} — begona filial: 403/404 boʻlishi kerak — ${info(r)}`).toContain(r.status);
  if (secret) expect(r.body, `${what} — javobda begona hujjat raqami yoʻq`).not.toContain(secret);
}
/** (c) Begona filial roʻyxati — 4xx yoki 200 boʻlsa ham begona maʼlumot yoʻq. */
function noLeak(r: Raw, what: string, secrets: string[]) {
  expect(r.status, `${what}: 500 emas — ${info(r)}`).toBeLessThan(500);
  if (ok(r)) for (const s of secrets) expect(r.body, `${what}: javobda begona «${s}» boʻlmasligi kerak — ${info(r)}`).not.toContain(s);
}
/** Tannarx sizmasligi: javobda tannarx qiymati yoʻq, `cost*` maydonlari boʻsh. */
function noCost(body: string, what: string) {
  for (const s of [plain(COST), plain(RECEIPT)]) expect(body, `${what}: tannarx «${s}» koʻrinmasligi kerak`).not.toContain(s);
  expect(body, `${what}: cost maydonlari boʻsh`).not.toMatch(/"(cost|avgCost|costSum|costPrice|purchasePrice)"\s*:\s*"?\d/);
}

type Card = { total: number; moves: { docType: string; in: number; out: number }[] };
const card = (a: Api, i: Ids) => a.get<Card>(`/api/stock/product-card/${i.product}?branchId=${i.branch}`);
type Buckets = { debt: string; advance: string };
async function debtOf(a: Api, side: "customers" | "suppliers", i: Ids, id: number) {
  const rows = (await a.get<{ rows: { counterpartyId: number; buckets: Buckets }[] }>(`/api/debts/${side}?branchId=${i.branch}`)).rows;
  const b = rows.find((r) => r.counterpartyId === id)?.buckets;
  return cents(b?.debt) - cents(b?.advance);
}
const balance = async (a: Api, b: number, acc: number) =>
  cents((await a.get<{ id: number; balance: string }[]>(`/api/money-accounts?branchId=${b}`)).find((x) => x.id === acc)?.balance);

/** Testlar orasidagi holat (serial). */
const st: {
  receipt?: number;
  receiptNo?: string;
  priceChange?: number;
  order?: number;
  trip?: number;
  stop?: number;
  close?: number;
  oReceiptDraft?: Receipt;
  oReceiptPosted?: Receipt;
  oOrder?: Order;
  oOrderQueued?: Order;
  oStock?: number;
  oReceiptAccepted?: Receipt;
  oPayment?: Payment;
} = {};

// =====================================================================================================================

test("Tayyorlov (CEO, API): 2 filial (oʻz + begona), xodimlar (9 rol), mashina, zona, mahsulot, mijoz, YB, narx; begona filialda hujjatlar", async () => {
  test.setTimeout(240_000);
  const c = await ceo();
  expect(await flag(c), "«Yangi imkoniyatlar» — oʻchiq (standart)").toBe(false);
  const made: Record<string, { branch: number; kassa: number }> = {};
  for (const [b, wh, kassa] of [
    [BRANCH, WH, KASSA],
    [OTHER, WH_O, KASSA_O],
  ] as const) {
    const id = (
      await c.post<{ id: number }>("/api/branches", {
        code: b.code,
        name: b.name,
        legalName: `${b.name} MChJ`,
        tin: b.tin,
        address: "Sinov koʻchasi 24",
      })
    ).id;
    await c.post("/api/warehouses", { branchId: id, name: wh, address: "Sinov koʻchasi 24" });
    const k = await c.post<{ id: number }>("/api/money-accounts", { branchId: id, kind: "CASH", name: kassa });
    made[b.code] = { branch: id, kassa: k.id };
  }
  const { branch, kassa } = made[BRANCH.code]!;
  const emp: Record<string, number> = {};
  for (const { first, last, ...e } of STAFF) {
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
  const zone = await c.post<{ id: number }>("/api/sales-zones", { branchId: branch, name: "Zz-24 zona" });
  await c.post(`/api/sales-zones/${zone.id}/owner`, { employeeId: emp[OPERATOR.login] });
  const zoneO = await c.post<{ id: number }>("/api/sales-zones", { branchId: made[OTHER.code]!.branch, name: "Zz-24 begona zona" });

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
  await c.post("/api/counterparties", { ...CUSTOMER, customer: true, supplier: false, kind: "PHARMACY" });
  await c.post("/api/counterparties", { ...SUPPLIER, customer: false, supplier: true });
  const i = await ids(c);
  await c.post(
    `/api/counterparties/${i.customer}/terms/${i.branch}`,
    { creditLimit: "10000000.00", paymentDays: 10, salesZoneId: zone.id },
    "put",
  );
  await c.post(
    `/api/counterparties/${i.customer}/terms/${i.other}`,
    { creditLimit: "10000000.00", paymentDays: 10, salesZoneId: zoneO.id },
    "put",
  );
  const base = (await c.get<{ id: number; base: boolean }[]>("/api/price-types")).find((x) => x.base)!.id;
  for (const b of [i.branch, i.other]) {
    const no = await c.post<{ id: number }>("/api/price-changes", {
      branchId: b,
      effectiveFrom: today(),
      note: "Ssenariy-24",
      lines: [{ productId: i.product, priceTypeId: base, newPrice: plain(PRICE) }],
    });
    await c.post(`/api/price-changes/${no.id}/submit`, {});
    if (b === i.branch) st.priceChange = no.id;
  }

  // Begona filial: oʻtkazilgan kirim (qoldiq bor), qabul qilinmagan kirim qoralamasi, buyurtma qoralamasi, toʻlov qoralamasi
  const receipt = (n: string, qty: number, batch: string) =>
    c.post<Receipt>("/api/receipts", {
      warehouseId: i.whO,
      supplierId: i.supplier,
      receiptDate: today(),
      invoiceNumber: n,
      paymentType: "TRANSFER",
      prepaid: false,
      lines: [
        { productId: i.product, batchNumber: batch, expiryDate: "2030-06-30", zoneId: i.zoneO, qty, bonusQty: 0, price: plain(COST) },
      ],
    });
  const posted = await receipt("Z24-B-1", 5, BATCH_O);
  await c.post(`/api/receipts/${posted.id}/accept`, { lines: posted.lines.map((l) => ({ lineId: l.id, receivedQty: 5, damagedQty: 0 })) });
  await c.post(`/api/receipts/${posted.id}/post`, { resolution: null });
  st.oReceiptPosted = await c.get<Receipt>(`/api/receipts/${posted.id}`);
  st.oReceiptDraft = await receipt("Z24-B-2", 3, `${BATCH_O}2`);
  const accepted = await receipt("Z24-B-3", 2, `${BATCH_O}3`);
  await c.post(`/api/receipts/${accepted.id}/accept`, {
    lines: accepted.lines.map((l) => ({ lineId: l.id, receivedQty: 2, damagedQty: 0 })),
  });
  st.oReceiptAccepted = await c.get<Receipt>(`/api/receipts/${accepted.id}`);
  expect(st.oReceiptAccepted.status, "begona kirim — qabul qilingan, oʻtkazilmagan").not.toBe("POSTED");
  st.oOrder = await c.post<Order>("/api/orders", {
    warehouseId: i.whO,
    customerId: i.customer,
    deliveryType: "PICKUP",
    paymentType: "TRANSFER",
    lines: [{ productId: i.product, qty: 1 }],
  });
  // Navbatdagi begona buyurtma (ombor mudiri «vaqt» beradigan holat)
  const q = await c.post<Order>("/api/orders", {
    warehouseId: i.whO,
    customerId: i.customer,
    deliveryType: "PICKUP",
    paymentType: "TRANSFER",
    lines: [{ productId: i.product, qty: 1 }],
  });
  let qo = await c.post<Order>(`/api/orders/${q.id}/submit`, {});
  if (qo.status === "PENDING_APPROVAL") qo = await c.post<Order>(`/api/orders/${q.id}/approve`, {});
  expect(qo.status, "begona buyurtma navbatda").toBe("QUEUED");
  st.oOrderQueued = qo;
  st.oPayment = await c.post<Payment>("/api/payments/customer", {
    branchId: i.other,
    customerId: i.customer,
    accountId: i.kassaO,
    amount: "1 000,00",
  });
  expect(st.oPayment.status, "begona filial toʻlovi — qoralama").toBe("DRAFT");
  // Begona filial qoldigʻi (oʻtkazilgan + qabul qilingan kirim) — (c) urinishlaridan keyin oʻzgarmasligi kerak
  st.oStock = (await c.get<Card>(`/api/stock/product-card/${i.product}?branchId=${i.other}`)).total;
  await c.dispose();
});

test("(a) Kirim: Xarid qoralama → Ombor mudiri qabul qiladi (tannarxni koʻrmaydi) → Buxgalter «Oʻtkazish» ikki marta — bitta; (b) har biri boshqasining qadamini qila olmaydi", async () => {
  const c = await ceo();
  const i = await ids(c);
  const buyer = await as(BUYER.login, PASSWORD);
  const keeper = await as(KEEPER.login, PASSWORD);
  const acc = await as(ACCOUNTANT.login, PASSWORD);
  const kr = await buyer.post<Receipt>("/api/receipts", {
    warehouseId: i.wh,
    supplierId: i.supplier,
    receiptDate: today(),
    invoiceNumber: "Z24-F-1",
    paymentType: "TRANSFER",
    prepaid: false,
    lines: [
      { productId: i.product, batchNumber: BATCH, expiryDate: "2030-06-30", zoneId: i.zone, qty: IN, bonusQty: 0, price: plain(COST) },
    ],
  });
  st.receipt = kr.id;
  st.receiptNo = kr.number;
  const acceptBody = { lines: kr.lines.map((l) => ({ lineId: l.id, receivedQty: IN, damagedQty: 0 })) };

  // (b) Xarid qabul qila olmaydi, Buxgalter qabul qila olmaydi, Ombor mudiri oʻtkaza olmaydi
  forbidden(await buyer.raw(`/api/receipts/${kr.id}/accept`, acceptBody), "Xarid kirimni qabul qiladi", await perms(buyer));
  forbidden(await acc.raw(`/api/receipts/${kr.id}/accept`, acceptBody), "Buxgalter kirimni qabul qiladi", await perms(acc));

  // Ombor mudiri koʻradi — tannarxsiz
  const seen = await keeper.rawGet(`/api/receipts/${kr.id}`);
  expect(seen.status, info(seen)).toBe(200);
  noCost(seen.body, "Ombor mudiri: kirim hujjati");
  await keeper.post(`/api/receipts/${kr.id}/accept`, acceptBody);
  forbidden(await keeper.raw(`/api/receipts/${kr.id}/post`, { resolution: null }), "Ombor mudiri kirimni oʻtkazadi", await perms(keeper));
  forbidden(await buyer.raw(`/api/receipts/${kr.id}/post`, { resolution: null }), "Xarid kirimni oʻtkazadi", await perms(buyer));

  // Buxgalter — ikki marta bosish (parallel)
  const pair = await Promise.all([
    acc.raw(`/api/receipts/${kr.id}/post`, { resolution: null }),
    acc.raw(`/api/receipts/${kr.id}/post`, { resolution: null }),
  ]);
  expect(pair.some(ok), `kamida bittasi oʻtadi: ${pair.map(info).join(" | ")}`).toBe(true);
  expect(Math.max(...pair.map((r) => r.status)), `500 emas: ${pair.map(info).join(" | ")}`).toBeLessThan(500);
  expect((await c.get<Receipt>(`/api/receipts/${kr.id}`)).status).toBe("POSTED");
  const k = await card(c, i);
  expect(k.total, "qoldiq 20 (ikki baravar emas)").toBe(IN);
  expect(await debtOf(c, "suppliers", i, i.supplier), "YB qarzi = kirim (bir marta)").toBe(RECEIPT);

  // Tannarx: Ombor mudiri va Operator qoldiqlar roʻyxatida — yoʻq; Buxgalter va Filial rahbari — bor (huquqi bor)
  const op = await as(OPERATOR.login, PASSWORD);
  for (const [who, a] of [
    ["Ombor mudiri", keeper],
    ["Operator", op],
  ] as const) {
    const r = await a.rawGet(`/api/stock?branchId=${i.branch}&size=200`);
    expect(r.status, `${who}: qoldiqlar ${info(r)}`).toBe(200);
    const rows = (JSON.parse(r.body) as { items: StockRow[] }).items.filter((x) => x.qty > 0);
    expect(rows.length, `${who}: qoldiq koʻrinadi`).toBeGreaterThan(0);
    for (const row of rows) expect([row.cost ?? null, row.costSum ?? null], `${who}: tannarx yuborilmaydi`).toEqual([null, null]);
    noCost(r.body, `${who}: /api/stock`);
  }
  const mg = await as(MANAGER.login, PASSWORD);
  const mr = (await mg.get<{ items: StockRow[] }>(`/api/stock?branchId=${i.branch}&size=200`)).items.filter((x) => x.qty > 0);
  expect(cents(mr[0]?.cost), "Filial rahbari tannarxni koʻradi (huquqi bor)").toBe(COST);
  for (const x of [buyer, keeper, acc, op, mg, c]) await x.dispose();
});

test("(a) Buyurtma → yigʻish → reys → yetkazish: har qadam oʻz roli; ikki marta «Navbatga» va «Yetkazildi» — bitta; Haydovchi tannarx koʻrmaydi", async () => {
  test.setTimeout(180_000);
  const c = await ceo();
  const i = await ids(c);
  const op = await as(OPERATOR.login, PASSWORD);
  const d = await op.post<Order>("/api/orders", {
    warehouseId: i.wh,
    customerId: i.customer,
    deliveryType: "DELIVERY",
    paymentType: "CASH",
    lines: [{ productId: i.product, qty: SOLD }],
  });
  expect(cents(d.total), "buyurtma summasi").toBe(SALE);
  st.order = d.id;
  const url = `/api/orders/${d.id}`;
  const pair = await Promise.all([op.raw(`${url}/submit`, {}), op.raw(`${url}/submit`, {})]);
  expect(pair.some(ok), pair.map(info).join(" | ")).toBe(true);
  expect(Math.max(...pair.map((r) => r.status)), pair.map(info).join(" | ")).toBeLessThan(500);
  let o = await c.get<Order>(url);
  if (o.status === "PENDING_APPROVAL") o = await c.post<Order>(`${url}/approve`, {});
  expect(o.status, "navbatda").toBe("QUEUED");
  // (b) Operator oʻzi yigʻa olmaydi, reys tuza olmaydi
  forbidden(await op.raw(`${url}/pick/start`), "Operator yigʻishni boshlaydi", await perms(op));
  forbidden(await op.raw(`${url}/time`, { pickMinutes: 15, markMinutes: 10 }), "Operator yigʻish vaqtini beradi", await perms(op));

  const k = await as(KEEPER.login, PASSWORD);
  await k.post(`${url}/time`, { pickMinutes: 15, markMinutes: 10 });
  const picker = (await k.get<{ id: number; name: string }[]>(`/api/orders/pickers?branchId=${i.branch}`)).find((p) =>
    p.name.includes(PICKER.first),
  );
  expect(picker, "yigʻuvchi roʻyxatda").toBeTruthy();
  await k.post(`${url}/assign-picker`, { pickerId: picker!.id, reason: "Ssenariy-24" });
  const pk = await as(PICKER.login, PASSWORD);
  // (b) Yigʻuvchi qoldiq va buyurtmalar roʻyxatini koʻrmaydi
  forbidden(await pk.rawGet(`/api/stock?branchId=${i.branch}`), "Yigʻuvchi qoldiqlarni koʻradi", await perms(pk));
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

  // Reysni Ombor mudiri tuzadi
  const opts = await k.get<{ vehicles: { id: number; plateNumber: string }[]; drivers: { id: number; fullName: string }[] }>(
    `/api/trips/options?branchId=${i.branch}`,
  );
  const tripBody = {
    vehicleId: opts.vehicles.find((v) => v.plateNumber === PLATE)!.id,
    driverId: opts.drivers.find((x) => x.fullName.includes(DRIVER.first))!.id,
    tripDate: today(),
    orderIds: [d.id],
  };
  forbidden(await op.raw("/api/trips", tripBody), "Operator reys tuzadi", await perms(op));
  const trip = await k.post<{ id: number; stops: { id: number; orderId: number }[] }>("/api/trips", tripBody);
  st.trip = trip.id;
  st.stop = trip.stops.find((s) => s.orderId === d.id)!.id;
  await k.dispose();
  await op.dispose();

  const dr = await as(DRIVER.login, PASSWORD);
  const drPerms = await perms(dr);
  // (b) Haydovchi: qoldiq, mahsulot kartasi, kirim, buyurtma — 403; kassa va toʻlov — 403
  forbidden(await dr.rawGet(`/api/stock?branchId=${i.branch}`), "Haydovchi qoldiqlarni koʻradi", drPerms);
  forbidden(await dr.rawGet(`/api/stock/product-card/${i.product}?branchId=${i.branch}`), "Haydovchi mahsulot kartasini koʻradi", drPerms);
  forbidden(await dr.rawGet(`/api/receipts/${st.receipt}`), "Haydovchi kirim hujjatini koʻradi", drPerms);
  forbidden(await dr.rawGet(`/api/orders/${d.id}`), "Haydovchi buyurtmani (toʻliq) koʻradi", drPerms);
  forbidden(
    await dr.rawGet(`/api/money-accounts/${i.kassa}/statement?from=${RUN_DAY}&to=${today()}`),
    "Haydovchi kassani koʻradi",
    drPerms,
  );
  forbidden(
    await dr.raw("/api/payments/customer", { branchId: i.branch, customerId: i.customer, accountId: i.kassa, amount: "1" }),
    "Haydovchi kassaga toʻlov yozadi",
    drPerms,
  );
  // Haydovchining oʻz ekranlari — tannarxsiz
  const mine = await dr.rawGet("/api/trips/mine");
  expect(mine.status, info(mine)).toBe(200);
  noCost(mine.body, "Haydovchi: /api/trips/mine");
  await dr.post(`/api/trips/${trip.id}/load-all`);
  await dr.post(`/api/trips/${trip.id}/start`);
  const lines = await dr.rawGet(`/api/trips/${trip.id}/stops/${st.stop}/lines`);
  expect(lines.status, info(lines)).toBe(200);
  noCost(lines.body, "Haydovchi: bekat qatorlari");
  const stop = `/api/trips/${trip.id}/stops/${st.stop}`;
  const photo = new FormData();
  photo.append("file", new File([new Uint8Array(PNG)], "yetkazildi.png", { type: "image/png" }));
  const up = await dr.multipart(`${stop}/photos`, photo);
  expect([200, 201], up.body.slice(0, 300)).toContain(up.status);
  const [x, y] = await Promise.all([dr.raw(`${stop}/deliver`, { cash: plain(SALE) }), dr.raw(`${stop}/deliver`, { cash: plain(SALE) })]);
  expect([x.status, y.status], `${info(x)} | ${info(y)}`).toContain(200);
  expect(Math.max(x.status, y.status), "ikkinchisi — 500 emas").toBeLessThan(500);
  await dr.post(`/api/trips/${trip.id}/finish`);
  await dr.dispose();

  expect((await c.get<Order>(url)).status).toBe("DELIVERED");
  expect((await card(c, i)).total, "qoldiq = 20 − 7").toBe(IN - SOLD);
  expect(await debtOf(c, "customers", i, i.customer), "qarz = sotuv (pul hali kassada emas)").toBe(SALE);
  await c.dispose();
});

test("(a) Kassir: haydovchidan kam qabul (mijoz 10 000,05 toʻlamagan) → mijozdan «6 000,03» (ikki marta «Oʻtkazish» — bitta) → chiqim; (b) boshqalar kassaga tega olmaydi", async () => {
  const c = await ceo();
  const i = await ids(c);
  const cs = await as(CASHIER.login, PASSWORD);
  const waiting = (await cs.get<{ tripId: number; amount: string }[]>(`/api/trips/cash?branchId=${i.branch}`)).filter(
    (w) => w.tripId === st.trip,
  );
  expect(
    waiting.reduce((s, w) => s + cents(w.amount), 0n),
    "haydovchidagi naqd = sotuv",
  ).toBe(SALE);
  const accept = {
    accountId: i.kassa,
    received: money(MT_TRIP),
    note: "Ssenariy-24: mijoz 10 000,05 toʻlamadi",
    unpaid: [{ stopId: st.stop, amount: money(UNPAID) }],
  };
  // (b) Operator va Ombor mudiri haydovchi pulini qabul qila olmaydi
  const op = await as(OPERATOR.login, PASSWORD);
  const k = await as(KEEPER.login, PASSWORD);
  forbidden(await op.raw(`/api/trips/${st.trip}/cash/accept`, accept), "Operator haydovchi pulini qabul qiladi", await perms(op));
  forbidden(await k.raw(`/api/trips/${st.trip}/cash/accept`, accept), "Ombor mudiri haydovchi pulini qabul qiladi", await perms(k));
  await cs.post(`/api/trips/${st.trip}/cash/accept`, accept);
  const again = await cs.raw(`/api/trips/${st.trip}/cash/accept`, accept);
  expect(again.status, `takror qabul rad: ${info(again)}`).toBeGreaterThanOrEqual(400);
  expect(again.status, info(again)).toBeLessThan(500);
  expect(await balance(c, i.branch, i.kassa), "kassa = haydovchidan qabul").toBe(MT_TRIP);
  expect(await debtOf(c, "customers", i, i.customer), "qarz = toʻlanmagan qism").toBe(UNPAID);

  // Mijoz toʻlovi — ikki marta «Oʻtkazish»
  const body = { branchId: i.branch, customerId: i.customer, accountId: i.kassa, amount: "6 000,03" };
  forbidden(await op.raw("/api/payments/customer", body), "Operator kassaga toʻlov yozadi", await perms(op));
  forbidden(await k.raw("/api/payments/customer", body), "Ombor mudiri kassaga toʻlov yozadi", await perms(k));
  const mt = await cs.post<Payment>("/api/payments/customer", body);
  expect(cents(mt.amount)).toBe(PAY);
  const pair = await Promise.all([cs.raw(`/api/payments/customer/${mt.id}/post`, {}), cs.raw(`/api/payments/customer/${mt.id}/post`, {})]);
  expect(pair.some(ok), pair.map(info).join(" | ")).toBe(true);
  expect(Math.max(...pair.map((r) => r.status)), pair.map(info).join(" | ")).toBeLessThan(500);
  const posted = (await c.get<Payment[]>(`/api/payments/customer?branchId=${i.branch}&customerId=${i.customer}`)).filter(
    (p) => p.status === "POSTED",
  );
  expect(posted.map((p) => cents(p.amount)).sort(), "ikki MT: haydovchidan va kassada (bir marta)").toEqual([PAY, MT_TRIP].sort());

  // Chiqim — faqat kassir (Operator va Ombor mudiri — 403)
  const items = await c.get<{ id: number; direction: string; system: boolean; active: boolean }[]>("/api/expense-items");
  const out = items.filter((x) => x.active && x.direction === "EXPENSE");
  const item = out.find((x) => !x.system) ?? out[0];
  expect(item, "xarajat moddasi").toBeTruthy();
  const ko = { branchId: i.branch, accountId: i.kassa, direction: "OUT", itemId: item!.id, amount: "1 234,56", note: "Ssenariy-24" };
  forbidden(await op.raw("/api/cash-ops", ko), "Operator kassadan chiqim qiladi", await perms(op));
  forbidden(await k.raw("/api/cash-ops", ko), "Ombor mudiri kassadan chiqim qiladi", await perms(k));
  await cs.post("/api/cash-ops", ko);
  expect(await balance(c, i.branch, i.kassa), "kassa = tushum − chiqim").toBe(CASH_END);
  expect(await debtOf(c, "customers", i, i.customer), "qarz = sotuv − toʻlovlar").toBe(DEBT_END);
  for (const a of [cs, op, k, c]) await a.dispose();
});

test("(b) Narx hujjati: Kassir, Operator, Ombor mudiri yarata/tasdiqlay olmaydi; Kassir, Filial rahbari va Buxgalter qoldiqni/narxni oʻzgartira olmaydi — 403", async () => {
  const c = await ceo();
  const i = await ids(c);
  const base = (await c.get<{ id: number; base: boolean }[]>("/api/price-types")).find((x) => x.base)!.id;
  const draft = {
    branchId: i.branch,
    effectiveFrom: today(),
    note: "Ssenariy-24: ruxsatsiz",
    lines: [{ productId: i.product, priceTypeId: base, newPrice: "1.00" }],
  };
  for (const who of [CASHIER, OPERATOR, KEEPER, ACCOUNTANT]) {
    const a = await as(who.login, PASSWORD);
    const p = await perms(a);
    forbidden(await a.raw("/api/price-changes", draft), `${who.roleCode}: narx hujjati yaratadi`, p);
    forbidden(await a.raw(`/api/price-changes/${st.priceChange}/submit`, {}), `${who.roleCode}: narx hujjatini yuboradi`, p);
    forbidden(
      await a.raw(`/api/price-changes/${st.priceChange}/approve`, { pin: "1234" }),
      `${who.roleCode}: narx hujjatini tasdiqlaydi`,
      p,
    );
    await a.dispose();
  }
  // Narx hujjatini tasdiqlash (prices.below huquqi) — faqat Direktor, Filial rahbari ham emas
  const mg = await as(MANAGER.login, PASSWORD);
  forbidden(
    await mg.raw(`/api/price-changes/${st.priceChange}/approve`, { pin: "1234" }),
    "Filial rahbari narx hujjatini tasdiqlaydi",
    await perms(mg),
  );
  await mg.dispose();
  // Kassir va Buxgalter hisobdan chiqara olmaydi
  const batch = (
    await c.get<{ items: (StockRow & { batchId: number; zoneType: string })[] }>(`/api/stock?branchId=${i.branch}&size=200`)
  ).items.find((r) => r.qty > 0 && r.zoneType === "MAIN")!.batchId;
  for (const who of [CASHIER, ACCOUNTANT, OPERATOR, DRIVER]) {
    const a = await as(who.login, PASSWORD);
    const r = await a.raw("/api/write-offs", {
      zoneId: i.zone,
      reason: "DAMAGED",
      note: "Ssenariy-24",
      lines: [{ batchId: batch, qty: 1 }],
    });
    forbidden(r, `${who.roleCode}: hisobdan chiqaradi`, await perms(a));
    await a.dispose();
  }
  expect((await card(c, i)).total, "qoldiq oʻzgarmadi").toBe(IN - SOLD);
  await c.dispose();
});

test("(a) Kassa kunini yopish: Operator yopa olmaydi (403); Kassir UI «Kunni yopish» ikki marta → bitta; Kassir, Buxgalter, Filial rahbari tasdiqlay olmaydi — Direktor tasdiqlaydi", async ({
  page,
}) => {
  const c = await ceo();
  const i = await ids(c);
  const closeBody = { accountId: i.kassa, denominations: [], note: "Ssenariy-24: ruxsatsiz" };
  for (const who of [OPERATOR, KEEPER, ACCOUNTANT, DRIVER]) {
    const a = await as(who.login, PASSWORD);
    forbidden(await a.raw("/api/cash-close", closeBody), `${who.roleCode}: kassa kunini yopadi`, await perms(a));
    await a.dispose();
  }

  await loginAs(page, CASHIER.login, PASSWORD);
  await page.goto(`/cash/close?acct=${i.kassa}`);
  await expect(page.getByRole("heading", { name: "Kassa kunini yopish" })).toBeVisible();
  await page.getByRole("radio", { name: "Jami summa" }).click();
  // Nuqta bilan minglar (xodim shunday yozishi mumkin): CASH_END → «63.901,27»
  await field(page, "Sanoq jami").fill(money(CASH_END).replace(/\u00a0/g, "."));
  await field(page, "Sanoq jami").press("Tab");
  await expect(page.getByText("Mos keldi — sanoq tizim qoldigʻiga teng")).toBeVisible();
  await page.getByRole("button", { name: "Kunni yopish" }).last().click();
  await page.getByRole("dialog").getByRole("button", { name: "Kunni yopish" }).dblclick();
  await expect(page.getByText(/tasdiqqa yuborildi/).first()).toBeVisible();

  type Close = { id: number; status: string; counted: string; expected: string; diff: string };
  const list = await c.get<Close[]>(`/api/cash-close?branchId=${i.branch}&accountId=${i.kassa}`);
  expect(
    list.map((x) => [x.status, cents(x.expected), cents(x.counted), cents(x.diff)]),
    "bitta yopish (ikki marta bosilgan), farq 0",
  ).toEqual([["PENDING", CASH_END, CASH_END, 0n]]);
  st.close = list[0]!.id;
  for (const who of [CASHIER, ACCOUNTANT, MANAGER, OPERATOR]) {
    const a = await as(who.login, PASSWORD);
    forbidden(await a.raw(`/api/cash-close/${st.close}/approve`), `${who.roleCode}: kassa yopilishini tasdiqlaydi`, await perms(a));
    forbidden(
      await a.raw(`/api/cash-close/${st.close}/reject`, { reason: "Ssenariy-24" }),
      `${who.roleCode}: kassa yopilishini rad etadi`,
      await perms(a),
    );
    await a.dispose();
  }
  const done = await c.post<Close>(`/api/cash-close/${st.close}/approve`, {});
  expect(done.status).toBe("CLOSED");
  expect(await balance(c, i.branch, i.kassa), "tasdiqdan keyin kassa oʻzgarmadi").toBe(CASH_END);
  await c.dispose();
});

test("(c) Boshqa filial hujjati id bilan: kirim, buyurtma, toʻlov, kassa — ochilmaydi va oʻzgartirilmaydi; roʻyxatlarda begona maʼlumot yoʻq", async () => {
  test.setTimeout(180_000);
  const c = await ceo();
  const i = await ids(c);
  const rd = st.oReceiptDraft!;
  const rp = st.oReceiptPosted!;
  const od = st.oOrder!;
  const mt = st.oPayment!;
  const ra = st.oReceiptAccepted!;
  const oq = st.oOrderQueued!;
  const secrets = [rd.number, rp.number, ra.number, od.number, oq.number, mt.number, BATCH_O, WH_O, KASSA_O];
  type Times = { status: string; pickMinutes: number | null; markMinutes: number | null };
  const times = (o: Times) => [o.status, o.pickMinutes, o.markMinutes];
  const oqBefore = times(await c.get<Times>(`/api/orders/${oq.id}`));

  const keeper = await as(KEEPER.login, PASSWORD);
  walled(await keeper.rawGet(`/api/receipts/${rd.id}`), "Ombor mudiri: begona kirim", rd.number);
  walled(await keeper.rawGet(`/api/receipts/${rp.id}/history`), "Ombor mudiri: begona kirim tarixi", rp.number);
  walled(
    await keeper.raw(`/api/receipts/${rd.id}/accept`, { lines: rd.lines.map((l) => ({ lineId: l.id, receivedQty: 3, damagedQty: 0 })) }),
    "Ombor mudiri: begona kirimni qabul qiladi",
  );
  walled(await keeper.rawGet(`/api/orders/${od.id}`), "Ombor mudiri: begona buyurtma", od.number);
  walled(await keeper.raw(`/api/orders/${oq.id}/time`, { pickMinutes: 5, markMinutes: 5 }), "Ombor mudiri: begona buyurtmaga vaqt");
  noLeak(await keeper.rawGet(`/api/stock?branchId=${i.other}&size=200`), "Ombor mudiri: begona qoldiqlar", secrets);
  noLeak(await keeper.rawGet(`/api/receipts?branchId=${i.other}`), "Ombor mudiri: begona kirimlar", secrets);
  noLeak(await keeper.rawGet(`/api/stock/product-card/${i.product}?branchId=${i.other}`), "Ombor mudiri: begona mahsulot kartasi", secrets);
  await keeper.dispose();

  const acc = await as(ACCOUNTANT.login, PASSWORD);
  walled(await acc.rawGet(`/api/receipts/${rp.id}`), "Buxgalter: begona kirim", rp.number);
  walled(await acc.raw(`/api/receipts/${ra.id}/post`, { resolution: null }), "Buxgalter: begona kirimni oʻtkazadi");
  walled(await acc.rawGet(`/api/payments/customer/${mt.id}`), "Buxgalter: begona toʻlov", mt.number);
  walled(
    await acc.rawGet(`/api/money-accounts/${i.kassaO}/statement?from=${RUN_DAY}&to=${today()}`),
    "Buxgalter: begona kassa koʻchirmasi",
  );
  noLeak(await acc.rawGet(`/api/debts/suppliers?branchId=${i.other}`), "Buxgalter: begona YB qarzlari", secrets);
  await acc.dispose();

  const op = await as(OPERATOR.login, PASSWORD);
  walled(await op.rawGet(`/api/orders/${od.id}`), "Operator: begona buyurtma", od.number);
  walled(await op.raw(`/api/orders/${od.id}/submit`, {}), "Operator: begona buyurtmani yuboradi");
  noLeak(await op.rawGet(`/api/orders?branchId=${i.other}`), "Operator: begona buyurtmalar", secrets);
  noLeak(await op.rawGet(`/api/stock?branchId=${i.other}&size=200`), "Operator: begona qoldiqlar", secrets);
  await op.dispose();

  const cs = await as(CASHIER.login, PASSWORD);
  walled(await cs.rawGet(`/api/payments/customer/${mt.id}`), "Kassir: begona toʻlov", mt.number);
  walled(await cs.raw(`/api/payments/customer/${mt.id}/post`, {}), "Kassir: begona toʻlovni oʻtkazadi");
  walled(await cs.rawGet(`/api/money-accounts/${i.kassaO}/statement?from=${RUN_DAY}&to=${today()}`), "Kassir: begona kassa koʻchirmasi");
  walled(await cs.rawGet(`/api/cash-close/preview?accountId=${i.kassaO}`), "Kassir: begona kassani yopish oynasi");
  walled(
    await cs.raw("/api/cash-close", {
      accountId: i.kassaO,
      closeDate: today(),
      denominations: [{ nominal: 1000, count: 1 }],
      coins: "0.00",
      note: "Ssenariy-24: sanoq",
    }),
    "Kassir: begona kassani yopadi",
  );
  const items = await c.get<{ id: number; direction: string; system: boolean; active: boolean }[]>("/api/expense-items");
  // Kirim (IN) — oʻz filialida muvaffaqiyatli boʻladigan soʻrov (boʻsh kassadan chiqim emas): rad etish faqat filial devoridan
  const inItems = items.filter((x) => x.active && x.direction === "INCOME");
  const item = inItems.find((x) => !x.system) ?? inItems[0];
  expect(item, "kirim moddasi").toBeTruthy();
  walled(
    await cs.raw("/api/cash-ops", {
      branchId: i.other,
      accountId: i.kassaO,
      direction: "IN",
      itemId: item!.id,
      amount: "1",
      note: "Ssenariy-24",
    }),
    "Kassir: begona kassaga kirim",
  );
  walled(
    await cs.raw("/api/payments/customer", { branchId: i.other, customerId: i.customer, accountId: i.kassaO, amount: "1" }),
    "Kassir: begona kassaga toʻlov",
  );
  noLeak(await cs.rawGet(`/api/payments/customer?branchId=${i.other}&customerId=${i.customer}`), "Kassir: begona toʻlovlar", secrets);
  noLeak(await cs.rawGet(`/api/money-accounts?branchId=${i.other}`), "Kassir: begona hisoblar", secrets);
  noLeak(await cs.rawGet(`/api/cash-ops?branchId=${i.other}&accountId=${i.kassaO}`), "Kassir: begona kassa amallari", secrets);
  await cs.dispose();

  const mg = await as(MANAGER.login, PASSWORD);
  walled(await mg.rawGet(`/api/orders/${od.id}`), "Filial rahbari: begona buyurtma", od.number);
  walled(await mg.rawGet(`/api/receipts/${rd.id}`), "Filial rahbari: begona kirim", rd.number);
  walled(await mg.rawGet(`/api/payments/customer/${mt.id}`), "Filial rahbari: begona toʻlov", mt.number);
  walled(await mg.raw(`/api/receipts/${ra.id}/post`, { resolution: null }), "Filial rahbari: begona kirimni oʻtkazadi");
  noLeak(await mg.rawGet(`/api/debts/customers?branchId=${i.other}`), "Filial rahbari: begona mijoz qarzlari", secrets);
  noLeak(await mg.rawGet(`/api/stock?branchId=${i.other}&size=200`), "Filial rahbari: begona qoldiqlar", secrets);
  await mg.dispose();

  // Begona hujjatlar oʻzgarmadi
  expect((await c.get<Receipt>(`/api/receipts/${rd.id}`)).status, "begona kirim qoralamasi oʻzgarmadi").toBe(rd.status);
  expect((await c.get<Order>(`/api/orders/${od.id}`)).status, "begona buyurtma qoralamada").toBe(od.status);
  expect((await c.get<Receipt>(`/api/receipts/${ra.id}`)).status, "begona qabul qilingan kirim oʻtkazilmadi").toBe(ra.status);
  expect(times(await c.get<Times>(`/api/orders/${oq.id}`)), "begona navbatdagi buyurtma: holat va yigʻish vaqti oʻzgarmadi").toEqual(
    oqBefore,
  );
  expect(oqBefore[0], "begona buyurtma navbatda").toBe("QUEUED");
  expect((await c.get<Payment>(`/api/payments/customer/${mt.id}`)).status, "begona toʻlov qoralamada").toBe("DRAFT");
  const oPays = await c.get<Payment[]>(`/api/payments/customer?branchId=${i.other}&customerId=${i.customer}`);
  expect(
    oPays.map((p) => [p.id, p.status]),
    "begona filialda yangi toʻlov yaratilmadi",
  ).toEqual([[mt.id, "DRAFT"]]);
  const oCloses = await c.get<{ id: number }[]>(`/api/cash-close?branchId=${i.other}&accountId=${i.kassaO}`);
  expect(oCloses, "begona kassa yopilmadi").toEqual([]);
  const oOps = await c.get<{ id: number }[]>(`/api/cash-ops?branchId=${i.other}&accountId=${i.kassaO}`);
  expect(oOps, "begona kassada amal yoʻq").toEqual([]);
  expect(await balance(c, i.other, i.kassaO), "begona kassa 0").toBe(0n);
  await c.dispose();
});

test("(d) Ruxsatsiz sahifa URL bilan: Operator — kassa yopish, Haydovchi — kirimlar, Kassir — narx belgilash, Ombor mudiri — kassa yopish → «Ruxsat yoʻq»", async ({
  page,
}) => {
  test.setTimeout(180_000);
  const serverErrors: string[] = [];
  page.on("response", (r) => {
    if (r.url().includes("/api/") && r.status() >= 500) serverErrors.push(`${r.status()} ${r.url()}`);
  });
  for (const [who, url] of [
    [OPERATOR, "/cash/close"],
    [DRIVER, "/receipts"],
    [CASHIER, "/prices/set"],
    [KEEPER, "/cash/close"],
  ] as const) {
    await loginAs(page, who.login, PASSWORD);
    await page.goto(url);
    await expect(page.getByText("Ruxsat yoʻq").first(), `${who.roleCode}: ${url} — «Ruxsat yoʻq»`).toBeVisible({ timeout: 20_000 });
  }
  expect(serverErrors, "API 5xx yoʻq").toEqual([]);
});

test("(e) SOLISHTIRISH (tiyinigacha): qoldiq = jurnal = /api/stock; mijoz qarzi = hujjatlar − toʻlovlar = akt = hisobot; YB; kassa = tushum − chiqim = koʻchirma", async () => {
  const c = await ceo();
  const i = await ids(c);
  const d = today();

  const k = await card(c, i);
  expect(
    k.moves.reduce((s, m) => s + m.in - m.out, 0),
    "jurnal yigʻindisi = qoldiq",
  ).toBe(k.total);
  expect(k.total, "qoldiq = 20 − 7").toBe(IN - SOLD);
  const rows = (await c.get<{ items: StockRow[] }>(`/api/stock?branchId=${i.branch}&size=200`)).items;
  expect(
    rows.reduce((s, r) => s + r.qty, 0),
    "/api/stock = kartochka",
  ).toBe(k.total);
  expect(
    rows.reduce((s, r) => s + r.reserved, 0),
    "osilib qolgan zahira yoʻq",
  ).toBe(0);
  const kO = await c.get<Card>(`/api/stock/product-card/${i.product}?branchId=${i.other}`);
  expect(kO.total, "begona filial qoldigʻi oʻzgarmadi").toBe(st.oStock);

  type Act = { opening: string; closing: string; debitTotal: string; creditTotal: string; lines: { debit: string; credit: string }[] };
  const act = await c.get<Act>(`/api/debts/customers/${i.customer}/act?branchId=${i.branch}&from=${RUN_DAY}&to=${d}`);
  expect(
    [act.lines.reduce((s, l) => s + cents(l.debit), 0n), act.lines.reduce((s, l) => s + cents(l.credit), 0n)],
    "akt qatorlari = jami",
  ).toEqual([cents(act.debitTotal), cents(act.creditTotal)]);
  expect(
    [cents(act.opening), cents(act.debitTotal), cents(act.creditTotal), cents(act.closing)],
    "akt: 0 + sotuv − (haydovchidan + kassada)",
  ).toEqual([0n, SALE, CASH_IN, DEBT_END]);
  expect(await debtOf(c, "customers", i, i.customer), "hisobot = akt").toBe(DEBT_END);
  const posted = (await c.get<Payment[]>(`/api/payments/customer?branchId=${i.branch}&customerId=${i.customer}`)).filter(
    (p) => p.status === "POSTED",
  );
  expect(SALE - posted.reduce((s, p) => s + cents(p.amount), 0n), "qarz = hujjatlar − toʻlovlar").toBe(DEBT_END);
  expect(await debtOf(c, "suppliers", i, i.supplier), "YB qarzi = kirim").toBe(RECEIPT);

  type Statement = { opening: string; income: string; expense: string; closing: string; moves: { amount: string }[] };
  const stm = await c.get<Statement>(`/api/money-accounts/${i.kassa}/statement?from=${RUN_DAY}&to=${d}`);
  expect([cents(stm.opening), cents(stm.income), cents(stm.expense), cents(stm.closing)], "kassa koʻchirmasi").toEqual([
    0n,
    CASH_IN,
    EXPENSE,
    CASH_END,
  ]);
  expect(
    stm.moves.reduce((s, m) => s + cents(m.amount), 0n),
    "harakatlar = tushum − chiqim",
  ).toBe(CASH_END);
  expect(await balance(c, i.branch, i.kassa), "kassa qoldigʻi = koʻchirma").toBe(CASH_END);

  type Row = { name: string; sales: string; returns: string; net: string };
  const sales = await c.get<{ rows: Row[] }>(`/api/reports/sales?branchId=${i.branch}&from=${RUN_DAY}&to=${d}&groupBy=CUSTOMER`);
  const row = sales.rows.find((r) => r.name === CUSTOMER.name);
  expect([cents(row?.sales), cents(row?.net)], "savdo hisoboti = sotuv").toEqual([SALE, SALE]);
  await c.dispose();
});
