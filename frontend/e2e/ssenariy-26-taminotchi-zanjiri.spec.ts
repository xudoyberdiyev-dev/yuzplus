import { expect, test } from "@playwright/test";
import { as, ceo, CEO_LOGIN, CEO_PASSWORD, cents, ean13, flag, plain, problem, shift, today, type Api, type Raw } from "./kochirish";
import { loginAs } from "./login";

/**
 * Sinovchi xodim — 26-ssenariy: «Taʼminotchi zanjiri» (YB tomoni boshidan oxirigacha).
 *
 * Oldingi ssenariylarda YB tomoni boʻlak-boʻlak edi (21 — bitta YT va kirim bekor qilish, 22 va 25 — bitta QY); chegirma (BNS, bonus
 * balans), YB avansi (AH), avansga aylanadigan qaytarish va akt sverka hujjati (AS) hech qayerda sinalmagan.
 *
 * Zanjir: KR-1 (2 partiya, biri kam keldi — «haqiqiy soni boʻyicha», chegirma 3 %) va KR-2 → BNS → naqd YT va oʻtgan oy oxiri
 * sanasi bilan bank YT → ALFA partiyasi toʻliq sotiladi → QY (bir xil soʻrov, ikki parallel QY, qoldiqdan koʻp, sotilgan partiya) →
 * ortiqcha YT (avans) → toʻlangan kirimdan QY (avans oshadi) → KR-3 → AH → bekor qilishlar (AH, YT) → UI dan toʻgʻri YT →
 * bonus hisobidan KR-4 va undan QY → xato KR-5 bekor → AS → SOLISHTIRISH tiyinigacha.
 *
 * Qoidalar (SPEC 5.1, 5.5, 305): chegirma qarzdan ayrilmaydi — bonus balansga tushadi; bonus hisobidan kirim qarz hosil qilmaydi,
 * tannarxi 0; YT eng eski qarzdan, ortigʻi — avans; farqli kirimda qarz haqiqiy songa; sotilgan tovarli kirim bekor boʻlmaydi.
 * Demak qarz = kirim − qaytarish − toʻlov, bonus balans esa alohida = BNS − bonusga olingan + bonus tovar qaytarilgani.
 *
 * «zanjir» guruhida: first-run («Toshkent», «Markaziy ombor», «Paracetamol E2E») va roles-chain (keeper.1, picker.1, marker.1) kerak.
 * Mahsulot, mijoz, YB, kassa va bank — oʻziniki («Zz-26 …»). Sanalar Tayyorlov kunidan (`st.day`) — yarim tundan oshsa ham oʻzgarmaydi.
 */
const PASSWORD = "Rol-parol-2026";
const PRODUCTS = [
  { name: "Zz-26 Sotiladigan dori", barcode: ean13("478026000001") },
  { name: "Zz-26 Qoladigan dori", barcode: ean13("478026000002") },
] as const;
const CUSTOMER = { tin: "310260001", name: "Zz-26 Dorixona" };
const SUPPLIERS = [
  { tin: "310260011", name: "Zz-26 Taʼminotchi" },
  { tin: "310260012", name: "Zz-26 Oldindan toʻlangan YB" },
  { tin: "310260013", name: "Zz-26 Chegirmali YB" },
  { tin: "310260014", name: "Zz-26 Katta son YB" },
] as const;
const KASSA = "Zz-26 kassa";
const BANK = "Zz-26 bank";
const WHY = { reason: "Ssenariy-26: xato kiritildi" };

const ALFA = "Z26-ALFA"; // KR-1, toʻliq sotiladi
const BETA = "Z26-BETA"; // KR-1, 5 oʻrniga 4 keldi
const GAMMA = "Z26-GAMMA"; // KR-2, koʻpi qaytariladi
const DELTA = "Z26-DELTA"; // KR-3, avansdan yopiladi
const BONUS = "Z26-BONUS"; // KR-4, bonus balansdan
const XATO = "Z26-XATO"; // KR-5, bekor qilinadi

// ===== Kutilgan raqamlar (tiyin / dona) =====
const Q_ALFA = 10;
const Q_BETA_DOC = 5;
const Q_BETA = 4;
const Q_GAMMA = 6;
const Q_DELTA = 3;
const Q_BONUS = 2;
const Q_XATO = 2;
const C_ALFA = 1_234_567n; // 12 345,67
const C_BETA = 800_005n; // 8 000,05
const C_GAMMA = 2_000_033n; // 20 000,33
const C_DELTA = 700_011n; // 7 000,11
const C_BONUS = 200_001n; // 2 000,01
const C_XATO = 9_999_999n; // 99 999,99
const PRICE = 1_500_055n; // 15 000,55 — sotuv narxi (tannarxdan yuqori)
const KR1 = C_ALFA * BigInt(Q_ALFA) + C_BETA * BigInt(Q_BETA); // 155 456,90 — haqiqiy soni boʻyicha
const KR2 = C_GAMMA * BigInt(Q_GAMMA); // 120 001,98
const KR3 = C_DELTA * BigInt(Q_DELTA); // 21 000,33
const KR4 = C_BONUS * BigInt(Q_BONUS); // 4 000,02 — bonus balansdan, qarz emas
const KR5 = C_XATO * BigInt(Q_XATO); // 199 999,98 — bekor qilinadi
const BNS = (KR1 * 3n + 50n) / 100n; // 3 %, HALF_UP — 4 663,71
const YT_CASH = 5_000_005n; // 50 000,05
const YT_BANK = 3_000_050n; // 30 000,50 — oʻtgan oyning oxirgi kuni
const YT_OVER = 10_000_000n; // 100 000,00 — qarzdan koʻp, keyin bekor
const YT_LAST = 1_234_567n; // 12 345,67 — UI dan
const QY_GAMMA_1 = 2;
const QY_GAMMA_2 = 3;
const QY_GAMMA = C_GAMMA * BigInt(QY_GAMMA_1 + QY_GAMMA_2); // 100 001,65
const QY_BETA = C_BETA; // 1 dona — 8 000,05
const QY_BONUS = C_BONUS; // 1 dona — bonus balansga qaytadi
const CASH_IN = 60_000_000n; // 600 000,00
const TO_BANK = 25_000_000n; // 250 000,00
const ADVANCE_YT = YT_CASH + YT_BANK + YT_OVER - (KR1 + KR2 - QY_GAMMA); // 4 543,32
const ADVANCE = ADVANCE_YT + QY_BETA; // 12 543,37
const DEBT_END = KR1 + KR2 + KR3 - QY_GAMMA - QY_BETA - YT_CASH - YT_BANK - YT_LAST; // 96 111,29
const BONUS_END = BNS - KR4 + QY_BONUS; // 2 663,70
const KASSA_END = CASH_IN - TO_BANK - YT_CASH; // 299 999,95
const BANK_END = TO_BANK - YT_BANK - YT_LAST; // 207 653,83
const LEFT_BETA = Q_BETA - 1;
const LEFT_GAMMA = Q_GAMMA - QY_GAMMA_1 - QY_GAMMA_2;

// ===== Yordamchilar =====
const uuid = () => crypto.randomUUID();
const ok = (r: Raw) => r.status >= 200 && r.status < 300;
const info = (rs: Raw[]) => rs.map((r) => `${r.status} ${r.body.slice(0, 300)}`).join(" | ");
const sum = (xs: bigint[]) => xs.reduce((s, x) => s + x, 0n);
/** Kutilgan rad: aniq holat va xato kodi. */
function refused(r: Raw, status: number, code: string, what: string) {
  expect([r.status, problem(r).code], `${what}: ${r.body.slice(0, 300)}`).toEqual([status, code]);
}
/** Ikki marta bosish (ikki parallel soʻrov): bittasi bajarildi, ikkinchisi 409. */
function oneOfTwo(pair: Raw[], what: string) {
  expect(pair.map((r) => (ok(r) ? "oʻtdi" : String(r.status))).sort(), `${what}: bittasi oʻtadi, ikkinchisi 409 — ${info(pair)}`).toEqual([
    "409",
    "oʻtdi",
  ]);
}
/** Bir xil clientRequestId bilan ikki parallel soʻrov: kamida bittasi oʻtadi, 500 yoʻq (hujjat soni alohida tekshiriladi). */
function replayed(pair: Raw[], what: string): Raw {
  const first = pair.find(ok);
  expect(first, `${what}: kamida bittasi oʻtadi — ${info(pair)}`).toBeTruthy();
  expect(Math.max(...pair.map((r) => r.status)), `${what}: 500 emas — ${info(pair)}`).toBeLessThan(500);
  return first!;
}

type Warehouse = { id: number; name: string; zones: { id: number; type: string }[] };
type Ids = {
  branch: number;
  wh: number;
  main: number;
  products: number[];
  customer: number;
  suppliers: number[];
  kassa: number;
  bank: number;
};
async function ids(c: Api): Promise<Ids> {
  const branch = (await c.get<{ id: number; name: string }[]>("/api/branches")).find((b) => /Toshkent/.test(b.name))!.id;
  const wh = (await c.get<Warehouse[]>(`/api/warehouses?branchId=${branch}`)).find((w) => /Markaziy ombor/.test(w.name))!;
  const cps = async (role: string) =>
    (await c.get<{ items: { id: number; tin: string }[] }>(`/api/counterparties?role=${role}&q=Zz-26&size=50`)).items;
  const [cs, ss] = [await cps("CUSTOMER"), await cps("SUPPLIER")];
  const ps = (await c.get<{ items: { id: number; name: string }[] }>(`/api/products?q=${encodeURIComponent("Zz-26")}`)).items;
  const acc = await c.get<{ id: number; name: string }[]>(`/api/money-accounts?branchId=${branch}`);
  const out = {
    branch,
    wh: wh.id,
    main: wh.zones.find((z) => z.type === "MAIN")?.id,
    products: PRODUCTS.map((p) => ps.find((x) => x.name === p.name)?.id),
    customer: cs.find((x) => x.tin === CUSTOMER.tin)?.id,
    suppliers: SUPPLIERS.map((s) => ss.find((x) => x.tin === s.tin)?.id),
    kassa: acc.find((x) => x.name === KASSA)?.id,
    bank: acc.find((x) => x.name === BANK)?.id,
  };
  for (const [k, v] of Object.entries(out)) for (const x of [v].flat()) expect(x, `tayyorlov: ${k}`).toBeTruthy();
  return out as Ids;
}

type Receipt = {
  id: number;
  number: string;
  status: string;
  debtAmount: string | null;
  openAmount: string | null;
  bonusAmount: string | null;
  lines: { id: number; qty: number }[];
};
type LineIn = { product: 0 | 1; batch: string; qty: number; cost: bigint };
const receiptBody = (i: Ids, supplier: number, invoice: string, lines: LineIn[], extra: Record<string, unknown> = {}) => ({
  warehouseId: i.wh,
  supplierId: i.suppliers[supplier],
  receiptDate: st.day || today(),
  invoiceNumber: invoice,
  paymentType: "TRANSFER",
  prepaid: false,
  lines: lines.map((l) => ({
    productId: i.products[l.product],
    batchNumber: l.batch,
    expiryDate: shift(st.day || today(), 700),
    zoneId: i.main,
    qty: l.qty,
    bonusQty: 0,
    price: plain(l.cost),
  })),
  ...extra,
});
const receipt = (c: Api, id: number) => c.get<Receipt>(`/api/receipts/${id}`);
/** Hamma qator toʻliq qabul qilinadi. */
const acceptAll = (c: Api, kr: Receipt) =>
  c.post(`/api/receipts/${kr.id}/accept`, { lines: kr.lines.map((l) => ({ lineId: l.id, receivedQty: l.qty, damagedQty: 0 })) });
/** Kirim: qoralama → qabul → oʻtkazish. */
async function receive(c: Api, body: unknown): Promise<Receipt> {
  const kr = await c.post<Receipt>("/api/receipts", body);
  await acceptAll(c, kr);
  await c.post(`/api/receipts/${kr.id}/post`, { resolution: null });
  const done = await receipt(c, kr.id);
  expect(done.status, `${done.number} oʻtkazildi`).toBe("POSTED");
  return done;
}
const receiptsOf = async (c: Api, i: Ids, supplier = 0) =>
  (
    await c.get<{ items: { id: number; status: string }[] }>(
      `/api/receipts?branchId=${i.branch}&supplierId=${i.suppliers[supplier]}&size=100`,
    )
  ).items;

type Buckets = { debt: string; advance: string };
/** Qarz hisobotidagi sof qarz; avans — manfiy. */
async function debtOf(c: Api, i: Ids, supplier = 0): Promise<bigint> {
  const b = (await c.get<{ rows: { counterpartyId: number; buckets: Buckets }[] }>(`/api/debts/suppliers?branchId=${i.branch}`)).rows.find(
    (r) => r.counterpartyId === i.suppliers[supplier],
  )?.buckets;
  return cents(b?.debt) - cents(b?.advance);
}
type OpenDocs = { debt: string; advance: string; docs: { docType: string; docId: number; open: string }[] };
const openDocs = (c: Api, i: Ids, supplier = 0) =>
  c.get<OpenDocs>(`/api/payments/supplier/open-docs?branchId=${i.branch}&supplierId=${i.suppliers[supplier]}`);
const bonusOf = async (c: Api, i: Ids, supplier = 0) =>
  cents((await c.get<{ balance: string }>(`/api/supplier-bonuses/${i.suppliers[supplier]}?branchId=${i.branch}`)).balance);
async function balances(c: Api, i: Ids): Promise<[bigint, bigint]> {
  const acc = await c.get<{ id: number; balance: string }[]>(`/api/money-accounts?branchId=${i.branch}`);
  const of = (id: number) => cents(acc.find((x) => x.id === id)?.balance);
  return [of(i.kassa), of(i.bank)];
}

type Payment = {
  id: number;
  number: string;
  status: string;
  amount: string;
  advance: string | null;
  allocations: { docId: number; amount: string }[];
};
const ytBody = (i: Ids, account: number, amount: string, extra: Record<string, unknown> = {}) => ({
  branchId: i.branch,
  supplierId: i.suppliers[0],
  accountId: account,
  amount,
  ...extra,
});
const paymentsOf = (c: Api, i: Ids, supplier = 0) =>
  c.get<Payment[]>(`/api/payments/supplier?branchId=${i.branch}&supplierId=${i.suppliers[supplier]}`);
const ytUrl = (id: number, action = "") => `/api/payments/supplier/${id}${action}`;
/** YT: qoralama → tasdiqlashda. */
async function sentYt(c: Api, body: unknown): Promise<Payment> {
  const p = await c.post<Payment>("/api/payments/supplier", body);
  return c.post<Payment>(ytUrl(p.id, "/send"));
}

type Qy = { id: number; number: string; status: string; supplierId: number; fromBonus: boolean; qty: number; totalAmount: string };
const returnsOf = async (c: Api, i: Ids, supplier = 0) =>
  (await c.get<{ items: Qy[] }>(`/api/supplier-returns?branchId=${i.branch}&supplierId=${i.suppliers[supplier]}&size=100`)).items;
const qyBody = (i: Ids, receiptId: number, batch: string, qty: number) => ({
  receiptId,
  zoneId: i.main,
  reason: "SURPLUS",
  note: "Ssenariy-26",
  lines: [{ batchId: st.batch[batch], qty }],
});

type Card = {
  total: number;
  reserved: number;
  lines: { batch: string; batchId: number; zoneType: string; qty: number; cost: string }[];
  moves: { docType: string; in: number; out: number }[];
};
const card = (c: Api, i: Ids, product: 0 | 1) => c.get<Card>(`/api/stock/product-card/${i.products[product]}?branchId=${i.branch}`);
/** «partiya|zona» → dona. Bonus partiya raqamiga server «-B» qoʻshadi. */
async function stock(c: Api, i: Ids, product: 0 | 1): Promise<Record<string, number>> {
  const rows = (await card(c, i, product)).lines.filter((l) => l.qty !== 0);
  for (const l of rows) st.batch[l.batch.replace(/-B$/, "")] = l.batchId;
  return Object.fromEntries(rows.map((l) => [`${l.batch}|${l.zoneType}`, l.qty]));
}

type Act = {
  opening: string;
  closing: string;
  debitTotal: string;
  creditTotal: string;
  lines: { docType: string; docId: number; debit: string; credit: string }[];
  bonus: { opening: string; accrued: string; used: string; closing: string } | null;
};
const act = (c: Api, i: Ids, from: string, to: string, supplier = 0) =>
  c.get<Act>(`/api/debts/suppliers/${i.suppliers[supplier]}/act?branchId=${i.branch}&from=${from}&to=${to}`);

/** Testlar orasidagi holat (serial). */
const st: {
  day: string;
  batch: Record<string, number>;
  kr1: number;
  kr2: number;
  kr3: number;
  ytBank: number;
  ytOver: number;
} = { day: "", batch: {}, kr1: 0, kr2: 0, kr3: 0, ytBank: 0, ytOver: 0 };
/** Tayyorlov kuni oyining birinchi kuni va undan oldingi kun (oʻtgan oyning oxiri). */
const monthStart = () => `${st.day.slice(0, 8)}01`;
const prevMonthEnd = () => shift(monthStart(), -1);

// =====================================================================================================================

test.describe("YB zanjiri", () => {
  test.describe.configure({ mode: "serial" });

  test("Tayyorlov (CEO, API): 2 mahsulot, mijoz, YB lar, kassa va bank, narx, boshlangʻich pul", async () => {
    test.setTimeout(180_000);
    st.day = today();
    const c = await ceo();
    expect(await flag(c), "«Yangi imkoniyatlar» — oʻchiq (standart)").toBe(false);
    const branch = (await c.get<{ id: number; name: string }[]>("/api/branches")).find((b) => /Toshkent/.test(b.name))!.id;
    const tpl = (await c.get<{ items: { id: number }[] }>(`/api/products?q=${encodeURIComponent("Paracetamol E2E")}`)).items[0];
    expect(tpl, "first-run mahsuloti").toBeTruthy();
    const t = await c.get<{ manufacturer?: { id: number } | null; unit: { id: number } }>(`/api/products/${tpl!.id}`);
    for (const p of PRODUCTS)
      await c.post("/api/products", {
        name: p.name,
        manufacturerId: t.manufacturer?.id ?? null,
        unitId: t.unit.id,
        barcodes: [p.barcode],
        controlled: false,
        marked: false,
        prescription: false,
        vatRate: "12",
      });
    await c.post("/api/counterparties", { ...CUSTOMER, customer: true, supplier: false, kind: "PHARMACY" });
    for (const s of SUPPLIERS) await c.post("/api/counterparties", { ...s, customer: false, supplier: true });
    await c.post("/api/money-accounts", { branchId: branch, kind: "CASH", name: KASSA });
    await c.post("/api/money-accounts", {
      branchId: branch,
      kind: "BANK",
      name: BANK,
      bankName: "E2E bank",
      accountNo: "20208000900000000026",
    });
    const i = await ids(c);

    const zones = await c.get<{ id: number; name: string }[]>(`/api/sales-zones?branchId=${i.branch}&activeOnly=true`);
    await c.post(
      `/api/counterparties/${i.customer}/terms/${i.branch}`,
      {
        creditLimit: "10000000.00",
        paymentDays: 10,
        salesZoneId: (zones.find((z) => z.name === "Markaz E2E") ?? zones[0])?.id ?? null,
        minShelfLifeDays: null,
      },
      "put",
    );
    const base = (await c.get<{ id: number; base: boolean }[]>("/api/price-types")).find((x) => x.base)!.id;
    const no = await c.post<{ id: number }>("/api/price-changes", {
      branchId: i.branch,
      effectiveFrom: st.day,
      note: "Ssenariy-26",
      lines: [{ productId: i.products[0], priceTypeId: base, newPrice: plain(PRICE) }],
    });
    await c.post(`/api/price-changes/${no.id}/submit`, {});

    // Kassaga pul, bir qismi — bankka
    type Item = { id: number; direction: string; system: boolean; active: boolean };
    const items = (await c.get<Item[]>("/api/expense-items")).filter((x) => x.active && x.direction === "INCOME");
    const item = items.find((x) => !x.system) ?? items[0];
    expect(item, "kirim moddasi").toBeTruthy();
    const op = await c.post<{ status: string }>("/api/cash-ops", {
      branchId: i.branch,
      accountId: i.kassa,
      direction: "IN",
      itemId: item!.id,
      amount: plain(CASH_IN),
    });
    expect(op.status).toBe("POSTED");
    await c.post("/api/money-transfers", {
      branchId: i.branch,
      fromAccountId: i.kassa,
      toAccountId: i.bank,
      amount: plain(TO_BANK),
    });
    expect(await balances(c, i), "kassa va bank").toEqual([CASH_IN - TO_BANK, TO_BANK]);
    await c.dispose();
  });

  test("Kirim: notoʻgʻri miqdor/narx — 400; KR-1 (kam keldi → haqiqiy soni boʻyicha) va KR-2; takror bosishlar — bitta hujjat, bitta qarz", async () => {
    const c = await ceo();
    const i = await ids(c);
    const one = (qty: number, price = plain(C_ALFA)) => {
      const b = receiptBody(i, 0, "Z26-F-X", [{ product: 0, batch: "Z26-X", qty: 1, cost: C_ALFA }]);
      return { ...b, lines: [{ ...b.lines[0], qty, price }] };
    };
    for (const q of [0, -3, 1.5, 10_000_001, 99_999_999_999])
      expect((await c.raw("/api/receipts", one(q))).status, `kirim miqdori ${q}`).toBe(400);
    for (const p of ["-1.00", "1.005", "99999999999999999999.99"])
      expect((await c.raw("/api/receipts", one(1, p))).status, `kirim narxi ${p}`).toBe(400);
    expect(await receiptsOf(c, i), "notoʻgʻri kirim yaratilmadi").toEqual([]);

    const body = receiptBody(
      i,
      0,
      "Z26-F-1",
      [
        { product: 0, batch: ALFA, qty: Q_ALFA, cost: C_ALFA },
        { product: 1, batch: BETA, qty: Q_BETA_DOC, cost: C_BETA },
      ],
      { dueDate: shift(st.day, 10), discountKind: "PERCENT", discountValue: "3", discountDate: st.day, clientRequestId: uuid() },
    );
    const kr1 = JSON.parse(
      replayed(await Promise.all([c.raw("/api/receipts", body), c.raw("/api/receipts", body)]), "«Saqlash» ikki marta").body,
    ) as Receipt;
    expect((await receiptsOf(c, i)).length, "bitta qoralama").toBe(1);
    st.kr1 = kr1.id;
    expect(await debtOf(c, i), "qoralama qarz yozmaydi").toBe(0n);

    // BETA: 5 oʻrniga 4 keldi — sababsiz qabul qilinmaydi, farq boʻyicha qaror majburiy
    const lines = (reason?: string) =>
      kr1.lines.map((l) =>
        l.qty === Q_BETA_DOC
          ? { lineId: l.id, receivedQty: Q_BETA, damagedQty: 0, ...(reason ? { diffReason: reason } : {}) }
          : { lineId: l.id, receivedQty: l.qty, damagedQty: 0 },
      );
    refused(await c.raw(`/api/receipts/${kr1.id}/accept`, { lines: lines() }), 400, "receipt.diffReasonRequired", "sababsiz farq");
    await c.post(`/api/receipts/${kr1.id}/accept`, { lines: lines("SHORT") });
    refused(await c.raw(`/api/receipts/${kr1.id}/post`, { resolution: null }), 400, "receipt.resolutionRequired", "farq qarorisiz");
    const post = () => c.raw(`/api/receipts/${kr1.id}/post`, { resolution: "ACTUAL" });
    oneOfTwo(await Promise.all([post(), post()]), "KR-1 «Oʻtkazish»");
    expect(await debtOf(c, i), "qarz — haqiqiy soni boʻyicha, bir marta").toBe(KR1);

    st.kr2 = (
      await receive(
        c,
        receiptBody(i, 0, "Z26-F-2", [{ product: 1, batch: GAMMA, qty: Q_GAMMA, cost: C_GAMMA }], { dueDate: shift(st.day, 20) }),
      )
    ).id;
    expect(await debtOf(c, i), "qarz = KR-1 + KR-2").toBe(KR1 + KR2);
    expect(await stock(c, i, 0)).toEqual({ [`${ALFA}|MAIN`]: Q_ALFA });
    expect(await stock(c, i, 1)).toEqual({ [`${BETA}|MAIN`]: Q_BETA, [`${GAMMA}|MAIN`]: Q_GAMMA });
    await c.dispose();
  });

  test("Chegirma (BNS): 3 % haqiqiy qarzdan, ikki marta bosish — bitta; qarz kamaymaydi, bonus balans oshadi", async () => {
    const c = await ceo();
    const i = await ids(c);
    refused(await c.raw(`/api/receipts/${st.kr2}/bonus`), 409, "receipt.noDiscount", "chegirmasiz kirim");
    const confirm = () => c.raw(`/api/receipts/${st.kr1}/bonus`);
    oneOfTwo(await Promise.all([confirm(), confirm()]), "«Bonus tasdiqlandi»");
    expect(cents((await receipt(c, st.kr1)).bonusAmount), "BNS summasi — HALF_UP").toBe(BNS);
    expect(await bonusOf(c, i), "bonus balans").toBe(BNS);
    expect(await debtOf(c, i), "chegirma qarzdan ayrilmaydi").toBe(KR1 + KR2);
    await c.dispose();
  });

  test("YT: notoʻgʻri summa/sana — 400, pul yetmasa — 409; naqd YT (ikki marta) va oʻtgan oy oxiri sanali bank YT — akt davrlari", async () => {
    const c = await ceo();
    const i = await ids(c);
    for (const a of ["0", "-5", "1,005", "abc", "99999999999999999999"])
      expect((await c.raw("/api/payments/supplier", ytBody(i, i.kassa, a))).status, `YT summasi «${a}»`).toBe(400);
    refused(
      await c.raw("/api/payments/supplier", ytBody(i, i.kassa, "100", { paymentDate: shift(today(), 2) })),
      400,
      "payment.dateFuture",
      "kelajak sana",
    );
    expect(await paymentsOf(c, i), "notoʻgʻri YT yaratilmadi").toEqual([]);

    // Kassadagidan koʻp — oʻtmaydi, hech narsa yozilmaydi
    const big = await sentYt(c, ytBody(i, i.kassa, "999 999,00"));
    refused(await c.raw(ytUrl(big.id, "/approve"), {}), 409, "money.insufficient", "kassada pul yetmaydi");
    expect(await debtOf(c, i), "rad etilgan YT qarzni oʻzgartirmadi").toBe(KR1 + KR2);
    await c.post(ytUrl(big.id, "/cancel"), WHY);

    // Naqd: «50 000,05», qoralama ikki marta (bitta kalit), tasdiq ikki marta
    const draft = ytBody(i, i.kassa, "50 000,05", { clientRequestId: uuid() });
    const cash = JSON.parse(
      replayed(
        await Promise.all([c.raw("/api/payments/supplier", draft), c.raw("/api/payments/supplier", draft)]),
        "YT «Saqlash» ikki marta",
      ).body,
    ) as Payment;
    expect((await paymentsOf(c, i)).filter((p) => p.status === "DRAFT").length, "bitta YT qoralamasi").toBe(1);
    refused(await c.raw(ytUrl(cash.id, "/approve"), {}), 409, "payment.notPending", "yuborilmagan YT tasdigʻi");
    await c.post(ytUrl(cash.id, "/send"));
    oneOfTwo(
      await Promise.all([c.raw(ytUrl(cash.id, "/approve"), {}), c.raw(ytUrl(cash.id, "/approve"), {})]),
      "YT «Tasdiqlash» ikki marta",
    );
    const paid = await c.get<Payment>(ytUrl(cash.id));
    expect(
      paid.allocations.map((a) => [a.docId, cents(a.amount)]),
      "eng eski qarz — KR-1",
    ).toEqual([[st.kr1, YT_CASH]]);

    // Bank: oʻtgan oyning oxirgi kuni bilan
    const bank = await sentYt(c, ytBody(i, i.bank, plain(YT_BANK), { paymentDate: prevMonthEnd() }));
    await c.post(ytUrl(bank.id, "/approve"), {});
    st.ytBank = bank.id;
    expect(await debtOf(c, i)).toBe(KR1 + KR2 - YT_CASH - YT_BANK);
    expect(await balances(c, i)).toEqual([CASH_IN - TO_BANK - YT_CASH, TO_BANK - YT_BANK]);

    // Oy chegarasi: YT oʻtgan oy aktida, shu oy aktida — faqat davr boshi qoldigʻi
    const prev = await act(c, i, prevMonthEnd(), prevMonthEnd());
    expect([cents(prev.opening), cents(prev.creditTotal), cents(prev.closing)], "oʻtgan oy akti").toEqual([0n, YT_BANK, -YT_BANK]);
    const cur = await act(c, i, monthStart(), today());
    expect([cents(cur.opening), cents(cur.closing)], "shu oy akti").toEqual([-YT_BANK, KR1 + KR2 - YT_CASH - YT_BANK]);
    expect(
      cur.lines.some((l) => l.docType === "YT" && l.docId === st.ytBank),
      "oʻtgan oy YT si shu oy qatorlarida yoʻq",
    ).toBe(false);
    const s = await c.get<{ opening: string }>(`/api/money-accounts/${i.bank}/statement?from=${monthStart()}&to=${today()}`);
    expect(cents(s.opening), "bank koʻchirmasi ham shu sanada").toBe(-YT_BANK);
    await c.dispose();
  });

  test("ALFA toʻliq sotiladi: sotilgan partiya YB ga qaytarilmaydi, kirimi bekor qilinmaydi", async () => {
    test.setTimeout(180_000);
    const c = await ceo();
    const i = await ids(c);
    type Order = { id: number; status: string; total: string; lines: { id: number }[] };
    const o = await c.post<Order>("/api/orders", {
      warehouseId: i.wh,
      customerId: i.customer,
      deliveryType: "PICKUP",
      paymentType: "TRANSFER",
      lines: [{ productId: i.products[0], qty: Q_ALFA }],
    });
    const url = `/api/orders/${o.id}`;
    await c.post(`${url}/submit`, {});
    if ((await c.get<Order>(url)).status === "PENDING_APPROVAL") await c.post(`${url}/approve`, {});

    // Zahiradagi tovar ham qaytarilmaydi
    refused(await c.raw("/api/supplier-returns", qyBody(i, st.kr1, ALFA, 1)), 409, "qy.notEnough", "zahiradagi partiyani qaytarish");

    const k = await as("keeper.1", PASSWORD);
    await k.post(`${url}/time`, { pickMinutes: 15, markMinutes: 10 });
    const picker = (await k.get<{ id: number; name: string }[]>(`/api/orders/pickers?branchId=${i.branch}`)).find((p) =>
      /Yigʻuvchiyev/.test(p.name),
    );
    expect(picker, "picker.1 roʻyxatda").toBeTruthy();
    await k.post(`${url}/assign-picker`, { pickerId: picker!.id, reason: "Ssenariy-26" });
    const pk = await as("picker.1", PASSWORD);
    const picking = await pk.post<Order>(`${url}/pick/start`);
    await pk.post(`${url}/pick/finish`, { lines: picking.lines.map((l) => ({ lineId: l.id })) });
    await pk.dispose();
    if ((await k.get<Order>(url)).status === "MARKING") {
      const mk = await as("marker.1", PASSWORD);
      const work = await mk.post<{ unmarkedLines: { lineId: number }[] }>(`/api/marking/orders/${o.id}/start`);
      await mk.post(`/api/marking/orders/${o.id}/confirm`, { lineIds: work.unmarkedLines.map((l) => l.lineId) });
      await mk.post(`/api/marking/orders/${o.id}/finish`, { verified: false });
      await mk.dispose();
    }
    await k.post(`${url}/check`, { checkedLines: o.lines.map((l) => l.id), places: 1 });
    await k.dispose();
    await c.post("/api/trips/pickup", { orderId: o.id });
    await c.post(`/api/trips/pickup/${o.id}/handover`);
    expect((await c.get<Order>(url)).status).toBe("DELIVERED");
    expect(await stock(c, i, 0), "ALFA qolmadi").toEqual({});

    const debt = await debtOf(c, i);
    refused(await c.raw("/api/supplier-returns", qyBody(i, st.kr1, ALFA, 1)), 409, "qy.notEnough", "sotilgan partiyani qaytarish");
    refused(await c.raw(`/api/receipts/${st.kr1}/cancel`, WHY), 409, "receipt.batchUsed", "sotilgan tovarli kirimni bekor qilish");
    expect(await returnsOf(c, i), "QY yaratilmadi").toEqual([]);
    expect(await debtOf(c, i), "qarz oʻzgarmadi").toBe(debt);
    await c.dispose();
  });

  test("QY: 0 / manfiy / kasr / qoldiqdan koʻp / begona partiya — rad; bir xil soʻrov — bitta; ikki parallel QY qoldiqdan oshmaydi", async () => {
    const c = await ceo();
    const i = await ids(c);
    const url = "/api/supplier-returns";
    for (const q of [0, -1, 1.5, 99_999_999_999])
      expect((await c.raw(url, qyBody(i, st.kr2, GAMMA, q))).status, `QY miqdori ${q}`).toBe(400);
    refused(await c.raw(url, qyBody(i, st.kr2, GAMMA, Q_GAMMA + 1)), 409, "qy.notEnough", "qoldiqdan koʻp");
    refused(await c.raw(url, qyBody(i, st.kr2, BETA, 1)), 400, "qy.batchNotInReceipt", "boshqa kirim partiyasi");
    const line = { batchId: st.batch[GAMMA], qty: Q_GAMMA };
    refused(
      await c.raw(url, { ...qyBody(i, st.kr2, GAMMA, 1), lines: [line, line] }),
      400,
      "qy.duplicateBatch",
      "bitta partiya ikki qatorda",
    );
    expect(await returnsOf(c, i), "notoʻgʻri QY yaratilmadi").toEqual([]);

    const same = { ...qyBody(i, st.kr2, GAMMA, QY_GAMMA_1), clientRequestId: uuid() };
    replayed(await Promise.all([c.raw(url, same), c.raw(url, same)]), "QY ikki marta");
    expect(
      (await returnsOf(c, i)).map((q) => [q.status, q.qty, cents(q.totalAmount)]),
      "bitta QY, kirim narxida",
    ).toEqual([["POSTED", QY_GAMMA_1, C_GAMMA * BigInt(QY_GAMMA_1)]]);

    // Qolgan 4 donadan ikki xodim bir vaqtda 3 tadan qaytaradi — faqat bittasi sigʻadi
    const c2 = await ceo();
    const mine = { ...qyBody(i, st.kr2, GAMMA, QY_GAMMA_2), clientRequestId: uuid() };
    const other = { ...qyBody(i, st.kr2, GAMMA, QY_GAMMA_2), clientRequestId: uuid() };
    oneOfTwo(await Promise.all([c.raw(url, mine), c2.raw(url, other)]), "ikki parallel QY");
    await c2.dispose();
    expect(await stock(c, i, 1)).toEqual({ [`${BETA}|MAIN`]: Q_BETA, [`${GAMMA}|MAIN`]: LEFT_GAMMA });
    expect(await debtOf(c, i), "qarz − qaytarish").toBe(KR1 + KR2 - YT_CASH - YT_BANK - QY_GAMMA);
    await c.dispose();
  });

  test("Ortiqcha YT → avans; toʻlangan kirimdan QY avansni oshiradi; KR-3 avansdan yopiladi (AH), takror AH — bitta", async () => {
    const c = await ceo();
    const i = await ids(c);
    const over = await sentYt(c, ytBody(i, i.kassa, plain(YT_OVER)));
    st.ytOver = over.id;
    const done = await c.post<Payment>(ytUrl(over.id, "/approve"), {});
    expect(cents(done.advance), "qarzdan ortigʻi — avans").toBe(ADVANCE_YT);
    expect(await debtOf(c, i), "YB da bizning avansimiz").toBe(-ADVANCE_YT);
    expect((await openDocs(c, i)).docs, "ochiq kirim qolmadi").toEqual([]);

    await c.post("/api/supplier-returns", qyBody(i, st.kr1, BETA, 1));
    expect(await debtOf(c, i), "toʻlangan kirimdan qaytarish — avansga").toBe(-ADVANCE);

    // Toʻlov kunlari KR-1 < KR-2 < KR-3: YT «eng eski qarz»ni toʻlov kuni boʻyicha oladi
    st.kr3 = (
      await receive(
        c,
        receiptBody(i, 0, "Z26-F-3", [{ product: 1, batch: DELTA, qty: Q_DELTA, cost: C_DELTA }], { dueDate: shift(st.day, 30) }),
      )
    ).id;
    const before = await openDocs(c, i);
    expect([cents(before.advance), before.docs.map((d) => [d.docId, cents(d.open)])], "avans va KR-3").toEqual([ADVANCE, [[st.kr3, KR3]]]);

    const url = "/api/advance-offsets/supplier";
    const offset = { branchId: i.branch, counterpartyId: i.suppliers[0] };
    for (const a of ["0", "-1", "1,005"]) expect((await c.raw(url, { ...offset, amount: a })).status, `AH summasi «${a}»`).toBe(400);
    const same = { ...offset, clientRequestId: uuid() };
    const ah = JSON.parse(replayed(await Promise.all([c.raw(url, same), c.raw(url, same)]), "AH ikki marta").body) as {
      id: number;
      amount: string;
    };
    expect(cents(ah.amount), "hisobga olingan avans").toBe(ADVANCE);
    refused(await c.raw(url, offset), 409, "advance.nothing", "avans tugagan");
    const after = await openDocs(c, i);
    expect([cents(after.advance), after.docs.map((d) => [d.docId, cents(d.open)])], "KR-3 qisman yopildi").toEqual([
      0n,
      [[st.kr3, KR3 - ADVANCE]],
    ]);
    expect(await debtOf(c, i), "AH sof qarzni oʻzgartirmaydi").toBe(KR3 - ADVANCE);

    // Bekor qilish tartibi: avansi ishlatilgan YT — avval AH; har biri faqat bir marta
    refused(await c.raw(ytUrl(st.ytOver, "/cancel"), WHY), 409, "payment.advanceUsed", "avansi ishlatilgan YT");
    const cancelAh = () => c.raw(`/api/advance-offsets/${ah.id}/cancel`, WHY);
    oneOfTwo(await Promise.all([cancelAh(), cancelAh()]), "AH bekor");
    expect(await debtOf(c, i), "AH bekor — sof qarz oʻsha").toBe(KR3 - ADVANCE);
    const cancelYt = () => c.raw(ytUrl(st.ytOver, "/cancel"), WHY);
    oneOfTwo(await Promise.all([cancelYt(), cancelYt()]), "YT bekor");
    refused(await c.raw(ytUrl(st.ytOver, "/approve"), {}), 409, "payment.notPending", "bekor qilingan YT ni qayta oʻtkazish");
    refused(await c.raw(ytUrl(st.ytOver, "/send")), 409, "payment.notDraft", "bekor qilingan YT ni qayta yuborish");
    expect(await debtOf(c, i), "qarz qaytdi").toBe(KR3 - ADVANCE + YT_OVER);
    expect(await balances(c, i), "pul kassaga bir marta qaytdi").toEqual([KASSA_END, TO_BANK - YT_BANK]);
    await c.dispose();
  });

  test("UI: toʻgʻri YT — «Tasdiqlash» oynada ikki marta bosiladi, pul bir marta chiqadi", async ({ page }) => {
    const c = await ceo();
    const i = await ids(c);
    const p = await sentYt(c, ytBody(i, i.bank, "12 345,67"));
    await loginAs(page, CEO_LOGIN, CEO_PASSWORD);
    await page.goto(`/payments/yt/${p.id}`);
    await page.getByRole("button", { name: "Tasdiqlash", exact: true }).click();
    await page.getByRole("dialog").getByRole("button", { name: "Tasdiqlash", exact: true }).dblclick();
    await expect.poll(async () => (await c.get<Payment>(ytUrl(p.id))).status).toBe("POSTED");
    await expect(page.getByRole("dialog")).toHaveCount(0);
    expect(await debtOf(c, i)).toBe(DEBT_END);
    expect(await balances(c, i)).toEqual([KASSA_END, BANK_END]);
    await c.dispose();
  });

  test("Bonus hisobidan KR-4: qarz yoʻq, tannarx 0; balansdan koʻp — rad; bonus tovar QY — balansga qaytadi", async () => {
    const c = await ceo();
    const i = await ids(c);
    const bonusReceipt = (invoice: string, batch: string, qty: number, cost: bigint) =>
      receiptBody(i, 0, invoice, [{ product: 1, batch, qty, cost }], { fromBonus: true });
    const kr4 = await receive(c, bonusReceipt("Z26-F-4", BONUS, Q_BONUS, C_BONUS));
    expect(await bonusOf(c, i), "balansdan ayrildi").toBe(BNS - KR4);
    expect(await debtOf(c, i), "bonus kirim qarz yozmaydi").toBe(DEBT_END);
    await stock(c, i, 1);
    const line = (await card(c, i, 1)).lines.find((l) => l.batchId === st.batch[BONUS]);
    expect([line?.qty, cents(line?.cost)], "bonus partiya: soni, tannarx 0").toEqual([Q_BONUS, 0n]);

    // Balansdan bir tiyin koʻp
    const over = await c.post<Receipt>("/api/receipts", bonusReceipt("Z26-F-4B", "Z26-KOP", 1, BNS - KR4 + 1n));
    await acceptAll(c, over);
    refused(await c.raw(`/api/receipts/${over.id}/post`, { resolution: null }), 409, "receipt.bonusInsufficient", "balansdan 1 tiyin koʻp");
    await c.post(`/api/receipts/${over.id}/cancel`, WHY);
    expect(await bonusOf(c, i)).toBe(BNS - KR4);

    await c.post("/api/supplier-returns", qyBody(i, kr4.id, BONUS, 1));
    expect(await bonusOf(c, i), "qaytarilgan bonus tovar — balansga").toBe(BONUS_END);
    expect(await debtOf(c, i), "bonus tovar qaytarilgani qarzni kamaytirmaydi").toBe(DEBT_END);
    await c.dispose();
  });

  test("Xato KR-5: chegirmasi tasdiqlangan, soʻng bekor — qarz, qoldiq, bonus qaytadi; bekor hujjat bilan hech narsa qilib boʻlmaydi", async () => {
    const c = await ceo();
    const i = await ids(c);
    const kr5 = await receive(
      c,
      receiptBody(i, 0, "Z26-F-5", [{ product: 1, batch: XATO, qty: Q_XATO, cost: C_XATO }], {
        discountKind: "SUM",
        discountValue: "1000.00",
        discountDate: st.day,
      }),
    );
    await c.post(`/api/receipts/${kr5.id}/bonus`);
    expect([await debtOf(c, i), await bonusOf(c, i)]).toEqual([DEBT_END + KR5, BONUS_END + 100_000n]);
    await stock(c, i, 1);
    const url = `/api/receipts/${kr5.id}`;
    oneOfTwo(await Promise.all([c.raw(`${url}/cancel`, WHY), c.raw(`${url}/cancel`, WHY)]), "KR-5 bekor");
    for (const [action, data] of [
      ["accept", { lines: kr5.lines.map((l) => ({ lineId: l.id, receivedQty: l.qty, damagedQty: 0 })) }],
      ["post", { resolution: null }],
      ["bonus", {}],
      ["cancel", WHY],
    ] as const)
      refused(
        await c.raw(`${url}/${action}`, data),
        409,
        action === "accept" ? "receipt.notDraft" : "receipt.badStatus",
        `bekor qilingan kirim: ${action}`,
      );
    refused(await c.raw("/api/supplier-returns", qyBody(i, kr5.id, XATO, 1)), 409, "qy.receiptNotPosted", "bekor kirimdan QY");
    expect([await debtOf(c, i), await bonusOf(c, i)], "qarz va bonus avvalgidek").toEqual([DEBT_END, BONUS_END]);
    await c.dispose();
  });

  test("SOLISHTIRISH: qoldiq = jurnal; qarz = kirim − qaytarish − toʻlov = akt = AS = hisobot; bonus alohida; kassa/bank = tushum − chiqim", async () => {
    const c = await ceo();
    const i = await ids(c);
    const [from, to] = [prevMonthEnd(), today()];

    // 1) Qoldiq = jurnal
    expect(await stock(c, i, 0)).toEqual({});
    const left = await stock(c, i, 1);
    expect(Object.fromEntries(Object.entries(left).map(([k, v]) => [k.replace(/-B\|/, "|"), v]))).toEqual({
      [`${BETA}|MAIN`]: LEFT_BETA,
      [`${GAMMA}|MAIN`]: LEFT_GAMMA,
      [`${DELTA}|MAIN`]: Q_DELTA,
      [`${BONUS}|MAIN`]: 1,
    });
    for (const p of [0, 1] as const) {
      const k = await card(c, i, p);
      expect(
        k.moves.reduce((s, m) => s + m.in - m.out, 0),
        `${PRODUCTS[p].name}: qoldiq = jurnal`,
      ).toBe(k.total);
      expect(k.reserved).toBe(0);
    }

    // 2) Qarz — hujjatlarning oʻzidan
    const krs = await Promise.all((await receiptsOf(c, i)).filter((r) => r.status === "POSTED").map((r) => receipt(c, r.id)));
    const received = sum(krs.map((r) => cents(r.debtAmount)));
    const qys = (await returnsOf(c, i)).filter((q) => q.status === "POSTED");
    const returned = sum(qys.filter((q) => !q.fromBonus).map((q) => cents(q.totalAmount)));
    const paid = sum((await paymentsOf(c, i)).filter((p) => p.status === "POSTED").map((p) => cents(p.amount)));
    expect([received, returned, paid], "kirim, qaytarish, toʻlov").toEqual([
      KR1 + KR2 + KR3,
      QY_GAMMA + QY_BETA,
      YT_CASH + YT_BANK + YT_LAST,
    ]);
    expect(received - returned - paid).toBe(DEBT_END);
    expect(await debtOf(c, i), "qarz hisoboti").toBe(DEBT_END);
    const open = await openDocs(c, i);
    expect([cents(open.debt), cents(open.advance), sum(open.docs.map((d) => cents(d.open)))], "ochiq hujjatlar").toEqual([
      DEBT_END,
      0n,
      DEBT_END,
    ]);
    type Invoice = { receiptId: number; supplierId: number; left: string };
    const invoices = (await c.get<{ rows: Invoice[] }>(`/api/debts/suppliers/invoices?branchId=${i.branch}`)).rows
      .filter((r) => r.supplierId === i.suppliers[0])
      .map((r): [number, bigint] => [r.receiptId, cents(r.left)])
      .sort((x, y) => x[0] - y[0]);
    expect(invoices, "YB qarzi kirimlar boʻyicha").toEqual([
      [st.kr1, KR1 - QY_BETA - YT_CASH - YT_BANK - YT_LAST],
      [st.kr2, KR2 - QY_GAMMA],
      [st.kr3, KR3],
    ]);

    // 3) Akt: qatorlar, jami va bonus boʻlimi (KR-5 BNS si bekor — hisobda yoʻq)
    const x = await act(c, i, from, to);
    expect([cents(x.opening), cents(x.closing), cents(x.debitTotal) - cents(x.creditTotal)], "akt").toEqual([0n, DEBT_END, DEBT_END]);
    expect(sum(x.lines.map((l) => cents(l.debit) - cents(l.credit))), "akt qatorlari").toBe(DEBT_END);
    expect(
      [x.bonus?.opening, x.bonus?.accrued, x.bonus?.used, x.bonus?.closing].map((v) => cents(v)),
      "aktdagi chegirma hisobi: boshi, tasdiqlangan, olingan tovar, oxiri",
    ).toEqual([0n, BNS, KR4 - QY_BONUS, BONUS_END]);
    expect(await bonusOf(c, i)).toBe(BONUS_END);

    // 4) Akt sverka hujjati (AS): holatlar ketma-ketligi
    type Recon = { head: { id: number; number: string; closing: string; status: string; theirBalance: string | null }; act: Act };
    const body = { side: "SUPPLIER", counterpartyId: i.suppliers[0], branchId: i.branch, from, to };
    expect((await c.raw("/api/reconciliations", { ...body, from: to, to: from })).status, "teskari davr").toBe(400);
    const as1 = await c.post<Recon>("/api/reconciliations", body);
    expect(as1.head.number).toMatch(/^AS-/);
    expect([cents(as1.head.closing), cents(as1.act.closing)], "AS = qarz").toEqual([DEBT_END, DEBT_END]);
    const status = (data: unknown) => c.raw(`/api/reconciliations/${as1.head.id}/status`, data);
    refused(await status({ status: "SIGNED" }), 400, "recon.statusInvalid", "yuborilmagan aktni imzolash");
    expect((await status({ status: "SENT" })).status).toBe(200);
    refused(await status({ status: "DIFF" }), 400, "recon.theirRequired", "farq — ularning qoldigʻisiz");
    expect((await status({ status: "DIFF", theirBalance: plain(DEBT_END + 1n), note: "1 tiyin farq" })).status).toBe(200);
    expect((await status({ status: "SIGNED" })).status).toBe(200);
    expect((await c.get<Recon>(`/api/reconciliations/${as1.head.id}`)).head.status).toBe("SIGNED");

    // 5) Kassa va bank
    expect(await balances(c, i), "kassa va bank = tushum − chiqim").toEqual([KASSA_END, BANK_END]);
    for (const [id, end] of [
      [i.kassa, KASSA_END],
      [i.bank, BANK_END],
    ] as const) {
      const s = await c.get<{ opening: string; income: string; expense: string; closing: string; moves: { amount: string }[] }>(
        `/api/money-accounts/${id}/statement?from=${from}&to=${to}`,
      );
      expect([cents(s.opening), cents(s.closing), cents(s.income) - cents(s.expense)], "koʻchirma").toEqual([0n, end, end]);
      expect(sum(s.moves.map((m) => cents(m.amount))), "harakatlar yigʻindisi").toBe(end);
    }

    // 6) Taʼminotchi tovari hisoboti (tannarxda): olib keldi = sotildi + boshqa (QY) + qoldi
    type Goods = { id: number; brought: string; sold: string; other: string; left: string };
    const goods = (
      await c.get<{ rows: Goods[] }>(`/api/reports/supplier-goods?branchId=${i.branch}&kind=COMPANY&from=${from}&to=${to}`)
    ).rows.find((r) => r.id === i.suppliers[0]);
    expect(
      [goods?.brought, goods?.sold, goods?.other, goods?.left].map((v) => cents(v)),
      "taʼminotchi tovari",
    ).toEqual([
      KR1 + KR2 + KR3,
      C_ALFA * BigInt(Q_ALFA),
      QY_GAMMA + QY_BETA,
      C_BETA * BigInt(LEFT_BETA) + C_GAMMA * BigInt(LEFT_GAMMA) + KR3,
    ]);
    await c.dispose();
  });
});

// ===== Mustaqil tekshiruvlar: har biri oʻz YB si bilan, zanjir raqamlariga taʼsir qilmaydi =====

// TOPILMA (02.01, CI 53258727096): `Receipts.post` oldindan toʻlangan kirimni ham oddiy qarz qilib yozadi — avans oʻz holicha, kirim
// toʻliq ochiq qoladi (sof qarz toʻgʻri, qoʻlda AH kerak). Tuzatilgach `fixme` olib tashlanadi.
test.fixme("100 % oldindan toʻlangan kirim avansdan yopiladi; avans yetmasa — faqat farqi qarz (SPEC 5.1)", async () => {
  const c = await ceo();
  const i = await ids(c);
  const y = await sentYt(c, { ...ytBody(i, i.kassa, "50000.00"), supplierId: i.suppliers[1] });
  await c.post(ytUrl(y.id, "/approve"), {});
  const prepaid = (invoice: string, batch: string, cost: bigint) =>
    receiptBody(i, 1, invoice, [{ product: 1, batch, qty: 1, cost }], { prepaid: true });
  const first = await receive(c, prepaid("Z26-P-1", "Z26-P1", 3_000_030n));
  expect.soft(cents(first.openAmount), "kirim avansdan yopildi — ochiq qarzi yoʻq").toBe(0n);
  const mid = await openDocs(c, i, 1);
  expect.soft([mid.docs.length, cents(mid.advance)], "ochiq qarz yoʻq, avans kamaydi").toEqual([0, 1_999_970n]);
  const second = await receive(c, prepaid("Z26-P-2", "Z26-P2", 2_500_000n));
  expect.soft(cents(second.openAmount), "avans yetmagan qismi — qarz").toBe(500_030n);
  expect(await debtOf(c, i, 1), "sof qarz = kirimlar − toʻlov").toBe(500_030n);
  await c.dispose();
});

// TOPILMA (02.01, CI 53258727096): `ProfitLossReport.bonus` faqat musbat BNS yozuvlarini oladi — bekor qilish (manfiy) hisobga olinmaydi,
// akt sverkadagi chegirma hisobi esa uni ayiradi. Tuzatilgach `fixme` olib tashlanadi.
test.fixme("Bekor qilingan kirim chegirmasi «Foyda va zarar»dagi «Olingan chegirmalar»da qolmaydi", async () => {
  const c = await ceo();
  const i = await ids(c);
  const month = today().slice(0, 7);
  const received = async () => {
    const r = await c.get<{ months: { month: string; bonusReceived: string }[] }>(
      `/api/reports/director/profit-loss?branchId=${i.branch}&months=3`,
    );
    return cents(r.months.find((m) => m.month.startsWith(month))?.bonusReceived);
  };
  const before = await received();
  const kr = await receive(
    c,
    receiptBody(i, 2, "Z26-C-1", [{ product: 1, batch: "Z26-C1", qty: 1, cost: 1_000_000n }], {
      discountKind: "SUM",
      discountValue: "1000.00",
      discountDate: today(),
    }),
  );
  await c.post(`/api/receipts/${kr.id}/bonus`);
  expect((await received()) - before, "tasdiqlangan chegirma hisobotda").toBe(100_000n);
  await c.post(`/api/receipts/${kr.id}/cancel`, WHY);
  expect(await bonusOf(c, i, 2), "bonus balans 0").toBe(0n);
  expect((await received()) - before, "kirim bekor — chegirma olinmagan").toBe(0n);
  await c.dispose();
});

test("Juda katta summa (narx × miqdor bazaga sigʻmaydi): 500 emas, qarz yozilmaydi", async () => {
  const c = await ceo();
  const i = await ids(c);
  const r = await c.raw(
    "/api/receipts",
    receiptBody(i, 3, "Z26-K-1", [{ product: 1, batch: "Z26-K1", qty: 10_000_000, cost: 999_999_999_999_999_999n }]),
  );
  const all = [r];
  if (ok(r)) {
    const kr = JSON.parse(r.body) as Receipt;
    const url = `/api/receipts/${kr.id}`;
    all.push(await c.raw(`${url}/accept`, { lines: kr.lines.map((l) => ({ lineId: l.id, receivedQty: l.qty, damagedQty: 0 })) }));
    all.push(await c.raw(`${url}/post`, { resolution: null }));
    expect(ok(all[2]!), `oʻtkazib boʻlmaydi: ${info(all)}`).toBe(false);
    await c.raw(`${url}/cancel`, WHY);
  }
  expect(Math.max(...all.map((x) => x.status)), `500 emas: ${info(all)}`).toBeLessThan(500);
  expect(await debtOf(c, i, 3)).toBe(0n);
  await c.dispose();
});
