import { expect, test } from "@playwright/test";
import { as, ceo, cents, plain, today, type Api } from "./kochirish";
import {
  CUSTOMER,
  KEEPER_B,
  MARKER_B,
  PASSWORD,
  PICKER_B,
  TEMP_PASSWORD,
  balance,
  card,
  debtRow,
  ids,
  numbered,
  ok,
  refused,
  walled,
  type Firm,
  type Ids,
  type Order,
} from "./ikki-firma";

/**
 * Sinovchi xodim — 27b-ssenariy: «Bir kompaniya — ikki firma», 2-qism: reys/haydovchi orqali yetkazish va qaytarish (QM).
 *
 * Bogʻliqlik («zanjir» guruhi): first-run (ikki filial, omborlar, «Markirovka» moduli), roles-chain (keeper.1, picker.1, marker.1 — A)
 * va 27-ssenariy (Zz-27 mahsulot/mijoz/kassalar, narxlar, qoldiq; B xodimlari keeper.s27, picker.s27, marker.s27 — 27 oxirida
 * bloklangan, bu yerda blokdan chiqariladi va oxirida yana bloklanadi). Raqamlar 27 dan keyingi holatga nisbatan (boshlangʻich snimok).
 *
 * Zanjir: A dan 2 va B dan 2 dona naqd yetkazish buyurtmasi → reys: A va B buyurtmasi bitta reysda — rad; A mashinasi B buyurtmasiga
 * — rad; A reysiga B buyurtmasini qoʻshish — rad (CEO: trip.mixedBranches; A xodimi: 404) → har filialda oʻz reysi, oʻz haydovchisi →
 * haydovchi naqd oladi → reys puli B kassasiga — rad; «Qabul» ikki marta — bittasi → B da 1 dona QM (koʻp — rad).
 * SOLISHTIRISH (tiyinigacha): har filialda qoldiq = jurnal (A + B = barcha), kassa = boshi + haydovchi naqdi = koʻchirma, mijoz qarzi
 * faqat B da QM ga kamayadi, A dagi avans joyida; savdo hisoboti filial filtri bilan; reys, MT, QM raqamlari — filial kodi bilan.
 */
const WHY = { reason: "Ssenariy-27b" };
const PNG = Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==", "base64");
const DRIVER_A = { login: "driver.s27a", firstName: "Dilshod", lastName: "Yigirmayettiyev", roleCode: "DRIVER", phone: "918772705" };
const DRIVER_B = { login: "driver.s27b", firstName: "Doniyor", lastName: "Yigirmayettiyev", roleCode: "DRIVER", phone: "918772706" };
const PLATE_A = "01 Z 271 AA";
const PLATE_B = "30 Z 272 BB";

// ===== Kutilgan raqamlar (tiyin / dona) =====
const PRICE_A = 1_500_055n; // 15 000,55 — 27 dagi A narxi
const PRICE_B = 1_700_033n; // 17 000,33 — 27 dagi B narxi
const Q_A = 2;
const Q_B = 2;
const Q_RET = 1;
const SALE_A = PRICE_A * BigInt(Q_A); // 30 001,10
const SALE_B = PRICE_B * BigInt(Q_B); // 34 000,66
const QM_B = PRICE_B * BigInt(Q_RET); // 17 000,33

type Snapshot = {
  stock: [number, number];
  kassa: [bigint, bigint];
  debtA: [bigint, bigint];
  debtB: [bigint, bigint];
  sales: [bigint, bigint];
  returns: [bigint, bigint];
};
type Trip = { id: number; number: string; branchId: number; status: string; stops: { id: number; orderId: number }[] };
type Options = { vehicles: { id: number; plateNumber: string }[]; drivers: { id: number; fullName: string }[] };

/** Testlar orasidagi holat (serial). */
const st = {
  day: "",
  base: null as Snapshot | null,
  oA: 0,
  oB: 0,
  tripA: 0,
  tripB: 0,
  qm: 0,
  staff: [] as number[],
};

type Row = { name: string; sales: string; returns: string };
async function salesRow(c: Api, f: Firm): Promise<[bigint, bigint]> {
  const r = (await c.get<{ rows: Row[] }>(`/api/reports/sales?branchId=${f.id}&from=${st.day}&to=${today()}&groupBy=CUSTOMER`)).rows.find(
    (x) => x.name === CUSTOMER.name,
  );
  return [cents(r?.sales), cents(r?.returns)];
}
async function snapshot(c: Api, i: Ids): Promise<Snapshot> {
  const [sA, sB] = [await salesRow(c, i.a), await salesRow(c, i.b)];
  return {
    stock: [(await card(c, i, i.a)).total, (await card(c, i, i.b)).total],
    kassa: [await balance(c, i.a), await balance(c, i.b)],
    debtA: await debtRow(c, "customers", i.customer, i.a.id),
    debtB: await debtRow(c, "customers", i.customer, i.b.id),
    sales: [sA[0], sB[0]],
    returns: [sA[1], sB[1]],
  };
}
async function vehicleAndDriver(c: Api, f: Firm, plate: string, driver: RegExp) {
  const o = await c.get<Options>(`/api/trips/options?branchId=${f.id}`);
  const v = o.vehicles.find((x) => x.plateNumber === plate);
  const d = o.drivers.find((x) => driver.test(x.fullName));
  expect(v && d, `${f.code}: mashina va haydovchi`).toBeTruthy();
  return { vehicleId: v!.id, driverId: d!.id };
}

test.describe("Ikki firma — reys va qaytarish", () => {
  test.describe.configure({ mode: "serial" });

  test.afterAll(async () => {
    if (st.staff.length === 0) return;
    const c = await ceo();
    for (const id of st.staff) {
      const r = await c.raw(`/api/employees/${id}/block`, WHY);
      if (!ok(r)) console.warn(`ssenariy-27b: xodim ${id} bloklanmadi — ${r.status} ${r.body.slice(0, 200)}`);
    }
    await c.dispose();
  });

  test("Tayyorlov (CEO): B xodimlari blokdan chiqadi, har filialda haydovchi va mashina; boshlangʻich snimok", async () => {
    test.setTimeout(180_000);
    st.day = today();
    const c = await ceo();
    const i = await ids(c);
    const emps = await c.get<{ id: number; login: string; status: string }[]>(`/api/employees?branchId=${i.b.id}`);
    for (const e of [KEEPER_B, PICKER_B, MARKER_B]) {
      const x = emps.find((y) => y.login === e.login);
      expect(x, `${e.login} (27-ssenariy)`).toBeTruthy();
      if (x!.status === "BLOCKED") await c.post(`/api/employees/${x!.id}/unblock`, {});
      st.staff.push(x!.id);
    }
    for (const [e, f, plate] of [
      [DRIVER_A, i.a, PLATE_A],
      [DRIVER_B, i.b, PLATE_B],
    ] as const) {
      const emp = await c.post<{ id: number }>("/api/employees", {
        ...e,
        branchId: f.id,
        fullName: `${e.firstName} ${e.lastName}`,
        temporaryPassword: TEMP_PASSWORD,
      });
      st.staff.push(emp.id);
      const u = await as(e.login, TEMP_PASSWORD);
      await u.post("/api/auth/password", { currentPassword: TEMP_PASSWORD, newPassword: PASSWORD });
      await u.dispose();
      await c.post("/api/vehicles", { branchId: f.id, plateNumber: plate, model: "Labo", hasRefrigerator: false });
    }
    st.base = await snapshot(c, i);
    expect(st.base.stock[0], "A da sotishga yetadi").toBeGreaterThanOrEqual(Q_A);
    expect(st.base.stock[1], "B da sotishga yetadi").toBeGreaterThanOrEqual(Q_B);
    await c.dispose();
  });

  test("Buyurtmalar: A dan 2, B dan 2 dona — naqd, yetkazib berish; yigʻish, markirovka, tekshiruv — reysga tayyor", async () => {
    test.setTimeout(240_000);
    const c = await ceo();
    const i = await ids(c);
    const ready = async (f: Firm, qty: number, keeper: string, picker: string, marker: string, pickerName: RegExp) => {
      const o = await c.post<Order>("/api/orders", {
        warehouseId: f.wh,
        customerId: i.customer,
        deliveryType: "DELIVERY",
        paymentType: "CASH",
        lines: [{ productId: i.product, qty }],
      });
      numbered(o.number, "BY", f);
      const url = `/api/orders/${o.id}`;
      expect((await c.post<Order>(`${url}/submit`, {})).status, "naqd — tasdiqsiz navbatga").toBe("QUEUED");
      const k = await as(keeper, PASSWORD);
      await k.post(`${url}/time`, { pickMinutes: 15, markMinutes: 10 });
      const p = (await k.get<{ id: number; name: string }[]>(`/api/orders/pickers?branchId=${f.id}`)).find((x) => pickerName.test(x.name));
      expect(p, `${picker} ${f.code} yigʻuvchilari roʻyxatida`).toBeTruthy();
      await k.post(`${url}/assign-picker`, { pickerId: p!.id, reason: "Ssenariy-27b" });
      const pk = await as(picker, PASSWORD);
      const picking = await pk.post<Order>(`${url}/pick/start`);
      await pk.post(`${url}/pick/finish`, { lines: picking.lines.map((l) => ({ lineId: l.id })) });
      await pk.dispose();
      expect((await k.get<Order>(url)).status, `${f.code}: yigʻishdan keyin markirovka`).toBe("MARKING");
      const mk = await as(marker, PASSWORD);
      const work = await mk.post<{ unmarkedLines: { lineId: number }[] }>(`/api/marking/orders/${o.id}/start`);
      await mk.post(`/api/marking/orders/${o.id}/confirm`, { lineIds: work.unmarkedLines.map((l) => l.lineId) });
      await mk.post(`/api/marking/orders/${o.id}/finish`, { verified: false });
      await mk.dispose();
      await k.post(`${url}/check`, { checkedLines: o.lines.map((l) => l.id), places: 1 });
      await k.dispose();
      const done = await c.get<Order>(url);
      expect(done.status, `${f.code}: reysga tayyor`).toBe("DOCUMENTING");
      return done;
    };
    const oA = await ready(i.a, Q_A, "keeper.1", "picker.1", "marker.1", /Yigʻuvchiyev/);
    const oB = await ready(i.b, Q_B, KEEPER_B.login, PICKER_B.login, MARKER_B.login, /(?=.*Pulat)(?=.*Yigirmayettiyev)/);
    expect([cents(oA.total), cents(oB.total)], "buyurtma = filial narxi × miqdor").toEqual([SALE_A, SALE_B]);
    st.oA = oA.id;
    st.oB = oB.id;
    await c.dispose();
  });

  test("Reys: ikki filial buyurtmasi bitta reysda, A mashinasi B buyurtmasiga, A reysiga B buyurtmasi — rad; har filialda oʻz reysi", async () => {
    const c = await ceo();
    const i = await ids(c);
    const a = await vehicleAndDriver(c, i.a, PLATE_A, /Dilshod/);
    const b = await vehicleAndDriver(c, i.b, PLATE_B, /Doniyor/);
    const trip = (vd: { vehicleId: number; driverId: number }, orderIds: number[]) => ({ ...vd, tripDate: today(), orderIds });

    refused(await c.raw("/api/trips", trip(a, [st.oA, st.oB])), 400, "trip.mixedBranches", "A va B buyurtmasi bitta reysda");
    refused(await c.raw("/api/trips", trip(a, [st.oB])), 400, "trip.vehicleUnknown", "A mashinasi — B buyurtmasi");
    refused(
      await c.raw("/api/trips", trip({ vehicleId: b.vehicleId, driverId: a.driverId }, [st.oB])),
      400,
      "trip.driverUnknown",
      "A haydovchisi — B reysi",
    );

    const tA = await c.post<Trip>("/api/trips", trip(a, [st.oA]));
    numbered(tA.number, "RS", i.a);
    refused(await c.raw(`/api/trips/${tA.id}/orders`, { orderIds: [st.oB] }), 400, "trip.mixedBranches", "A reysiga B buyurtmasi");
    const k1 = await as("keeper.1", PASSWORD);
    walled(await k1.raw(`/api/trips/${tA.id}/orders`, { orderIds: [st.oB] }), "keeper.1 A reysiga B buyurtmasi");
    await k1.dispose();
    expect(
      (await c.get<Trip>(`/api/trips/${tA.id}`)).stops.map((s) => s.orderId),
      "A reysida faqat A buyurtmasi",
    ).toEqual([st.oA]);

    const tB = await c.post<Trip>("/api/trips", trip(b, [st.oB]));
    numbered(tB.number, "RS", i.b);
    st.tripA = tA.id;
    st.tripB = tB.id;

    // Filial devori: reys kartochkasi
    const ka = await as("keeper.1", PASSWORD);
    expect((await ka.rawGet(`/api/trips/${tA.id}`)).status, "keeper.1 oʻz reysi").toBe(200);
    walled(await ka.rawGet(`/api/trips/${tB.id}`), "keeper.1 (A) B reysini ochadi");
    await ka.dispose();
    const kb = await as(KEEPER_B.login, PASSWORD);
    expect((await kb.rawGet(`/api/trips/${tB.id}`)).status, "keeper.s27 oʻz reysi").toBe(200);
    walled(await kb.rawGet(`/api/trips/${tA.id}`), "keeper.s27 (B) A reysini ochadi");
    await kb.dispose();
    await c.dispose();
  });

  test("Haydovchilar naqd oladi; reys puli B kassasiga — rad; «Qabul» ikki marta — bittasi; kassa har filialda alohida", async () => {
    test.setTimeout(180_000);
    const c = await ceo();
    const i = await ids(c);
    for (const [login, tripId, cash] of [
      [DRIVER_A.login, st.tripA, SALE_A],
      [DRIVER_B.login, st.tripB, SALE_B],
    ] as const) {
      const dr = await as(login, PASSWORD);
      const t = await c.get<Trip>(`/api/trips/${tripId}`);
      await dr.post(`/api/trips/${tripId}/load-all`);
      await dr.post(`/api/trips/${tripId}/start`);
      const form = new FormData();
      form.append("file", new File([PNG], "yetkazildi.png", { type: "image/png" }));
      const up = await dr.multipart(`/api/trips/${tripId}/stops/${t.stops[0].id}/photos`, form);
      expect([200, 201], `${login} rasm: ${up.status} ${up.body.slice(0, 200)}`).toContain(up.status);
      await dr.post(`/api/trips/${tripId}/stops/${t.stops[0].id}/deliver`, { cash: plain(cash) });
      await dr.post(`/api/trips/${tripId}/finish`);
      await dr.dispose();
    }
    for (const id of [st.oA, st.oB]) expect((await c.get<Order>(`/api/orders/${id}`)).status).toBe("DELIVERED");
    const base = st.base!;
    expect([await balance(c, i.a), await balance(c, i.b)], "naqd haydovchida — kassalar oʻzgarmagan").toEqual(base.kassa);

    // Notoʻgʻri filial kassasi
    const accept = (tripId: number, f: Firm, amount: bigint) =>
      c.raw(`/api/trips/${tripId}/cash/accept`, { accountId: f.kassa, received: plain(amount) });
    refused(await accept(st.tripA, i.b, SALE_A), 400, "payment.cashAccountRequired", "A reysi puli B kassasiga");
    expect([await balance(c, i.a), await balance(c, i.b)], "rad — hech narsa yozilmadi").toEqual(base.kassa);

    // A: ikki parallel qabul — bittasi
    const pair = await Promise.all([accept(st.tripA, i.a, SALE_A), accept(st.tripA, i.a, SALE_A)]);
    const passed = pair.filter((r) => r.status === 200);
    expect(passed, `bittasi oʻtadi: ${pair.map((r) => `${r.status} ${r.body.slice(0, 200)}`).join(" | ")}`).toHaveLength(1);
    refused(
      pair.find((r) => r.status !== 200)!,
      409,
      "trip.cashNotFound",
      "ikkinchi parallel qabul",
    );
    const resA = JSON.parse(passed[0].body) as { expected: string; payments: string[] };
    expect(cents(resA.expected), "A: kutilgan = haydovchi naqdi").toBe(SALE_A);
    expect(resA.payments, "A: bitta MT").toHaveLength(1);
    numbered(resA.payments[0], "MT", i.a);

    const rB = await accept(st.tripB, i.b, SALE_B);
    expect(rB.status, rB.body.slice(0, 300)).toBe(200);
    const resB = JSON.parse(rB.body) as { expected: string; payments: string[] };
    expect(cents(resB.expected)).toBe(SALE_B);
    numbered(resB.payments[0], "MT", i.b);

    expect([await balance(c, i.a), await balance(c, i.b)], "kassa = boshi + oʻz filiali haydovchisi naqdi").toEqual([
      base.kassa[0] + SALE_A,
      base.kassa[1] + SALE_B,
    ]);
    expect(await debtRow(c, "customers", i.customer, i.a.id), "A: naqd yetkazish qarz qoldirmaydi, avans joyida").toEqual(base.debtA);
    expect(await debtRow(c, "customers", i.customer, i.b.id), "B: qarz oʻzgarmadi").toEqual(base.debtB);
    await c.dispose();
  });

  test("QM B da: sotilgandan koʻp — rad; 1 dona — qoldiq va qarz faqat B da; A xodimi B QM sini ochmaydi", async () => {
    const c = await ceo();
    const i = await ids(c);
    const sales = await c.get<{ id: number; number: string; total: string }[]>(`/api/customer-returns/sales?customerId=${i.customer}`);
    const sale = sales.find((s) => s.number.includes(`-${i.b.code}-`) && cents(s.total) === SALE_B);
    expect(sale, "B dagi reys sotuvi").toBeTruthy();
    const lines = await c.get<{ saleLineId: number; sold: number }[]>(`/api/customer-returns/sales/${sale!.id}/lines`);
    expect(lines.map((l) => l.sold)).toEqual([Q_B]);
    const body = (qty: number) => ({ saleId: sale!.id, lines: [{ saleLineId: lines[0].saleLineId, qty, reason: "REFUSED" }] });
    refused(await c.raw("/api/customer-returns", body(Q_B + 1)), 409, "qm.qtyExceeds", "sotilgandan koʻp");

    const qm = await c.post<{ id: number; number: string; status: string; total: string }>("/api/customer-returns", body(Q_RET));
    numbered(qm.number, "QM", i.b);
    expect(cents(qm.total), "QM = B narxi × 1").toBe(QM_B);
    st.qm = qm.id;
    const again = await c.raw(`/api/customer-returns/${qm.id}/approve`, {});
    refused(again, 409, "qm.notPending", "CEO QM darhol qabul — qayta «Qabul» rad");

    const ka = await as("keeper.1", PASSWORD);
    walled(await ka.rawGet(`/api/customer-returns/${qm.id}`), "keeper.1 (A) B QM sini ochadi");
    walled(await ka.raw(`/api/customer-returns/${qm.id}/approve`, {}), "keeper.1 (A) B QM sini qabul qiladi");
    await ka.dispose();
    const kb = await as(KEEPER_B.login, PASSWORD);
    expect((await kb.rawGet(`/api/customer-returns/${qm.id}`)).status, "keeper.s27 oʻz QM si").toBe(200);
    await kb.dispose();

    const base = st.base!;
    expect([(await card(c, i, i.a)).total, (await card(c, i, i.b)).total], "qaytarish faqat B qoldigʻiga").toEqual([
      base.stock[0] - Q_A,
      base.stock[1] - Q_B + Q_RET,
    ]);
    expect(await debtRow(c, "customers", i.customer, i.b.id), "B qarzi QM ga kamaydi").toEqual([base.debtB[0] - QM_B, 0n]);
    expect(await debtRow(c, "customers", i.customer, i.a.id), "A oʻzgarmadi").toEqual(base.debtA);
    await c.dispose();
  });

  test("SOLISHTIRISH: qoldiq = jurnal (A + B = barcha), kassa = koʻchirma, qarz = akt, savdo hisoboti — har filialda tiyinigacha", async () => {
    const c = await ceo();
    const i = await ids(c);
    const base = st.base!;
    const d = today();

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
    expect([cA.total, cB.total, cAll.total]).toEqual([
      base.stock[0] - Q_A,
      base.stock[1] - Q_B + Q_RET,
      base.stock[0] - Q_A + base.stock[1] - Q_B + Q_RET,
    ]);

    // Kassa: bugungi koʻchirma yakuni = hisob qoldigʻi; bugungi tushum ichida haydovchi naqdi
    for (const [f, end] of [
      [i.a, base.kassa[0] + SALE_A],
      [i.b, base.kassa[1] + SALE_B],
    ] as const) {
      const s = await c.get<{ opening: string; income: string; expense: string; closing: string }>(
        `/api/money-accounts/${f.kassa}/statement?from=${st.day}&to=${d}`,
      );
      expect(cents(s.closing), `kassa ${f.code}: koʻchirma = qoldiq`).toBe(await balance(c, f));
      expect(cents(s.opening) + cents(s.income) - cents(s.expense), `kassa ${f.code}: boshi + tushum − chiqim`).toBe(cents(s.closing));
      expect(await balance(c, f), `kassa ${f.code}`).toBe(end);
    }

    // Qarz: hisobot = akt; barcha filiallar = A + B
    const debtA = await debtRow(c, "customers", i.customer, i.a.id);
    const debtB = await debtRow(c, "customers", i.customer, i.b.id);
    expect([debtA, debtB]).toEqual([base.debtA, [base.debtB[0] - QM_B, 0n]]);
    expect(await debtRow(c, "customers", i.customer), "barcha filiallar = A + B").toEqual([debtA[0] + debtB[0], debtA[1] + debtB[1]]);
    for (const [f, row] of [
      [i.a, debtA],
      [i.b, debtB],
    ] as const) {
      const act = await c.get<{ closing: string }>(`/api/debts/customers/${i.customer}/act?branchId=${f.id}&from=${st.day}&to=${d}`);
      expect(cents(act.closing), `akt ${f.code} = qarz − avans`).toBe(row[0] - row[1]);
    }

    // Savdo hisoboti: filial filtri bilan — oʻz sotuvi va qaytarishi
    expect([await salesRow(c, i.a), await salesRow(c, i.b)], "savdo hisoboti [sotuv, qaytarish] A / B").toEqual([
      [base.sales[0] + SALE_A, base.returns[0]],
      [base.sales[1] + SALE_B, base.returns[1] + QM_B],
    ]);
    await c.dispose();
  });
});
