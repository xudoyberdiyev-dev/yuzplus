import { expect, test, type Page } from "@playwright/test";
import { as, CEO_LOGIN, CEO_PASSWORD, cents, ceo, ean13, flag, plain, problem, shift, today, type Api, type Raw } from "./kochirish";
import { loginAs } from "./login";

/**
 * Sinovchi xodim — 14-ssenariy: xodimlar dasturga maʼlumot kiritishni boshlaydi (3.01.2027) — mijoz va taʼminotchilarning
 * BOSHLANGʻICH QARZI va AVANSI qoʻlda («Boshlangʻich qoldiq» → «Mijozlar qarzi» drawer, UI), YB qarzi va kassa/bank (API) →
 * shu mijozga savdo → qisman toʻlov (ikki marta bosish) → YB ga qisman toʻlov → akt sverka va qarzlar hisoboti → SOLISHTIRISH
 * tiyinigacha: mijoz qarzi = boshlangʻich qarz + sotuv − toʻlov; YB qarzi = boshlangʻich − toʻlov; kassa/bank = BQ ± toʻlovlar.
 *
 * Kesish sanasi — joriy yildan oldingi 31.12 (yil chegarasi: 31.12 → 01.01). CI soati haqiqiy sana boʻlgani uchun «31.12.2026»
 * hali kelajak boʻlishi mumkin — shuning uchun «oxirgi oʻtgan 31.12» olinadi (3.01.2027 da aynan 31.12.2026).
 *
 * Ataylab xatolar: summa nuqta/vergul/boʻsh joy bilan («1 250 000,50», «99.999,99», «1.234.567,89», «-300 000,25»), notoʻgʻri
 * («12,34,56»), 0, manfiy kassa, juda katta son (bir mijozga ikki qator — yigʻindi NUMERIC(18,2) dan oshadi), bir mijoz bir hujjatda
 * ikki marta (qatorlar yigʻiladi), shu filialga ikkinchi qarz BQ (rad), boshqa filialda shu mijoz (alohida), ikki qoralamani parallel
 * oʻtkazish (bittasi), «Oʻtkazish» ni ikki marta bosish (qarz bir marta), toʻlovni ikki parallel oʻtkazish (bir marta).
 *
 * Nomlar «Zz-14 …», filiallar alohida — boshqa ssenariylarga taʼsir qilmaydi.
 */
// «serial» emas: bitta test yiqilsa ham keyingilari ishlaydi (holat har testda API dan olinadi — `posted()`), tartib — fayldagidek (workers: 1)

const PASSWORD = "Rol-parol-2026";
const TEMP_PASSWORD = "Vaqtincha-parol-2026";
const BRANCH = { code: "ZZN", name: "Zz-14 Qarz filiali", tin: "310149990" };
const BRANCH2 = { code: "ZZM", name: "Zz-14 Ikkinchi filial", tin: "310149980" };
const WH = "Zz-14 ombor";
const WH2 = "Zz-14 ombor 2";
const KASSA = "Zz-14 kassa";
const BANK = "Zz-14 bank";
const KASSA2 = "Zz-14 kassa 2";
const KEEPER = { login: "keeper.s14", first: "Bobur", last: "Oʻntoʻrtov", roleCode: "WAREHOUSE_MANAGER", phone: "918770141" };
const PICKER = { login: "picker.s14", first: "Sanjar", last: "Oʻntoʻrtov", roleCode: "PICKER", phone: "918770142" };
const MARKER = { login: "marker.s14", first: "Zarina", last: "Oʻntoʻrtova", roleCode: "MARKER", phone: "918770143" };

/** Kesish sanasi — joriy yildan oldingi 31.12; NEXT — 01.01. */
const DATE = `${Number(today().slice(0, 4)) - 1}-12-31`;
const NEXT = shift(DATE, 1);
const uz = (iso: string) => iso.split("-").reverse().join(".");
const DUE1 = shift(today(), 30); // muddat — kelajakda (buyurtma «muddati oʻtgan qarz» bilan toʻxtamasin)
const DUE2 = shift(today(), 60);

const PRODUCT = { name: "Zz-14 Sirop 001", barcode: ean13("478014000001") };
const customers = [
  { tin: "310140001", name: "Zz-14 Dorixona 1" },
  { tin: "310140002", name: "Zz-14 Dorixona 2" },
  { tin: "310140003", name: "Zz-14 Dorixona 3" },
];
const suppliers = [
  { tin: "310140011", name: "Zz-14 Taʼminotchi 1" },
  { tin: "310140012", name: "Zz-14 Taʼminotchi 2" },
];

/** Mijozlar qarzi (UI da qoʻlda): 1-mijoz ikki qator (bir mijoz ikki marta — yigʻiladi), 2-mijoz avans, yozuvlar har xil. */
const DEBT_LINES: { c: number; amount: bigint; typed: string; due: string | null; ref: string }[] = [
  { c: 0, amount: 125_000_050n, typed: "1 250 000,50", due: DUE1, ref: "SU-1401" },
  { c: 1, amount: -30_000_025n, typed: "-300 000,25", due: null, ref: "" },
  { c: 0, amount: 9_999_999n, typed: "99.999,99", due: DUE2, ref: "SU-1402" },
  { c: 2, amount: 123_456_789n, typed: "1.234.567,89", due: null, ref: "SU-1403" },
];
const DEBT_OF = (c: number) => DEBT_LINES.filter((d) => d.c === c).reduce((s, d) => s + d.amount, 0n);
const DEBT_TOTAL = DEBT_LINES.reduce((s, d) => s + d.amount, 0n);

/** YB qarzi (API): 1-YB — bizning qarzimiz, 2-YB — biz bergan avans (manfiy). */
const SUP_LINES = [
  { s: 0, amount: 4_500_000_000n },
  { s: 1, amount: -150_000_050n },
];
const SUP_OF = (s: number) => SUP_LINES.filter((d) => d.s === s).reduce((t, d) => t + d.amount, 0n);
const CASH0 = 250_000_000n; // kassa BQ: 2 500 000,00
const BANK0 = 8_000_000_000n; // bank BQ: 80 000 000,00

const QTY0 = 50; // tovar BQ (savdo uchun)
const SOLD = 7;
const PRICE = 345_678n; // 3 456,78
const SALE = PRICE * BigInt(SOLD);
const PAY = 50_000_025n; // mijoz qisman toʻlovi «500 000,25»
const SUP_PAY = 1_000_000_000n; // YB ga qisman toʻlov 10 000 000,00 (bankdan)
const B2_A = 77_777n; // 2-filial: 1-mijozga «777,77» va «888,88» — parallel oʻtkazishda bittasi
const B2_B = 88_888n;
const HUGE = "9999999999999999.99";

// ===== API yordamchilari =====
type Ids = {
  branch: number;
  branch2: number;
  wh: number;
  zone: number;
  kassa: number;
  bank: number;
  kassa2: number;
  product: number;
  customers: number[];
  suppliers: number[];
};
type Warehouse = { id: number; name: string; zones: { id: number; type: string }[] };
async function ids(a: Api): Promise<Ids> {
  const bs = await a.get<{ id: number; name: string }[]>("/api/branches");
  const branch = bs.find((b) => b.name === BRANCH.name)?.id;
  const branch2 = bs.find((b) => b.name === BRANCH2.name)?.id;
  expect(branch && branch2, "ssenariy-14 filiallari").toBeTruthy();
  const wh = (await a.get<Warehouse[]>(`/api/warehouses?branchId=${branch}`)).find((w) => w.name === WH)!;
  const acc = await a.get<{ id: number; name: string }[]>(`/api/money-accounts?branchId=${branch}`);
  const acc2 = await a.get<{ id: number; name: string }[]>(`/api/money-accounts?branchId=${branch2}`);
  const cps = (role: string) => a.get<{ items: { id: number; tin: string }[] }>(`/api/counterparties?role=${role}&q=Zz-14&size=50`);
  const cs = (await cps("CUSTOMER")).items;
  const ss = (await cps("SUPPLIER")).items;
  const p = (await a.get<{ items: { id: number; name: string }[] }>(`/api/products?q=${encodeURIComponent(PRODUCT.name)}`)).items;
  return {
    branch: branch!,
    branch2: branch2!,
    wh: wh.id,
    zone: wh.zones.find((z) => z.type === "MAIN")!.id,
    kassa: acc.find((x) => x.name === KASSA)!.id,
    bank: acc.find((x) => x.name === BANK)!.id,
    kassa2: acc2.find((x) => x.name === KASSA2)!.id,
    product: p.find((x) => x.name === PRODUCT.name)!.id,
    customers: customers.map((c) => cs.find((x) => x.tin === c.tin)!.id),
    suppliers: suppliers.map((c) => ss.find((x) => x.tin === c.tin)!.id),
  };
}

type DebtReport = { rows: { counterpartyId: number; tin: string; buckets: { debt: string; advance: string } }[] };
const debts = (a: Api, side: "customers" | "suppliers", branch?: number) =>
  a.get<DebtReport>(`/api/debts/${side}${branch ? `?branchId=${branch}` : ""}`);
const net = (r: DebtReport["rows"][number]) => cents(r.buckets.debt) - cents(r.buckets.advance);
/** Hisobotdagi qarz (shu kontragentlar boʻyicha, «STIR summa»; qatori yoʻq — 0). */
async function debtMap(a: Api, side: "customers" | "suppliers", list: { tin: string }[], branch?: number) {
  const rows = (await debts(a, side, branch)).rows;
  return list.map((p) => {
    const r = rows.filter((x) => x.tin === p.tin);
    return `${p.tin} ${plain(r.reduce((s, x) => s + net(x), 0n))}`;
  });
}
const want = (list: { tin: string }[], f: (k: number) => bigint) => list.map((p, k) => `${p.tin} ${plain(f(k))}`);

type Fin = { id: number; number: string; kind: string; status: string; total: string; lines: number };
const finDocs = async (a: Api, branch: number, kind: string) =>
  (await a.get<Fin[]>(`/api/opening-finance?branchId=${branch}`)).filter((d) => d.kind === kind);
type FinLine = {
  counterpartyId?: number | null;
  accountId?: number | null;
  amount: string;
  dueDate?: string | null;
  docRef?: string | null;
};
const finBody = (kind: string, branch: number, lines: FinLine[], note = "Ssenariy-14") => ({
  kind,
  branchId: branch,
  cutoffDate: DATE,
  note,
  lines,
});

type Act = {
  opening: string;
  closing: string;
  debitTotal: string;
  creditTotal: string;
  lines: { docNumber: string; debit: string; credit: string }[];
};
const act = (a: Api, side: "customers" | "suppliers", id: number, branch: number, from: string, to: string) =>
  a.get<Act>(`/api/debts/${side}/${id}/act?branchId=${branch}&from=${from}&to=${to}`);
type Statement = { opening: string; income: string; expense: string; closing: string };
const statement = async (a: Api, account: number, from: string, to: string) => {
  const s = await a.get<Statement>(`/api/money-accounts/${account}/statement?from=${from}&to=${to}`);
  return [cents(s.opening), cents(s.income), cents(s.expense), cents(s.closing)];
};
const balance = async (a: Api, branch: number, account: number) =>
  cents((await a.get<{ id: number; balance: string }[]>(`/api/money-accounts?branchId=${branch}`)).find((x) => x.id === account)?.balance);

const statuses = (x: Raw, y: Raw) => [x.status, y.status].sort();

// ===== UI yordamchilari =====
async function openCustomerDebt(page: Page) {
  await page.goto("/opening");
  // Matritsa filial nomini «filiali» soʻzisiz koʻrsatadi: «Zz-14 Qarz 1/1 ombor»
  const short = BRANCH.name.replace(/ filiali$/, "");
  const row = page.getByRole("row").filter({ has: page.getByRole("rowheader", { name: new RegExp(`^${short} \\d`) }) });
  await expect(row).toHaveCount(1, { timeout: 20_000 });
  await row.getByRole("cell").nth(1).getByRole("button").first().click(); // BQ_TYPES: GOODS, CUSTOMER_DEBT, …
  const dialog = page.getByRole("dialog");
  await expect(dialog).toContainText("Mijozlar qarzi");
  return dialog;
}

/** Filialdagi oʻtkazilgan mijozlar qarzi BQ (bitta boʻlishi shart). */
async function posted(a: Api, branch: number): Promise<Fin> {
  const p = (await finDocs(a, branch, "CUSTOMER_DEBT")).filter((d) => d.status === "POSTED");
  expect(p, "oʻtkazilgan mijozlar qarzi BQ — bitta").toHaveLength(1);
  return p[0];
}

// =====================================================================================================================

test("Tayyorlov (CEO, API): 2 filial, ombor, kassa, bank, mahsulot (tovar BQ), 3 mijoz, 2 YB, ombor xodimlari", async () => {
  test.setTimeout(180_000);
  const c = await ceo();
  const branchIds: number[] = [];
  for (const b of [BRANCH, BRANCH2]) {
    const r = await c.post<{ id: number }>("/api/branches", {
      code: b.code,
      name: b.name,
      legalName: `${b.name} MChJ`,
      tin: b.tin,
      address: "Sinov koʻchasi 14",
    });
    branchIds.push(r.id);
  }
  await c.post("/api/warehouses", { branchId: branchIds[0], name: WH, address: "Sinov koʻchasi 14" });
  await c.post("/api/warehouses", { branchId: branchIds[1], name: WH2, address: "Sinov koʻchasi 14" });
  await c.post("/api/money-accounts", { branchId: branchIds[0], kind: "CASH", name: KASSA });
  await c.post("/api/money-accounts", {
    branchId: branchIds[0],
    kind: "BANK",
    name: BANK,
    bankName: "E2E bank",
    accountNo: "20208000900000000014",
  });
  await c.post("/api/money-accounts", { branchId: branchIds[1], kind: "CASH", name: KASSA2 });
  for (const { first, last, ...e } of [KEEPER, PICKER, MARKER]) {
    await c.post("/api/employees", {
      ...e,
      branchId: branchIds[0],
      firstName: first,
      lastName: last,
      fullName: `${first} ${last}`,
      temporaryPassword: TEMP_PASSWORD,
    });
    const u = await as(e.login, TEMP_PASSWORD);
    await u.post("/api/auth/password", { currentPassword: TEMP_PASSWORD, newPassword: PASSWORD });
    await u.dispose();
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
  for (const s of suppliers) await c.post("/api/counterparties", { ...s, customer: false, supplier: true });
  const i = await ids(c);

  // Tovar BQ (savdo uchun) — shu kesish sanasi bilan
  const g = await c.post<{ id: number }>("/api/opening-balances", {
    branchId: i.branch,
    warehouseId: i.wh,
    cutoffDate: DATE,
    note: "Ssenariy-14: tovar",
    lines: [
      {
        productId: i.product,
        zoneId: i.zone,
        batchNumber: "Z14-001",
        producedOn: null,
        expiryDate: "2029-09-30",
        cost: "1000.00",
        bonus: false,
        qty: QTY0,
      },
    ],
  });
  await c.post(`/api/opening-balances/${g.id}/post`, {});

  expect((await debts(c, "customers", i.branch)).rows, "yangi filial — mijoz qarzi yoʻq").toHaveLength(0);
  expect((await debts(c, "suppliers", i.branch)).rows, "yangi filial — YB qarzi yoʻq").toHaveLength(0);
  expect(await finDocs(c, i.branch, "CUSTOMER_DEBT")).toHaveLength(0);
  await c.dispose();
});

test("Mijozlar qarzi qoʻlda (UI): notoʻgʻri summa, 0 — rad; nuqta/vergul/boʻsh joy, avans, bir mijoz ikki qator → «Saqlash» (qoralama)", async ({
  page,
}) => {
  test.setTimeout(180_000);
  const c = await ceo();
  const i = await ids(c);
  await loginAs(page, CEO_LOGIN, CEO_PASSWORD);
  const dialog = await openCustomerDebt(page);
  await dialog.getByLabel(/^Kesish sanasi/).fill(uz(DATE));
  await dialog.getByLabel(/^Izoh/).fill("Ssenariy-14: 3.01 dan kiritish");
  await dialog.getByRole("button", { name: "Qator qoʻshish" }).click(); // 3 ta boʻsh qator + 1
  for (const [n, l] of DEBT_LINES.entries()) {
    await dialog.getByRole("combobox", { name: `${n + 1}. Kontragent`, exact: true }).click();
    await page.getByPlaceholder("Qidirish").fill(customers[l.c].name);
    await page
      .getByRole("option", { name: new RegExp(customers[l.c].name) })
      .first()
      .click();
    await expect(dialog.getByRole("combobox", { name: `${n + 1}. Kontragent`, exact: true })).toContainText(customers[l.c].name);
    await dialog
      .getByLabel(/^Summa/)
      .nth(n)
      .fill(n === 3 ? "12,34,56" : l.typed);
    if (l.due)
      await dialog
        .getByLabel(/^Toʻlov muddati/)
        .nth(n)
        .fill(uz(l.due));
    if (l.ref)
      await dialog
        .getByLabel(/^Asos hujjat №/)
        .nth(n)
        .fill(l.ref);
  }
  // Notoʻgʻri yozuv — mijozda toʻxtaydi, serverga hech narsa ketmaydi
  await dialog.getByRole("button", { name: "Saqlash", exact: true }).click();
  await expect(dialog.getByText("4-qatorda summa notoʻgʻri. Masalan: 1250000,50")).toBeVisible();
  expect(await finDocs(c, i.branch, "CUSTOMER_DEBT"), "notoʻgʻri summa — hujjat yaratilmadi").toHaveLength(0);
  // 0 — server rad etadi (qaysi qatorda ekani bilan)
  await dialog
    .getByLabel(/^Summa/)
    .nth(3)
    .fill("0");
  await dialog.getByRole("button", { name: "Saqlash", exact: true }).click();
  await expect(dialog.getByText("4-qatorda summa nol. Summani kiriting yoki qatorni olib tashlang.")).toBeVisible({ timeout: 15_000 });
  expect(await finDocs(c, i.branch, "CUSTOMER_DEBT"), "0 — hujjat yaratilmadi").toHaveLength(0);
  // Toʻgʻri: «1.234.567,89»
  await dialog
    .getByLabel(/^Summa/)
    .nth(3)
    .fill(DEBT_LINES[3].typed);
  await dialog.getByRole("button", { name: "Saqlash", exact: true }).click();
  await expect(page.getByRole("status").getByText("Saqlandi").first()).toBeVisible({ timeout: 20_000 });
  const drafts = await finDocs(c, i.branch, "CUSTOMER_DEBT");
  expect(
    drafts.map((d) => [d.status, d.lines, cents(d.total)]),
    "bitta qoralama, 4 qator",
  ).toEqual([["DRAFT", DEBT_LINES.length, DEBT_TOTAL]]);
  expect((await debts(c, "customers", i.branch)).rows, "qoralama qarzga taʼsir qilmaydi").toHaveLength(0);

  type Detail = { cutoffDate: string; lines: { counterpartyId: number; amount: string; dueDate: string | null; docRef: string | null }[] };
  const d = await c.get<Detail>(`/api/opening-finance/${drafts[0].id}`);
  expect(d.cutoffDate, "kesish sanasi — 31.12").toBe(DATE);
  expect(
    d.lines.map((l) => `${l.counterpartyId} ${l.amount} ${l.dueDate ?? "-"} ${l.docRef ?? "-"}`),
    "qatorlar = kiritilgan (tiyinigacha)",
  ).toEqual(DEBT_LINES.map((l) => `${i.customers[l.c]} ${plain(l.amount)} ${l.due ?? "-"} ${l.ref || "-"}`));
  await c.dispose();
});

/**
 * MAHSULOT XATOSI (UI, qarz BQ): «Boshlangʻich qoldiq» → saqlangan «Mijozlar qarzi» qoralamasida «Oʻtkazish» bosilganda hujjat
 * OʻTKAZILMAYDI — xato ham, xabar ham chiqmaydi, hujjat «Qoralama» boʻlib qoladi (CI 52204389070: 30 s dan keyin ham DRAFT).
 * Taxminiy sabab: `finance-drawer.tsx` — «Oʻtkazish» avval saqlaydi (PUT → version+1), `Editor` kaliti `doc.version` boʻlgani uchun
 * muharrir qayta yaratiladi va `save.mutate(…, { onSuccess })` ichidagi `post.mutate` chaqirilmay qoladi.
 * Takrorlash: /opening → filial qatori → «Mijozlar qarzi» → qatorlar → «Saqlash» → «Oʻtkazish» (ikki marta bosildi; bir marta — tekshirilmagan).
 * Qarz ikki marta yozilmasligi API da tekshiriladi (keyingi testlar; qoralama API orqali oʻtkaziladi).
 */
test.fail(
  "Tekshiruv (UI): saqlangan qarz qoralamasida «Oʻtkazish» (ikki marta bosish) — hujjat bir marta oʻtkazilishi kerak",
  async ({ page }) => {
    test.setTimeout(90_000);
    const c = await ceo();
    const i = await ids(c);
    expect(
      (await finDocs(c, i.branch, "CUSTOMER_DEBT")).map((x) => x.status),
      "oldingi testdagi qoralama",
    ).toEqual(["DRAFT"]);
    await loginAs(page, CEO_LOGIN, CEO_PASSWORD);
    const dialog = await openCustomerDebt(page);
    await expect(dialog.getByLabel(/^Summa/)).toHaveCount(DEBT_LINES.length);
    await dialog.getByRole("button", { name: "Oʻtkazish", exact: true }).dblclick();
    await expect
      .poll(async () => (await finDocs(c, i.branch, "CUSTOMER_DEBT")).map((x) => x.status), { timeout: 20_000 })
      .toEqual(["POSTED"]);
    await expect(
      page
        .getByRole("status")
        .getByText(/Oʻtkazildi — Mijozlar qarzi jurnalga yozildi/)
        .first(),
    ).toBeVisible({ timeout: 10_000 });
    await c.dispose();
  },
);

test("Ikki marta boshlangʻich qarz: shu filialga ikkinchi BQ rad; 2-filialda shu mijoz — alohida; ikki qoralama parallel — bittasi", async () => {
  const c = await ceo();
  const i = await ids(c);
  // UI testi yiqilib qoralama qolgan boʻlsa — zanjir davom etsin (UI xatosi oʻsha testda koʻrinadi)
  const left = (await finDocs(c, i.branch, "CUSTOMER_DEBT")).filter((d) => d.status === "DRAFT");
  if (left.length === 1 && (await finDocs(c, i.branch, "CUSTOMER_DEBT")).every((d) => d.status !== "POSTED")) {
    // ikki marta bosish (API, parallel) — bittasi oʻtadi, qarz bir marta
    const u = `/api/opening-finance/${left[0].id}/post`;
    const [p1, p2] = await Promise.all([c.raw(u), c.raw(u)]);
    expect(statuses(p1, p2), `${p1.body.slice(0, 200)} | ${p2.body.slice(0, 200)}`).toEqual([200, 409]);
  }
  await posted(c, i.branch);
  expect(await debtMap(c, "customers", customers, i.branch), "qarzlar hisoboti = BQ (bir mijoz — ikki qator yigʻindisi)").toEqual(
    want(customers, DEBT_OF),
  );
  // Shu filial, shu mijoz — ikkinchi BQ: qoralama boʻladi, oʻtkazish rad
  const again = await c.post<Fin>(
    "/api/opening-finance",
    finBody("CUSTOMER_DEBT", i.branch, [{ counterpartyId: i.customers[0], amount: "1250000.50", dueDate: null, docRef: "SU-1401" }]),
  );
  const r = await c.raw(`/api/opening-finance/${again.id}/post`);
  expect([r.status, problem(r).code], "filial × tur uchun ikkinchi BQ").toEqual([409, "opening.fin.alreadyPosted"]);
  await c.post(`/api/opening-finance/${again.id}/cancel`, { reason: "Ssenariy-14: takror" });
  expect(await debtMap(c, "customers", customers, i.branch), "1-filial qarzi oʻzgarmadi").toEqual(want(customers, DEBT_OF));

  // 2-filial: ikki qoralama (shu mijoz) — parallel oʻtkazish, faqat bittasi
  const x = await c.post<Fin>(
    "/api/opening-finance",
    finBody("CUSTOMER_DEBT", i.branch2, [{ counterpartyId: i.customers[0], amount: plain(B2_A) }]),
  );
  const y = await c.post<Fin>(
    "/api/opening-finance",
    finBody("CUSTOMER_DEBT", i.branch2, [{ counterpartyId: i.customers[0], amount: plain(B2_B) }]),
  );
  const [px, py] = await Promise.all([c.raw(`/api/opening-finance/${x.id}/post`), c.raw(`/api/opening-finance/${y.id}/post`)]);
  expect(statuses(px, py), `parallel: ${px.body.slice(0, 200)} | ${py.body.slice(0, 200)}`).toEqual([200, 409]);
  const won = px.status === 200 ? B2_A : B2_B;
  const loser = px.status === 200 ? y : x;
  expect(problem(px.status === 200 ? py : px).code).toBe("opening.fin.alreadyPosted");
  await c.post(`/api/opening-finance/${loser.id}/cancel`, { reason: "Ssenariy-14: parallel" });
  expect(
    (await finDocs(c, i.branch2, "CUSTOMER_DEBT")).filter((d) => d.status === "POSTED").map((d) => cents(d.total)),
    "2-filialda bitta oʻtkazilgan",
  ).toEqual([won]);
  expect(await debtMap(c, "customers", customers.slice(0, 1), i.branch2), "2-filial: faqat oʻz BQ si").toEqual([
    `${customers[0].tin} ${plain(won)}`,
  ]);
  expect(await debtMap(c, "customers", customers, i.branch), "1-filial: 2-filial qoʻshilmadi").toEqual(want(customers, DEBT_OF));
  // Barcha filiallar — yigʻindi
  expect(await debtMap(c, "customers", customers), "barcha filiallar = 1-filial + 2-filial").toEqual(
    want(customers, (k) => DEBT_OF(k) + (k === 0 ? won : 0n)),
  );
  await c.dispose();
});

test("YB qarzi va kassa/bank BQ (API): manfiy kassa, takror hisob, 0, «1 250 000,50» — rad; toʻgʻrisi → oʻtkazish", async () => {
  const c = await ceo();
  const i = await ids(c);
  // Pul: manfiy, bitta hisob ikki marta, 0, boʻsh joyli summa — rad
  for (const [lines, status, code] of [
    [[{ accountId: i.kassa, amount: "-100.00" }], 400, "opening.fin.moneyNegative"],
    [
      [
        { accountId: i.kassa, amount: "100.00" },
        { accountId: i.kassa, amount: "200.00" },
      ],
      400,
      "opening.fin.accountDuplicate",
    ],
    [[{ accountId: i.kassa, amount: "0.00" }], 400, "opening.fin.zero"],
    [[{ accountId: i.kassa2, amount: "100.00" }], 400, "opening.fin.accountUnknown"], // boshqa filial hisobi
    [[{ accountId: i.kassa, amount: "2 500 000,00" }], 400, undefined],
  ] as const) {
    const r = await c.raw("/api/opening-finance", finBody("MONEY", i.branch, lines as unknown as FinLine[]));
    expect(r.status, `${JSON.stringify(lines)}: ${r.body.slice(0, 300)}`).toBe(status);
    if (code) expect(problem(r).code).toBe(code);
  }
  expect(await finDocs(c, i.branch, "MONEY"), "rad etilganlar — hujjat yoʻq").toHaveLength(0);
  const m = await c.post<Fin>(
    "/api/opening-finance",
    finBody("MONEY", i.branch, [
      { accountId: i.kassa, amount: plain(CASH0) },
      { accountId: i.bank, amount: plain(BANK0) },
    ]),
  );
  const [a, b] = await Promise.all([c.raw(`/api/opening-finance/${m.id}/post`), c.raw(`/api/opening-finance/${m.id}/post`)]);
  expect(statuses(a, b), "ikki marta bosish — bir marta").toEqual([200, 409]);
  expect(await balance(c, i.branch, i.kassa), "kassa = BQ").toBe(CASH0);
  expect(await balance(c, i.branch, i.bank), "bank = BQ").toBe(BANK0);

  // YB qarzi: mijoz belgisi yoʻq kontragent — rad; toʻgʻrisi (qarz + avans)
  const wrong = await c.raw(
    "/api/opening-finance",
    finBody("SUPPLIER_DEBT", i.branch, [{ counterpartyId: i.customers[0], amount: "100.00" }]),
  );
  expect([wrong.status, problem(wrong).code], "mijoz YB emas").toEqual([400, "opening.fin.partyUnknown"]);
  const s = await c.post<Fin>(
    "/api/opening-finance",
    finBody(
      "SUPPLIER_DEBT",
      i.branch,
      SUP_LINES.map((l) => ({ counterpartyId: i.suppliers[l.s], amount: plain(l.amount), dueDate: l.amount > 0n ? DUE1 : null })),
    ),
  );
  await c.post(`/api/opening-finance/${s.id}/post`);
  expect(await debtMap(c, "suppliers", suppliers, i.branch), "YB qarzi = BQ").toEqual(want(suppliers, SUP_OF));
  await c.dispose();
});

test("Juda katta son: bir mijozga ikki qator «9 999 999 999 999 999,99» — oʻtkazish tushunarli rad (500 emas), qarz oʻzgarmaydi", async () => {
  const c = await ceo();
  const i = await ids(c);
  // 2-filial YB qarzi (boʻsh) — yigʻindi NUMERIC(18,2) dan oshadi
  const big = await c.raw(
    "/api/opening-finance",
    finBody("SUPPLIER_DEBT", i.branch2, [
      { counterpartyId: i.suppliers[0], amount: HUGE },
      { counterpartyId: i.suppliers[0], amount: HUGE },
    ]),
  );
  const tooBig = await c.raw(
    "/api/opening-finance",
    finBody("SUPPLIER_DEBT", i.branch2, [{ counterpartyId: i.suppliers[0], amount: "99999999999999999" }]),
  );
  expect(tooBig.status, "17 xonali son — 400").toBe(400);
  if (big.status === 201 || big.status === 200) {
    const id = (JSON.parse(big.body) as Fin).id;
    const r = await c.raw(`/api/opening-finance/${id}/post`);
    expect(r.status, `ikki katta qator: ${r.body.slice(0, 300)}`).not.toBe(500);
    if (r.status !== 200) {
      expect(r.status, "rad — 4xx").toBeLessThan(500);
      expect(problem(r).code ?? "", "xato kaliti bor").not.toBe("");
      await c.post(`/api/opening-finance/${id}/cancel`, { reason: "Ssenariy-14: katta son" });
    }
  } else {
    expect(big.status, `yaratish rad: ${big.body.slice(0, 300)}`).toBe(400);
  }
  expect(await debtMap(c, "customers", customers, i.branch), "1-filial qarzi oʻzgarmadi").toEqual(want(customers, DEBT_OF));
  await c.dispose();
});

test("Savdo (1-mijoz, 7 dona, olib ketish) → qisman toʻlov «500 000,25» (rad: 0, manfiy, «abc»; ikki parallel oʻtkazish) → YB ga qisman toʻlov", async () => {
  test.setTimeout(180_000);
  const c = await ceo();
  const i = await ids(c);
  const customer = i.customers[0];
  const base = (await c.get<{ id: number; base: boolean }[]>("/api/price-types")).find((t) => t.base)!.id;
  const no = await c.post<{ id: number }>("/api/price-changes", {
    branchId: i.branch,
    effectiveFrom: today(),
    note: "Ssenariy-14",
    lines: [{ productId: i.product, priceTypeId: base, newPrice: plain(PRICE) }],
  });
  await c.post(`/api/price-changes/${no.id}/submit`, {});

  type Order = { id: number; status: string; total: string; lines: { id: number }[] };
  const draft = await c.post<Order>("/api/orders", {
    warehouseId: i.wh,
    customerId: customer,
    deliveryType: "PICKUP",
    paymentType: "TRANSFER",
    lines: [{ productId: i.product, qty: SOLD }],
  });
  expect(cents(draft.total)).toBe(SALE);
  const sent = await c.post<Order>(`/api/orders/${draft.id}/submit`, {});
  const queued = sent.status === "PENDING_APPROVAL" ? await c.post<Order>(`/api/orders/${draft.id}/approve`, {}) : sent;
  expect(queued.status).toBe("QUEUED");
  const url = `/api/orders/${draft.id}`;
  const k = await as(KEEPER.login, PASSWORD);
  await k.post(`${url}/time`, { pickMinutes: 15, markMinutes: 10 });
  const picker = (await k.get<{ id: number; name: string }[]>(`/api/orders/pickers?branchId=${i.branch}`)).find((p) =>
    p.name.includes(PICKER.first),
  );
  expect(picker, "yigʻuvchi roʻyxatda").toBeTruthy();
  await k.post(`${url}/assign-picker`, { pickerId: picker!.id, reason: "Ssenariy-14" });
  const pk = await as(PICKER.login, PASSWORD);
  const picking = await pk.post<Order>(`${url}/pick/start`);
  await pk.post(`${url}/pick/finish`, { lines: picking.lines.map((l) => ({ lineId: l.id })) });
  await pk.dispose();
  const after = await k.get<Order>(url);
  if (after.status === "MARKING") {
    const mk = await as(MARKER.login, PASSWORD);
    const work = await mk.post<{ unmarkedLines: { lineId: number }[] }>(`/api/marking/orders/${draft.id}/start`);
    await mk.post(`/api/marking/orders/${draft.id}/confirm`, { lineIds: work.unmarkedLines.map((l) => l.lineId) });
    await mk.post(`/api/marking/orders/${draft.id}/finish`, { verified: false });
    await mk.dispose();
  }
  await k.post(`${url}/check`, { checkedLines: after.lines.map((l) => l.id), places: 1 });
  await k.dispose();
  await c.post("/api/trips/pickup", { orderId: draft.id });
  if (await flag(c)) {
    const proof = new FormData();
    const png = Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==", "base64");
    proof.append("photos", new File([new Uint8Array(png)], "topshirish.png", { type: "image/png" }));
    proof.append("receiverName", "Zz-14 Xaridor");
    const handed = await c.multipart(`/api/trips/pickup/${draft.id}/handover-proof`, proof);
    expect(handed.status, handed.body.slice(0, 500)).toBe(200);
  } else {
    await c.post(`/api/trips/pickup/${draft.id}/handover`);
  }
  expect((await c.get<Order>(url)).status).toBe("DELIVERED");
  expect(await debtMap(c, "customers", customers.slice(0, 1), i.branch), "sotuvdan keyin: BQ + sotuv").toEqual([
    `${customers[0].tin} ${plain(DEBT_OF(0) + SALE)}`,
  ]);

  // Toʻlov: notoʻgʻri summalar — rad, hech narsa yozilmaydi
  const pay = (amount: string) => ({ branchId: i.branch, customerId: customer, accountId: i.kassa, amount });
  for (const bad of ["0", "0,00", "-500 000,25", "abc", "99999999999999999999"]) {
    const r = await c.raw("/api/payments/customer", pay(bad));
    expect(r.status, `toʻlov «${bad}»: ${r.body.slice(0, 200)}`).toBe(400);
  }
  const p = await c.post<{ id: number; amount: string }>("/api/payments/customer", pay("500 000,25"));
  expect(cents(p.amount), "«500 000,25» = 500000.25").toBe(PAY);
  const [x, y] = await Promise.all([c.raw(`/api/payments/customer/${p.id}/post`, {}), c.raw(`/api/payments/customer/${p.id}/post`, {})]);
  expect([x.status, y.status], "kamida bittasi oʻtdi").toContain(200);
  expect(await balance(c, i.branch, i.kassa), "kassa = BQ + toʻlov (bir marta)").toBe(CASH0 + PAY);

  // YB ga qisman toʻlov (bankdan)
  const out = await c.post<{ id: number }>("/api/payments/supplier", {
    branchId: i.branch,
    supplierId: i.suppliers[0],
    accountId: i.bank,
    amount: plain(SUP_PAY),
  });
  await c.post(`/api/payments/supplier/${out.id}/send`);
  await c.post(`/api/payments/supplier/${out.id}/approve`, {});
  await c.dispose();
});

test("SOLISHTIRISH (API, tiyinigacha): mijoz qarzi = BQ + sotuv − toʻlov = akt sverka = hisobot; YB = BQ − toʻlov; kassa va bank", async () => {
  test.setTimeout(120_000);
  const c = await ceo();
  const i = await ids(c);
  const debt = await posted(c, i.branch);
  const custWant = (k: number) => DEBT_OF(k) + (k === 0 ? SALE - PAY : 0n);
  const supWant = (k: number) => SUP_OF(k) - (k === 0 ? SUP_PAY : 0n);

  // 1) Qarzlar hisoboti
  expect(await debtMap(c, "customers", customers, i.branch), "mijozlar qarzi hisoboti").toEqual(want(customers, custWant));
  expect(await debtMap(c, "suppliers", suppliers, i.branch), "YB qarzi hisoboti").toEqual(want(suppliers, supWant));
  const report = await debts(c, "customers", i.branch);
  expect(
    report.rows.reduce((s, r) => s + net(r), 0n),
    "filial jami = BQ jami + sotuv − toʻlov",
  ).toBe(DEBT_TOTAL + SALE - PAY);
  expect(report.rows.find((r) => r.tin === customers[1].tin)!.buckets.advance, "2-mijoz — avans (qarz emas)").toBe(plain(-DEBT_OF(1)));

  // 2) Akt sverka (kesishdan oldingi oydan bugungacha): ochilish 0, yakun = hisobot, arifmetika, BQ qatorlari = kiritilgan
  for (const [side, list, idsOf, f, bq] of [
    ["customers", customers, i.customers, custWant, DEBT_OF],
    ["suppliers", suppliers, i.suppliers, supWant, SUP_OF],
  ] as const) {
    for (const [k, id] of idsOf.entries()) {
      const a = await act(c, side, id, i.branch, shift(DATE, -30), today());
      expect(cents(a.opening), `${list[k].name}: akt boshi`).toBe(0n);
      expect(cents(a.closing), `${list[k].name}: akt yakuni = hisobot`).toBe(f(k));
      expect(cents(a.opening) + cents(a.debitTotal) - cents(a.creditTotal), `${list[k].name}: akt arifmetikasi`).toBe(cents(a.closing));
      const bqLines = a.lines.filter((l) => l.docNumber.startsWith("BQ"));
      expect(
        bqLines.reduce((s, l) => s + cents(l.debit) - cents(l.credit), 0n),
        `${list[k].name}: aktda BQ`,
      ).toBe(bq(k));
    }
  }
  const a1 = await act(c, "customers", i.customers[0], i.branch, shift(DATE, -30), today());
  expect(
    a1.lines.filter((l) => l.docNumber === debt.number).reduce((s, l) => s + cents(l.debit) - cents(l.credit), 0n),
    "1-mijoz: ikki qator bitta BQ da",
  ).toBe(DEBT_OF(0));
  // 2-filial akti — faqat oʻz BQ si
  const a2 = await act(c, "customers", i.customers[0], i.branch2, shift(DATE, -30), today());
  expect(cents(a2.closing), "2-filial akti").toBe(cents((await posted(c, i.branch2)).total));

  // 3) Kassa va bank: BQ — kesish sanasida (31.12), keyin toʻlovlar
  expect(await statement(c, i.kassa, shift(DATE, -30), DATE), "kassa: dekabr — BQ kirim").toEqual([0n, CASH0, 0n, CASH0]);
  expect(await statement(c, i.kassa, NEXT, today()), "kassa: 01.01 dan — ochilish BQ, + toʻlov").toEqual([CASH0, PAY, 0n, CASH0 + PAY]);
  expect(await statement(c, i.bank, NEXT, today()), "bank: 01.01 dan — ochilish BQ, − YB toʻlovi").toEqual([
    BANK0,
    0n,
    SUP_PAY,
    BANK0 - SUP_PAY,
  ]);
  expect(await balance(c, i.branch, i.kassa)).toBe(CASH0 + PAY);
  expect(await balance(c, i.branch, i.bank)).toBe(BANK0 - SUP_PAY);

  // 4) Oʻtkazilgan qarz BQ — bekor qilinmaydi (oʻzgarmaydi)
  const cancel = await c.raw(`/api/opening-finance/${debt.id}/cancel`, { reason: "Ssenariy-14: oʻtkazilgandan keyin" });
  expect([cancel.status, problem(cancel).code]).toEqual([409, "opening.notDraft"]);
  await c.dispose();
});

/**
 * MAHSULOT XATOSI (qarz, yil chegarasi): mijoz/YB qarzi BQ jurnalga KESISH SANASI bilan emas, OʻTKAZILGAN kun bilan yoziladi
 * (`OpeningFinances.post` → `PartyLedger.record` sanasiz, `occurred_at = now()`), kassa/bank BQ esa kesish sanasi bilan
 * (`MoneyLedger.post(…, cutoffDate, …)`). Natija: 31.12 holatidagi qarz 3.01 da kiritilsa, dekabr akti yakuni 0, yanvar aktida
 * ochilish saldosi 0 va BQ «yanvar aylanmasi» boʻlib chiqadi (kassa koʻchirmasi esa toʻgʻri — yuqoridagi 3-band).
 * Takrorlash: kesish sanasi 31.12 (oʻtgan) bilan «Mijozlar qarzi» BQ → oʻtkazish → akt sverka 01.12–31.12 va 01.01–bugun.
 */
test.fail("Tekshiruv: qarz BQ akt sverkada kesish sanasida — dekabr yakuni = BQ, 01.01 dan ochilish = BQ", async () => {
  const c = await ceo();
  const i = await ids(c);
  const dec = await act(c, "customers", i.customers[0], i.branch, shift(DATE, -30), DATE);
  expect(cents(dec.closing), "31.12 dagi qarz = BQ").toBe(DEBT_OF(0));
  const jan = await act(c, "customers", i.customers[0], i.branch, NEXT, today());
  expect(cents(jan.opening), "01.01 ochilish saldosi = BQ").toBe(DEBT_OF(0));
  expect(cents(jan.closing), "yakun").toBe(DEBT_OF(0) + SALE - PAY);
  await c.dispose();
});
