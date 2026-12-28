import { randomUUID } from "node:crypto";
import { inflateRawSync } from "node:zlib";
import { expect, request, test, type Locator, type Page } from "@playwright/test";
import {
  apply,
  applyRaw,
  as,
  BASE,
  cents,
  check,
  CUSTOMER_HEAD,
  DEBT_HEAD,
  ean13,
  flag,
  GOODS_HEAD,
  MONEY_HEAD,
  plain,
  plan,
  problem,
  PRODUCT_HEAD,
  reconcile,
  today,
  typed,
  xlsx,
  XLSX_MIME,
  type Api,
  type Applied,
  type CellValue,
  type Raw,
  type Run,
  type Section,
  type SheetData,
  type Upload,
} from "./kochirish";
import { loginAs, submitLogin } from "./login";
import { RUN_DAY } from "./run-day";
import { freshTotp, loadToza, saveToza } from "./toza";

/**
 * Sinovchi xodim — 17-ssenariy «Toza kompaniya», 3-qism. 1–2-qism (`ssenariy-17-toza-kompaniya.spec.ts`) qatʼiy rejimda
 * (`YUZPLUS_TENANT_STRICT` + kompaniya baza rollari) super admin ochgan YANGI kompaniyada savdo zanjirini oʻtkazgan; bu fayl shu
 * kompaniyada qolgan yoʻllarni sinaydi (fayl nomi alifbo boʻyicha 17 dan keyin — CI «toza» guruhida ketma-ket):
 *
 *  1) «Yangi imkoniyatlar» kaliti: yangi kompaniyada standart OʻCHIQ — usta, sertifikatlar yopiq (UI + API) → Direktor UI’da yoqadi
 *     («Yoqish» ikki marta — bitta audit);
 *  2) Koʻchish ustasi (3.01 dagi yoʻl) — ikkinchi filialga: xato fayl (har xato oʻz qatorida, hech narsa yozilmaydi) → KATTA fayl
 *     (1 000 mahsulot, 3 000 tovar qatori, 250 qarz qatori, kassa; summalar «100.000,25», «100000.25», «1 234,56», son …) UI’da
 *     «Qoralama sifatida», «Qoʻllash» ikki marta — bitta qoralama → shu fayl yana (ogohlantirish, ikki parallel — bittasi, takror
 *     karta yoʻq) → qoralamani bekor qilish → yana → oʻtkazish (ikki parallel — bittasi) → oʻtkazilgandan keyin yana — rad →
 *     tovar BQ bekor (ikki parallel) → tovar varagʻi qayta oʻtkaziladi;
 *  3) Sertifikatlar — koʻchgan partiyaga (soxta PDF rad, ikki parallel — bitta, fayl qatʼiy rejimdagi fayl omboridan qaytadi);
 *  4) chop etish / Excel / PDF — 1–2-qism hujjatlari (hisob-faktura, yoʻl varaqasi, reys varaqasi, qaytarish, akt sverka, hisobot,
 *     qoldiq); Excel ichidagi summa = hisob;
 *  5) chat: buyurtma izohida @belgilash (UI) → bildirishnoma; shaxsiy xabar + fayl (API) — begona xodimga fayl berilmaydi;
 *  6) Telegram (bot sozlanmagan — soxta muhit): ulash rad, hisobot qabul qiluvchilari faqat bogʻlaganlar, webhook yopiq;
 *  7) haydovchi ilovasi API: mobil kirish (token), reyslar tarixi, xarajat (ikki marta yuborish — bitta), chek rasmi, chiqish;
 *  8) kalit OʻCHIRILADI — maʼlumot joyida; SOLISHTIRISH tiyinigacha (ikkala filial);
 *  9) platformada super admin profil menyusidan «Parolni almashtirish» (UI): ataylab xatolar → almashtirish → eski parol rad; ikki marta bosish — alohida «XATO» testi.
 *
 * Dastur xatosi topilsa — test yiqiladi (fixme emas); takrorlash qadamlari hisobotda.
 */
// Ketma-ket (workers: 1, fayl tartibida), lekin serial EMAS: bitta yoʻl yiqilsa qolganlari baribir tekshiriladi (koʻchirish zanjiri
// testlari oʻzaro bogʻliq — biri yiqilsa keyingilari ham yiqiladi; qolganlari 1–2-qism maʼlumotiga tayanadi).
test.skip(process.env.E2E_TOZA !== "1", "faqat «E2E (toza)» job’ida (17-ssenariydan keyin)");

// ===== 17-ssenariy (1–2-qism) bilan bir xil =====
const DIR_PASSWORD = "Direktor-parol-2026";
const PASSWORD = "Rol-parol-2026";
const PLATFORM_LOGIN = process.env.E2E_PLATFORM_LOGIN ?? "ceo";
const NEW_PLATFORM_PASSWORD = "Toza-Platforma-Yangi-2027";
const THIRD_PLATFORM_PASSWORD = "Toza-Platforma-Uchinchi-2027";
const B1 = { name: "Toza Samarqand", wh: "Toza ombor", kassa: "Toza kassa" };
const OPERATOR = { login: "operator.s17" };
const KEEPER = { login: "keeper.s17" };
const PICKER = { login: "picker.s17", name: "Sanjar Tozayev" };
const DRIVER = { login: "driver.s17" };
const CASHIER = { login: "cashier.s17" };
const P1 = "Zz-17 Sirop 100 ml";
const C1 = { tin: "317170011", name: "Zz-17 Dorixona" };
const LOT1 = "Z17-1";
const PRICE1 = 1_234_567n;
const SALE1 = PRICE1 * 7n; // 86 419,69
const DEBT1 = 12_407_427n; // 17: BQ + sotuv − toʻlov − qaytarish = 124 074,27
const CASH1 = 135_000_075n; // 17: BQ + toʻlov = 1 350 000,75
const STOCK1 = [`${LOT1} MAIN 33`, `${LOT1} QUARANTINE 1`].sort();

// ===== 3-qism: ikkinchi filial (koʻchirish) =====
const B2 = { code: "TBX", name: "Toza Buxoro", legal: "Zz-17 Toza Dori Buxoro MChJ", tin: "317170003" };
const WH2 = "Toza ombor 2";
const KASSA2 = "Toza kassa 2";
const DATE = today();
const KEY = "new_features";

const N_PRODUCTS = 1_000;
const N_CUSTOMERS = 200;
const pad = (n: number, w = 4) => String(n).padStart(w, "0");
const products = Array.from({ length: N_PRODUCTS }, (_, k) => ({
  code: String(91_700_001 + k),
  name: `Zz-17c Dori ${pad(k + 1)}`,
  barcode: ean13(`47817${pad(k + 1, 7)}`),
}));
const customers = Array.from({ length: N_CUSTOMERS }, (_, k) => ({ tin: String(317_180_001 + k), name: `Zz-17c Mijoz ${pad(k + 1, 3)}` }));
/** Har mahsulotda 3 partiya → 3 000 qator. */
const goods = products.flatMap((p, k) =>
  [0, 1, 2].map((b) => ({
    p,
    batch: `Z17C-${pad(k + 1)}-${b + 1}`,
    expiry: ["2029-09-30", "2030-03-31", "2031-01-31"][b],
    cost: BigInt(100_025 + k * 3_571 + b * 1_013),
    qty: [1_000 + k, 5 + (k % 40), 1 + (k % 7)][b],
  })),
);
type Debt = { tin: string; amount: bigint; cell?: CellValue; ref: string };
const customerDebts: Debt[] = [
  ...[...customers, ...customers.slice(0, 48)].map((c, k) => {
    const v = 50_000_025n + BigInt(k) * 77_777n;
    return { tin: c.tin, amount: k % 10 === 9 ? -v : v, ref: `Z17C-SU-${pad(k + 1, 3)}` };
  }),
  // Ataylab: odamlar yozadigan ikki koʻrinish — ikkalasi ham 100 000,25
  { tin: customers[0].tin, amount: 10_000_025n, cell: "100.000,25", ref: "Z17C-SU-NUQTA" },
  { tin: customers[1].tin, amount: 10_000_025n, cell: "100000.25", ref: "Z17C-SU-POINT" },
];
const CASH2 = 250_000_025n; // «2 500 000,25»

const sum = (xs: bigint[]) => xs.reduce((s, x) => s + x, 0n);
const partySum = (tin: string) => sum(customerDebts.filter((d) => d.tin === tin).map((d) => d.amount));
type Totals = { rows: number; qty: number; amount: bigint };
const FILE: Record<Exclude<Section, "SUPPLIER_DEBT">, Totals> = {
  GOODS: { rows: goods.length, qty: goods.reduce((s, g) => s + g.qty, 0), amount: sum(goods.map((g) => g.cost * BigInt(g.qty))) },
  CUSTOMER_DEBT: { rows: customerDebts.length, qty: 0, amount: sum(customerDebts.map((d) => d.amount)) },
  MONEY: { rows: 1, qty: 0, amount: CASH2 },
};
const SECTIONS: Section[] = ["GOODS", "CUSTOMER_DEBT", "MONEY"];

const uz = (iso: string) => iso.split("-").reverse().join(".");
function dateCell(iso: string, style: number): CellValue {
  return [uz(iso), uz(iso).slice(3), iso, { date: iso }, uz(iso).replaceAll(".", "/")][style % 5];
}
type Goods = (typeof goods)[number];
function goodsRow(g: Goods, i: number): CellValue[] {
  const by = i % 3;
  const qty = i % 4 === 0 ? String(g.qty).replace(/\B(?=(\d{3})+$)/, " ") : i % 4 === 1 ? String(g.qty) : g.qty;
  return [
    i % 2 ? B2.name : B2.code,
    WH2,
    by === 0 ? g.p.code : "",
    by === 1 ? g.p.barcode : "",
    by === 2 ? g.p.name : "",
    "",
    g.batch,
    "",
    dateCell(g.expiry, i),
    typed(g.cost, i),
    qty,
    "",
  ];
}
const debtRow = (d: Debt, i: number): CellValue[] => [B2.code, d.tin, "", d.cell ?? typed(d.amount, i), "", d.ref];
const productRow = (p: (typeof products)[number]): CellValue[] => [
  p.code,
  p.name,
  "Zz-17c modda",
  "Zz-17c zavod",
  "Zz-17c toifa",
  p.barcode,
  "03004001001000117",
  `FRM-${p.code}`,
  "12",
];

type BadRow = { sheet: string; row: number; message: RegExp };
function book(withErrors: boolean): { sheets: SheetData[]; errors: BadRow[] } {
  const sheets: SheetData[] = [
    { name: "Mahsulotlar", rows: [PRODUCT_HEAD, ...products.slice(0, 500).map(productRow), [], ...products.slice(500).map(productRow)] },
    {
      name: "Mijozlar",
      rows: [CUSTOMER_HEAD, ...customers.map((c) => [c.tin, c.name, "Dorixona", "", "Buxoro, Sinov koʻchasi 17", "+998901231717"])],
    },
    {
      name: "Tovar",
      rows: [GOODS_HEAD, ...goods.slice(0, 1500).map(goodsRow), [], ...goods.slice(1500).map((g, i) => goodsRow(g, i + 1500))],
    },
    { name: "Mijozlar qarzi", rows: [DEBT_HEAD("Mijoz"), ...customerDebts.map(debtRow)] },
    { name: "Kassa va bank", rows: [MONEY_HEAD, [B2.code, KASSA2, "2 500 000,25"]] },
  ];
  const errors: BadRow[] = [];
  const at = (name: string) => sheets.find((s) => s.name === name)!;
  if (withErrors) {
    const bad = (name: string, row: CellValue[], message: RegExp) => {
      at(name).rows.push(row);
      errors.push({ sheet: name, row: at(name).rows.length, message });
    };
    const line = (patch: Record<number, CellValue>) => {
      const r = goodsRow({ ...goods[0], batch: `Z17C-XATO-${at("Tovar").rows.length}` }, 0);
      for (const [k, v] of Object.entries(patch)) r[Number(k)] = v;
      return r;
    };
    bad("Tovar", line({ 0: "YOQ" }), /Filial topilmadi.*«YOQ»/);
    bad("Tovar", line({ 1: "Yoʻq ombor" }), /Ombor topilmadi: «Yoʻq ombor»/);
    bad("Tovar", line({ 2: "99999999" }), /Mahsulot topilmadi: «99999999»/);
    bad("Tovar", line({ 8: "31.02.2029" }), /Sana notoʻgʻri: «31\.02\.2029»/);
    bad("Tovar", line({ 9: "12,5,0" }), /Summa notoʻgʻri: «12,5,0»/);
    bad("Tovar", line({ 9: "-100" }), /Summa notoʻgʻri: «-100»/);
    bad("Tovar", line({ 10: "1,5" }), /butun musbat son.*«1,5»/);
    bad("Tovar", line({ 10: "0" }), /butun musbat son.*«0»/);
    bad("Mijozlar qarzi", [B2.code, "399999999", "", "1000", "", ""], /Kontragent topilmadi: «399999999»/);
    bad("Mijozlar qarzi", [B2.code, customers[0].tin, "", "ming soʻm", "", ""], /Summa notoʻgʻri: «ming soʻm»/);
    bad("Mijozlar qarzi", [B2.code, customers[0].tin, "", "0,00", "", ""], /Summa kiritilmagan yoki nol/);
    bad("Kassa va bank", [B2.code, "Yoʻq kassa", "1000"], /Hisob topilmadi: «Yoʻq kassa»/);
    bad("Kassa va bank", [B2.code, KASSA2, "-1000"], /manfiy boʻlmaydi/);
  }
  // «Jami» qatorlari — maʼlumot emas
  at("Tovar").rows.push(["", "", "", "", "Jami", "", "", "", "", "", FILE.GOODS.qty, ""]);
  at("Mijozlar qarzi").rows.push(["", "", "Jami", plain(FILE.CUSTOMER_DEBT.amount), "", ""]);
  return { sheets, errors };
}

const good = book(false);
const GOOD: Upload = { name: "zz17c-katta.xlsx", bytes: xlsx(good.sheets) };
const GOODS_ONLY: Upload = { name: "zz17c-tovar.xlsx", bytes: xlsx(good.sheets.filter((s) => s.name === "Tovar")) };
const PLAN = [plan("PRODUCTS", "Mahsulotlar"), plan("CUSTOMERS", "Mijozlar")];

const PDF = Buffer.from("%PDF-1.4\n% Ssenariy-17c\n1 0 obj<<>>endobj\ntrailer<<>>\n%%EOF\n");
const FAKE_PDF = Buffer.from("MZ\x90\x00 bu PDF emas");
const PNG = Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==", "base64");

// ===== Yordamchilar =====

const tz = loadToza();
/** Direktor logini — 17 yozgan; boʻlmasa (mahalliy) — Operator sessiyasidagi kompaniya raqamidan. */
async function directorLogin(): Promise<string> {
  if (tz.director) return tz.director;
  const op = await as(OPERATOR.login, PASSWORD);
  const me = await op.get<{ company: { id: number } }>("/api/auth/me");
  await op.dispose();
  tz.director = `direktor${me.company.id}`;
  return tz.director;
}
const director = async () => as(await directorLogin(), DIR_PASSWORD);

function field(page: Page | Locator, label: string) {
  const escaped = label.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  return page.getByLabel(new RegExp(`^${escaped}\\s*\\*?$`));
}
const code = (r: Raw) => problem(r).code ?? "";

type Ids = { b1: number; b2: number; wh2: number; kassa1: number; kassa2: number; customer1: number; product1: number };
async function ids(a: Api): Promise<Ids> {
  const branches = await a.get<{ id: number; name: string }[]>("/api/branches");
  const b1 = branches.find((b) => b.name === B1.name)?.id ?? 0;
  const b2 = branches.find((b) => b.name === B2.name)?.id ?? 0;
  expect(b1, "17-ssenariy filiali").toBeTruthy();
  const acc = async (b: number) => (b ? await a.get<{ id: number; name: string }[]>(`/api/money-accounts?branchId=${b}`) : []);
  const wh2 = b2 ? (await a.get<{ id: number; name: string }[]>(`/api/warehouses?branchId=${b2}`)).find((w) => w.name === WH2)?.id : 0;
  const c1 = (await a.get<{ items: { id: number; tin: string }[] }>(`/api/counterparties?role=CUSTOMER&q=Zz-17%20Dorixona&size=20`)).items;
  const p1 = (await a.get<{ items: { id: number; name: string }[] }>(`/api/products?q=${encodeURIComponent(P1)}`)).items;
  return {
    b1,
    b2,
    wh2: wh2 ?? 0,
    kassa1: (await acc(b1)).find((x) => x.name === B1.kassa)?.id ?? 0,
    kassa2: (await acc(b2)).find((x) => x.name === KASSA2)?.id ?? 0,
    customer1: c1.find((x) => x.tin === C1.tin)?.id ?? 0,
    product1: p1.find((x) => x.name === P1)?.id ?? 0,
  };
}

type StockRow = {
  batchId: number;
  zoneId: number;
  zoneType: string;
  productCode: string;
  batchNumber: string;
  qty: number;
  reserved: number;
  cost: string | null;
  costSum: string;
  expiryDate: string;
};
async function stock(a: Api, branch: number): Promise<StockRow[]> {
  const out: StockRow[] = [];
  for (let page = 0; ; page++) {
    const r = await a.get<{ items: StockRow[]; total: number }>(`/api/stock?branchId=${branch}&page=${page}&size=200`);
    out.push(...r.items);
    if (r.items.length === 0 || out.length >= r.total) return out.filter((x) => x.qty !== 0);
  }
}
const stockMap = (rows: StockRow[]) => rows.map((r) => `${r.batchNumber} ${r.zoneType} ${r.qty}`).sort();

type DebtReport = { rows: { counterpartyId: number; tin: string; buckets: { debt: string; advance: string } }[] };
const debts = (a: Api, branch: number) => a.get<DebtReport>(`/api/debts/customers?branchId=${branch}`);
const net = (r: DebtReport["rows"][number]) => cents(r.buckets.debt) - cents(r.buckets.advance);
const balance = async (a: Api, branch: number, account: number) =>
  cents((await a.get<{ id: number; balance: string }[]>(`/api/money-accounts?branchId=${branch}`)).find((x) => x.id === account)?.balance);

type OpeningRow = { id: number; status: string };
const goodsDocs = async (a: Api, branch: number) =>
  (await a.get<{ items: OpeningRow[] }>(`/api/opening-balances?branchId=${branch}&size=200`)).items;
const financeDocs = (a: Api, branch: number) => a.get<(OpeningRow & { kind: Section })[]>(`/api/opening-finance?branchId=${branch}`);

/** 2-filialga hali hech narsa oʻtkazilmagan. */
async function expectNothingPosted(a: Api, i: Ids, what: string) {
  expect(await stock(a, i.b2), `${what}: qoldiq yoʻq`).toHaveLength(0);
  expect((await debts(a, i.b2)).rows, `${what}: mijoz qarzi yoʻq`).toHaveLength(0);
  expect(await balance(a, i.b2, i.kassa2), `${what}: kassa 0`).toBe(0n);
}

/** 1–2-qism raqamlari (1-filial) oʻzgarmagan. */
async function expectPart1Intact(a: Api, i: Ids, what: string) {
  expect(stockMap(await stock(a, i.b1)), `${what}: 1-filial qoldigʻi`).toEqual(STOCK1);
  const row = (await debts(a, i.b1)).rows.find((r) => r.counterpartyId === i.customer1);
  expect(row ? net(row) : 0n, `${what}: 1-filial mijoz qarzi`).toBe(DEBT1);
  expect(await balance(a, i.b1, i.kassa1), `${what}: 1-filial kassasi`).toBe(CASH1);
}

async function expectStockIsFile(a: Api, branch: number, what: string) {
  const show = (c: string, b: string, q: number, cost: bigint, e: string) => `${c}|${b}|${q}|${plain(cost)}|${e}`;
  expect(
    (await stock(a, branch)).map((r) => show(r.productCode, r.batchNumber, r.qty, cents(r.cost), r.expiryDate)).sort(),
    `${what}: qoldiq = fayl`,
  ).toEqual(goods.map((g) => show(g.p.code, g.batch, g.qty, g.cost, g.expiry)).sort());
}

async function expectReconciled(a: Api, run: number, sections: Section[], status: string) {
  const r = await reconcile(a, run);
  expect(r.match, `solishtirish: ${JSON.stringify(r.rows)}`).toBe(true);
  expect(r.rows.map((x) => x.section).sort()).toEqual([...sections].sort());
  for (const x of r.rows) {
    const f = FILE[x.section as keyof typeof FILE];
    expect([x.sourceRows, x.programRows], `${x.section}: qatorlar`).toEqual([f.rows, f.rows]);
    expect([x.sourceQty, x.programQty], `${x.section}: dona`).toEqual([f.qty, f.qty]);
    expect([cents(x.sourceAmount), cents(x.programAmount)], `${x.section}: summa`).toEqual([f.amount, f.amount]);
    expect(x.documentStatus, `${x.section}: hujjat holati`).toBe(status);
  }
}

function expectSections(run: Run) {
  const got = run.opening.flatMap((o) => o.sections);
  for (const s of got) {
    const f = FILE[s.section as keyof typeof FILE];
    expect([s.rows, s.qty, cents(s.amount)], `tekshirish: ${s.section}`).toEqual([f.rows, f.qty, f.amount]);
  }
  return got.map((s) => s.section).sort();
}

const offProblem = (r: Raw, what: string) =>
  expect([r.status, code(r)], `${what}: kalit oʻchiq — 403 feature.off (${r.body.slice(0, 200)})`).toEqual([403, "feature.off"]);

/** Kalit tugmasi: input koʻrinmas, foydalanuvchi yorligʻini bosadi («new_features» — roʻyxatda birinchi). */
async function openFeatures(page: Page) {
  await page.goto("/settings");
  await expect(page.getByRole("heading", { name: "Sozlamalar", level: 1 })).toBeVisible();
  await page.getByRole("button", { name: "Yangi imkoniyatlar", exact: true }).click();
  await expect(page.getByText("Yangi imkoniyatlar (V2)")).toBeVisible();
}
const toggle = (page: Page) =>
  page
    .locator("label", { has: page.getByRole("switch", { name: "Yoqish" }) })
    .first()
    .click();

type AuditRow = { id: number; action: string; entityId: string; newValue: string | null };
async function featureAudit(a: Api): Promise<AuditRow[]> {
  const p = await a.get<{ items: AuditRow[] }>("/api/audit?entityType=company_feature&size=100");
  return p.items.filter((r) => r.action === "settings.feature" && r.entityId === KEY).sort((x, y) => x.id - y.id);
}

async function openMigration(page: Page, file: Upload, sheets: number) {
  await page.goto("/settings/migration");
  await expect(page.getByRole("heading", { name: "Koʻchish ustasi", level: 1 })).toBeVisible();
  await page.getByText("100+ shabloni", { exact: true }).first().click();
  await page.getByLabel(/^Koʻchirish sanasi\s*\*?$/).fill(uz(DATE));
  await page.getByRole("button", { name: "Davom etish" }).click();
  await page.getByLabel("Fayl tanlash").setInputFiles({ name: file.name, mimeType: XLSX_MIME, buffer: file.bytes });
  await expect(page.getByText(file.name).first()).toBeVisible({ timeout: 30_000 });
  await expect(page.getByText(`${sheets} ta varaq`)).toBeVisible();
  await page.getByRole("button", { name: "Tekshirish", exact: true }).click();
}

// ----- .xlsx oʻquvchi (kutubxonasiz): kataklar matni -----
function unzip(buf: Buffer): Map<string, string> {
  const out = new Map<string, string>();
  let end = buf.length - 22;
  while (end >= 0 && buf.readUInt32LE(end) !== 0x06054b50) end--;
  expect(end, "xlsx: zip oxiri").toBeGreaterThanOrEqual(0);
  const count = buf.readUInt16LE(end + 10);
  let p = buf.readUInt32LE(end + 16);
  for (let k = 0; k < count; k++) {
    const method = buf.readUInt16LE(p + 10);
    const size = buf.readUInt32LE(p + 20);
    const nameLen = buf.readUInt16LE(p + 28);
    const extra = buf.readUInt16LE(p + 30);
    const comment = buf.readUInt16LE(p + 32);
    const local = buf.readUInt32LE(p + 42);
    const name = buf.subarray(p + 46, p + 46 + nameLen).toString("utf8");
    const start = local + 30 + buf.readUInt16LE(local + 26) + buf.readUInt16LE(local + 28);
    const data = buf.subarray(start, start + size);
    out.set(name, (method === 8 ? inflateRawSync(data) : data).toString("utf8"));
    p += 46 + nameLen + extra + comment;
  }
  return out;
}
/** Katakdagi qiymatni tiyinga: «124074.27», «124.074,27», «124 074,27», «124074.26999999» (Excel soni) — yaxlitlab (satr bilan, float’siz). */
function cellCents(v: string): bigint | null {
  // «1.250.000,00» (server Excel’i — Money.format), «1 250 000,00», «1250000.00», Excel soni
  let t = v.replace(/[\s\u00a0\u202f]/g, "").replace(/soʻm$/i, "");
  if (t.includes(",")) t = t.replaceAll(".", "").replace(",", ".");
  else if ((t.match(/\./g) ?? []).length > 1) t = t.replaceAll(".", "");
  const m = /^(-?)(\d+)(?:\.(\d+))?$/.exec(t);
  if (!m) return null;
  const frac = (m[3] ?? "").padEnd(3, "0");
  let c = BigInt(m[2]) * 100n + BigInt(frac.slice(0, 2));
  if (Number(frac[2]) >= 5) c += 1n;
  return m[1] ? -c : c;
}
function xlsxValues(buf: Buffer): string[] {
  const files = unzip(buf);
  const values: string[] = [];
  for (const [name, text] of files) {
    if (!/^xl\/(worksheets\/[^/]+|sharedStrings)\.xml$/.test(name)) continue;
    for (const m of text.matchAll(/<(?:v|t)(?:\s[^>]*)?>([^<]*)<\/(?:v|t)>/g))
      values.push(
        m[1]
          .replace(/&#x([0-9a-f]+);/gi, (_, h: string) => String.fromCharCode(parseInt(h, 16)))
          .replace(/&#(\d+);/g, (_, n: string) => String.fromCharCode(Number(n)))
          .replace(/&amp;/g, "&"),
      );
  }
  return values;
}
/** Excel’da shu summa bormi; yoʻq boʻlsa — xabarda fayl ichidagi qiymatlar (sababni koʻrish uchun). */
function expectAmountIn(buf: Buffer, amount: bigint, what: string) {
  const values = xlsxValues(buf);
  const names = [...unzip(buf).keys()].join(", ");
  expect(
    values.map(cellCents).filter((x) => x === amount),
    `${what}: ${plain(amount)} yoʻq. Fayllar: ${names}; qiymatlar: ${JSON.stringify(values.slice(0, 120))}`,
  ).not.toHaveLength(0);
}

/** Brauzer sessiyasi orqali faylni bayt sifatida olish. */
async function download(page: Page, url: string, kind: "pdf" | "xlsx"): Promise<Buffer> {
  const r = await page.request.get(url);
  const body = await r.body();
  expect(r.status(), `${url}: ${body.subarray(0, 300).toString()}`).toBe(200);
  const type = r.headers()["content-type"] ?? "";
  if (kind === "pdf") {
    expect(type, `${url}: turi`).toContain("application/pdf");
    expect(body.subarray(0, 5).toString("latin1"), `${url}: PDF`).toBe("%PDF-");
  } else {
    expect(type, `${url}: turi`).toContain("spreadsheetml");
    expect(body.subarray(0, 2).toString("latin1"), `${url}: xlsx (zip)`).toBe("PK");
  }
  expect(body.length, `${url}: boʻsh emas`).toBeGreaterThan(500);
  return body;
}

const st: { first?: Applied; last?: Applied; cert?: number; batches?: number[]; expense?: number } = {};

// =====================================================================================================================

test("Kalit (yangi kompaniya): standart OʻCHIQ — usta va sertifikatlar yopiq (UI + API); Direktor UI’da «Yoqish» ikki marta → bitta audit", async ({
  page,
}) => {
  const d = await director();
  const me = await d.get<{ features: string[]; modules: string[] }>("/api/auth/me");
  expect(await flag(d), "yangi kompaniyada «Yangi imkoniyatlar» standart oʻchiq").toBe(false);
  expect(me.features).not.toContain(KEY);
  expect(me.modules, "tarif modullari: sertifikatlar (farma) va haydovchi ilovasi").toEqual(
    expect.arrayContaining(["mod_pharma", "mod_driver_app"]),
  );
  for (const url of ["/api/migration/template", "/api/migration/runs", "/api/certificates"]) offProblem(await d.rawGet(url), url);
  const audit0 = (await featureAudit(d)).length;

  await loginAs(page, await directorLogin(), DIR_PASSWORD);
  await page.goto("/settings/migration");
  await expect(page.getByText("Koʻchish ustasi yoqilmagan")).toBeVisible();
  await expect(page.locator('a[href="/certificates"]'), "menyuda «Sertifikatlar» yoʻq").toHaveCount(0);

  await openFeatures(page);
  await expect(page.getByText("Oʻchiq", { exact: true }).first()).toBeVisible();
  await toggle(page);
  const dlg = page.getByRole("dialog", { name: "Yangi imkoniyatlarni yoqasizmi?" });
  await dlg.getByRole("button", { name: "Yoqish", exact: true }).dblclick();
  await expect(page.getByText("Yangi imkoniyatlar yoqildi").first()).toBeVisible();
  await expect(dlg).toBeHidden();
  await expect(page.locator('a[href="/certificates"]').first(), "menyuda «Sertifikatlar» paydo boʻldi").toBeAttached();
  await page.goto("/settings/migration");
  await expect(page.getByText("100+ shabloni", { exact: true }).first(), "usta ochildi").toBeVisible();

  expect(await flag(d)).toBe(true);
  expect((await featureAudit(d)).length, "ikki marta bosish — bitta audit").toBe(audit0 + 1);
  expect((await d.rawGet("/api/migration/template")).status, "shablon yuklab olinadi").toBe(200);
  await d.dispose();
});

test("Tayyorlov (Direktor, API): 2-filial «Toza Buxoro», ombor, kassa; Ombor mudiri ustani ishlata olmaydi", async () => {
  const d = await director();
  let i = await ids(d);
  if (!i.b2) {
    const b = await d.post<{ id: number }>("/api/branches", {
      code: B2.code,
      name: B2.name,
      legalName: B2.legal,
      tin: B2.tin,
      address: "Buxoro, Sinov koʻchasi 17",
    });
    await d.post("/api/warehouses", { branchId: b.id, name: WH2, address: "Buxoro, Sinov koʻchasi 17" });
    await d.post("/api/money-accounts", { branchId: b.id, kind: "CASH", name: KASSA2 });
    i = await ids(d);
  }
  expect([i.b2 > 0, i.wh2 > 0, i.kassa2 > 0], "2-filial, ombor, kassa").toEqual([true, true, true]);
  await expectNothingPosted(d, i, "yangi filial");
  await expectPart1Intact(d, i, "boshida");
  const k = await as(KEEPER.login, PASSWORD);
  const r = await k.multipart(`/api/migration/runs?source=TEMPLATE&date=${DATE}`, new FormData());
  expect(r.status, `ombor mudiri — ruxsat yoʻq: ${r.body.slice(0, 200)}`).toBe(403);
  await k.dispose();
  await d.dispose();
});

test("Koʻchirish — xato fayl (API + UI): har xato oʻz qatorida; «Qoʻllash» yopiq — hech narsa yozilmaydi (mahsulot ham)", async ({
  page,
}) => {
  test.setTimeout(240_000);
  const bad = book(true);
  const file: Upload = { name: "zz17c-xatoli.xlsx", bytes: xlsx(bad.sheets) };
  const d = await director();
  const i = await ids(d);
  const run = await check(d, [file], PLAN, DATE);
  expect(run.canApply, "xato bor — qoʻllab boʻlmaydi").toBe(false);
  const got = run.opening.flatMap((o) => o.errors);
  for (const e of bad.errors) {
    const m = got.filter((x) => x.sheet === e.sheet && x.row === e.row);
    expect(m, `${e.sheet}, ${e.row}-qator: bitta xato (${e.message}); bor: ${JSON.stringify(m)}`).toHaveLength(1);
    expect(m[0].message, `${e.sheet}, ${e.row}-qator`).toMatch(e.message);
  }
  expect(got.length, `ortiqcha xato yoʻq: ${JSON.stringify(got.slice(0, 20))}`).toBe(bad.errors.length);
  expect(expectSections(run)).toEqual([...SECTIONS].sort());
  const refused = await applyRaw(d, run.id, [file], PLAN, "POST");
  expect([refused.status, code(refused)], refused.body.slice(0, 300)).toEqual([400, "openingImport.hasErrors"]);

  await loginAs(page, await directorLogin(), DIR_PASSWORD);
  await openMigration(page, file, 5);
  await expect(page.getByText("Qoldiq yoki qarzda xato bor")).toBeVisible({ timeout: 120_000 });
  await expect(page.getByRole("button", { name: "Qoʻllash", exact: true })).toBeDisabled();

  const found = await d.get<{ items: { code: string }[] }>(`/api/products?q=${products[0].code}`);
  expect(
    found.items.filter((p) => p.code === products[0].code),
    "mahsulot ham yaratilmadi",
  ).toHaveLength(0);
  expect(await goodsDocs(d, i.b2), "BQ yoʻq").toHaveLength(0);
  expect(await financeDocs(d, i.b2), "BQ (pul) yoʻq").toHaveLength(0);
  await expectNothingPosted(d, i, "xato fayl");
  await d.dispose();
});

test("Koʻchirish — KATTA fayl (UI): 1 000 mahsulot, 3 000 tovar qatori → «Qoralama sifatida», «Qoʻllash» ikki marta → bitta qoralama; «Hammasi toʻgʻri koʻchdi»", async ({
  page,
}) => {
  test.setTimeout(300_000);
  const d = await director();
  const i = await ids(d);
  await loginAs(page, await directorLogin(), DIR_PASSWORD);
  const started = Date.now();
  await openMigration(page, GOOD, 5);
  await expect(page.getByText("Qoldiq va qarz tayyor")).toBeVisible({ timeout: 120_000 });
  console.log(`ssenariy-17c: katta fayl tekshiruvi ${Math.round((Date.now() - started) / 1000)} s`);
  await page.getByText("Qoralama sifatida", { exact: true }).click();
  await page.getByRole("button", { name: "Qoʻllash", exact: true }).click();
  const dialog = page.getByRole("dialog", { name: "Koʻchirishni qoʻllaysizmi?" });
  await dialog.getByRole("button", { name: "Qoʻllash", exact: true }).dblclick();
  await expect(page.getByText("Koʻchirish qoʻllandi — qoralamalar yaratildi").first()).toBeVisible({ timeout: 180_000 });
  await page.getByRole("button", { name: "Solishtirish", exact: true }).click();
  await expect(page.getByText("Hammasi toʻgʻri koʻchdi")).toBeVisible({ timeout: 60_000 });

  const runs = await d.get<{ id: number; status: string; files: string[] }[]>("/api/migration/runs");
  const applied = runs.filter((r) => r.files.includes(GOOD.name) && r.status !== "CHECKED");
  expect(
    applied.map((r) => r.status),
    "ikki marta bosish — bitta qoʻllash",
  ).toEqual(["APPLIED"]);
  await expectReconciled(d, applied[0].id, SECTIONS, "DRAFT");
  expect(
    (await goodsDocs(d, i.b2)).map((x) => x.status),
    "bitta tovar qoralamasi",
  ).toEqual(["DRAFT"]);
  expect((await financeDocs(d, i.b2)).map((x) => `${x.kind} ${x.status}`).sort(), "har pul turiga bitta qoralama").toEqual([
    "CUSTOMER_DEBT DRAFT",
    "MONEY DRAFT",
  ]);
  const list = await d.get<{ items: { name: string }[] }>(`/api/counterparties?role=CUSTOMER&q=Zz-17c&size=500`);
  expect(new Set(list.items.map((x) => x.name)).size, "mijozlar soni").toBe(N_CUSTOMERS);
  await expectNothingPosted(d, i, "qoralama");
  await expectPart1Intact(d, i, "qoralamadan keyin");
  await d.dispose();
});

test("Takror yuklash (API): «allaqachon koʻchirilgan» ogohlantirishi; ikki parallel «Qoʻllash» — bittasi; takror karta yoʻq; qoralama almashadi", async () => {
  test.setTimeout(240_000);
  const d = await director();
  const i = await ids(d);
  const before = [...(await goodsDocs(d, i.b2)), ...(await financeDocs(d, i.b2))].map((x) => x.id).sort();
  const run = await check(d, [GOOD], PLAN, DATE);
  expect(run.files[0].prior?.status, "avvalgi koʻchirish koʻrsatiladi").toBe("APPLIED");
  expect(run.canApply).toBe(true);
  expect(expectSections(run)).toEqual([...SECTIONS].sort());
  const [x, y] = await Promise.all([applyRaw(d, run.id, [GOOD], PLAN, "DRAFT"), applyRaw(d, run.id, [GOOD], PLAN, "DRAFT")]);
  expect([x.status, y.status].sort(), `bittasi oʻtadi: ${x.body.slice(0, 300)} | ${y.body.slice(0, 300)}`).toEqual([200, 409]);
  expect(["migration.applyInProgress", "migration.alreadyApplied"]).toContain(code(x.status === 409 ? x : y));
  st.first = JSON.parse(x.status === 200 ? x.body : y.body) as Applied;
  expect(
    st.first.catalog.map((s) => [s.kind, s.rows, s.created]),
    "mavjud kartalar takrorlanmaydi",
  ).toEqual([
    ["PRODUCTS", N_PRODUCTS, 0],
    ["CUSTOMERS", N_CUSTOMERS, 0],
  ]);
  const after = [...(await goodsDocs(d, i.b2)), ...(await financeDocs(d, i.b2))].map((z) => z.id).sort();
  expect(after, "yangi hujjat yoʻq — oʻsha qoralamalar").toEqual(before);
  await expectReconciled(d, st.first.runId, SECTIONS, "DRAFT");
  await expectNothingPosted(d, i, "ikkinchi yuklash");
  await d.dispose();
});

test("Qoralamani bekor qilish → oʻtkazib boʻlmaydi → yana yuklash → oʻtkazish (har hujjat ikki parallel — bittasi); qoldiq, qarz, kassa = fayl", async () => {
  test.setTimeout(300_000);
  const d = await director();
  const i = await ids(d);
  const draft = st.first!.documents.find((x) => x.section === "GOODS")!;
  await d.post(`/api/opening-balances/${draft.id}/cancel`, { reason: "Ssenariy-17c: qoralama bekor" });
  expect((await d.raw(`/api/opening-balances/${draft.id}/post`)).status, "bekor qilingan qoralama oʻtmaydi").toBe(409);

  const run = await check(d, [GOOD], PLAN, DATE);
  st.last = await apply(d, run.id, [GOOD], PLAN, "DRAFT");
  expect(st.last.documents.find((x) => x.section === "GOODS")!.id, "bekor qilingani tirilmaydi").not.toBe(draft.id);
  for (const doc of st.last.documents) {
    const url = doc.section === "GOODS" ? `/api/opening-balances/${doc.id}/post` : `/api/opening-finance/${doc.id}/post`;
    const [x, y] = await Promise.all([d.raw(url), d.raw(url)]);
    expect(
      [x.status, y.status].sort(),
      `${doc.section}: ikki parallel oʻtkazish — bittasi: ${x.body.slice(0, 200)} | ${y.body.slice(0, 200)}`,
    ).toEqual([200, 409]);
  }
  await expectStockIsFile(d, i.b2, "oʻtkazilgandan keyin");
  await expectReconciled(d, st.last.runId, SECTIONS, "POSTED");
  expect(await balance(d, i.b2, i.kassa2), "kassa = fayl").toBe(CASH2);
  await d.dispose();
});

test("Oʻtkazilgandan keyin: shu fayl yana — rad; kassa BQ bekor boʻlmaydi; tovar BQ bekor (ikki parallel) → qoldiq 0 → tovar varagʻi qayta", async () => {
  test.setTimeout(300_000);
  const d = await director();
  const i = await ids(d);
  const again = await check(d, [GOOD], PLAN, DATE);
  expect(again.canApply, "ikkinchi marta oʻtkazib boʻlmaydi").toBe(false);
  expect(
    [...new Set(again.opening.flatMap((o) => o.errors).map((e) => e.sheet))].sort(),
    "uch varaqda ham «allaqachon oʻtkazilgan»",
  ).toEqual(["Kassa va bank", "Mijozlar qarzi", "Tovar"]);
  const refused = await applyRaw(d, again.id, [GOOD], PLAN, "POST");
  expect([refused.status, code(refused)]).toEqual([400, "openingImport.hasErrors"]);

  const money = st.last!.documents.find((x) => x.section === "MONEY")!;
  expect((await d.raw(`/api/opening-finance/${money.id}/cancel`, { reason: "Ssenariy-17c" })).status, "oʻtkazilgan kassa BQ").toBe(409);

  const doc = st.last!.documents.find((x) => x.section === "GOODS")!;
  const reason = { reason: "Ssenariy-17c: qayta koʻchirish" };
  const [x, y] = await Promise.all([
    d.raw(`/api/opening-balances/${doc.id}/cancel`, reason),
    d.raw(`/api/opening-balances/${doc.id}/cancel`, reason),
  ]);
  expect([x.status, y.status].sort(), "ikki parallel bekor qilish — bittasi").toEqual([200, 409]);
  expect(await stock(d, i.b2), "bekor qilindi — qoldiq 0").toHaveLength(0);

  const run = await check(d, [GOODS_ONLY], [], DATE);
  expect(run.canApply, JSON.stringify(run.opening.flatMap((o) => o.errors).slice(0, 5))).toBe(true);
  const r = await apply(d, run.id, [GOODS_ONLY], [], "POST");
  expect(r.status).toBe("POSTED");
  await expectReconciled(d, run.id, ["GOODS"], "POSTED");
  await expectStockIsFile(d, i.b2, "qayta oʻtkazilgandan keyin");
  await expectPart1Intact(d, i, "koʻchirishdan keyin");
  await d.dispose();
});

// ===== Sertifikatlar =====

type CertRow = {
  batchId: number;
  productId: number;
  batchNumber: string;
  status: string;
  certificate?: { id: number; number: string } | null;
};
function certForm(productId: number, batchIds: number[], file = PDF, name = "sertifikat.pdf"): FormData {
  const fd = new FormData();
  fd.append("productId", String(productId));
  for (const b of batchIds) fd.append("batchId", String(b));
  fd.append("number", "UZ-S17C-0001");
  fd.append("issuer", "Sinov markazi S17");
  fd.append("issuedOn", DATE);
  fd.append("validUntil", "2029-12-31");
  fd.append("file", new File([new Uint8Array(file)], name, { type: "application/pdf" }));
  return fd;
}

test("Sertifikatlar (kalit yoqiq): koʻchgan partiyalarga — soxta PDF rad; ikki parallel — bitta; fayl qaytib olinadi; roʻyxatda «Bor»", async ({
  page,
}) => {
  const d = await director();
  const i = await ids(d);
  const p = products[0];
  const list = await d.get<{ items: CertRow[] }>(`/api/certificates?size=50&branchId=${i.b2}&q=${p.code}`);
  const rows = list.items.filter((r) => r.batchNumber.startsWith(`Z17C-0001-`));
  expect(rows.map((r) => [r.batchNumber, r.status]).sort(), "uchala partiya «Sertifikat yoʻq»").toEqual([
    ["Z17C-0001-1", "NONE"],
    ["Z17C-0001-2", "NONE"],
    ["Z17C-0001-3", "NONE"],
  ]);
  const productId = rows[0].productId;
  st.batches = rows.filter((r) => r.batchNumber !== "Z17C-0001-3").map((r) => r.batchId);

  const fake = await d.multipart("/api/certificates", certForm(productId, st.batches, FAKE_PDF, "skaner.pdf"));
  expect([fake.status, code(fake)], `soxta PDF: ${fake.body.slice(0, 200)}`).toEqual([400, "certificate.fileType"]);
  const [r1, r2] = await Promise.all([
    d.multipart("/api/certificates", certForm(productId, st.batches)),
    d.multipart("/api/certificates", certForm(productId, st.batches)),
  ]);
  expect([r1, r2].filter((r) => r.status === 201).length, `ikki parallel: ${r1.status} ${r1.body} | ${r2.status} ${r2.body}`).toBe(1);
  const lost = r1.status === 201 ? r2 : r1;
  expect([lost.status, code(lost)], lost.body.slice(0, 200)).toEqual([409, "certificate.alreadyAttached"]);

  const after = await d.get<{ items: CertRow[] }>(`/api/certificates?size=50&branchId=${i.b2}&q=${p.code}`);
  const by = new Map(after.items.map((r) => [r.batchNumber, r]));
  expect(
    ["Z17C-0001-1", "Z17C-0001-2", "Z17C-0001-3"].map((b) => by.get(b)?.certificate?.number ?? null),
    "ikki partiyada bitta sertifikat",
  ).toEqual(["UZ-S17C-0001", "UZ-S17C-0001", null]);
  st.cert = by.get("Z17C-0001-1")!.certificate!.id;

  await loginAs(page, await directorLogin(), DIR_PASSWORD);
  const f = await page.request.get(`/api/certificates/${st.cert}/file?download=true`);
  expect(f.status(), "sertifikat fayli (qatʼiy rejim fayl ombori)").toBe(200);
  expect(Buffer.compare(await f.body(), PDF), "fayl — aynan yuklangani").toBe(0);
  await d.dispose();
});

// ===== Chop etish / Excel / PDF (1–2-qism hujjatlari) =====

test("Chop etish / Excel / PDF: hisob-faktura, yoʻl varaqasi, reys, qaytarish, akt sverka, hisobotlar — fayl ochiladi, Excel’dagi summa = hisob", async ({
  page,
}) => {
  test.setTimeout(180_000);
  const d = await director();
  const i = await ids(d);
  const order = (await d.get<{ items: { id: number }[] }>(`/api/orders?branchId=${i.b1}&customerId=${i.customer1}`)).items[0].id;
  const trip = (await d.get<{ id: number; orders: number }[]>(`/api/trips?branchId=${i.b1}&active=false`))[0]?.id;
  const ret = (await d.get<{ items: { id: number }[] }>(`/api/customer-returns?branchId=${i.b1}&customerId=${i.customer1}`)).items[0]?.id;
  expect([order > 0, Boolean(trip), Boolean(ret)], "1–2-qism hujjatlari").toEqual([true, true, true]);
  await loginAs(page, await directorLogin(), DIR_PASSWORD);

  for (const url of [
    `/api/orders/${order}/invoice/pdf`,
    `/api/orders/${order}/waybill/pdf`,
    `/api/trips/${trip}/sheet/pdf`,
    `/api/customer-returns/${ret}/pdf`,
    `/api/debts/customers/${i.customer1}/act/pdf?branchId=${i.b1}&from=${RUN_DAY}&to=${today()}`,
  ])
    await download(page, url, "pdf");

  expectAmountIn(await download(page, `/api/orders/${order}/invoice/xlsx`, "xlsx"), SALE1, "hisob-faktura Excel: jami = 7 × 12 345,67");
  expectAmountIn(
    await download(page, `/api/debts/customers/${i.customer1}/act/xlsx?branchId=${i.b1}&from=${RUN_DAY}&to=${today()}`, "xlsx"),
    DEBT1,
    "akt sverka Excel: yakuniy qarz",
  );
  await download(page, `/api/stock/export?branchId=${i.b1}`, "xlsx");

  // UI: hisobot sahifasidagi tugma — fayl yuklanadi
  await page.goto(`/reports/sales`);
  const dl = page.waitForEvent("download");
  await page.getByRole("button", { name: "Excelʼga yuklab olish" }).click();
  expect((await dl).suggestedFilename(), "Excel fayl nomi").toMatch(/\.xlsx$/);
  await expect(page.getByRole("alert").filter({ hasText: /juda koʻp|xato/i })).toHaveCount(0);
  // JSON hisobot (17-ssenariyda tekshirilgan) va uning Excel’i — bir xil soʻrov
  const json = await d.get<{ total: { sales: string } }>(
    `/api/reports/sales?branchId=${i.b1}&from=${RUN_DAY}&to=${today()}&groupBy=CUSTOMER`,
  );
  expect(cents(json.total.sales), "savdo hisoboti (JSON)").toBe(SALE1);
  expectAmountIn(
    await download(page, `/api/reports/sales/export?branchId=${i.b1}&from=${RUN_DAY}&to=${today()}&groupBy=CUSTOMER`, "xlsx"),
    SALE1,
    "savdo hisoboti Excel: sotuv (JSON bilan bir xil soʻrov)",
  );
  await d.dispose();
});

// ===== Chat =====

test("Chat: Operator buyurtma izohida @Sanjar (UI) → yigʻuvchiga bildirishnoma; shaxsiy xabar + fayl (API) — begona xodimga fayl yoʻq", async ({
  page,
}) => {
  test.setTimeout(180_000);
  const d = await director();
  const i = await ids(d);
  const order = (await d.get<{ items: { id: number }[] }>(`/api/orders?branchId=${i.b1}&customerId=${i.customer1}`)).items[0].id;
  await d.dispose();
  const word = `toza${Date.now() % 100000}`;

  await loginAs(page, OPERATOR.login, PASSWORD);
  await page.goto(`/orders/${order}?tab=comments`);
  const comments = page.getByTestId("doc-comments");
  await expect(comments).toBeVisible();
  const box = comments.getByRole("textbox");
  await box.fill(`Qadoqni tekshiring ${word} @San`);
  await page
    .getByRole("option", { name: new RegExp(PICKER.name) })
    .first()
    .click();
  await comments.getByRole("button", { name: "Yuborish" }).click();
  await expect(comments.getByText(word)).toBeVisible();
  await expect(comments.getByText(new RegExp(`@${PICKER.name}`))).toBeVisible();

  await loginAs(page, PICKER.login, PASSWORD);
  await page.getByRole("button", { name: /^Bildirishnomalar/ }).click();
  await expect(page.getByText(/sizni belgiladi/).first(), "belgilangan yigʻuvchiga bildirishnoma").toBeVisible();

  // Shaxsiy xabar + fayl (qatʼiy rejimdagi fayl ombori): Operator → Kassir
  const op = await as(OPERATOR.login, PASSWORD);
  const cashier = await as(CASHIER.login, PASSWORD);
  const keeper = await as(KEEPER.login, PASSWORD);
  const cashierId = (await cashier.get<{ id: number }>("/api/auth/me")).id;
  const fd = new FormData();
  fd.append("file", new File([new Uint8Array(PDF)], "chek-17c.pdf", { type: "application/pdf" }));
  const up = await op.multipart("/api/messages/files", fd);
  expect(up.status, up.body.slice(0, 300)).toBe(201);
  const file = JSON.parse(up.body) as { id: number };
  const sent = await op.post<{ threadId: number; messageId: number }>("/api/messages/threads", {
    audience: "PERSON",
    employeeIds: [cashierId],
    message: { kind: "MESSAGE", body: `Chek ${word}`, fileIds: [file.id] },
  });
  const thread = await cashier.get<{ messages: { body: string | null; files: { id: number }[] }[] }>(
    `/api/messages/threads/${sent.threadId}`,
  );
  const msg = thread.messages.find((m) => m.body === `Chek ${word}`);
  expect(
    msg?.files.map((f) => f.id),
    "kassir xabarni fayl bilan oladi",
  ).toEqual([file.id]);
  const mine = await cashier.rawGet(`/api/messages/files/${file.id}`);
  expect(mine.status, "qatnashchi faylni yuklab oladi").toBe(200);
  const other = await keeper.rawGet(`/api/messages/files/${file.id}`);
  expect([403, 404], `begona xodim faylni ololmaydi: ${other.status}`).toContain(other.status);
  const hits = await cashier.get<{ hits: { threadId: number }[] }>(`/api/messages/search?q=${word}`);
  expect(
    hits.hits.map((h) => h.threadId),
    "qidiruv topadi",
  ).toContain(sent.threadId);
  for (const a of [op, cashier, keeper]) await a.dispose();
});

// ===== Telegram (bot sozlanmagan — soxta muhit) =====

test("Telegram (bot sozlanmagan): holat «ulanmagan, mavjud emas»; ulash — 409 aniq kod; hisobot qabul qiluvchisi faqat bogʻlagan xodim; webhook yopiq", async ({
  page,
}) => {
  const d = await director();
  const me = await d.get<{ id: number }>("/api/auth/me");
  const s = await d.get<{ linked: boolean; available: boolean; url: string | null }>("/api/me/telegram");
  expect([s.linked, s.available, s.url], "Telegram holati").toEqual([false, false, null]);
  const link = await d.raw("/api/me/telegram/link");
  expect([link.status, code(link)], `ulash: ${link.body.slice(0, 200)}`).toEqual([409, "telegram.notConfigured"]);
  const rep = await d.get<{ candidates: unknown[]; botEnabled: boolean }>("/api/settings/telegram-report");
  expect([rep.botEnabled, rep.candidates], "qabul qiluvchilar yoʻq").toEqual([false, []]);
  const wrong = await d.raw("/api/settings/telegram-report", { employeeIds: [me.id] }, "put");
  expect([wrong.status, code(wrong)], `bogʻlamagan xodim: ${wrong.body.slice(0, 200)}`).toEqual([400, "settings.telegramReportNotLinked"]);
  // Ikki marta saqlash (boʻsh roʻyxat) — xatosiz
  const [x, y] = await Promise.all([
    d.raw("/api/settings/telegram-report", { employeeIds: [] }, "put"),
    d.raw("/api/settings/telegram-report", { employeeIds: [] }, "put"),
  ]);
  expect([x.status, y.status], `${x.body.slice(0, 200)} | ${y.body.slice(0, 200)}`).toEqual([200, 200]);
  const hook = await d.raw("/api/telegram/webhook", { update_id: 1, message: { text: "/start c1-soxta", chat: { id: 1 } } });
  expect(hook.status, `webhook (sir berilmagan) — yopiq: ${hook.body.slice(0, 200)}`).toBeGreaterThanOrEqual(400);
  expect(hook.status).toBeLessThan(500);
  await d.dispose();

  // UI: profil sahifasi ochiladi, «Telegramni ulash» taklif qilinmaydi (bot yoʻq)
  await loginAs(page, await directorLogin(), DIR_PASSWORD);
  await page.goto("/profile");
  await expect(page.getByRole("heading", { level: 1 }).first()).toBeVisible();
  await expect(page.getByRole("button", { name: /Telegram.*ulash|Ulash/ })).toHaveCount(0);
});

// ===== Haydovchi ilovasi API =====

test("Haydovchi ilovasi (API): mobil kirish — token; reyslar tarixi; xarajat «50 000,50» ikki marta → bitta; chek rasmi; chiqish — token bekor", async () => {
  const anon = await request.newContext({ baseURL: BASE });
  const bad = await anon.post("/api/mobile/auth/login", { data: { login: DRIVER.login, password: "notoʻgʻri-parol-1", device: "E2E" } });
  expect(bad.status(), "notoʻgʻri parol").toBe(401);
  const notDriver = await anon.post("/api/mobile/auth/login", { data: { login: OPERATOR.login, password: PASSWORD, device: "E2E" } });
  expect(notDriver.status(), `ilovaga faqat haydovchi: ${await notDriver.text()}`).toBeGreaterThanOrEqual(400);
  expect(notDriver.status()).toBeLessThan(500);
  const login = await anon.post("/api/mobile/auth/login", {
    data: { login: DRIVER.login, password: PASSWORD, device: "E2E · Ssenariy-17c" },
  });
  const body = await login.text();
  expect(login.status(), `haydovchi kirishi: ${body.slice(0, 300)}`).toBe(200);
  const { token, me } = JSON.parse(body) as { token: string; me: { login: string; company: { name: string } } };
  expect(me.login).toBe(DRIVER.login);
  await anon.dispose();

  const app = await request.newContext({ baseURL: BASE, extraHTTPHeaders: { Authorization: `Bearer ${token}` } });
  const get = async <T>(url: string) => {
    const r = await app.get(url);
    const t = await r.text();
    expect(r.status(), `GET ${url}: ${t.slice(0, 300)}`).toBe(200);
    return JSON.parse(t) as T;
  };
  expect((await get<{ login: string }>("/api/auth/me")).login, "token — haydovchi").toBe(DRIVER.login);
  expect((await app.get("/api/trips/mine")).status(), "faol reys yoʻq").toBe(204);
  const history = await get<{ status: string; orders: number; delivered: number; total: string }[]>("/api/trips/mine/history");
  expect(
    history.map((t) => [t.orders, t.delivered, cents(t.total)]),
    "17-ssenariy reysi: 1 buyurtma yetkazilgan",
  ).toEqual([[1, 1, SALE1]]);

  const uuid = randomUUID();
  const expense = { kind: "MEAL", amount: "50 000,50", source: "OWN", note: "Ssenariy-17c tushlik", clientUuid: uuid };
  const [a, b] = await Promise.all([
    app.post("/api/driver/expenses", { data: expense }),
    app.post("/api/driver/expenses", { data: expense }),
  ]);
  const [ta, tb] = [await a.text(), await b.text()];
  expect([a.status(), b.status()], `ikki marta yuborish: ${ta} | ${tb}`).toEqual([201, 201]);
  expect(JSON.parse(ta), "bir xil clientUuid — oʻsha yozuv").toEqual(JSON.parse(tb));
  st.expense = (JSON.parse(ta) as { id: number }).id;
  const adv = await app.post("/api/driver/expenses", { data: { ...expense, clientUuid: randomUUID(), source: "ADVANCE" } });
  expect([adv.status(), ((await adv.json()) as { code?: string }).code], "reyssiz — faqat oʻz pulidan").toEqual([
    400,
    "trip.expenseNoTripSource",
  ]);
  const zero = await app.post("/api/driver/expenses", { data: { ...expense, clientUuid: randomUUID(), amount: "0,00" } });
  expect(zero.status(), "0 soʻm — rad").toBe(400);
  const photo = await app.post(`/api/driver/expenses/${st.expense}/photos`, {
    multipart: { file: { name: "chek.png", mimeType: "image/png", buffer: PNG } },
  });
  expect(photo.status(), `chek rasmi: ${(await photo.text()).slice(0, 200)}`).toBe(201);
  const mine = await get<{ items: { id: number; amount: string; status: string; photos: number }[]; total: string; pendingCount: number }>(
    "/api/driver/expenses",
  );
  expect(
    mine.items.map((e) => [e.id, cents(e.amount), e.status, e.photos]),
    "mening xarajatlarim",
  ).toEqual([[st.expense, 5_000_050n, "PENDING", 1]]);
  expect([cents(mine.total), mine.pendingCount]).toEqual([5_000_050n, 1]);

  const out = await app.post("/api/mobile/auth/logout");
  expect(out.status(), "chiqish").toBeLessThan(300);
  expect((await app.get("/api/auth/me")).status(), "token bekor").toBe(401);
  await app.dispose();

  const d = await director();
  const i = await ids(d);
  expect(await balance(d, i.b1, i.kassa1), "tasdiqlanmagan xarajat kassaga tegmaydi").toBe(CASH1);
  await d.dispose();
});

// ===== Kalit oʻchirildi + SOLISHTIRISH =====

test("Kalit OʻCHIRILDI (UI): maʼlumot joyida; usta va sertifikatlar yopiq (API 403), menyuda yoʻq", async ({ page }) => {
  await loginAs(page, await directorLogin(), DIR_PASSWORD);
  await openFeatures(page);
  await expect(page.getByText("Yoqilgan", { exact: true }).first()).toBeVisible();
  await toggle(page);
  const dlg = page.getByRole("dialog", { name: "Yangi imkoniyatlarni oʻchirasizmi?" });
  await dlg.getByRole("button", { name: "Oʻchirish", exact: true }).click();
  await expect(page.getByText("Yangi imkoniyatlar oʻchirildi").first()).toBeVisible();
  await expect(page.locator('a[href="/certificates"]')).toHaveCount(0);
  await page.goto("/settings/migration");
  await expect(page.getByText("Koʻchish ustasi yoqilmagan")).toBeVisible();

  const d = await director();
  expect(await flag(d)).toBe(false);
  for (const url of [`/api/migration/runs/${st.last?.runId ?? 1}/reconcile`, "/api/certificates", `/api/certificates/${st.cert ?? 1}/file`])
    offProblem(await d.rawGet(url), url);
  await d.dispose();
});

test("SOLISHTIRISH (tiyinigacha): 2-filial qoldiq = jurnal = fayl, qarz = fayl (akt ham), kassa = fayl; 1-filial — 1–2-qism raqamlari", async () => {
  test.setTimeout(240_000);
  const d = await director();
  const i = await ids(d);
  // 2-filial: qoldiq
  await expectStockIsFile(d, i.b2, "yakun");
  const rows = await stock(d, i.b2);
  expect(
    rows.every((r) => r.reserved === 0),
    "zahira yoʻq",
  ).toBe(true);
  expect(
    rows.reduce((s, r) => s + cents(r.costSum), 0n),
    "partiyalar tannarxi = fayl",
  ).toBe(FILE.GOODS.amount);
  expect(cents((await d.get<{ value: string }>(`/api/stock/summary?branchId=${i.b2}`)).value), "«Qoldiqlar» jami = fayl").toBe(
    FILE.GOODS.amount,
  );
  type Card = { total: number; moves: { in: number; out: number }[] };
  for (let k = 0; k < N_PRODUCTS; k += 100) {
    const p = (await d.get<{ items: { id: number; code: string }[] }>(`/api/products?q=${products[k].code}`)).items.find(
      (x) => x.code === products[k].code,
    )!;
    const card = await d.get<Card>(`/api/stock/product-card/${p.id}?branchId=${i.b2}`);
    expect(
      card.moves.reduce((s, m) => s + m.in - m.out, 0),
      `${products[k].name}: jurnal = qoldiq (bekor qilingan BQ ham jurnalda)`,
    ).toBe(card.total);
    expect(card.total, `${products[k].name}: qoldiq = fayl`).toBe(goods[3 * k].qty + goods[3 * k + 1].qty + goods[3 * k + 2].qty);
  }
  // 2-filial: qarz
  const report = (await debts(d, i.b2)).rows;
  expect(report.map((r) => `${r.tin} ${plain(net(r))}`).sort(), "har mijoz qarzi = fayl").toEqual(
    customers.map((c) => `${c.tin} ${plain(partySum(c.tin))}`).sort(),
  );
  expect(sum(report.map(net)), "qarz jami = fayl").toBe(FILE.CUSTOMER_DEBT.amount);
  for (const c of [customers[0], customers[1], customers[9]]) {
    const id = report.find((r) => r.tin === c.tin)!.counterpartyId;
    const act = await d.get<{ opening: string; closing: string; debitTotal: string; creditTotal: string }>(
      `/api/debts/customers/${id}/act?branchId=${i.b2}&from=${RUN_DAY}&to=${today()}`,
    );
    expect(cents(act.closing), `${c.name}: akt yakuni = fayl`).toBe(partySum(c.tin));
    expect(cents(act.opening) + cents(act.debitTotal) - cents(act.creditTotal), `${c.name}: akt arifmetikasi`).toBe(cents(act.closing));
  }
  // Qoʻlda hisoblangan: 500 000,25 + 655 554,25 + «100.000,25» va 500 778,02 + 656 332,02 + «100000.25»
  const tinDebt = (tin: string) => net(report.find((r) => r.tin === tin)!);
  expect([tinDebt(customers[0].tin), tinDebt(customers[1].tin)], "«100.000,25» va «100000.25» — ikkalasi 100 000,25").toEqual([
    125_555_475n,
    125_711_029n,
  ]);
  // 2-filial: kassa
  type Statement = { opening: string; income: string; expense: string; closing: string };
  const s = await d.get<Statement>(`/api/money-accounts/${i.kassa2}/statement?from=${RUN_DAY}&to=${today()}`);
  expect(cents(s.closing), "kassa koʻchirmasi = fayl").toBe(CASH2);
  expect(cents(s.opening) + cents(s.income) - cents(s.expense), "koʻchirma arifmetikasi").toBe(CASH2);
  expect(await balance(d, i.b2, i.kassa2), "kassa qoldigʻi = fayl").toBe(CASH2);
  // 1-filial — oʻzgarmagan
  await expectPart1Intact(d, i, "yakun");
  await d.dispose();
});

// ===== Platforma: super admin parolini almashtirish (UI) =====

test("Platforma (UI): profil menyusi → «Parolni almashtirish» — qisqa, mos emas, notoʻgʻri joriy parol rad; toʻgʻri → eski parol bilan kirib boʻlmaydi", async ({
  page,
}) => {
  test.setTimeout(420_000);
  const secret = tz.platformSecret;
  expect(secret, "17-ssenariy super admin 2FA kalitini yozgan (e2e/toza.ts)").toBeTruthy();
  const oldPassword = tz.platformPassword ?? process.env.E2E_PLATFORM_PASSWORD ?? "";

  async function platformLogin(password: string): Promise<void> {
    await page.context().clearCookies();
    await page.goto("/admin/login");
    await expect(page.getByRole("heading", { name: "Platformaga kirish" })).toBeVisible();
    await expect(page.locator("input:focus")).toHaveCount(1);
    await field(page, "Login").fill(PLATFORM_LOGIN);
    await field(page, "Parol").fill(password);
    await expect(field(page, "Login")).toHaveValue(PLATFORM_LOGIN);
    await page.getByRole("button", { name: "Kirish", exact: true }).click();
  }

  /** Parol + yangi kod bilan oxirigacha: kirdimi. */
  async function platformWorks(password: string): Promise<boolean> {
    await platformLogin(password);
    await expect(
      page
        .getByText(/notoʻgʻri/)
        .first()
        .or(page.getByRole("heading", { name: "Ikki bosqichli tasdiqlash" })),
    ).toBeVisible({
      timeout: 20_000,
    });
    if (!(await page.getByRole("heading", { name: "Ikki bosqichli tasdiqlash" }).isVisible())) return false;
    await field(page, "Kod").fill(await freshTotp(secret!));
    await page.getByRole("button", { name: "Tasdiqlash", exact: true }).click();
    await expect(
      page
        .getByText(/notoʻgʻri/)
        .first()
        .or(page.getByRole("button", { name: "Profil menyusi" })),
    ).toBeVisible({ timeout: 20_000 });
    return page.getByRole("button", { name: "Profil menyusi" }).isVisible();
  }
  /** Bosgandan keyin foydalanuvchi nimani koʻrdi. */
  async function outcome(dialog: Locator) {
    const toast = page.getByText("Parol almashtirildi").first();
    await expect(toast.or(dialog.getByRole("alert")).first())
      .toBeVisible({ timeout: 15_000 })
      .catch(() => undefined);
    await page.waitForTimeout(1000);
    const open = await dialog.isVisible();
    return { toast: await toast.isVisible(), dialogOpen: open, alert: open ? await dialog.getByRole("alert").allTextContents() : [] };
  }

  await platformLogin(oldPassword);
  await expect(page.getByRole("heading", { name: "Ikki bosqichli tasdiqlash" })).toBeVisible({ timeout: 20_000 });
  await field(page, "Kod").fill(await freshTotp(secret!));
  await page.getByRole("button", { name: "Tasdiqlash", exact: true }).click();
  await expect(page).not.toHaveURL(/\/admin\/login/, { timeout: 20_000 });

  await page.getByRole("button", { name: "Profil menyusi" }).click();
  await page.getByRole("menuitem", { name: "Parolni almashtirish" }).click();
  const dlg = page.getByRole("dialog", { name: "Parolni almashtirish" });
  const submit = () => dlg.getByRole("button", { name: "Parolni almashtirish", exact: true }).click();
  // Ataylab: joriy parolsiz, qisqa, mos emas — serverga yuborilmaydi
  await field(dlg, "Yangi parol").fill(NEW_PLATFORM_PASSWORD);
  await submit();
  await expect(dlg.getByText("Joriy parolni kiriting.")).toBeVisible();
  await field(dlg, "Joriy parol").fill(oldPassword);
  await field(dlg, "Yangi parol").fill("Qisqa-1");
  await field(dlg, "Parolni takrorlang").fill("Qisqa-1");
  await submit();
  await expect(dlg.getByText("Parol kamida 12 belgidan iborat boʻlsin.")).toBeVisible();
  await field(dlg, "Yangi parol").fill(NEW_PLATFORM_PASSWORD);
  await field(dlg, "Parolni takrorlang").fill(`${NEW_PLATFORM_PASSWORD}x`);
  await submit();
  await expect(dlg.getByText("Parollar bir xil emas. Qayta kiriting.")).toBeVisible();
  // Notoʻgʻri joriy parol — server rad etadi, oyna ochiq
  await field(dlg, "Joriy parol").fill(`${oldPassword}-xato`);
  await field(dlg, "Parolni takrorlang").fill(NEW_PLATFORM_PASSWORD);
  await field(dlg, "Kod").fill(await freshTotp(secret!));
  await submit();
  await expect(dlg.getByText(/notoʻgʻri/).first(), "notoʻgʻri joriy parol — rad").toBeVisible({ timeout: 20_000 });
  await expect(field(dlg, "Kod"), "kod tozalandi").toHaveValue("");
  // Toʻgʻri — ikki marta bosiladi (javoblar yoziladi: foydalanuvchi nima koʻrgani va server nima qilgani alohida)
  const changes: number[] = [];
  page.on("response", (r) => {
    if (r.url().includes("/api/platform/password/change")) changes.push(r.status());
  });
  await field(dlg, "Joriy parol").fill(oldPassword);
  await field(dlg, "Kod").fill(await freshTotp(secret!));
  await dlg.getByRole("button", { name: "Parolni almashtirish", exact: true }).dblclick();
  const doubleClick = await outcome(dlg);
  saveToza({ platformDoubleClick: doubleClick });
  const firstChanges = [...changes];

  // Server holati (kod bilan oxirigacha): eski parol — rad, yangisi — kiradi
  expect(await platformWorks(oldPassword), "eski parol bilan platformaga kirib boʻlmaydi").toBe(false);
  expect(await platformWorks(NEW_PLATFORM_PASSWORD), "yangi parol bilan kiradi").toBe(true);
  saveToza({ platformPassword: NEW_PLATFORM_PASSWORD });
  expect(
    firstChanges.filter((x) => x === 204),
    `ikki marta bosish — bitta almashtirish: ${JSON.stringify(firstChanges)}`,
  ).toHaveLength(1);

  // Taqqoslash uchun: bir marta bosish (yangi → uchinchi parol)
  await page.getByRole("button", { name: "Profil menyusi" }).click();
  await page.getByRole("menuitem", { name: "Parolni almashtirish" }).click();
  await field(dlg, "Joriy parol").fill(NEW_PLATFORM_PASSWORD);
  await field(dlg, "Yangi parol").fill(THIRD_PLATFORM_PASSWORD);
  await field(dlg, "Parolni takrorlang").fill(THIRD_PLATFORM_PASSWORD);
  await field(dlg, "Kod").fill(await freshTotp(secret!));
  await dlg.getByRole("button", { name: "Parolni almashtirish", exact: true }).click();
  const singleClick = await outcome(dlg);
  if (await platformWorks(THIRD_PLATFORM_PASSWORD)) saveToza({ platformPassword: THIRD_PLATFORM_PASSWORD });

  // ERP’ga baribir kira olmaydi (aʼzoliksiz platforma hisobi)
  await submitLogin(page, PLATFORM_LOGIN, loadToza().platformPassword ?? THIRD_PLATFORM_PASSWORD);
  await expect(page.getByText("Login yoki parol notoʻgʻri")).toBeVisible({ timeout: 20_000 });

  expect(singleClick, "bir marta bosish: «Parol almashtirildi» koʻrinadi, oyna yopiladi").toEqual({
    toast: true,
    dialogOpen: false,
    alert: [],
  });
});

/**
 * DASTUR XATOSI (29.12, sinovchi): «Parolni almashtirish» oynasida tugma ikki marta bosilsa — server parolni almashtiradi (bitta 204,
 * eski parol rad, yangisi ishlaydi), lekin oyna JIM yopiladi: «Parol almashtirildi» xabari chiqmaydi (bir marta bosishda chiqadi).
 * Foydalanuvchi parol almashdimi-yoʻqmi bilmaydi. Natija oldingi testda yoziladi (`e2e/toza.ts`), bu yerda tekshiriladi —
 * tuzatilgach yashil boʻladi.
 */
test("XATO (platforma, UI): «Parolni almashtirish» ikki marta bosilganda ham «Parol almashtirildi» koʻrinadi (parol almashgan)", () => {
  const seen = loadToza().platformDoubleClick;
  expect(seen, "oldingi test natijasi yozilgan").toBeTruthy();
  expect(seen, "ikki marta bosish: parol almashdi — foydalanuvchi ham «Parol almashtirildi» ni koʻrishi kerak").toEqual({
    toast: true,
    dialogOpen: false,
    alert: [],
  });
});
