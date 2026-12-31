import { expect, test } from "@playwright/test";
import { cents, ceo, plain, problem, shift, today, type Api, type Raw } from "./kochirish";

/**
 * Sinovchi xodim — 18-ssenariy: «Yil chegarasi». 31.12 kuni kassa ochiq qoldi; xodimlar 01.01 dan keyin dekabr hujjatlarini
 * orqa sana bilan kiritadi (MT/YT «Toʻlov sanasi = 31.12» va «01.12»), 31.12 kassa kunini kechikib yopadi, yanvar hujjatlari — bugun.
 * Keyin davrlar boʻyicha SOLISHTIRISH tiyinigacha: 01.12–31.12, 01.01–bugun va 01.12–bugun — kassa/bank koʻchirmasi, kun yopish,
 * mijoz/YB qarzi = BQ − toʻlovlar = akt sverka = qarz hisoboti.
 *
 * Ataylab: kelajak sana, 0 summa, vergul/nuqta/boʻsh joy, ikki parallel «Oʻtkazish», yopilgan 31.12 ga yana toʻlov, oy boshi (01.12) va
 * oy oxiri (31.12) sanalari. 23:59 / 00:00 (Toshkent ↔ UTC) chegarasi — backend IT da (`YearBoundaryIT`): e2e da soatni surib boʻlmaydi.
 *
 * «Oldingi yil» — joriy yildan bittasi kam (CI qaysi kuni ishlamasin, dekabr — oʻtgan). Faqat `first-run` kerak (CEO) — CI da «boshqa»
 * guruhida (playwright.config.ts). Nomlar «Zz-18 …», filiali alohida. Hammasi API orqali (UI — 3/9/14/15-ssenariylarda).
 */
// «serial» emas: bitta test yiqilsa ham keyingilari ishlaydi (holat har testda API dan olinadi), tartib — fayldagidek (workers: 1)

const BRANCH = { code: "ZZY", name: "Zz-18 Yil filiali", tin: "310189990" };
const KASSA = "Zz-18 kassa";
const BANK = "Zz-18 bank";
const customers = [
  { tin: "310180001", name: "Zz-18 Dorixona 1" },
  { tin: "310180002", name: "Zz-18 Dorixona 2" },
];
const supplier = { tin: "310180011", name: "Zz-18 Taʼminotchi" };

const PREV = Number(today().slice(0, 4)) - 1;
const CUT = `${PREV}-11-30`; // BQ kesish sanasi — dekabrdan oldingi kun
const DEC1 = `${PREV}-12-01`;
const DEC31 = `${PREV}-12-31`;
const JAN1 = `${PREV + 1}-01-01`;
const TODAY = today();

// ===== Kutilgan raqamlar (tiyin) =====
const BQ1 = 100_000_001n; // 1-mijoz qarzi BQ: 1 000 000,01
const BQ2 = 50_000_050n; // 2-mijoz: 500 000,50
const SBQ = 200_000_000n; // YB qarzi BQ: 2 000 000,00
const CASH0 = 30_000_000n; // kassa BQ: 300 000,00
const BANK0 = 500_000_000n; // bank BQ: 5 000 000,00
const MT1 = { amount: 25_000_025n, typed: "250 000,25", date: DEC31 }; // 1-mijoz, oy/yil oxiri
const MT3 = { amount: 60_000_000n, typed: "600 000,00", date: DEC1 }; // 2-mijoz, oy boshi — qarzdan koʻp (avans 99 999,50)
const MT2 = { amount: 10_000_010n, typed: "100000.10", date: TODAY }; // 1-mijoz, yanvar (bugun)
const YT = { amount: 75_000_075n, typed: "750 000,75", date: DEC31 }; // YB ga, bankdan, 31.12
const CASH_DEC = CASH0 + MT1.amount + MT3.amount; // 31.12 yakuni: 1 150 000,25
const LATE = 777n; // yopilgan 31.12 ga yana toʻlov — rad etilishi kerak

// ===== API yordamchilari =====
type Ids = { branch: number; kassa: number; bank: number; customers: number[]; supplier: number };
async function ids(a: Api): Promise<Ids> {
  const branch = (await a.get<{ id: number; name: string }[]>("/api/branches")).find((b) => b.name === BRANCH.name)?.id;
  expect(branch, "18-ssenariy filiali").toBeTruthy();
  const acc = await a.get<{ id: number; name: string }[]>(`/api/money-accounts?branchId=${branch}`);
  const cps = (role: string) => a.get<{ items: { id: number; tin: string }[] }>(`/api/counterparties?role=${role}&q=Zz-18&size=50`);
  const cs = (await cps("CUSTOMER")).items;
  const ss = (await cps("SUPPLIER")).items;
  return {
    branch: branch!,
    kassa: acc.find((x) => x.name === KASSA)!.id,
    bank: acc.find((x) => x.name === BANK)!.id,
    customers: customers.map((c) => cs.find((x) => x.tin === c.tin)!.id),
    supplier: ss.find((x) => x.tin === supplier.tin)!.id,
  };
}

type Fin = { id: number; kind: string; status: string };
const finBody = (kind: string, branch: number, lines: object[]) => ({
  kind,
  branchId: branch,
  cutoffDate: CUT,
  note: "Ssenariy-18",
  lines,
});

type Payment = { id: number; number: string; status: string; paymentDate: string; amount: string; advance?: string | null };
const mt = (i: Ids, customer: number, amount: string, paymentDate: string) => ({
  branchId: i.branch,
  customerId: customer,
  accountId: i.kassa,
  amount,
  paymentDate,
});

type Act = {
  opening: string;
  debitTotal: string;
  creditTotal: string;
  closing: string;
  lines: { date: string; docNumber: string; debit: string; credit: string }[];
};
const act = (a: Api, side: "customers" | "suppliers", id: number, branch: number, from: string, to: string) =>
  a.get<Act>(`/api/debts/${side}/${id}/act?branchId=${branch}&from=${from}&to=${to}`);
/** [boshi, oshdi, kamaydi, yakuni] — tiyin. */
const actNums = (x: Act) => [cents(x.opening), cents(x.debitTotal), cents(x.creditTotal), cents(x.closing)];

type Statement = { opening: string; income: string; expense: string; closing: string; moves: { moveDate: string; docNumber: string }[] };
const statement = (a: Api, account: number, from: string, to: string) =>
  a.get<Statement>(`/api/money-accounts/${account}/statement?from=${from}&to=${to}`);
const stNums = (s: Statement) => [cents(s.opening), cents(s.income), cents(s.expense), cents(s.closing)];
const balance = async (a: Api, branch: number, account: number) =>
  cents((await a.get<{ id: number; balance: string }[]>(`/api/money-accounts?branchId=${branch}`)).find((x) => x.id === account)?.balance);

type DebtReport = { rows: { counterpartyId: number; buckets: { debt: string; advance: string } }[] };
const net = async (a: Api, side: "customers" | "suppliers", branch: number, id: number) =>
  (await a.get<DebtReport>(`/api/debts/${side}?branchId=${branch}`)).rows
    .filter((r) => r.counterpartyId === id)
    .reduce((s, r) => s + cents(r.buckets.debt) - cents(r.buckets.advance), 0n);

type Close = { accountId: number; closeDate: string; expected: string; counted: string; diff: string; status: string };
const closesOf = (a: Api, branch: number, account: number) => a.get<Close[]>(`/api/cash-close?branchId=${branch}&accountId=${account}`);

const statuses = (x: Raw, y: Raw) => [x.status, y.status].sort();

// =====================================================================================================================

test("Tayyorlov (CEO, API): filial, kassa, bank, 2 mijoz, YB; BQ (30.11): mijozlar qarzi, YB qarzi, kassa va bank", async () => {
  test.setTimeout(120_000);
  const c = await ceo();
  const b = await c.post<{ id: number }>("/api/branches", {
    code: BRANCH.code,
    name: BRANCH.name,
    legalName: `${BRANCH.name} MChJ`,
    tin: BRANCH.tin,
    address: "Sinov koʻchasi 18",
  });
  await c.post("/api/money-accounts", { branchId: b.id, kind: "CASH", name: KASSA });
  await c.post("/api/money-accounts", {
    branchId: b.id,
    kind: "BANK",
    name: BANK,
    bankName: "E2E bank",
    accountNo: "20208000900000000018",
  });
  for (const cu of customers) await c.post("/api/counterparties", { ...cu, customer: true, supplier: false, kind: "PHARMACY" });
  await c.post("/api/counterparties", { ...supplier, customer: false, supplier: true });
  const i = await ids(c);

  const docs: Fin[] = [];
  docs.push(
    await c.post<Fin>(
      "/api/opening-finance",
      finBody("CUSTOMER_DEBT", i.branch, [
        { counterpartyId: i.customers[0], amount: plain(BQ1), dueDate: null, docRef: "SU-1801" },
        { counterpartyId: i.customers[1], amount: plain(BQ2), dueDate: null, docRef: "SU-1802" },
      ]),
    ),
  );
  docs.push(
    await c.post<Fin>("/api/opening-finance", finBody("SUPPLIER_DEBT", i.branch, [{ counterpartyId: i.supplier, amount: plain(SBQ) }])),
  );
  docs.push(
    await c.post<Fin>(
      "/api/opening-finance",
      finBody("MONEY", i.branch, [
        { accountId: i.kassa, amount: plain(CASH0) },
        { accountId: i.bank, amount: plain(BANK0) },
      ]),
    ),
  );
  for (const d of docs) await c.post(`/api/opening-finance/${d.id}/post`);

  expect(await balance(c, i.branch, i.kassa), "kassa = BQ").toBe(CASH0);
  expect(await balance(c, i.branch, i.bank), "bank = BQ").toBe(BANK0);
  expect(await net(c, "customers", i.branch, i.customers[0]), "1-mijoz = BQ").toBe(BQ1);
  expect(await net(c, "suppliers", i.branch, i.supplier), "YB = BQ").toBe(SBQ);
  await c.dispose();
});

test("Dekabr hujjatlari orqa sana bilan (01.01 dan keyin): MT 31.12 va 01.12, YT 31.12; rad: kelajak sana, 0; ikki parallel oʻtkazish", async () => {
  test.setTimeout(120_000);
  const c = await ceo();
  const i = await ids(c);

  // Rad: ertangi sana, 0 summa — hujjat yaratilmaydi
  const future = await c.raw("/api/payments/customer", mt(i, i.customers[0], "1,00", shift(TODAY, 1)));
  expect([future.status, problem(future).code], "ertangi sana").toEqual([400, "payment.dateFuture"]);
  const zero = await c.raw("/api/payments/customer", mt(i, i.customers[0], "0,00", DEC31));
  expect([zero.status, problem(zero).code], "0 summa").toEqual([400, "payment.amountInvalid"]);
  // API qatʼiy: nuqta — faqat kasr ajratgich («600.000,00» — minglar nuqta bilan — rad; UI oʻzi normallashtiradi)
  const dots = await c.raw("/api/payments/customer", mt(i, i.customers[1], "600.000,00", DEC1));
  expect([dots.status, problem(dots).code], "«600.000,00»").toEqual([400, "payment.amountInvalid"]);

  // MT1: 1-mijoz, 31.12 — ikki marta «Oʻtkazish» parallel → bir marta
  const p1 = await c.post<Payment>("/api/payments/customer", mt(i, i.customers[0], MT1.typed, MT1.date));
  expect([p1.paymentDate, cents(p1.amount)], "MT1 sanasi va summasi").toEqual([DEC31, MT1.amount]);
  const [x, y] = await Promise.all([c.raw(`/api/payments/customer/${p1.id}/post`, {}), c.raw(`/api/payments/customer/${p1.id}/post`, {})]);
  expect(statuses(x, y), "ikki marta bosish — bir marta").toEqual([200, 409]);

  // MT3: 2-mijoz, 01.12 (oy boshi) — qarzdan koʻp: ortigʻi avans
  const p3 = await c.post<Payment>("/api/payments/customer", mt(i, i.customers[1], MT3.typed, MT3.date));
  const posted3 = await c.post<Payment>(`/api/payments/customer/${p3.id}/post`, {});
  expect(cents(posted3.advance), "MT3 avansi = 600 000,00 − 500 000,50").toBe(MT3.amount - BQ2);

  // YT: YB ga bankdan, 31.12 — yuborish → tasdiq
  const out = await c.post<{ id: number; paymentDate: string }>("/api/payments/supplier", {
    branchId: i.branch,
    supplierId: i.supplier,
    accountId: i.bank,
    amount: YT.typed,
    paymentDate: YT.date,
  });
  expect(out.paymentDate, "YT sanasi").toBe(DEC31);
  await c.post(`/api/payments/supplier/${out.id}/send`);
  await c.post(`/api/payments/supplier/${out.id}/approve`, {});

  expect(await balance(c, i.branch, i.kassa), "kassa = BQ + MT1 + MT3").toBe(CASH_DEC);
  expect(await balance(c, i.branch, i.bank), "bank = BQ − YT").toBe(BANK0 - YT.amount);
  await c.dispose();
});

test("31.12 kassa kunini kechikib yopish: kutilgan = 31.12 gacha (yanvar kirmaydi); yopilgan 31.12 ga yana MT — rad", async () => {
  test.setTimeout(120_000);
  const c = await ceo();
  const i = await ids(c);
  const pv = await c.get<{ closeDate: string; expected: string; income: string; expense: string }>(
    `/api/cash-close/preview?accountId=${i.kassa}&date=${DEC31}`,
  );
  expect([pv.closeDate, cents(pv.expected), cents(pv.income), cents(pv.expense)], "31.12 oldindan koʻrish").toEqual([
    DEC31,
    CASH_DEC,
    MT1.amount,
    0n,
  ]);
  // Ertangi kunni yopib boʻlmaydi
  const tomorrow = await c.raw("/api/cash-close", { accountId: i.kassa, closeDate: shift(TODAY, 1), denominations: [], coins: "0" });
  expect(tomorrow.status, `ertangi kun: ${tomorrow.body.slice(0, 200)}`).toBe(400);

  const r = await c.raw("/api/cash-close", { accountId: i.kassa, closeDate: DEC31, denominations: [], coins: plain(CASH_DEC) });
  expect([200, 201], `31.12 yopish: ${r.body.slice(0, 300)}`).toContain(r.status);
  const done = (await closesOf(c, i.branch, i.kassa)).filter((x) => x.closeDate === DEC31);
  expect(
    done.map((x) => [x.status, cents(x.expected), cents(x.counted), cents(x.diff)]),
    "31.12 — bitta yopilgan yozuv, farq 0",
  ).toEqual([["CLOSED", CASH_DEC, CASH_DEC, 0n]]);

  // Yopilgan kunga (va undan oldingi 01.12 ga) MT — oʻtkazilmaydi, kassa oʻzgarmaydi
  for (const d of [DEC31, DEC1]) {
    const late = await c.post<Payment>("/api/payments/customer", mt(i, i.customers[0], plain(LATE), d));
    const p = await c.raw(`/api/payments/customer/${late.id}/post`, {});
    expect([p.status, problem(p).code], `yopilgan kun ${d}`).toEqual([409, "money.dayClosed"]);
  }
  expect(await balance(c, i.branch, i.kassa), "kassa oʻzgarmadi").toBe(CASH_DEC);
  await c.dispose();
});

test("Yanvar: 1-mijoz bugun MT «100000.10»", async () => {
  const c = await ceo();
  const i = await ids(c);
  const p = await c.post<Payment>("/api/payments/customer", mt(i, i.customers[0], MT2.typed, MT2.date));
  expect(cents(p.amount), "«100000.10» = 100 000,10").toBe(MT2.amount);
  const done = await c.post<Payment>(`/api/payments/customer/${p.id}/post`, {});
  expect(done.status).toBe("POSTED");
  expect(await balance(c, i.branch, i.kassa)).toBe(CASH_DEC + MT2.amount);
  await c.dispose();
});

test("SOLISHTIRISH kassa va bank (API, tiyinigacha): 01.12–31.12, 01.01–bugun, 01.12–bugun; qoldiq = koʻchirma", async () => {
  const c = await ceo();
  const i = await ids(c);
  const kDec = await statement(c, i.kassa, DEC1, DEC31);
  expect(stNums(kDec), "kassa dekabr: BQ + MT1 + MT3").toEqual([CASH0, MT1.amount + MT3.amount, 0n, CASH_DEC]);
  expect(
    kDec.moves.map((m) => m.moveDate),
    "kassa dekabr harakatlari — 01.12 va 31.12 sanalarida",
  ).toEqual([DEC1, DEC31]);
  expect(stNums(await statement(c, i.kassa, JAN1, TODAY)), "kassa yanvar: ochilish = 31.12 yakuni").toEqual([
    CASH_DEC,
    MT2.amount,
    0n,
    CASH_DEC + MT2.amount,
  ]);
  expect(stNums(await statement(c, i.kassa, DEC1, TODAY)), "kassa 01.12–bugun").toEqual([
    CASH0,
    MT1.amount + MT3.amount + MT2.amount,
    0n,
    CASH_DEC + MT2.amount,
  ]);
  expect(stNums(await statement(c, i.kassa, shift(CUT, -29), CUT)), "kassa noyabr: faqat BQ").toEqual([0n, CASH0, 0n, CASH0]);
  expect(await balance(c, i.branch, i.kassa), "kassa qoldigʻi = koʻchirma yakuni").toBe(CASH_DEC + MT2.amount);

  expect(stNums(await statement(c, i.bank, DEC1, DEC31)), "bank dekabr: − YT").toEqual([BANK0, 0n, YT.amount, BANK0 - YT.amount]);
  expect(stNums(await statement(c, i.bank, JAN1, TODAY)), "bank yanvar: harakat yoʻq").toEqual([
    BANK0 - YT.amount,
    0n,
    0n,
    BANK0 - YT.amount,
  ]);
  expect(await balance(c, i.branch, i.bank)).toBe(BANK0 - YT.amount);
  await c.dispose();
});

test("SOLISHTIRISH qarzlar (API, tiyinigacha): hisobot = BQ − toʻlovlar = akt sverka 01.12–bugun (butun davr)", async () => {
  const c = await ceo();
  const i = await ids(c);
  const want1 = BQ1 - MT1.amount - MT2.amount;
  const want2 = BQ2 - MT3.amount; // manfiy — avans
  const wantS = SBQ - YT.amount;
  expect(await net(c, "customers", i.branch, i.customers[0]), "1-mijoz qarzi").toBe(want1);
  expect(await net(c, "customers", i.branch, i.customers[1]), "2-mijoz — avans").toBe(want2);
  expect(await net(c, "suppliers", i.branch, i.supplier), "YB qarzi").toBe(wantS);

  expect(actNums(await act(c, "customers", i.customers[0], i.branch, DEC1, TODAY)), "1-mijoz akti 01.12–bugun").toEqual([
    BQ1,
    0n,
    MT1.amount + MT2.amount,
    want1,
  ]);
  expect(actNums(await act(c, "customers", i.customers[1], i.branch, DEC1, TODAY)), "2-mijoz akti 01.12–bugun").toEqual([
    BQ2,
    0n,
    MT3.amount,
    want2,
  ]);
  expect(actNums(await act(c, "suppliers", i.supplier, i.branch, DEC1, TODAY)), "YB akti 01.12–bugun").toEqual([SBQ, 0n, YT.amount, wantS]);
  // BQ — kesish sanasida (30.11): noyabr akti yakuni = BQ
  expect(cents((await act(c, "customers", i.customers[0], i.branch, shift(CUT, -29), CUT)).closing), "30.11 holati = BQ").toBe(BQ1);
  await c.dispose();
});

/**
 * XATO (sinovchi, 01.01.2027): orqa sanali MT/YT mijoz/YB jurnaliga (party_ledger.occurred_at) hujjat sanasi bilan emas, oʻtkazilgan
 * payt (now()) bilan yoziladi — kassa koʻchirmasi toʻlovni 31.12 / 01.12 da koʻrsatadi, dekabr akt sverkasi esa koʻrmaydi (toʻlov
 * yanvarga tushadi). `Payments.doPost` / `SupplierPayments` → `parties.record(...)`; BQ uchun xuddi shu muammo `recordOn` bilan tuzatilgan.
 * Kutilgan: dekabr akti yakuni = BQ − dekabr toʻlovlari = kassa koʻchirmasidagi dekabr; yanvar akti ochilishi = dekabr yakuni.
 */
test("SOLISHTIRISH akt sverka davrlari (API): dekabr akti = BQ − dekabr toʻlovlari (kassa bilan bir xil); yanvar ochilishi = dekabr yakuni", async () => {
  const c = await ceo();
  const i = await ids(c);
  const dec1 = await act(c, "customers", i.customers[0], i.branch, DEC1, DEC31);
  const jan1 = await act(c, "customers", i.customers[0], i.branch, JAN1, TODAY);
  const dec2 = await act(c, "customers", i.customers[1], i.branch, DEC1, DEC31);
  const decS = await act(c, "suppliers", i.supplier, i.branch, DEC1, DEC31);
  const janS = await act(c, "suppliers", i.supplier, i.branch, JAN1, TODAY);
  const got = {
    "1-mijoz dekabr": actNums(dec1),
    "1-mijoz yanvar": actNums(jan1),
    "1-mijoz dekabr MT qatori sanasi": dec1.lines.filter((l) => cents(l.credit) > 0n).map((l) => l.date),
    "2-mijoz dekabr (MT 01.12)": actNums(dec2),
    "YB dekabr (YT 31.12)": actNums(decS),
    "YB yanvar": actNums(janS),
  };
  expect(got, "akt sverka davrlari = kassa/bank koʻchirmasi sanalari").toEqual({
    "1-mijoz dekabr": [BQ1, 0n, MT1.amount, BQ1 - MT1.amount],
    "1-mijoz yanvar": [BQ1 - MT1.amount, 0n, MT2.amount, BQ1 - MT1.amount - MT2.amount],
    "1-mijoz dekabr MT qatori sanasi": [DEC31],
    "2-mijoz dekabr (MT 01.12)": [BQ2, 0n, MT3.amount, BQ2 - MT3.amount],
    "YB dekabr (YT 31.12)": [SBQ, 0n, YT.amount, SBQ - YT.amount],
    "YB yanvar": [SBQ - YT.amount, 0n, 0n, SBQ - YT.amount],
  });
  await c.dispose();
});
