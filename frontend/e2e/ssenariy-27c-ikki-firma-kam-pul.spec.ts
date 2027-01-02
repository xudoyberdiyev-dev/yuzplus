import { randomUUID } from "node:crypto";
import { expect, test } from "@playwright/test";
import { as, ceo, cents, flag, plain, problem, setFlag, today, type Api, type Raw } from "./kochirish";
import {
  ACC_A,
  KEEPER_B,
  MARKER_B,
  PASSWORD,
  PICKER_B,
  balance,
  card,
  debtRow,
  ids,
  info,
  mtBody,
  mtOpen,
  numbered,
  ok,
  refused,
  twice,
  type Firm,
  type Ids,
  type Order,
  type Payment,
} from "./ikki-firma";

/**
 * Sinovchi xodim — 27c-ssenariy: «Bir kompaniya — ikki firma», 3-qism: kam pul qabul qilish va qisman toʻlov.
 *
 * Bogʻliqlik («zanjir» guruhi): first-run, roles-chain (keeper.1, picker.1, marker.1 — A), 27 (Zz-27 mahsulot/mijoz/kassalar, narxlar,
 * qoldiq; keeper.s27, picker.s27, marker.s27 — B; acc.s27 — A buxgalteri) va 27b (haydovchilar driver.s27a / driver.s27b, mashinalar).
 * Xodimlar 27/27b oxirida bloklangan — bu yerda blokdan chiqariladi va oxirida yana bloklanadi. Raqamlar 27b dan keyingi holatga
 * nisbatan (boshlangʻich snimok).
 *
 * Zanjir (har filialda): naqd yetkazish buyurtmasi → reys → haydovchi toʻliq naqd oladi → kassir KAM sanaydi: farq = «Mijoz toʻlamagan»
 * (qarzda qoladi) + «Haydovchi kamomadi» (KO chiqim + xodim kamomadi jurnali) → qolgan qarzga qisman MT (vergul/nuqta/boʻsh joy/U+00A0
 * bilan summa) → A da haydovchi kamomadining bir qismini qaytaradi → kunni yopish: kassada yana kam (tuzatuvchi KO).
 * Ataylab: izohsiz farq, sababsiz kam, notoʻgʻri taqsimot, boshqa reys bekati, boshqa filial kassasi, yaroqsiz summa («abc», «1,005», 0,
 * manfiy); ikki marta bosish — reys puli qabuli, MT yaratish (oʻsha kalit) va oʻtkazish, kamomad qaytarish (oʻsha kalit), kunni yopish
 * — hammasi bir marta yoziladi; yopilgan kunga MT kiritilmaydi; A buxgalteri B kamomadlarini koʻrmaydi va qaytara olmaydi.
 * SOLISHTIRISH (tiyinigacha, har filialda alohida): kassa = boshi + tushum − chiqim = koʻchirma (tushum/chiqim oʻsishi aynan bizning
 * hujjatlar), mijoz qarzi = ochiq hujjatlar = hisobot = akt, oʻsishi = toʻlanmagan − MT; haydovchi kamomadi qoldigʻi = jurnal;
 * «Kassalar kamomadi» hisobotida kun summasi, filial filtri bilan boshqa filial kuni yoʻq; qoldiq = jurnal (A + B = barcha).
 */
const WHY = { reason: "Ssenariy-27c" };
const PNG = Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==", "base64");
const DRIVER_A = "driver.s27a";
const DRIVER_B = "driver.s27b";
const PLATE_A = "01 Z 271 AA";
const PLATE_B = "30 Z 272 BB";

// ===== Kutilgan raqamlar (tiyin / dona) =====
const PRICE_A = 1_500_055n; // 15 000,55 — 27 dagi A narxi
const PRICE_B = 1_700_033n; // 17 000,33 — 27 dagi B narxi
const Q_A = 3;
const Q_B = 2;
const SALE_A = PRICE_A * BigInt(Q_A); // 45 001,65 — haydovchi A olgan naqd
const SALE_B = PRICE_B * BigInt(Q_B); // 34 000,66 — haydovchi B olgan naqd
const RECV_A = 4_000_000n; // 40 000,00 — kassir A sanagan («40 000,00»)
const UNPAID_A = 300_000n; // 3 000,00 — «Mijoz toʻlamagan»
const DSHORT_A = SALE_A - RECV_A - UNPAID_A; // 2 001,65 — «Haydovchi kamomadi»
const RECV_B = 2_900_066n; // 29 000,66 — kassir B sanagan («29 000.66»)
const UNPAID_B = 400_000n; // 4 000,00
const DSHORT_B = SALE_B - RECV_B - UNPAID_B; // 1 000,00
const MT_A = 100_050n; // 1 000,50 — qisman («1 000,5»)
const MT_B = 200_000n; // 2 000,00 — qisman («2 000» U+00A0 bilan)
const REPAY_A = 50_000n; // 500,00 — haydovchi A kamomadining bir qismini qaytardi
const CLOSE_SHORT_A = 125_050n; // 1 250,50 — kunni yopishda A kassasida kam
const CLOSE_SHORT_B = 99n; // 0,99 — B kassasida kam
// Kassa oʻsishi: tushum (haydovchidan MT + qisman MT + qaytarilgan kamomad) − chiqim (haydovchi kamomadi KO + yopish tuzatuvchi KO)
const IN_A = SALE_A - UNPAID_A + MT_A + REPAY_A;
const OUT_A = DSHORT_A + CLOSE_SHORT_A;
const IN_B = SALE_B - UNPAID_B + MT_B;
const OUT_B = DSHORT_B + CLOSE_SHORT_B;
// Mijoz qarzi (qarz − avans) oʻsishi: toʻlanmagan − qisman MT
const NET_A = UNPAID_A - MT_A; // 1 999,50
const NET_B = UNPAID_B - MT_B; // 2 000,00

/** 4000000n → «40 000,00» (sep — minglar ajratgichi, dec — kasr). */
function typedMoney(c: bigint, sep = " ", dec = ","): string {
  const a = c < 0n ? -c : c;
  const int = (a / 100n).toString().replace(/\B(?=(\d{3})+(?!\d))/g, sep);
  return `${c < 0n ? "-" : ""}${int}${dec}${(a % 100n).toString().padStart(2, "0")}`;
}

type Stmt = { opening: string; income: string; expense: string; closing: string };
type ShortageOverview = {
  balances: { employeeId: number; branchId: number; balance: string; total: string }[];
  entries: {
    id: number;
    employeeId: number;
    branchId: number;
    kind: string;
    amount: string;
    tripId: number | null;
    cashOp: string | null;
  }[];
};
type CashDay = { id: number; date: string; branchId: number; accountId: number; shortage: string; surplus: string; status: string };
type CashReport = { shortage: string; days: CashDay[] };
type Close = { id: number; accountId: number; expected: string; counted: string; diff: string; status: string };
type Trip = { id: number; number: string; branchId: number; status: string; stops: { id: number; orderId: number }[] };
type Options = { vehicles: { id: number; plateNumber: string }[]; drivers: { id: number; fullName: string }[] };
type Accepted = { expected: string; received: string; diff: string; payments: string[]; unpaid: string; shortage: string };

type Snapshot = {
  stock: [number, number];
  kassa: [bigint, bigint];
  stmt: [Stmt, Stmt];
  netA: bigint;
  netB: bigint;
  mts: [number, number];
  drv: [bigint, bigint];
};

/** Testlar orasidagi holat (serial). */
const st = {
  day: "",
  base: null as Snapshot | null,
  oA: 0,
  oB: 0,
  tripA: 0,
  tripB: 0,
  stopA: 0,
  stopB: 0,
  drvA: 0,
  drvB: 0,
  staff: [] as number[],
  flag0: null as boolean | null,
};

const net = ([d, a]: [bigint, bigint]) => d - a;
const stmt = (c: Api, f: Firm) => c.get<Stmt>(`/api/money-accounts/${f.kassa}/statement?from=${st.day}&to=${today()}`);
const liveMts = async (c: Api, f: Firm, i: Ids) =>
  (await c.get<Payment[]>(`/api/payments/customer?branchId=${f.id}&customerId=${i.customer}`)).filter((p) => p.status !== "CANCELLED");
const overview = (c: Api, branch?: number) => c.get<ShortageOverview>(`/api/shortages${branch === undefined ? "" : `?branchId=${branch}`}`);
async function driverBalance(c: Api, f: Firm, emp: number): Promise<bigint> {
  return cents((await overview(c, f.id)).balances.find((b) => b.employeeId === emp)?.balance);
}
async function snapshot(c: Api, i: Ids): Promise<Snapshot> {
  return {
    stock: [(await card(c, i, i.a)).total, (await card(c, i, i.b)).total],
    kassa: [await balance(c, i.a), await balance(c, i.b)],
    stmt: [await stmt(c, i.a), await stmt(c, i.b)],
    netA: net(await debtRow(c, "customers", i.customer, i.a.id)),
    netB: net(await debtRow(c, "customers", i.customer, i.b.id)),
    mts: [(await liveMts(c, i.a, i)).length, (await liveMts(c, i.b, i)).length],
    drv: [await driverBalance(c, i.a, st.drvA), await driverBalance(c, i.b, st.drvB)],
  };
}
/** Rad etildi va hech narsa yozilmadi: kassalar va haydovchi kamomadlari — soʻrovdan oldingi holatda. */
async function untouched(c: Api, i: Ids, kassa: [bigint, bigint], drv: [bigint, bigint], what: string) {
  expect([await balance(c, i.a), await balance(c, i.b)], `${what}: kassalar oʻzgarmadi`).toEqual(kassa);
  expect([await driverBalance(c, i.a, st.drvA), await driverBalance(c, i.b, st.drvB)], `${what}: kamomad yozilmadi`).toEqual(drv);
}
function expect4xx(r: Raw, what: string) {
  expect(r.status, `${what}: ${r.body.slice(0, 300)}`).toBeGreaterThanOrEqual(400);
  expect(r.status, `${what}: ${r.body.slice(0, 300)}`).toBeLessThan(500);
}

test.describe("Ikki firma — kam pul va qisman toʻlov", () => {
  test.describe.configure({ mode: "serial" });

  test.afterAll(async () => {
    const c = await ceo();
    try {
      if (st.flag0 !== null) await setFlag(c, st.flag0);
    } catch (e) {
      console.warn("ssenariy-27c: kalit tiklanmadi —", e);
    }
    for (const id of st.staff) {
      const r = await c.raw(`/api/employees/${id}/block`, WHY);
      if (!ok(r)) console.warn(`ssenariy-27c: xodim ${id} bloklanmadi — ${r.status} ${r.body.slice(0, 200)}`);
    }
    await c.dispose();
  });

  test("Tayyorlov (CEO): 27/27b xodimlari blokdan chiqadi; boshlangʻich snimok (kassa, koʻchirma, qarz, haydovchi kamomadi)", async () => {
    test.setTimeout(180_000);
    st.day = today();
    const c = await ceo();
    const i = await ids(c);
    for (const [f, logins] of [
      [i.b, [KEEPER_B.login, PICKER_B.login, MARKER_B.login, DRIVER_B]],
      [i.a, [DRIVER_A, ACC_A.login]],
    ] as const) {
      const emps = await c.get<{ id: number; login: string; status: string }[]>(`/api/employees?branchId=${f.id}`);
      for (const login of logins) {
        const x = emps.find((y) => y.login === login);
        expect(x, `${login} (27/27b-ssenariy)`).toBeTruthy();
        if (x!.status === "BLOCKED") await c.post(`/api/employees/${x!.id}/unblock`, {});
        st.staff.push(x!.id);
        if (login === DRIVER_A) st.drvA = x!.id;
        if (login === DRIVER_B) st.drvB = x!.id;
      }
    }
    st.base = await snapshot(c, i);
    expect(st.base.stock[0], "A da sotishga yetadi").toBeGreaterThanOrEqual(Q_A);
    expect(st.base.stock[1], "B da sotishga yetadi").toBeGreaterThanOrEqual(Q_B);
    await c.dispose();
  });

  test("Buyurtma → reys → haydovchi toʻliq naqd oladi: A da 3, B da 2 dona; naqd haydovchida — kassalar oʻzgarmagan", async () => {
    test.setTimeout(300_000);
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
      await k.post(`${url}/assign-picker`, { pickerId: p!.id, reason: "Ssenariy-27c" });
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

    for (const [f, plate, driver, login, orderId, cash] of [
      [i.a, PLATE_A, /Dilshod/, DRIVER_A, oA.id, SALE_A],
      [i.b, PLATE_B, /Doniyor/, DRIVER_B, oB.id, SALE_B],
    ] as const) {
      const opt = await c.get<Options>(`/api/trips/options?branchId=${f.id}`);
      const v = opt.vehicles.find((x) => x.plateNumber === plate);
      const d = opt.drivers.find((x) => driver.test(x.fullName));
      expect(v && d, `${f.code}: mashina va haydovchi (27b)`).toBeTruthy();
      const t = await c.post<Trip>("/api/trips", { vehicleId: v!.id, driverId: d!.id, tripDate: st.day, orderIds: [orderId] });
      numbered(t.number, "RS", f);
      const dr = await as(login, PASSWORD);
      await dr.post(`/api/trips/${t.id}/load-all`);
      await dr.post(`/api/trips/${t.id}/start`);
      const form = new FormData();
      form.append("file", new File([PNG], "yetkazildi.png", { type: "image/png" }));
      const up = await dr.multipart(`/api/trips/${t.id}/stops/${t.stops[0].id}/photos`, form);
      expect([200, 201], `${login} rasm: ${up.status} ${up.body.slice(0, 200)}`).toContain(up.status);
      await dr.post(`/api/trips/${t.id}/stops/${t.stops[0].id}/deliver`, { cash: plain(cash) });
      await dr.post(`/api/trips/${t.id}/finish`);
      await dr.dispose();
      if (f.id === i.a.id) [st.tripA, st.stopA] = [t.id, t.stops[0].id];
      else [st.tripB, st.stopB] = [t.id, t.stops[0].id];
    }
    for (const id of [st.oA, st.oB]) expect((await c.get<Order>(`/api/orders/${id}`)).status).toBe("DELIVERED");
    expect([await balance(c, i.a), await balance(c, i.b)], "naqd haydovchida — kassalar oʻzgarmagan").toEqual(st.base!.kassa);
    await c.dispose();
  });

  test("A: kassir kam sanaydi «40 000,00» — 3 000,00 mijoz toʻlamagan + 2 001,65 haydovchi kamomadi; «Qabul» ikki marta — bittasi", async () => {
    const c = await ceo();
    const i = await ids(c);
    const base = st.base!;
    const body = {
      accountId: i.a.kassa,
      received: typedMoney(RECV_A),
      note: "Ssenariy-27c: kam",
      unpaid: [{ stopId: st.stopA, amount: typedMoney(UNPAID_A) }],
      shortage: typedMoney(DSHORT_A),
    };
    const accept = () => c.raw(`/api/trips/${st.tripA}/cash/accept`, body);
    const pair = await Promise.all([accept(), accept()]);
    const passed = pair.filter((r) => r.status === 200);
    expect(passed, `bittasi oʻtadi: ${info(pair)}`).toHaveLength(1);
    refused(
      pair.find((r) => r.status !== 200)!,
      409,
      "trip.cashNotFound",
      "ikkinchi parallel qabul",
    );
    const res = JSON.parse(passed[0].body) as Accepted;
    expect(
      [cents(res.expected), cents(res.received), cents(res.diff), cents(res.unpaid), cents(res.shortage)],
      "kutilgan / sanalgan / farq / toʻlanmagan / kamomad",
    ).toEqual([SALE_A, RECV_A, RECV_A - SALE_A, UNPAID_A, DSHORT_A]);
    expect(res.payments, "bitta MT — toʻlagan qismi").toHaveLength(1);
    numbered(res.payments[0], "MT", i.a);
    // Uchinchi marta (kechikkan takror) — yana rad
    refused(await accept(), 409, "trip.cashNotFound", "takror qabul");

    expect(await balance(c, i.a), "A kassasi = boshi + sanalgan (MT − kamomad KO)").toBe(base.kassa[0] + RECV_A);
    expect(await balance(c, i.b), "B kassasi oʻzgarmadi").toBe(base.kassa[1]);
    expect(net(await debtRow(c, "customers", i.customer, i.a.id)), "A qarzi: toʻlanmagan qism qoldi").toBe(base.netA + UNPAID_A);
    expect(net(await debtRow(c, "customers", i.customer, i.b.id)), "B qarzi: yetkazilgan sotuv, puli hali haydovchida").toBe(
      base.netB + SALE_B,
    );
    expect(await driverBalance(c, i.a, st.drvA), "haydovchi A kamomadi").toBe(base.drv[0] + DSHORT_A);
    expect(await driverBalance(c, i.b, st.drvB), "haydovchi B — oʻzgarmadi").toBe(base.drv[1]);
    const entries = (await overview(c, i.a.id)).entries.filter((e) => e.tripId === st.tripA);
    expect(
      entries.map((e) => [e.kind, e.employeeId, e.branchId, cents(e.amount)]),
      "kamomad jurnali: bitta yozuv",
    ).toEqual([["SHORTAGE", st.drvA, i.a.id, DSHORT_A]]);
    expect(entries[0].cashOp, "kamomad KO bilan").toMatch(new RegExp(`^KO-${i.a.code}-\\d{6}$`));
    await c.dispose();
  });

  test("B: ataylab — izohsiz, sababsiz, notoʻgʻri taqsimot, A bekati, A kassasi, «abc» — rad va hech narsa yozilmaydi", async () => {
    const c = await ceo();
    const i = await ids(c);
    const kassa: [bigint, bigint] = [await balance(c, i.a), await balance(c, i.b)];
    const drv: [bigint, bigint] = [await driverBalance(c, i.a, st.drvA), await driverBalance(c, i.b, st.drvB)];
    const accept = (b: object) =>
      c.raw(`/api/trips/${st.tripB}/cash/accept`, { accountId: i.b.kassa, received: typedMoney(RECV_B, " ", "."), ...b });
    const split = { unpaid: [{ stopId: st.stopB, amount: plain(UNPAID_B) }], shortage: plain(DSHORT_B) };
    refused(await accept({ ...split }), 400, "trip.cashNoteRequired", "farq izohsiz");
    refused(await accept({ note: "kam" }), 400, "trip.cashReasonRequired", "kam — sababsiz");
    refused(
      await accept({ note: "kam", unpaid: split.unpaid, shortage: plain(DSHORT_B - 1n) }),
      400,
      "trip.cashSplitMismatch",
      "toʻlanmagan + kamomad ≠ farq (0,01 kam)",
    );
    refused(
      await accept({ note: "kam", unpaid: [{ stopId: st.stopA, amount: plain(UNPAID_B) }], shortage: plain(DSHORT_B) }),
      400,
      "trip.cashUnpaidInvalid",
      "A reysi bekati B qabulida",
    );
    refused(
      await accept({ note: "kam", unpaid: [{ stopId: st.stopB, amount: plain(SALE_B + 1n) }], shortage: "0" }),
      400,
      "trip.cashUnpaidInvalid",
      "toʻlanmagan > bekat naqdi",
    );
    refused(await accept({ note: "kam", ...split, accountId: i.a.kassa }), 400, "payment.cashAccountRequired", "B reysi puli A kassasiga");
    refused(await accept({ note: "kam", ...split, received: "abc" }), 400, "trip.cashReceivedInvalid", "summa «abc»");
    refused(await accept({ note: "ortiq", received: plain(SALE_B + 1n), ...split }), 400, "trip.cashSplitMismatch", "ortiqchada taqsimot");
    await untouched(c, i, kassa, drv, "B rad etilgan qabullar");
    const a1 = await as(ACC_A.login, PASSWORD);
    const foreign = await a1.raw(`/api/trips/${st.tripB}/cash/accept`, { accountId: i.b.kassa, received: plain(SALE_B), note: null });
    expect([403, 404, 409], `A buxgalteri B reysi pulini qabul qiladi: ${foreign.status} ${foreign.body.slice(0, 200)}`).toContain(
      foreign.status,
    );
    await a1.dispose();
    await untouched(c, i, kassa, drv, "A buxgalteri B reysi");
    await c.dispose();
  });

  test("Reys puli qabulida «29000,665» va «2.900066E4» — umumiy kiritma qoidasi boʻyicha yaroqsiz summa", async () => {
    // Money.parseInput (MT, KO, kunni yopish, reys puli qabuli): koʻpi bilan 2 kasr xona, yaxlitlanmaydi («1,005» xato), faqat raqamlar.
    // Avval reys puli qabuli (TripController.parseMoney → Money.of) 3 xonani HALF_UP yaxlitlardi va eksponentni qabul qilardi — tuzatildi.
    // Probalar xavfsiz: yaxlitlansa ham boshqa sabab bilan (taqsimot / izoh) rad etiladi — hech narsa yozilmaydi.
    const c = await ceo();
    const i = await ids(c);
    const kassa: [bigint, bigint] = [await balance(c, i.a), await balance(c, i.b)];
    const drv: [bigint, bigint] = [await driverBalance(c, i.a, st.drvA), await driverBalance(c, i.b, st.drvB)];
    const url = `/api/trips/${st.tripB}/cash/accept`;
    const three = await c.raw(url, {
      accountId: i.b.kassa,
      received: "29000,665",
      note: "kam",
      unpaid: [{ stopId: st.stopB, amount: plain(UNPAID_B) }],
      shortage: plain(DSHORT_B),
    });
    const exp = await c.raw(url, { accountId: i.b.kassa, received: "2.900066E4" });
    await untouched(c, i, kassa, drv, "yaroqsiz summa probalari");
    expect([three.status, exp.status], `${info([three, exp])}`).toEqual([400, 400]);
    expect.soft(problem(three).code, "«29000,665» — 3 kasr xona").toBe("trip.cashReceivedInvalid");
    expect.soft(problem(exp).code, "«2.900066E4» — eksponent").toBe("trip.cashReceivedInvalid");
    await c.dispose();
  });

  test("B: kassir kam sanaydi «29 000.66» — 4 000,00 toʻlanmagan + 1 000,00 kamomad; A ga sizmaydi", async () => {
    const c = await ceo();
    const i = await ids(c);
    const base = st.base!;
    const kassaA = await balance(c, i.a);
    const r = await c.raw(`/api/trips/${st.tripB}/cash/accept`, {
      accountId: i.b.kassa,
      received: typedMoney(RECV_B, " ", "."),
      note: "Ssenariy-27c: kam",
      unpaid: [{ stopId: st.stopB, amount: typedMoney(UNPAID_B, "\u00a0") }],
      shortage: typedMoney(DSHORT_B),
    });
    expect(r.status, r.body.slice(0, 300)).toBe(200);
    const res = JSON.parse(r.body) as Accepted;
    expect([cents(res.expected), cents(res.diff), cents(res.unpaid), cents(res.shortage)]).toEqual([
      SALE_B,
      RECV_B - SALE_B,
      UNPAID_B,
      DSHORT_B,
    ]);
    numbered(res.payments[0], "MT", i.b);
    expect(await balance(c, i.b), "B kassasi = boshi + sanalgan").toBe(base.kassa[1] + RECV_B);
    expect(await balance(c, i.a), "A kassasi oʻzgarmadi").toBe(kassaA);
    expect(net(await debtRow(c, "customers", i.customer, i.b.id)), "B qarzi: toʻlanmagan qoldi").toBe(base.netB + UNPAID_B);
    expect(net(await debtRow(c, "customers", i.customer, i.a.id)), "A qarzi oʻzgarmadi").toBe(base.netA + UNPAID_A);
    expect(await driverBalance(c, i.b, st.drvB), "haydovchi B kamomadi").toBe(base.drv[1] + DSHORT_B);
    expect(await driverBalance(c, i.a, st.drvA), "haydovchi A — oʻzgarmadi").toBe(base.drv[0] + DSHORT_A);
    await c.dispose();
  });

  test("Qisman MT: «1 000,5» (A) va «2 000» U+00A0 (B); yaroqsiz summa rad; oʻsha kalit bilan takror — bitta MT; «Oʻtkazish» ikki marta — bir marta", async () => {
    test.setTimeout(180_000);
    const c = await ceo();
    const i = await ids(c);
    const base = st.base!;
    for (const bad of ["1,005", "0", "-5,00", "abc", "1.000,50", ""])
      refused(
        await c.raw("/api/payments/customer", { ...mtBody(i, i.a, i.a.kassa, 1n), amount: bad }),
        400,
        bad === "" ? "validation.failed" : "payment.amountInvalid",
        `MT «${bad}»`,
      );
    expect((await liveMts(c, i.a, i)).length, "yaroqsiz summalar — MT yaratilmadi").toBe(base.mts[0] + 1);

    for (const [f, amount, typed] of [
      [i.a, MT_A, "1 000,5"],
      [i.b, MT_B, "2\u00a0000"],
    ] as const) {
      const kassa = await balance(c, f);
      const netBefore = net(await debtRow(c, "customers", i.customer, f.id));
      const body = { ...mtBody(i, f, f.kassa, amount), amount: typed, clientRequestId: randomUUID() };
      const first = await c.post<Payment>("/api/payments/customer", body);
      const again = await c.post<Payment>("/api/payments/customer", body);
      expect(again.id, `${f.code}: oʻsha kalit — oʻsha MT`).toBe(first.id);
      numbered(first.number, "MT", f);
      expect(cents(first.amount), `${f.code}: «${typed}» = ${plain(amount)}`).toBe(amount);
      const post = () => c.raw(`/api/payments/customer/${first.id}/post`, { allocations: null });
      twice(await Promise.all([post(), post()]), `${f.code} MT «Oʻtkazish» ikki marta`);
      expect((await c.get<Payment>(`/api/payments/customer/${first.id}`)).status).toBe("POSTED");
      expect(await balance(c, f), `${f.code} kassasi — bir marta`).toBe(kassa + amount);
      expect(net(await debtRow(c, "customers", i.customer, f.id)), `${f.code} qarzi MT ga kamaydi`).toBe(netBefore - amount);
    }
    expect([(await liveMts(c, i.a, i)).length, (await liveMts(c, i.b, i)).length], "har filialda +2 MT (reys + qisman)").toEqual([
      base.mts[0] + 2,
      base.mts[1] + 2,
    ]);
    // A toʻlovi B filiali nomidan emas: A MT B qarzini yopmaydi
    expect(net(await debtRow(c, "customers", i.customer, i.b.id)), "B qarzi = boshi + toʻlanmagan − B MT").toBe(base.netB + NET_B);
    expect(net(await debtRow(c, "customers", i.customer, i.a.id)), "A qarzi = boshi + toʻlanmagan − A MT").toBe(base.netA + NET_A);
    await c.dispose();
  });

  test("Kamomad qaytarish: haydovchi A «500,00» — oʻsha kalit bilan ikki marta (ketma-ket va parallel) — bitta KO; qoldiqdan koʻp — rad; A buxgalteri B ni koʻrmaydi", async () => {
    const c = await ceo();
    const i = await ids(c);
    const base = st.base!;
    const kassa = await balance(c, i.a);
    const body = {
      branchId: i.a.id,
      employeeId: st.drvA,
      accountId: i.a.kassa,
      amount: "500,00",
      note: "Ssenariy-27c",
      clientRequestId: randomUUID(),
    };
    const one = await c.post<{ cashOp: string }>("/api/shortages/repay", body);
    expect(one.cashOp).toMatch(new RegExp(`^KO-${i.a.code}-\\d{6}$`));
    const pair = await Promise.all([c.raw("/api/shortages/repay", body), c.raw("/api/shortages/repay", body)]);
    for (const r of pair) {
      expect(r.status, `takror: ${r.body.slice(0, 200)}`).toBe(200);
      expect((JSON.parse(r.body) as { cashOp: string }).cashOp, "takror — oʻsha KO").toBe(one.cashOp);
    }
    const left = base.drv[0] + DSHORT_A - REPAY_A;
    refused(
      await c.raw("/api/shortages/repay", { ...body, amount: plain(left + 1n), clientRequestId: randomUUID() }),
      409,
      "shortage.exceedsBalance",
      "qoldiqdan 0,01 koʻp",
    );
    expect4xx(
      await c.raw("/api/shortages/repay", { ...body, accountId: i.b.kassa, clientRequestId: randomUUID() }),
      "A kamomadi B kassasiga",
    );
    expect4xx(
      await c.raw("/api/shortages/repay", { ...body, branchId: i.b.id, clientRequestId: randomUUID() }),
      "A haydovchisi B filiali nomidan",
    );
    expect(await balance(c, i.a), "A kassasi — bir marta +500,00").toBe(kassa + REPAY_A);
    expect(await driverBalance(c, i.a, st.drvA), "haydovchi A qoldigʻi").toBe(left);
    expect(await driverBalance(c, i.b, st.drvB), "haydovchi B oʻzgarmadi").toBe(base.drv[1] + DSHORT_B);
    const repaid = (await overview(c, i.a.id)).entries.filter((e) => e.kind === "REPAID" && e.cashOp === one.cashOp);
    expect(
      repaid.map((e) => cents(e.amount)),
      "jurnalda bitta «Qaytardi»",
    ).toEqual([REPAY_A]);

    // Filial devori: A buxgalteri
    const u = await as(ACC_A.login, PASSWORD);
    const mine = await u.get<ShortageOverview>("/api/shortages");
    expect(
      mine.balances.filter((b) => b.branchId !== i.a.id),
      "A buxgalteri — B qoldiqlari yoʻq",
    ).toEqual([]);
    expect(
      mine.entries.filter((e) => e.branchId !== i.a.id),
      "A buxgalteri — B jurnali yoʻq",
    ).toEqual([]);
    expect(cents(mine.balances.find((b) => b.employeeId === st.drvA)?.balance), "A buxgalteri oʻz haydovchisini koʻradi").toBe(left);
    refused(await u.rawGet(`/api/shortages?branchId=${i.b.id}`), 403, "auth.forbidden", "A buxgalteri B kamomadlari");
    const foreign = await u.raw("/api/shortages/repay", {
      branchId: i.b.id,
      employeeId: st.drvB,
      accountId: i.b.kassa,
      amount: "1,00",
      clientRequestId: randomUUID(),
    });
    expect([403, 404], `A buxgalteri B haydovchisi kamomadini qaytaradi: ${foreign.status} ${foreign.body.slice(0, 200)}`).toContain(
      foreign.status,
    );
    await u.dispose();
    expect(await driverBalance(c, i.b, st.drvB), "B — hech narsa yozilmadi").toBe(base.drv[1] + DSHORT_B);
    expect(await balance(c, i.b), "B kassasi oʻzgarmadi").toBe(base.kassa[1] + RECV_B + MT_B);
    await c.dispose();
  });

  test("Kunni yopish: A da 1 250,50 kam (izohsiz — rad; ikki parallel — bittasi), B da 0,01 kamroq 0,99; yopilgan kunga MT kiritilmaydi", async () => {
    test.setTimeout(180_000);
    const c = await ceo();
    const i = await ids(c);
    for (const [f, short, sep] of [
      [i.a, CLOSE_SHORT_A, " "],
      [i.b, CLOSE_SHORT_B, "\u00a0"],
    ] as const) {
      const bal = await balance(c, f);
      const pv = await c.get<{ expected: string }>(`/api/cash-close/preview?accountId=${f.kassa}&date=${st.day}`);
      expect(cents(pv.expected), `${f.code}: kutilgan = kassa qoldigʻi`).toBe(bal);
      const body = { accountId: f.kassa, closeDate: st.day, denominations: [], coins: typedMoney(bal - short, sep) };
      refused(await c.raw("/api/cash-close", body), 400, "cashClose.noteRequired", `${f.code}: farq izohsiz`);
      const full = { ...body, note: "Ssenariy-27c: kam" };
      const pair = await Promise.all([c.raw("/api/cash-close", full), c.raw("/api/cash-close", full)]);
      const passed = pair.filter((r) => r.status === 201);
      expect(passed, `${f.code}: bittasi oʻtadi — ${info(pair)}`).toHaveLength(1);
      expect4xx(
        pair.find((r) => r.status !== 201)!,
        `${f.code}: ikkinchi parallel yopish`,
      );
      const rec = JSON.parse(passed[0].body) as Close;
      expect([cents(rec.expected), cents(rec.counted), cents(rec.diff)], `${f.code}: kutilgan / sanalgan / farq`).toEqual([
        bal,
        bal - short,
        -short,
      ]);
      expect(await balance(c, f), `${f.code}: tuzatuvchi KO bir marta — qoldiq = sanalgan`).toBe(bal - short);
    }
    // Yopilgan kunga MT (A kassasi) — kiritilmaydi
    const before = await balance(c, i.a);
    const d = await c.raw("/api/payments/customer", { ...mtBody(i, i.a, i.a.kassa, 100n), paymentDate: st.day });
    if (ok(d)) {
      const id = (JSON.parse(d.body) as Payment).id;
      expect4xx(await c.raw(`/api/payments/customer/${id}/post`, { allocations: null }), "yopilgan kunga MT oʻtkazish");
      await c.post(`/api/payments/customer/${id}/cancel`, WHY);
    } else expect4xx(d, "yopilgan kunga MT");
    expect(await balance(c, i.a), "yopilgan kassa oʻzgarmadi").toBe(before);
    await c.dispose();
  });

  test("SOLISHTIRISH: kassa = boshi + tushum − chiqim = koʻchirma, qarz = hujjatlar − toʻlovlar = akt, kamomad hisobotlari, qoldiq = jurnal — har filialda tiyinigacha", async () => {
    test.setTimeout(180_000);
    const c = await ceo();
    const i = await ids(c);
    const base = st.base!;
    // Tayyorlov kuni (st.day): tungi CI yarim tundan oshsa ham kassa kuni va oy oʻzgarmaydi
    const d = st.day;

    // Kassa
    for (const [k, f, inc, out, start] of [
      [0, i.a, IN_A, OUT_A, base.kassa[0]],
      [1, i.b, IN_B, OUT_B, base.kassa[1]],
    ] as const) {
      const s = await stmt(c, f);
      const s0 = base.stmt[k];
      expect(cents(s.closing), `kassa ${f.code}: koʻchirma = qoldiq`).toBe(await balance(c, f));
      expect(cents(s.opening) + cents(s.income) - cents(s.expense), `kassa ${f.code}: boshi + tushum − chiqim`).toBe(cents(s.closing));
      expect(
        [cents(s.income) - cents(s0.income), cents(s.expense) - cents(s0.expense)],
        `kassa ${f.code}: [tushum, chiqim] oʻsishi`,
      ).toEqual([inc, out]);
      expect(await balance(c, f), `kassa ${f.code}`).toBe(start + inc - out);
    }

    // Mijoz qarzi: ochiq hujjatlar = hisobot = akt; oʻsish = toʻlanmagan − qisman MT; barcha = A + B
    const rows: [bigint, bigint][] = [];
    for (const [f, delta, start] of [
      [i.a, NET_A, base.netA],
      [i.b, NET_B, base.netB],
    ] as const) {
      const row = await debtRow(c, "customers", i.customer, f.id);
      rows.push(row);
      const od = await mtOpen(c, f, i);
      // open-docs: hujjatlar — musbat ochiq qoldiqlar, «advance» — taqsimlanmagan toʻlovlar, «debt» = hujjatlar − avans;
      // qarz hisoboti avansni hujjatlardan ayiradi: [max(hujjatlar − avans, 0), max(avans − hujjatlar, 0)]
      const docs = od.docs.reduce((s, x) => s + cents(x.open), 0n);
      const adv = cents(od.advance);
      expect(cents(od.debt), `${f.code}: open-docs debt = hujjatlar − avans`).toBe(docs - adv);
      expect(row, `${f.code}: qarz hisoboti = ochiq hujjatlar − avans`).toEqual(docs >= adv ? [docs - adv, 0n] : [0n, adv - docs]);
      expect(net(row), `${f.code}: qarz = boshi + toʻlanmagan − MT`).toBe(start + delta);
      const act = await c.get<{ closing: string }>(`/api/debts/customers/${i.customer}/act?branchId=${f.id}&from=${st.day}&to=${today()}`);
      expect(cents(act.closing), `akt ${f.code} = qarz − avans`).toBe(net(row));
      expect(
        od.docs.every((x) => x.docNumber.includes(`-${f.code}-`)),
        `${f.code}: ochiq hujjatlar faqat oʻz filialidan — ${od.docs.map((x) => x.docNumber).join(", ")}`,
      ).toBe(true);
    }
    expect(await debtRow(c, "customers", i.customer), "barcha filiallar = A + B").toEqual([
      rows[0][0] + rows[1][0],
      rows[0][1] + rows[1][1],
    ]);

    // Haydovchi kamomadi: qoldiq = jurnal (SHORTAGE − REPAID − WRITTEN_OFF), filial boʻyicha
    for (const [f, emp, end] of [
      [i.a, st.drvA, base.drv[0] + DSHORT_A - REPAY_A],
      [i.b, st.drvB, base.drv[1] + DSHORT_B],
    ] as const) {
      const o = await overview(c, f.id);
      const mine = o.entries.filter((e) => e.employeeId === emp);
      expect(
        o.entries.every((e) => e.branchId === f.id),
        `${f.code}: jurnalda faqat oʻz filiali`,
      ).toBe(true);
      const sum = mine.reduce((s, e) => s + (e.kind === "SHORTAGE" ? cents(e.amount) : -cents(e.amount)), 0n);
      expect(sum, `${f.code}: jurnal yigʻindisi = qoldiq`).toBe(end);
      expect(cents(o.balances.find((b) => b.employeeId === emp)?.balance), `${f.code}: haydovchi qoldigʻi`).toBe(end);
    }

    // «Kassalar kamomadi» (oy) — «Yangi imkoniyatlar» kaliti kerak; filial filtri
    st.flag0 = await flag(c);
    await setFlag(c, true);
    const m = d.slice(0, 7);
    for (const [f, other, short] of [
      [i.a, i.b, CLOSE_SHORT_A],
      [i.b, i.a, CLOSE_SHORT_B],
    ] as const) {
      const rep = await c.get<CashReport>(`/api/shortages/cash?month=${m}&branchId=${f.id}`);
      const day = rep.days.filter((x) => x.accountId === f.kassa && x.date === d);
      expect(
        day.map((x) => [cents(x.shortage), cents(x.surplus), x.status]),
        `${f.code}: kassa kuni`,
      ).toEqual([[short, 0n, "CLOSED"]]);
      expect(
        rep.days.every((x) => x.branchId === f.id),
        `${f.code}: boshqa filial kuni yoʻq`,
      ).toBe(true);
      expect(
        rep.days.some((x) => x.accountId === other.kassa),
        `${f.code}: ${other.code} kassasi sizmadi`,
      ).toBe(false);
      expect(cents(rep.shortage), `${f.code}: oy jami = tasdiqlangan kunlar yigʻindisi`).toBe(
        rep.days.filter((x) => x.status === "CLOSED").reduce((s, x) => s + cents(x.shortage), 0n),
      );
    }
    const all = await c.get<CashReport>(`/api/shortages/cash?month=${m}`);
    const sumOf = async (f: Firm) => cents((await c.get<CashReport>(`/api/shortages/cash?month=${m}&branchId=${f.id}`)).shortage);
    const others = all.days.filter((x) => x.branchId !== i.a.id && x.branchId !== i.b.id && x.status === "CLOSED");
    expect(cents(all.shortage), "barcha filiallar = A + B (+ boshqa filiallar)").toBe(
      (await sumOf(i.a)) + (await sumOf(i.b)) + others.reduce((s, x) => s + cents(x.shortage), 0n),
    );
    const u = await as(ACC_A.login, PASSWORD);
    const own = await u.rawGet(`/api/shortages/cash?month=${m}`);
    expect(own.status, own.body.slice(0, 200)).toBe(200);
    const ownDays = (JSON.parse(own.body) as CashReport).days;
    expect(
      ownDays.filter((x) => x.branchId !== i.a.id),
      "A buxgalteri — B kunlari yoʻq",
    ).toEqual([]);
    expect(
      ownDays.filter((x) => x.accountId === i.a.kassa && x.date === d).map((x) => [cents(x.shortage), x.status]),
      "A buxgalteri — A kassasining yopilgan kuni bor",
    ).toEqual([[CLOSE_SHORT_A, "CLOSED"]]);
    refused(await u.rawGet(`/api/shortages/cash?month=${m}&branchId=${i.b.id}`), 403, "auth.forbidden", "A buxgalteri B kassa kamomadlari");
    await u.dispose();
    await setFlag(c, st.flag0);

    // Qoldiq = jurnal (A + B = barcha)
    const [cA, cB, cAll] = [await card(c, i, i.a), await card(c, i, i.b), await card(c, i)];
    for (const [k, x] of [
      ["A", cA],
      ["B", cB],
      ["barcha", cAll],
    ] as const)
      expect(
        x.moves.reduce((s, mv) => s + mv.in - mv.out, 0),
        `${k}: jurnal yigʻindisi = qoldiq`,
      ).toBe(x.total);
    expect([cA.total, cB.total, cAll.total]).toEqual([base.stock[0] - Q_A, base.stock[1] - Q_B, base.stock[0] - Q_A + base.stock[1] - Q_B]);
    await c.dispose();
  });
});
