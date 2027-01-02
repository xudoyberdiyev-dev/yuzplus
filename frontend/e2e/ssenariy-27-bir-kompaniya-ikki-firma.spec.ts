import { expect, test } from "@playwright/test";
import { as, ceo, cents, ean13, plain, problem, today, type Api, type Raw } from "./kochirish";

/**
 * Sinovchi xodim — 27-ssenariy: «Bir kompaniya — bir nechta firma» (egasi qarori 02.01.2027: mijozning bir joyda bir nechta firmasi
 * bor — bitta kompaniya, har firma (STIR) = alohida filial + oʻz ombori; 03.01 dan xodimlar shunday ishlaydi).
 *
 * Bogʻliqlik («zanjir» guruhi): first-run — ikkala filial, omborlar, «Paracetamol E2E» shabloni, «Markaz E2E» zonasi va
 * «Markirovka» moduli; roles-chain — keeper.1, picker.1, marker.1 (A). Qolgan hamma narsa («Zz-27 …», B xodimlari) — oʻziniki.
 * Firma A — «Toshkent» (first-run, Markaziy ombor), firma B — «E2E Samarqand» (first-run, oʻz STIR, Samarqand ombori). Har birida
 * oʻz kassasi («Zz-27 kassa A/B»). Barcha filial xodimi — CEO (Direktor, scope = all); bitta filial xodimlari: keeper.1 / picker.1 (A,
 * roles-chain), keeper.s27 / picker.s27 (B, shu yerda) va buxgalter acc.s27 (faqat A). Yangi xodimlar oxirida bloklanadi — keyingi
 * ssenariylar (3–9) uchun xodim oʻrni boʻshaydi.
 *
 * Zanjir: bitta YB dan A ga va B ga alohida kirim → bitta mijozga A dan va B dan sotuv (oʻzi olib ketadi) → MT (A — ortigʻi avans,
 * B — qisman) → YT (A — qisman, B — ortigʻi avans). SPEC 2 (70-qator): «shartlar, limit, narx turi va qarz har filial boʻyicha alohida»
 * — demak A dagi toʻlov/avans B qarzini yopmaydi, «barcha filiallar» hisoboti = filiallar yigʻindisi (avans boshqa filial qarzidan
 * ayrilmaydi).
 * SOLISHTIRISH (tiyinigacha, har filialda alohida): qoldiq = jurnal, barcha = A + B; mijoz/YB qarzi = hujjatlar − toʻlovlar = akt =
 * qarz hisoboti; kassa = tushum − chiqim = koʻchirma; savdo hisoboti filial filtri bilan va filtrsiz; hujjat raqamlari — filial kodi bilan.
 * Ataylab: ikki marta bosish (kirim oʻtkazish, MT oʻtkazish, YT tasdigʻi), notoʻgʻri filial (A toʻlovi B kassasiga, B kirimi A zonasiga,
 * A toʻlovini B hujjatiga taqsimlash, B da A qoldigʻidan sotish), bitta filial xodimi boshqa filial hujjatini id bilan ochish/oʻzgartirish.
 */
const PASSWORD = "Rol-parol-2026";
const TEMP_PASSWORD = "Vaqtincha-parol-2026";
const PRODUCT = { name: "Zz-27 Ikki firma dori", barcode: ean13("478027000001") };
const CUSTOMER = { tin: "310270001", name: "Zz-27 Dorixona" };
const SUPPLIER = { tin: "310270011", name: "Zz-27 Taʼminotchi" };
const KASSA_A = "Zz-27 kassa A";
const KASSA_B = "Zz-27 kassa B";
const KEEPER_B = {
  login: "keeper.s27",
  firstName: "Botir",
  lastName: "Yigirmayettiyev",
  roleCode: "WAREHOUSE_MANAGER",
  phone: "918772701",
};
const PICKER_B = { login: "picker.s27", firstName: "Pulat", lastName: "Yigirmayettiyev", roleCode: "PICKER", phone: "918772702" };
const MARKER_B = { login: "marker.s27", firstName: "Malika", lastName: "Yigirmayettiyeva", roleCode: "MARKER", phone: "918772704" };
const ACC_A = { login: "acc.s27", firstName: "Barno", lastName: "Yigirmayettiyeva", roleCode: "ACCOUNTANT", phone: "918772703" };

// ===== Kutilgan raqamlar (tiyin / dona) =====
const Q_IN_A = 20;
const Q_IN_B = 15;
const COST_A = 1_234_567n; // 12 345,67
const COST_B = 987_655n; // 9 876,55
const KR_A = COST_A * BigInt(Q_IN_A); // 246 913,40
const KR_B = COST_B * BigInt(Q_IN_B); // 148 148,25
const PRICE_A = 1_500_055n; // 15 000,55 — A narxi
const PRICE_B = 1_700_033n; // 17 000,33 — B narxi (har filialda oʻz narxi)
const Q_SOLD_A = 4;
const Q_SOLD_B = 3;
const SALE_A = PRICE_A * BigInt(Q_SOLD_A); // 60 002,20
const SALE_B = PRICE_B * BigInt(Q_SOLD_B); // 51 000,99
const ADV_A = 123_457n; // 1 234,57 — A dagi ortiqcha MT
const MT_A = SALE_A + ADV_A; // 61 236,77
const MT_B = 2_000_001n; // 20 000,01 — qisman
const DEBT_B = SALE_B - MT_B; // 31 000,98
const CASH_IN_A = 50_000_000n; // 500 000,00
const CASH_IN_B = 30_000_000n; // 300 000,00
const YT_A = 10_000_005n; // 100 000,05 — qisman
const SUP_ADV_B = 55_555n; // 555,55 — B dagi ortiqcha YT
const YT_B = KR_B + SUP_ADV_B; // 148 703,80
const SUP_DEBT_A = KR_A - YT_A; // 146 913,35
const KASSA_A_END = CASH_IN_A + MT_A - YT_A; // 461 236,72
const KASSA_B_END = CASH_IN_B + MT_B - YT_B; // 171 296,21

// ===== Yordamchilar =====
const WHY = { reason: "Ssenariy-27" };
const ok = (r: Raw) => r.status >= 200 && r.status < 300;
const info = (rs: Raw[]) => rs.map((r) => `${r.status} ${r.body.slice(0, 300)}`).join(" | ");
/** Kutilgan rad: aniq holat va xato kodi. */
function refused(r: Raw, status: number, code: string, what: string) {
  expect([r.status, problem(r).code], `${what}: ${r.body.slice(0, 300)}`).toEqual([status, code]);
}
/** Boshqa filial hujjati / filiali: backend devori — 404 error.notFound (mavjudligi ham oshkor boʻlmaydi). */
function walled(r: Raw, what: string) {
  refused(r, 404, "error.notFound", what);
}
/** Ikki marta bosish: kamida bittasi oʻtadi, 500 yoʻq (natija alohida — bir marta yozilgani tekshiriladi). */
function twice(pair: Raw[], what: string) {
  expect(pair.some(ok), `${what}: kamida bittasi oʻtadi — ${info(pair)}`).toBe(true);
  expect(Math.max(...pair.map((r) => r.status)), `${what}: 500 emas — ${info(pair)}`).toBeLessThan(500);
}

type Zone = { id: number; type: string };
type Warehouse = { id: number; name: string; zones: Zone[] };
type Firm = { id: number; code: string; wh: number; main: number; kassa: number };
type Ids = { a: Firm; b: Firm; product: number; customer: number; supplier: number };
async function ids(c: Api): Promise<Ids> {
  const branches = await c.get<{ id: number; name: string; code: string }[]>("/api/branches");
  const firm = async (name: RegExp, wh: RegExp, kassa: string) => {
    const b = branches.find((x) => name.test(x.name));
    expect(b, `filial ${name}`).toBeTruthy();
    const w = (await c.get<Warehouse[]>(`/api/warehouses?branchId=${b!.id}`)).find((x) => wh.test(x.name));
    expect(w, `ombor ${wh}`).toBeTruthy();
    const acc = await c.get<{ id: number; name: string }[]>(`/api/money-accounts?branchId=${b!.id}`);
    return {
      id: b!.id,
      code: b!.code,
      wh: w!.id,
      main: w!.zones.find((z) => z.type === "MAIN")?.id ?? 0,
      kassa: acc.find((x) => x.name === kassa)?.id ?? 0,
    };
  };
  const a = await firm(/^Toshkent/, /Markaziy ombor/, KASSA_A);
  const b = await firm(/E2E Samarqand/, /Samarqand ombori/, KASSA_B);
  const cps = async (role: string) =>
    (await c.get<{ items: { id: number; tin: string }[] }>(`/api/counterparties?role=${role}&q=Zz-27&size=50`)).items;
  const out = {
    a,
    b,
    product: (await c.get<{ items: { id: number; name: string }[] }>(`/api/products?q=${encodeURIComponent("Zz-27")}`)).items.find(
      (x) => x.name === PRODUCT.name,
    )?.id,
    customer: (await cps("CUSTOMER")).find((x) => x.tin === CUSTOMER.tin)?.id,
    supplier: (await cps("SUPPLIER")).find((x) => x.tin === SUPPLIER.tin)?.id,
  };
  for (const [k, v] of Object.entries({ ...out, aMain: a.main, aKassa: a.kassa, bMain: b.main, bKassa: b.kassa }))
    expect(v, `tayyorlov: ${k}`).toBeTruthy();
  expect(a.id, "ikki alohida filial").not.toBe(b.id);
  expect(a.code, "filial kodlari har xil").not.toBe(b.code);
  return out as Ids;
}

/** Hujjat raqami shu filial kodi bilan: «KR-TSH-000012». */
const numbered = (n: string, prefix: string, f: Firm) =>
  expect(n, `${prefix} raqami — ${f.code}`).toMatch(new RegExp(`^${prefix}-${f.code}-\\d{6}$`));

type Receipt = { id: number; number: string; status: string; lines: { id: number; qty: number }[] };
const receiptBody = (i: Ids, f: Firm, zone: number, invoice: string, qty: number, cost: bigint, batch: string) => ({
  warehouseId: f.wh,
  supplierId: i.supplier,
  receiptDate: today(),
  invoiceNumber: invoice,
  paymentType: "TRANSFER",
  prepaid: false,
  lines: [{ productId: i.product, batchNumber: batch, expiryDate: "2029-12-31", zoneId: zone, qty, bonusQty: 0, price: plain(cost) }],
});
const receiptsIn = async (c: Api, f: Firm, i: Ids) =>
  (await c.get<{ items: { id: number; status: string }[] }>(`/api/receipts?branchId=${f.id}&supplierId=${i.supplier}&size=100`)).items;

type Order = { id: number; number: string; status: string; total: string; lines: { id: number }[] };
type Payment = {
  id: number;
  number: string;
  branchId: number;
  status: string;
  amount: string;
  allocations: { docId: number; amount: string }[];
};
type OpenDocs = { debt: string; advance: string; docs: { docType: string; docId: number; docNumber: string; open: string }[] };
const mtOpen = (c: Api, f: Firm, i: Ids) => c.get<OpenDocs>(`/api/payments/customer/open-docs?branchId=${f.id}&customerId=${i.customer}`);
const ytOpen = (c: Api, f: Firm, i: Ids) => c.get<OpenDocs>(`/api/payments/supplier/open-docs?branchId=${f.id}&supplierId=${i.supplier}`);
const mtBody = (i: Ids, f: Firm, account: number, amount: bigint) => ({
  branchId: f.id,
  customerId: i.customer,
  accountId: account,
  amount: plain(amount),
});
const ytBody = (i: Ids, f: Firm, account: number, amount: bigint) => ({
  branchId: f.id,
  supplierId: i.supplier,
  accountId: account,
  amount: plain(amount),
});

type Buckets = { debt: string; advance: string };
type DebtReport = { rows: { counterpartyId: number; buckets: Buckets }[] };
/** Qarz hisoboti qatori: [qarz, avans] (filial yoki barcha filiallar). */
async function debtRow(c: Api, side: "customers" | "suppliers", party: number, branch?: number): Promise<[bigint, bigint]> {
  const q = branch === undefined ? "" : `?branchId=${branch}`;
  const b = (await c.get<DebtReport>(`/api/debts/${side}${q}`)).rows.find((r) => r.counterpartyId === party)?.buckets;
  return [cents(b?.debt), cents(b?.advance)];
}
async function balance(c: Api, f: Firm): Promise<bigint> {
  const acc = await c.get<{ id: number; balance: string }[]>(`/api/money-accounts?branchId=${f.id}`);
  return cents(acc.find((x) => x.id === f.kassa)?.balance);
}
type Card = { total: number; lines: { batch: string; qty: number }[]; moves: { in: number; out: number }[] };
const card = (c: Api, i: Ids, f?: Firm) => c.get<Card>(`/api/stock/product-card/${i.product}${f ? `?branchId=${f.id}` : ""}`);

/** Testlar orasidagi holat (serial). */
const st = { day: "", krA: 0, krB: 0, orderA: 0, orderB: 0, mtA: 0, mtB: 0, ytA: 0, ytB: 0, staff: [] as number[] };

// =====================================================================================================================

test.describe("Bir kompaniya — ikki firma", () => {
  test.describe.configure({ mode: "serial" });

  test.afterAll(async () => {
    // Yangi xodimlar bloklanadi — litsenziya oʻrni keyingi ssenariylarga boʻshaydi
    if (st.staff.length === 0) return;
    const c = await ceo();
    for (const id of st.staff) {
      const r = await c.raw(`/api/employees/${id}/block`, WHY);
      if (!ok(r)) console.warn(`ssenariy-27: xodim ${id} bloklanmadi — ${r.status} ${r.body.slice(0, 200)}`);
    }
    await c.dispose();
  });

  test("Tayyorlov (CEO, API): mahsulot, mijoz, YB, A va B kassalari, har filial narxi va sharti, B xodimlari (ombor, yigʻuvchi, markirovka), A buxgalteri", async () => {
    test.setTimeout(180_000);
    st.day = today();
    const c = await ceo();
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
    const branches = await c.get<{ id: number; name: string }[]>("/api/branches");
    const bA = branches.find((x) => /^Toshkent/.test(x.name))!.id;
    const bB = branches.find((x) => /E2E Samarqand/.test(x.name))!.id;
    await c.post("/api/money-accounts", { branchId: bA, kind: "CASH", name: KASSA_A });
    await c.post("/api/money-accounts", { branchId: bB, kind: "CASH", name: KASSA_B });
    const i = await ids(c);

    const base = (await c.get<{ id: number; base: boolean }[]>("/api/price-types")).find((x) => x.base)!.id;
    type Item = { id: number; direction: string; system: boolean; active: boolean };
    const items = (await c.get<Item[]>("/api/expense-items")).filter((x) => x.active && x.direction === "INCOME");
    const item = items.find((x) => !x.system) ?? items[0];
    expect(item, "kirim moddasi").toBeTruthy();
    for (const [f, price, cash] of [
      [i.a, PRICE_A, CASH_IN_A],
      [i.b, PRICE_B, CASH_IN_B],
    ] as const) {
      const zones = await c.get<{ id: number; name: string }[]>(`/api/sales-zones?branchId=${f.id}&activeOnly=true`);
      await c.post(
        `/api/counterparties/${i.customer}/terms/${f.id}`,
        {
          creditLimit: "10000000.00",
          paymentDays: 10,
          salesZoneId: (zones.find((z) => z.name === "Markaz E2E") ?? zones[0])?.id ?? null,
          minShelfLifeDays: null,
        },
        "put",
      );
      const no = await c.post<{ id: number }>("/api/price-changes", {
        branchId: f.id,
        effectiveFrom: st.day,
        note: "Ssenariy-27",
        lines: [{ productId: i.product, priceTypeId: base, newPrice: plain(price) }],
      });
      await c.post(`/api/price-changes/${no.id}/submit`, {});
      const op = await c.post<{ status: string }>("/api/cash-ops", {
        branchId: f.id,
        accountId: f.kassa,
        direction: "IN",
        itemId: item!.id,
        amount: plain(cash),
      });
      expect(op.status).toBe("POSTED");
    }
    expect([await balance(c, i.a), await balance(c, i.b)], "kassalar — har filialda oʻzi").toEqual([CASH_IN_A, CASH_IN_B]);

    for (const [e, branchId] of [
      [KEEPER_B, i.b.id],
      [PICKER_B, i.b.id],
      [MARKER_B, i.b.id],
      [ACC_A, i.a.id],
    ] as const) {
      const emp = await c.post<{ id: number }>("/api/employees", {
        ...e,
        branchId,
        fullName: `${e.firstName} ${e.lastName}`,
        temporaryPassword: TEMP_PASSWORD,
      });
      st.staff.push(emp.id);
      const u = await as(e.login, TEMP_PASSWORD);
      await u.post("/api/auth/password", { currentPassword: TEMP_PASSWORD, newPassword: PASSWORD });
      await u.dispose();
    }
    await c.dispose();
  });

  test("Kirim: bitta YB dan A ga va B ga; B kirimi A zonasiga — rad; B xodimi A kirimini qabul qila olmaydi; «Oʻtkazish» ikki marta — bitta", async () => {
    test.setTimeout(180_000);
    const c = await ceo();
    const i = await ids(c);

    // Notoʻgʻri filial: B ombori, A zonasi
    const wrong = await c.raw("/api/receipts", receiptBody(i, i.b, i.a.main, "Z27-XATO", 1, COST_B, "Z27-XATO"));
    refused(wrong, 400, "receipt.zoneInvalid", "B kirimi A zonasiga");
    expect(await receiptsIn(c, i.b, i), "B da kirim yaratilmadi").toEqual([]);

    // A: qoralama → B xodimi ochib/qabul qila olmaydi → qabul → oʻtkazish
    const krA = await c.post<Receipt>("/api/receipts", receiptBody(i, i.a, i.a.main, "Z27-F-A", Q_IN_A, COST_A, "Z27-A"));
    numbered(krA.number, "KR", i.a);
    const kb = await as(KEEPER_B.login, PASSWORD);
    walled(await kb.rawGet(`/api/receipts/${krA.id}`), "keeper.s27 (B) A kirimini ochadi");
    walled(
      await kb.raw(`/api/receipts/${krA.id}/accept`, {
        lines: krA.lines.map((l) => ({ lineId: l.id, receivedQty: l.qty, damagedQty: 0 })),
      }),
      "keeper.s27 (B) A kirimini qabul qiladi",
    );
    await kb.dispose();
    expect((await c.get<Receipt>(`/api/receipts/${krA.id}`)).status, "A kirimi oʻzgarmadi").toBe(krA.status);
    await c.post(`/api/receipts/${krA.id}/accept`, { lines: krA.lines.map((l) => ({ lineId: l.id, receivedQty: l.qty, damagedQty: 0 })) });
    await c.post(`/api/receipts/${krA.id}/post`, { resolution: null });
    st.krA = krA.id;

    // B: «Oʻtkazish» ikki marta (parallel)
    const krB = await c.post<Receipt>("/api/receipts", receiptBody(i, i.b, i.b.main, "Z27-F-B", Q_IN_B, COST_B, "Z27-B"));
    numbered(krB.number, "KR", i.b);
    // Ijobiy nazorat: keeper.s27 oʻz filiali kirimini ochadi (A dagi 404 — ruxsat yoʻqligidan emas)
    const kb2 = await as(KEEPER_B.login, PASSWORD);
    expect((await kb2.rawGet(`/api/receipts/${krB.id}`)).status, "keeper.s27 oʻz kirimi").toBe(200);
    await kb2.dispose();
    await c.post(`/api/receipts/${krB.id}/accept`, { lines: krB.lines.map((l) => ({ lineId: l.id, receivedQty: l.qty, damagedQty: 0 })) });
    const post = () => c.raw(`/api/receipts/${krB.id}/post`, { resolution: null });
    twice(await Promise.all([post(), post()]), "B kirimi «Oʻtkazish» ikki marta");
    st.krB = krB.id;
    for (const [id, f] of [
      [krA.id, i.a],
      [krB.id, i.b],
    ] as const) {
      expect((await c.get<Receipt>(`/api/receipts/${id}`)).status).toBe("POSTED");
      expect(
        (await receiptsIn(c, f, i)).map((r) => r.id),
        `${f.code}: faqat oʻz kirimi`,
      ).toEqual([id]);
    }

    // Qoldiq va YB qarzi — har filialda alohida, tiyinigacha
    expect([(await card(c, i, i.a)).total, (await card(c, i, i.b)).total, (await card(c, i)).total], "qoldiq A / B / barcha").toEqual([
      Q_IN_A,
      Q_IN_B,
      Q_IN_A + Q_IN_B,
    ]);
    expect(await debtRow(c, "suppliers", i.supplier, i.a.id), "YB qarzi A").toEqual([KR_A, 0n]);
    expect(await debtRow(c, "suppliers", i.supplier, i.b.id), "YB qarzi B (ikki marta bosish — bir marta)").toEqual([KR_B, 0n]);
    expect(await debtRow(c, "suppliers", i.supplier), "YB qarzi barcha filiallar").toEqual([KR_A + KR_B, 0n]);
    await c.dispose();
  });

  test("Sotuv: A dan 4, B dan 3 (oʻzi olib ketadi) — har filialda oʻz narxi; B da A qoldigʻidan sotib boʻlmaydi; A xodimi B buyurtmasini ochmaydi", async () => {
    test.setTimeout(240_000);
    const c = await ceo();
    const i = await ids(c);
    const draft = (f: Firm, qty: number) =>
      c.post<Order>("/api/orders", {
        warehouseId: f.wh,
        customerId: i.customer,
        deliveryType: "PICKUP",
        paymentType: "TRANSFER",
        lines: [{ productId: i.product, qty }],
      });

    // Ataylab: B da B qoldigʻidan koʻp (A da yetarli) — rad
    const over = await draft(i.b, Q_IN_B + 1);
    const sub = await c.raw(`/api/orders/${over.id}/submit`, {});
    refused(sub, 400, "order.hasErrors", "B qoldigʻidan koʻp");
    await c.raw(`/api/orders/${over.id}/cancel`, WHY);

    const sell = async (f: Firm, qty: number, keeper: string, picker: string, marker: string, pickerName: RegExp): Promise<Order> => {
      const o = await draft(f, qty);
      numbered(o.number, "BY", f);
      const url = `/api/orders/${o.id}`;
      const s = await c.post<Order>(`${url}/submit`, {});
      expect(s.status, "limit ichida — tasdiqsiz navbatga").toBe("QUEUED");
      const k = await as(keeper, PASSWORD);
      await k.post(`${url}/time`, { pickMinutes: 15, markMinutes: 10 });
      const p = (await k.get<{ id: number; name: string }[]>(`/api/orders/pickers?branchId=${f.id}`)).find((x) => pickerName.test(x.name));
      expect(p, `${picker} ${f.code} yigʻuvchilari roʻyxatida`).toBeTruthy();
      await k.post(`${url}/assign-picker`, { pickerId: p!.id, reason: "Ssenariy-27" });
      const pk = await as(picker, PASSWORD);
      const picking = await pk.post<Order>(`${url}/pick/start`);
      await pk.post(`${url}/pick/finish`, { lines: picking.lines.map((l) => ({ lineId: l.id })) });
      await pk.dispose();
      // «Markirovka» moduli yoqilgan (OrderPicking: yigʻishdan keyin MARKING) — ikkala filialda
      expect((await k.get<Order>(url)).status, `${f.code}: yigʻishdan keyin markirovka`).toBe("MARKING");
      const mk = await as(marker, PASSWORD);
      const work = await mk.post<{ unmarkedLines: { lineId: number }[] }>(`/api/marking/orders/${o.id}/start`);
      await mk.post(`/api/marking/orders/${o.id}/confirm`, { lineIds: work.unmarkedLines.map((l) => l.lineId) });
      await mk.post(`/api/marking/orders/${o.id}/finish`, { verified: false });
      await mk.dispose();
      await k.post(`${url}/check`, { checkedLines: o.lines.map((l) => l.id), places: 1 });
      await k.dispose();
      await c.post("/api/trips/pickup", { orderId: o.id });
      await c.post(`/api/trips/pickup/${o.id}/handover`);
      const done = await c.get<Order>(url);
      expect(done.status).toBe("DELIVERED");
      return done;
    };
    const oA = await sell(i.a, Q_SOLD_A, "keeper.1", "picker.1", "marker.1", /Yigʻuvchiyev/);
    const oB = await sell(i.b, Q_SOLD_B, KEEPER_B.login, PICKER_B.login, MARKER_B.login, /(?=.*Pulat)(?=.*Yigirmayettiyev)/);
    st.orderA = oA.id;
    st.orderB = oB.id;
    expect([cents(oA.total), cents(oB.total)], "buyurtma summasi — filial narxi × miqdor").toEqual([SALE_A, SALE_B]);

    // Filial devori: buyurtmalar
    const ka = await as("keeper.1", PASSWORD);
    expect((await ka.rawGet(`/api/orders/${oA.id}`)).status, "keeper.1 oʻz buyurtmasini ochadi").toBe(200);
    walled(await ka.rawGet(`/api/orders/${oB.id}`), "keeper.1 (A) B buyurtmasini ochadi");
    await ka.dispose();
    const kb = await as(KEEPER_B.login, PASSWORD);
    walled(await kb.rawGet(`/api/orders/${oA.id}`), "keeper.s27 (B) A buyurtmasini ochadi");
    await kb.dispose();

    // Sotuv hujjatlari (SV) — har filialda oʻz prefiksi, mijoz qarzi alohida
    const [odA, odB] = [await mtOpen(c, i.a, i), await mtOpen(c, i.b, i)];
    expect(
      odA.docs.map((d) => [d.docType, cents(d.open)]),
      "A ochiq hujjatlari",
    ).toEqual([["SV", SALE_A]]);
    expect(
      odB.docs.map((d) => [d.docType, cents(d.open)]),
      "B ochiq hujjatlari",
    ).toEqual([["SV", SALE_B]]);
    numbered(odA.docs[0].docNumber, "SV", i.a);
    numbered(odB.docs[0].docNumber, "SV", i.b);
    expect([(await card(c, i, i.a)).total, (await card(c, i, i.b)).total]).toEqual([Q_IN_A - Q_SOLD_A, Q_IN_B - Q_SOLD_B]);
    await c.dispose();
  });

  test("MT: notoʻgʻri filial kassasi va B hujjatiga taqsimot — rad; A da ortiqcha (ikki marta bosish) — avans A da qoladi, B qarzini yopmaydi", async () => {
    test.setTimeout(180_000);
    const c = await ceo();
    const i = await ids(c);
    const live = async (f: Firm) =>
      (await c.get<Payment[]>(`/api/payments/customer?branchId=${f.id}&customerId=${i.customer}`)).filter((p) => p.status !== "CANCELLED");

    // A toʻlovi B kassasiga — rad
    refused(await c.raw("/api/payments/customer", mtBody(i, i.a, i.b.kassa, MT_A)), 400, "payment.accountUnknown", "A MT — B kassasi");
    expect(await live(i.a), "A da MT yaratilmadi").toEqual([]);

    // A MT ni B sotuviga qoʻlda taqsimlash — rad (A da bunday ochiq hujjat yoʻq)
    const svB = (await mtOpen(c, i.b, i)).docs[0];
    const mtA = await c.post<Payment>("/api/payments/customer", mtBody(i, i.a, i.a.kassa, MT_A));
    numbered(mtA.number, "MT", i.a);
    refused(
      await c.raw(`/api/payments/customer/${mtA.id}/post`, {
        allocations: [{ docType: svB.docType, docId: svB.docId, amount: plain(MT_B) }],
      }),
      400,
      "payment.allocUnknown",
      "A MT → B sotuvi",
    );
    expect(cents((await mtOpen(c, i.b, i)).debt), "B qarzi oʻzgarmadi").toBe(SALE_B);

    // «Oʻtkazish» ikki marta — bitta oʻtkazish
    const postA = () => c.raw(`/api/payments/customer/${mtA.id}/post`, { allocations: null });
    twice(await Promise.all([postA(), postA()]), "A MT «Oʻtkazish» ikki marta");
    st.mtA = mtA.id;
    expect(await balance(c, i.a), "A kassasi — bir marta").toBe(CASH_IN_A + MT_A);
    expect(await balance(c, i.b), "B kassasi oʻzgarmadi").toBe(CASH_IN_B);

    const odA = await mtOpen(c, i.a, i);
    expect([odA.docs.length, cents(odA.advance)], "A: qarz yopildi, ortigʻi avans").toEqual([0, ADV_A]);
    const odB = await mtOpen(c, i.b, i);
    expect([cents(odB.debt), cents(odB.advance)], "B: qarz joyida, A avansi B ga oʻtmaydi").toEqual([SALE_B, 0n]);
    const pre = await c.get<{ advance: string; available: string }>(
      `/api/advance-offsets/customer/preview?branchId=${i.b.id}&counterpartyId=${i.customer}`,
    );
    expect([cents(pre.advance), cents(pre.available)], "B da hisobga olinadigan avans yoʻq").toEqual([0n, 0n]);

    // B: qisman MT
    const mtB = await c.post<Payment>("/api/payments/customer", mtBody(i, i.b, i.b.kassa, MT_B));
    numbered(mtB.number, "MT", i.b);
    await c.post(`/api/payments/customer/${mtB.id}/post`, { allocations: null });
    st.mtB = mtB.id;
    expect(cents((await mtOpen(c, i.b, i)).debt), "B qarzi = sotuv − MT").toBe(DEBT_B);
    expect(cents((await mtOpen(c, i.a, i)).advance), "A avansi oʻzgarmadi").toBe(ADV_A);
    expect([(await live(i.a)).length, (await live(i.b)).length], "har filialda bitta MT").toEqual([1, 1]);
    await c.dispose();
  });

  test("YT: B toʻlovi A kassasidan — rad; A da qisman, B da ortiqcha (tasdiq ikki marta) — avans B da, A qarzini yopmaydi", async () => {
    test.setTimeout(180_000);
    const c = await ceo();
    const i = await ids(c);
    const yt = (id: number, action = "") => `/api/payments/supplier/${id}${action}`;

    refused(await c.raw("/api/payments/supplier", ytBody(i, i.b, i.a.kassa, YT_B)), 400, "payment.accountUnknown", "B YT — A kassasi");
    expect(await c.get<Payment[]>(`/api/payments/supplier?branchId=${i.b.id}&supplierId=${i.supplier}`), "B da YT yaratilmadi").toEqual([]);

    const ytA = await c.post<Payment>("/api/payments/supplier", ytBody(i, i.a, i.a.kassa, YT_A));
    numbered(ytA.number, "YT", i.a);
    await c.post(yt(ytA.id, "/send"));
    await c.post(yt(ytA.id, "/approve"), {});
    st.ytA = ytA.id;

    const ytB = await c.post<Payment>("/api/payments/supplier", ytBody(i, i.b, i.b.kassa, YT_B));
    numbered(ytB.number, "YT", i.b);
    await c.post(yt(ytB.id, "/send"));
    const approve = () => c.raw(yt(ytB.id, "/approve"), {});
    twice(await Promise.all([approve(), approve()]), "B YT «Tasdiqlash» ikki marta");
    st.ytB = ytB.id;
    for (const id of [ytA.id, ytB.id]) expect((await c.get<Payment>(yt(id))).status).toBe("POSTED");

    expect([await balance(c, i.a), await balance(c, i.b)], "kassalar — pul bir marta chiqdi").toEqual([KASSA_A_END, KASSA_B_END]);
    const [oA, oB] = [await ytOpen(c, i.a, i), await ytOpen(c, i.b, i)];
    expect([cents(oA.debt), cents(oA.advance)], "A: YB qarzi = kirim − YT, B avansi bu yerga oʻtmaydi").toEqual([SUP_DEBT_A, 0n]);
    expect([oB.docs.length, cents(oB.advance)], "B: qarz yopildi, ortigʻi avans").toEqual([0, SUP_ADV_B]);
    await c.dispose();
  });

  test("Filial devori: A buxgalteri B toʻlovi/kirimi/qarzini id bilan ochmaydi, bekor qilmaydi, B nomidan toʻlov yaratmaydi", async () => {
    const c = await ceo();
    const i = await ids(c);
    const u = await as(ACC_A.login, PASSWORD);
    // Ijobiy nazorat: oʻz filiali ochiladi (rad faqat ruxsat yoʻqligidan emas)
    expect((await u.rawGet(`/api/payments/customer/${st.mtA}`)).status, "oʻz MT si").toBe(200);
    expect((await u.rawGet(`/api/receipts/${st.krA}`)).status, "oʻz kirimi").toBe(200);
    walled(await u.rawGet(`/api/payments/customer/${st.mtB}`), "B MT sini ochish");
    walled(await u.rawGet(`/api/payments/supplier/${st.ytB}`), "B YT sini ochish");
    walled(await u.rawGet(`/api/receipts/${st.krB}`), "B kirimini ochish");
    expect((await u.rawGet(`/api/payments/supplier/${st.ytA}`)).status, "oʻz YT si").toBe(200);
    // Yaratish va oʻzgartirish: oʻz filialida — oʻtadi (qoralama, CEO bekor qiladi), B da — 404
    const ownMt = await u.raw("/api/payments/customer", mtBody(i, i.a, i.a.kassa, 100n));
    expect(ownMt.status, `A da MT qoralamasi: ${ownMt.body.slice(0, 300)}`).toBe(201);
    const mtDraft = JSON.parse(ownMt.body) as Payment;
    const edit = await u.raw(`/api/payments/customer/${mtDraft.id}`, mtBody(i, i.a, i.a.kassa, 200n), "put");
    expect(edit.status, `oʻz MT qoralamasini oʻzgartirish: ${edit.body.slice(0, 300)}`).toBe(200);
    walled(await u.raw(`/api/payments/customer/${st.mtB}`, mtBody(i, i.a, i.a.kassa, 200n), "put"), "B MT sini oʻzgartirish");
    walled(await u.raw("/api/payments/customer", mtBody(i, i.b, i.b.kassa, 100n)), "B nomidan MT");
    const ownYt = await u.raw("/api/payments/supplier", ytBody(i, i.a, i.a.kassa, 100n));
    expect(ownYt.status, `A da YT qoralamasi: ${ownYt.body.slice(0, 300)}`).toBe(201);
    const ytDraft = JSON.parse(ownYt.body) as Payment;
    walled(await u.raw("/api/payments/supplier", ytBody(i, i.b, i.b.kassa, 100n)), "B nomidan YT");
    expect(
      (await u.rawGet(`/api/payments/customer/open-docs?branchId=${i.a.id}&customerId=${i.customer}`)).status,
      "oʻz ochiq hujjatlari",
    ).toBe(200);
    walled(await u.rawGet(`/api/payments/customer/open-docs?branchId=${i.b.id}&customerId=${i.customer}`), "B ochiq hujjatlari");
    // Qarz hisoboti: B filtri va «barcha filiallar» — rad (bitta filial xodimi); oʻz filiali — faqat A raqamlari
    walled(await u.rawGet(`/api/debts/customers?branchId=${i.b.id}`), "B mijozlar qarzi");
    walled(await u.rawGet("/api/debts/customers"), "barcha filiallar mijozlar qarzi");
    walled(await u.rawGet(`/api/debts/suppliers?branchId=${i.b.id}`), "B YB qarzi");
    expect(await debtRow(u, "customers", i.customer, i.a.id), "A buxgalteri: oʻz filiali").toEqual([0n, ADV_A]);
    expect(await debtRow(u, "suppliers", i.supplier, i.a.id), "A buxgalteri: oʻz YB qarzi").toEqual([SUP_DEBT_A, 0n]);
    await u.dispose();
    await c.post(`/api/payments/customer/${mtDraft.id}/cancel`, WHY);
    await c.post(`/api/payments/supplier/${ytDraft.id}/cancel`, WHY);
    expect((await c.get<Payment>(`/api/payments/customer/${st.mtB}`)).status, "B MT oʻzgarmadi").toBe("POSTED");
    expect(cents((await mtOpen(c, i.b, i)).debt), "B qarzi oʻzgarmadi").toBe(DEBT_B);
    await c.dispose();
  });

  test("SOLISHTIRISH: har filialda qoldiq = jurnal, qarz = hujjatlar − toʻlovlar = akt = hisobot, kassa = tushum − chiqim; barcha = A + B", async () => {
    const c = await ceo();
    const i = await ids(c);
    const d = today();

    // 1) Qoldiq = jurnal; partiyalar oʻz filialida
    const [cA, cB, cAll] = [await card(c, i, i.a), await card(c, i, i.b), await card(c, i)];
    for (const [k, x] of [
      ["A", cA],
      ["B", cB],
      ["barcha", cAll],
    ] as const)
      expect(
        x.moves.reduce((s, m) => s + m.in - m.out, 0),
        `${k}: jurnal yigʻindisi = qoldiq`,
      ).toBe(x.total);
    expect([cA.total, cB.total, cAll.total]).toEqual([Q_IN_A - Q_SOLD_A, Q_IN_B - Q_SOLD_B, Q_IN_A - Q_SOLD_A + Q_IN_B - Q_SOLD_B]);
    expect(
      cA.lines.filter((l) => l.qty > 0).map((l) => l.batch),
      "A da faqat A partiyasi",
    ).toEqual(["Z27-A"]);
    expect(
      cB.lines.filter((l) => l.qty > 0).map((l) => l.batch),
      "B da faqat B partiyasi",
    ).toEqual(["Z27-B"]);

    // 2) Mijoz qarzi: hisobot = akt = hujjatlar − toʻlovlar; barcha filiallar — yigʻindi (A avansi B qarzidan ayrilmaydi)
    expect(await debtRow(c, "customers", i.customer, i.a.id), "mijoz A: [qarz, avans]").toEqual([0n, ADV_A]);
    expect(await debtRow(c, "customers", i.customer, i.b.id), "mijoz B").toEqual([DEBT_B, 0n]);
    expect(await debtRow(c, "customers", i.customer), "mijoz barcha filiallar = A + B").toEqual([DEBT_B, ADV_A]);
    type Act = { opening: string; closing: string; debitTotal: string; creditTotal: string };
    const act = (side: string, party: number, f: Firm) =>
      c.get<Act>(`/api/debts/${side}/${party}/act?branchId=${f.id}&from=${st.day}&to=${d}`);
    const closing = async (side: string, party: number, f: Firm) => {
      const a = await act(side, party, f);
      expect(cents(a.closing), `${side} akt ${f.code}: yakuniy = boshi + debet − kredit`).toBe(
        cents(a.opening) + cents(a.debitTotal) - cents(a.creditTotal),
      );
      return [cents(a.opening), cents(a.debitTotal), cents(a.creditTotal), cents(a.closing)];
    };
    expect(await closing("customers", i.customer, i.a), "mijoz akti A").toEqual([0n, SALE_A, MT_A, -ADV_A]);
    expect(await closing("customers", i.customer, i.b), "mijoz akti B").toEqual([0n, SALE_B, MT_B, DEBT_B]);

    // 3) YB qarzi
    expect(await debtRow(c, "suppliers", i.supplier, i.a.id), "YB A").toEqual([SUP_DEBT_A, 0n]);
    expect(await debtRow(c, "suppliers", i.supplier, i.b.id), "YB B").toEqual([0n, SUP_ADV_B]);
    expect(await debtRow(c, "suppliers", i.supplier), "YB barcha filiallar = A + B").toEqual([SUP_DEBT_A, SUP_ADV_B]);
    const sA = await act("suppliers", i.supplier, i.a);
    const sB = await act("suppliers", i.supplier, i.b);
    expect([cents(sA.closing), cents(sB.closing)], "YB akti: A qarz, B avans (manfiy)").toEqual([SUP_DEBT_A, -SUP_ADV_B]);

    // 4) Kassa = tushum − chiqim (koʻchirma)
    for (const [f, inc, exp] of [
      [i.a, CASH_IN_A + MT_A, YT_A],
      [i.b, CASH_IN_B + MT_B, YT_B],
    ] as const) {
      const s = await c.get<{ opening: string; income: string; expense: string; closing: string; moves: { amount: string }[] }>(
        `/api/money-accounts/${f.kassa}/statement?from=${st.day}&to=${d}`,
      );
      expect([cents(s.opening), cents(s.income), cents(s.expense), cents(s.closing)], `kassa ${f.code}`).toEqual([0n, inc, exp, inc - exp]);
      expect(cents(s.closing), `kassa ${f.code}: koʻchirma = qoldiq`).toBe(await balance(c, f));
    }

    // 5) Savdo hisoboti: filial filtri bilan — oʻz sotuvi, filtrsiz — yigʻindi
    type Row = { name: string; sales: string; net: string };
    const sales = async (f?: Firm) =>
      cents(
        (
          await c.get<{ rows: Row[] }>(`/api/reports/sales?${f ? `branchId=${f.id}&` : ""}from=${st.day}&to=${d}&groupBy=CUSTOMER`)
        ).rows.find((r) => r.name === CUSTOMER.name)?.sales,
      );
    expect([await sales(i.a), await sales(i.b), await sales()], "savdo hisoboti A / B / barcha").toEqual([SALE_A, SALE_B, SALE_A + SALE_B]);
    await c.dispose();
  });
});
