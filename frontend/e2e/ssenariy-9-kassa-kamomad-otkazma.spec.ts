import { expect, request, test, type APIRequestContext } from "@playwright/test";
import { firstLoginAs, loginAs } from "./login";

/**
 * Sinovchi xodim — 9-ssenariy: kassa kamomadlari (KASSA-KAM) va kassadan bankka katta oʻtkazma tasdigʻi («Yangi imkoniyatlar»).
 * Ikki kassa, ikki kassir. K1 (kassir A): D−2 kam yopiladi (CEO tasdiqlaydi), D−1 ortiqcha yopiladi (tasdiqlanadi), bugun kalit
 * OʻCHIQ — chegaradan katta IO darhol oʻtadi; kalit YOQIQ — chegaraga teng IO darhol, kattasi «Tasdiqlashda» → shu kunni yopish rad
 * etiladi → CEO tasdigʻi (ikki parallel — bittasi) → pul bir marta oʻtadi → bugun kam yopiladi, lekin tasdiqlanmaydi («Tasdiq
 * kutilmoqda», jamiga kirmaydi). K2 (kassir B): D−1 da 0,01 kam (tasdiqlanadi).
 * Tekshiruv: «Kamomadlar → Kassalar» oy jami = tasdiqlangan kunlar yigʻindisi tiyinigacha (oy chegarasi — har kun oʻz oyida),
 * ortiqcha kamomaddan ayirilmaydi, kassir faqat oʻzi yopgan kunlarni koʻradi. Oxirida SOLISHTIRISH: kassa = tushum − chiqim.
 * Kalit holati oxirida avvalgi holatiga qaytariladi.
 */
test.describe.configure({ mode: "serial" });

const BASE = process.env.E2E_BASE_URL ?? "http://localhost:3000";
const CEO_LOGIN = process.env.E2E_CEO_LOGIN ?? "ceo";
const CEO_PASSWORD = "Yangi-CEO-parol-2026";
const PASSWORD = "Rol-parol-2026";
const TEMP_PASSWORD = "Vaqtincha-parol-2026";
const KEY = "new_features";
const CASHIER_A = { login: "cashier.s9a", first: "Nodira", last: "Toʻqqizova", phone: "918770091" };
const CASHIER_B = { login: "cashier.s9b", first: "Lola", last: "Toʻqqizbekova", phone: "918770092" };
const K1 = "Ssenariy-9 kassa-1";
const K2 = "Ssenariy-9 kassa-2";
const BANK = "Ssenariy-9 bank";

// ===== Kutilgan raqamlar (tiyin) =====
const IN_D2 = 100_000_050n; // 1 000 000,50
const COUNT_D2 = 98_765_425n; // 987 654,25 → kam 12 346,25
const SHORT_D2 = IN_D2 - COUNT_D2;
const IN_D1 = 10_000_000n; // 100 000,00
const COUNT_D1 = 108_770_000n; // 1 087 700,00 → ortiqcha 45,75
const SURPLUS_D1 = COUNT_D1 - (COUNT_D2 + IN_D1);
const IN_D0 = 800_000_000n; // 8 000 000,00
const IO_OFF = 200_000_001n; // 2 000 000,01 — kalit oʻchiq: darhol
const IO_EQ = 200_000_000n; // 2 000 000,00 — chegaraga teng: darhol
const IO_BIG = 250_000_000n; // 2 500 000,00 — kalit yoqiq: tasdiqqa
const BAL_D0 = COUNT_D1 + IN_D0 - IO_OFF - IO_EQ - IO_BIG; // 2 587 699,99
const COUNT_D0 = 258_700_000n; // 2 587 000,00 → kam 699,99 (tasdiqlanmaydi)
const SHORT_D0 = BAL_D0 - COUNT_D0;
const IN_K2 = 50_000_000n; // 500 000,00
const SHORT_K2 = 1n; // 0,01
const INCOME_K1 = IN_D2 + IN_D1 + IN_D0 + SURPLUS_D1;
const EXPENSE_K1 = SHORT_D2 + IO_OFF + IO_EQ + IO_BIG;

function cents(s: string | null | undefined): bigint {
  const t = (s ?? "0").trim();
  const neg = t.startsWith("-");
  const [i, f = ""] = (neg ? t.slice(1) : t).split(".");
  const v = BigInt(i || "0") * 100n + BigInt((f + "00").slice(0, 2));
  return neg ? -v : v;
}

/** 6172835n → «61 728,35» (U+00A0). */
function money(c: bigint): string {
  const neg = c < 0n;
  const a = neg ? -c : c;
  const int = (a / 100n).toString().replace(/\B(?=(\d{3})+(?!\d))/g, "\u00a0");
  return `${neg ? "-" : ""}${int},${(a % 100n).toString().padStart(2, "0")}`;
}

/** 6172835n → «61728.35» (API). */
function plain(c: bigint): string {
  return `${c / 100n}.${(c % 100n).toString().padStart(2, "0")}`;
}

function today(): string {
  return new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Tashkent" }).format(new Date());
}

function shift(iso: string, days: number): string {
  const d = new Date(`${iso}T12:00:00Z`);
  d.setUTCDate(d.getUTCDate() + days);
  return d.toISOString().slice(0, 10);
}

const D0 = today();
const D1 = shift(D0, -1);
const D2 = shift(D0, -2);

async function as(login: string, password: string) {
  const ctx: APIRequestContext = await request.newContext({ baseURL: BASE });
  const xsrf = async () => decodeURIComponent((await ctx.storageState()).cookies.find((c) => c.name === "XSRF-TOKEN")?.value ?? "");
  await ctx.get("/api/auth/csrf");
  const r = await ctx.post("/api/auth/login", { headers: { "X-XSRF-TOKEN": await xsrf() }, data: { login, password } });
  expect(r.ok(), `${login} kirishi: ${r.status()} ${await r.text()}`).toBeTruthy();
  await ctx.get("/api/auth/csrf");
  async function rawGet(url: string) {
    const g = await ctx.get(url);
    return { status: g.status(), body: await g.text() };
  }
  async function get<T>(url: string): Promise<T> {
    const g = await rawGet(url);
    expect(g.status, `${login} GET ${url}: ${g.body}`).toBe(200);
    return JSON.parse(g.body) as T;
  }
  async function raw(url: string, data: unknown = {}, method: "post" | "put" = "post") {
    const p = await ctx[method](url, { headers: { "X-XSRF-TOKEN": await xsrf() }, data });
    return { status: p.status(), body: await p.text() };
  }
  async function post<T>(url: string, data: unknown = {}, method: "post" | "put" = "post"): Promise<T> {
    const p = await raw(url, data, method);
    expect([200, 201, 204], `${login} ${method.toUpperCase()} ${url}: ${p.status} ${p.body}`).toContain(p.status);
    return (p.body ? JSON.parse(p.body) : null) as T;
  }
  return { get, rawGet, post, raw, dispose: () => ctx.dispose() };
}

type Api = Awaited<ReturnType<typeof as>>;
const ceo = () => as(CEO_LOGIN, CEO_PASSWORD);
const cashierA = () => as(CASHIER_A.login, PASSWORD);
const cashierB = () => as(CASHIER_B.login, PASSWORD);

function expect4xx(r: { status: number; body: string }, what: string) {
  expect(r.status, `${what}: ${r.body}`).toBeGreaterThanOrEqual(400);
  expect(r.status, `${what}: ${r.body}`).toBeLessThan(500);
}

type Close = { id: number; accountId: number; closeDate: string; expected: string; counted: string; diff: string; status: string };
type Transfer = { id: number; number: string; fromAccountId: number; toAccountId: number; amount: string; status: string };
type Statement = { opening: string; income: string; expense: string; closing: string; moves: { amount: string }[] };
type Day = {
  id: number;
  date: string;
  accountId: number;
  account: string;
  cashier: string;
  shortage: string;
  surplus: string;
  status: string;
};
type Report = {
  month: string;
  shortage: string;
  times: number;
  surplus: string;
  pending: number;
  pendingShortage: string;
  previousShortage: string;
  previousTimes: number;
  ownOnly: boolean;
  days: Day[];
  cashiers: { cashierId: number; cashier: string; shortage: string; times: number; surplus: string; pending: number }[];
  truncated: boolean;
};

async function ids(a: Api) {
  const branches = await a.get<{ id: number; name: string }[]>("/api/branches");
  const branch = branches.find((b) => /Toshkent/.test(b.name))?.id;
  expect(branch, "first-run «Toshkent» filialini yaratadi").toBeTruthy();
  const accounts = await a.get<{ id: number; name: string; balance: string }[]>(`/api/money-accounts?branchId=${branch}`);
  const k1 = accounts.find((x) => x.name === K1);
  const k2 = accounts.find((x) => x.name === K2);
  const bank = accounts.find((x) => x.name === BANK);
  expect(k1 && k2 && bank, "kassalar va bank yaratilgan").toBeTruthy();
  return { branch: branch!, k1: k1!.id, k2: k2!.id, bank: bank!.id, accounts };
}

async function flag(a: Api): Promise<boolean> {
  return (await a.get<{ key: string; enabled: boolean }[]>("/api/settings/features")).find((r) => r.key === KEY)?.enabled ?? false;
}

async function setFlag(a: Api, enabled: boolean) {
  await a.post(`/api/settings/features/${KEY}`, { enabled }, "put");
  expect(await flag(a)).toBe(enabled);
}

async function incomeItem(a: Api): Promise<number> {
  const items = await a.get<{ id: number; direction: string; system: boolean; active: boolean }[]>("/api/expense-items");
  const it =
    items.find((i) => i.active && !i.system && i.direction === "INCOME") ?? items.find((i) => i.active && i.direction === "INCOME");
  expect(it, "faol kirim moddasi").toBeTruthy();
  return it!.id;
}

async function kirim(cs: Api, c: Api, account: number, amount: string, opDate: string) {
  const { branch } = await ids(c);
  await cs.post("/api/cash-ops", {
    branchId: branch,
    accountId: account,
    direction: "IN",
    itemId: await incomeItem(c),
    amount,
    opDate,
    note: "Ssenariy-9",
  });
}

async function closesOf(a: Api, account: number) {
  const { branch } = await ids(a);
  return a.get<Close[]>(`/api/cash-close?branchId=${branch}&accountId=${account}`);
}

async function transfers(a: Api) {
  const { branch, k1 } = await ids(a);
  return (await a.get<Transfer[]>(`/api/money-transfers?branchId=${branch}`)).filter((t) => t.fromAccountId === k1);
}

async function balance(a: Api, account: number): Promise<bigint> {
  const { accounts } = await ids(a);
  return cents(accounts.find((x) => x.id === account)?.balance);
}

async function threshold(a: Api): Promise<bigint> {
  const v = (await a.get<{ values: { key: string; value: string }[] }>("/api/settings")).values.find(
    (x) => x.key === "cashBranchApprove",
  )?.value;
  expect(v, "cashBranchApprove sozlamasi").toBeTruthy();
  return cents(v);
}

const month = (iso: string) => iso.slice(0, 7);
const report = (a: Api, m: string) => a.get<Report>(`/api/shortages/cash?month=${m}`);

let FLAG0 = false;
let flagRead = false;

test.afterAll(async () => {
  // Yiqilsa ham: kalit ssenariydan oldingi holatiga (keyingi spec’lar eski koʻrinishni kutadi). Xato asl xatoni koʻmmasin — faqat log.
  if (!flagRead) return;
  try {
    const c = await ceo();
    try {
      await setFlag(c, FLAG0);
    } finally {
      await c.dispose();
    }
  } catch (e) {
    console.warn("ssenariy-9 afterAll: kalit tiklanmadi —", e);
  }
});

// =====================================================================================================================

test("Tayyorlov (CEO, API): ikki kassa, bank, ikki kassir; kassirlarning birinchi kirishi (UI)", async ({ page }) => {
  const c = await ceo();
  FLAG0 = await flag(c);
  flagRead = true;
  expect(await threshold(c), "standart chegara 2 000 000 — ssenariy raqamlari shunga moslangan").toBe(IO_EQ);
  const branches = await c.get<{ id: number; name: string }[]>("/api/branches");
  const branch = branches.find((b) => /Toshkent/.test(b.name))!.id;
  for (const [name, who] of [
    [K1, CASHIER_A],
    [K2, CASHIER_B],
  ] as const) {
    const k = await c.post<{ id: number }>("/api/money-accounts", { branchId: branch, kind: "CASH", name });
    const emp = await c.post<{ id: number }>("/api/employees", {
      branchId: branch,
      firstName: who.first,
      lastName: who.last,
      fullName: `${who.first} ${who.last}`,
      login: who.login,
      phone: who.phone,
      roleCode: "CASHIER",
      temporaryPassword: TEMP_PASSWORD,
      cashAccountIds: [k.id],
    });
    await c.post(`/api/money-accounts/${k.id}/cashier`, { cashierId: emp.id }, "put");
  }
  await c.post("/api/money-accounts", {
    branchId: branch,
    kind: "BANK",
    name: BANK,
    bankName: "E2E bank",
    accountNo: "20208000900000000009",
  });
  await c.dispose();
  await firstLoginAs(page, CASHIER_A.login, TEMP_PASSWORD, PASSWORD);
  await firstLoginAs(page, CASHIER_B.login, TEMP_PASSWORD, PASSWORD);
});

test("K1, D−2: kirim «1 000 000,50» → kam sanaladi (ikki parallel yopish — bittasi) → CEO tasdiqlaydi (ikki marta — bitta KO)", async () => {
  const cs = await cashierA();
  const c = await ceo();
  const { k1 } = await ids(c);
  await kirim(cs, c, k1, "1 000 000,50", D2);
  const body = { accountId: k1, closeDate: D2, denominations: [], coins: "987 654,25", note: "Ssenariy-9: D−2 kam" };
  const [r1, r2] = await Promise.all([cs.raw("/api/cash-close", body), cs.raw("/api/cash-close", body)]);
  const ok = [r1, r2].filter((r) => r.status === 201);
  expect(ok, `bittasi oʻtadi: ${r1.status} ${r1.body} | ${r2.status} ${r2.body}`).toHaveLength(1);
  expect4xx(
    [r1, r2].find((r) => r.status !== 201)!,
    "ikkinchi parallel yopish",
  );
  const rec = JSON.parse(ok[0].body) as Close;
  expect(rec.status).toBe("PENDING");
  expect(cents(rec.expected)).toBe(IN_D2);
  expect(cents(rec.diff), "farq = sanalgan − kutilgan").toBe(-SHORT_D2);
  // Kassir oʻzi tasdiqlay olmaydi
  expect((await cs.raw(`/api/cash-close/${rec.id}/approve`)).status).toBe(403);
  const [a1, a2] = await Promise.all([c.raw(`/api/cash-close/${rec.id}/approve`), c.raw(`/api/cash-close/${rec.id}/approve`)]);
  expect(
    [a1, a2].filter((r) => r.status === 200),
    `tasdiq bittasi: ${a1.status} ${a1.body} | ${a2.status} ${a2.body}`,
  ).toHaveLength(1);
  expect(await balance(c, k1), "tuzatuvchi KO bir marta: qoldiq = sanalgan").toBe(COUNT_D2);
  await cs.dispose();
  await c.dispose();
});

test("K1, D−1: kirim «100000.00» → ortiqcha 45,75 → tasdiqlanadi; K2, D−1: kassir B 0,01 kam → tasdiqlanadi", async () => {
  const cs = await cashierA();
  const c = await ceo();
  const { k1, k2 } = await ids(c);
  await kirim(cs, c, k1, "100000.00", D1);
  const r = await cs.post<Close>("/api/cash-close", {
    accountId: k1,
    closeDate: D1,
    denominations: [{ nominal: 100000, count: 10 }],
    coins: "87700.00",
    note: "Ssenariy-9: D−1 ortiqcha",
  });
  expect(cents(r.diff), "ortiqcha").toBe(SURPLUS_D1);
  await c.post(`/api/cash-close/${r.id}/approve`);
  expect(await balance(c, k1)).toBe(COUNT_D1);
  // Ataylab: kassir A boshqa kassani yopa olmaydi
  expect4xx(await cs.raw("/api/cash-close", { accountId: k2, closeDate: D1, denominations: [], note: "x" }), "begona kassa");
  await cs.dispose();

  const csb = await cashierB();
  await kirim(csb, c, k2, "500 000", D1);
  // Ataylab: 1 tiyin farq izohsiz (chegara 0) — rad etiladi
  expect4xx(await csb.raw("/api/cash-close", { accountId: k2, closeDate: D1, denominations: [], coins: "499999.99" }), "izohsiz 0,01");
  const rb = await csb.post<Close>("/api/cash-close", {
    accountId: k2,
    closeDate: D1,
    denominations: [],
    coins: "499999.99",
    note: "Ssenariy-9: 1 tiyin",
  });
  expect(cents(rb.diff)).toBe(-SHORT_K2);
  await c.post(`/api/cash-close/${rb.id}/approve`);
  await csb.dispose();
  await c.dispose();
});

test("Kalit OʻCHIQ: «Kassalar» hisoboti yopiq; chegaradan katta IO «2 000 000,01» darhol oʻtadi", async () => {
  const c = await ceo();
  await setFlag(c, false);
  const cs = await cashierA();
  const { branch, k1, bank } = await ids(c);
  const off = await c.rawGet(`/api/shortages/cash?month=${month(D0)}`);
  expect(off.status, off.body).toBe(403);
  await kirim(cs, c, k1, "8 000 000", D0);
  // Ataylab: notoʻgʻri summa shakllari
  for (const amount of ["2.000.000,01", "1,005", "0", "-1", "abc", ""]) {
    expect4xx(await cs.raw("/api/money-transfers", { branchId: branch, fromAccountId: k1, toAccountId: bank, amount }), `IO «${amount}»`);
  }
  const t = await cs.post<Transfer>("/api/money-transfers", {
    branchId: branch,
    fromAccountId: k1,
    toAccountId: bank,
    amount: "2 000 000,01",
  });
  expect(t.status, "kalit oʻchiq — tasdiqsiz").toBe("POSTED");
  expect(await balance(c, k1)).toBe(COUNT_D1 + IN_D0 - IO_OFF);
  expect(await balance(c, bank)).toBe(IO_OFF);
  await cs.dispose();
  await c.dispose();
});

test("Kalit YOQIQ: chegaraga teng IO darhol; «2\u00a0500\u00a0000,00» — «Tasdiqlashda», kunni yopish rad; CEO tasdigʻi (ikki parallel) — pul bir marta", async () => {
  const c = await ceo();
  await setFlag(c, true);
  const cs = await cashierA();
  const { branch, k1, bank } = await ids(c);
  const eq = await cs.post<Transfer>("/api/money-transfers", { branchId: branch, fromAccountId: k1, toAccountId: bank, amount: "2000000" });
  expect(eq.status, "chegaraga teng — tasdiqsiz").toBe("POSTED");
  const big = await cs.post<Transfer>("/api/money-transfers", {
    branchId: branch,
    fromAccountId: k1,
    toAccountId: bank,
    amount: "2\u00a0500\u00a0000,00",
    note: "Ssenariy-9 katta",
  });
  expect(big.status).toBe("PENDING");
  const before = COUNT_D1 + IN_D0 - IO_OFF - IO_EQ;
  expect(await balance(c, k1), "tasdiqgacha pul chiqmagan").toBe(before);
  expect(await balance(c, bank)).toBe(IO_OFF + IO_EQ);

  // Tasdiq kutayotgan oʻtkazma bor kunni yopib boʻlmaydi
  const pv = await cs.get<{ pendingOps: number }>(`/api/cash-close/preview?accountId=${k1}`);
  expect(pv.pendingOps).toBe(1);
  const blocked = await cs.raw("/api/cash-close", { accountId: k1, denominations: [], coins: plain(before), note: "sinov" });
  expect(blocked.status, blocked.body).toBe(409);
  expect(
    (await closesOf(c, k1)).filter((x) => x.closeDate === D0),
    "bugungi yopish yozuvi yoʻq",
  ).toHaveLength(0);

  // Kassir oʻzi tasdiqlay olmaydi; CEO ikki marta bosadi
  expect((await cs.raw(`/api/money-transfers/${big.id}/approve`)).status).toBe(403);
  const [a1, a2] = await Promise.all([c.raw(`/api/money-transfers/${big.id}/approve`), c.raw(`/api/money-transfers/${big.id}/approve`)]);
  expect(
    [a1, a2].filter((r) => r.status >= 200 && r.status < 300),
    `tasdiq bittasi: ${a1.status} ${a1.body} | ${a2.status} ${a2.body}`,
  ).toHaveLength(1);
  expect4xx(await c.raw(`/api/money-transfers/${big.id}/approve`), "qayta tasdiq");
  expect4xx(await c.raw(`/api/money-transfers/${big.id}/reject`, { reason: "kech" }), "tasdiqlanganni rad etish");
  expect(await balance(c, k1), "pul bir marta chiqdi").toBe(BAL_D0);
  expect(await balance(c, bank), "pul bir marta tushdi").toBe(IO_OFF + IO_EQ + IO_BIG);
  const mine = await transfers(c);
  expect(mine.map((x) => x.status).sort()).toEqual(["POSTED", "POSTED", "POSTED"]);
  await cs.dispose();
  await c.dispose();
});

test("K1, bugun: 699,99 kam yopiladi, tasdiqlanmaydi — «Tasdiq kutilmoqda», jamiga kirmaydi", async () => {
  const cs = await cashierA();
  const c = await ceo();
  const { k1 } = await ids(c);
  const r = await cs.post<Close>("/api/cash-close", {
    accountId: k1,
    denominations: [{ nominal: 200000, count: 12 }],
    coins: "187000",
    note: "Ssenariy-9: bugun kam, tasdiq kutilmoqda",
  });
  expect(r.status).toBe("PENDING");
  expect(cents(r.expected)).toBe(BAL_D0);
  expect(cents(r.diff)).toBe(-SHORT_D0);
  await cs.dispose();
  await c.dispose();
});

test("«Kamomadlar → Kassalar» (API): oy jami = tasdiqlangan kunlar yigʻindisi tiyinigacha; ortiqcha ayirilmaydi; kassir faqat oʻzinikini", async () => {
  const c = await ceo();
  const { k1, k2 } = await ids(c);
  const months = [...new Set([month(D2), month(D1), month(D0)])];
  const ours: { date: string; account: number; shortage: bigint; surplus: bigint; status: string }[] = [
    { date: D2, account: k1, shortage: SHORT_D2, surplus: 0n, status: "CLOSED" },
    { date: D1, account: k1, shortage: 0n, surplus: SURPLUS_D1, status: "CLOSED" },
    { date: D1, account: k2, shortage: SHORT_K2, surplus: 0n, status: "CLOSED" },
    { date: D0, account: k1, shortage: SHORT_D0, surplus: 0n, status: "PENDING" },
  ];
  for (const m of months) {
    const rep = await report(c, m);
    expect(rep.ownOnly, "CEO — hammasi").toBe(false);
    expect(rep.truncated).toBe(false);
    const closed = rep.days.filter((d) => d.status === "CLOSED");
    const pend = rep.days.filter((d) => d.status === "PENDING");
    expect(cents(rep.shortage), `${m}: oy jami = tasdiqlangan kunlar kamomadi yigʻindisi`).toBe(
      closed.reduce((s, d) => s + cents(d.shortage), 0n),
    );
    expect(rep.times, `${m}: necha marta`).toBe(closed.filter((d) => cents(d.shortage) > 0n).length);
    expect(cents(rep.surplus), `${m}: ortiqcha alohida`).toBe(closed.reduce((s, d) => s + cents(d.surplus), 0n));
    expect(rep.pending).toBe(pend.length);
    expect(cents(rep.pendingShortage)).toBe(pend.reduce((s, d) => s + cents(d.shortage), 0n));
    expect(
      rep.cashiers.reduce((s, x) => s + cents(x.shortage), 0n),
      `${m}: kassirlar jami = oy jami`,
    ).toBe(cents(rep.shortage));
    for (const d of rep.days) expect(cents(d.shortage) === 0n || cents(d.surplus) === 0n, "kun: yo kam, yo ortiqcha").toBe(true);
    // Bizning kunlar — oʻz oyida, aniq summalar bilan
    for (const o of ours.filter((x) => month(x.date) === m)) {
      const row = rep.days.find((d) => d.accountId === o.account && d.date === o.date);
      expect(row, `${o.date} ${o.account} hisobotda`).toBeTruthy();
      expect(cents(row!.shortage)).toBe(o.shortage);
      expect(cents(row!.surplus)).toBe(o.surplus);
      expect(row!.status).toBe(o.status);
    }
    const prev = await report(c, shift(`${m}-01`, -1).slice(0, 7));
    expect(cents(rep.previousShortage), "oldingi oy = oldingi oy hisoboti").toBe(cents(prev.shortage));
    expect(rep.previousTimes).toBe(prev.times);
    // Kassir A (K1) jami: ortiqcha kamomaddan ayirilmaydi, tasdiqlanmagan qoʻshilmaydi
    const a = rep.cashiers.find((x) => x.cashier === `${CASHIER_A.first} ${CASHIER_A.last}`);
    const aShort = ours
      .filter((o) => month(o.date) === m && o.account === k1 && o.status === "CLOSED")
      .reduce((s, o) => s + o.shortage, 0n);
    const aSur = ours.filter((o) => month(o.date) === m && o.account === k1 && o.status === "CLOSED").reduce((s, o) => s + o.surplus, 0n);
    expect(cents(a?.shortage), `${m}: kassir A kamomadi`).toBe(aShort);
    expect(cents(a?.surplus), `${m}: kassir A ortiqchasi`).toBe(aSur);
  }
  // Ataylab: notoʻgʻri oy
  for (const bad of ["2026-13", "2026/12", "abc", "1999-12"]) {
    expect4xx(await c.rawGet(`/api/shortages/cash?month=${encodeURIComponent(bad)}`), `oy «${bad}»`);
  }
  await c.dispose();

  // Kassirlar — faqat oʻzi yopgan kunlar
  for (const [who, mk, own, other] of [
    ["A", cashierA, k1, k2],
    ["B", cashierB, k2, k1],
  ] as const) {
    const cs = await mk();
    for (const m of months) {
      const rep = await report(cs, m);
      expect(rep.ownOnly, `kassir ${who}: ownOnly`).toBe(true);
      expect(
        rep.days.every((d) => d.accountId === own),
        `kassir ${who}: faqat oʻz kassasi (${rep.days.map((d) => d.account).join(", ")})`,
      ).toBe(true);
      expect(rep.days.some((d) => d.accountId === other)).toBe(false);
      expect(rep.cashiers.length).toBeLessThanOrEqual(1);
      expect(cents(rep.shortage)).toBe(rep.days.filter((d) => d.status === "CLOSED").reduce((s, d) => s + cents(d.shortage), 0n));
    }
    await cs.dispose();
  }
});

test("UI: CEO «Kassalar» yorligʻida oy jami va «Tasdiq kutilmoqda»; kassir A faqat oʻz kunlarini koʻradi", async ({ page }) => {
  const c = await ceo();
  const rep = await report(c, month(D0));
  await c.dispose();
  await loginAs(page, CEO_LOGIN, CEO_PASSWORD);
  await page.goto("/cash/shortages");
  await page.getByRole("tab", { name: "Kassalar" }).click();
  await expect(page.getByText(money(cents(rep.shortage)), { exact: true }).first()).toBeVisible();
  const today = page.getByRole("row").filter({ hasText: K1 }).filter({ hasText: "Tasdiq kutilmoqda" });
  await expect(today.first()).toContainText(money(SHORT_D0));
  await expect(page.getByText(/Tasdiq kutilmoqda: \d+ kun/).first()).toBeVisible();

  await loginAs(page, CASHIER_A.login, PASSWORD);
  await page.goto("/cash/shortages");
  await page.getByRole("tab", { name: "Kassalar" }).click();
  await expect(page.getByText("Faqat siz yopgan kunlar koʻrsatilmoqda.")).toBeVisible();
  await expect(page.getByRole("row").filter({ hasText: K1 }).first()).toBeVisible();
  await expect(page.getByRole("row").filter({ hasText: K2 })).toHaveCount(0);
});

test("SOLISHTIRISH (API, tiyinigacha): kassa = tushum − chiqim; bank = oʻtkazmalar; kalit avvalgi holatiga qaytariladi", async () => {
  const c = await ceo();
  const { k1, k2, bank } = await ids(c);
  const from = shift(D2, -1);
  for (const [acc, inc, exp, name] of [
    [k1, INCOME_K1, EXPENSE_K1, "K1"],
    [k2, IN_K2, SHORT_K2, "K2"],
    [bank, IO_OFF + IO_EQ + IO_BIG, 0n, "bank"],
  ] as const) {
    const st = await c.get<Statement>(`/api/money-accounts/${acc}/statement?from=${from}&to=${D0}`);
    expect(cents(st.opening), `${name}: boshlangʻich`).toBe(0n);
    expect(cents(st.income), `${name}: tushum`).toBe(inc);
    expect(cents(st.expense), `${name}: chiqim`).toBe(exp);
    expect(
      st.moves.reduce((s, m) => s + cents(m.amount), 0n),
      `${name}: harakatlar = tushum − chiqim`,
    ).toBe(inc - exp);
    expect(cents(st.closing), `${name}: yakuniy = tushum − chiqim`).toBe(inc - exp);
    expect(await balance(c, acc), `${name}: qoldiq = koʻchirma`).toBe(inc - exp);
  }
  expect(INCOME_K1 - EXPENSE_K1).toBe(BAL_D0);
  // Kun yopishlar: tasdiqlangan farqlar = tuzatuvchi KO
  const k1c = await closesOf(c, k1);
  expect(
    k1c
      .filter((x) => x.status === "CLOSED")
      .map((x) => cents(x.diff))
      .sort(),
  ).toEqual([-SHORT_D2, SURPLUS_D1].sort());
  expect(k1c.filter((x) => x.status === "PENDING")).toHaveLength(1);
  // Kutilayotgan kunni tozalash (keyingi spec’lar uchun) va kalitni qaytarish
  const pend = k1c.find((x) => x.status === "PENDING")!;
  await c.post(`/api/cash-close/${pend.id}/reject`, { reason: "Ssenariy-9: tozalash" });
  expect(await balance(c, k1), "rad etilgan yopish qoldiqqa taʼsir qilmaydi").toBe(BAL_D0);
  await setFlag(c, FLAG0);
  await c.dispose();
});
