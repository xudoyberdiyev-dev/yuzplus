import { deflateRawSync } from "node:zlib";
import { expect, request, type APIRequestContext } from "@playwright/test";

/**
 * Koʻchish ustasi ssenariylari (10 va 10b) uchun umumiy yordamchilar: kutubxonasiz .xlsx yozuvchi (matn, son, sana va foiz
 * kataklari — Excel’dagi kabi), API sessiyasi, pul formatlari va usta API si.
 */
export const BASE = process.env.E2E_BASE_URL ?? "http://localhost:3000";
export const CEO_LOGIN = process.env.E2E_CEO_LOGIN ?? "ceo";
export const CEO_PASSWORD = "Yangi-CEO-parol-2026";
export const XLSX_MIME = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
export const KEY = "new_features";

// ===== .xlsx =====

/** Matn — matn katagi; son — General son; `{ date }` — Excel sanasi; `{ pct }` — foiz formati (12% = 0.12). */
export type CellValue = string | number | { date: string } | { pct: number };
export type SheetData = { name: string; rows: CellValue[][] };

const CRC = Array.from({ length: 256 }, (_, n) => {
  let c = n;
  for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
  return c >>> 0;
});

function crc32(b: Buffer): number {
  let c = 0xffffffff;
  for (const x of b) c = CRC[(c ^ x) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}

function zip(entries: [string, string][]): Buffer {
  const parts: Buffer[] = [];
  const central: Buffer[] = [];
  let offset = 0;
  for (const [name, text] of entries) {
    const n = Buffer.from(name);
    const raw = Buffer.from(text);
    const data = deflateRawSync(raw);
    const meta = Buffer.alloc(26);
    meta.writeUInt16LE(20, 0);
    meta.writeUInt16LE(0x0800, 2);
    meta.writeUInt16LE(8, 4);
    meta.writeUInt16LE(0x21, 8); // 1980-01-01 — fayl xeshi har safar bir xil
    meta.writeUInt32LE(crc32(raw), 10);
    meta.writeUInt32LE(data.length, 14);
    meta.writeUInt32LE(raw.length, 18);
    meta.writeUInt16LE(n.length, 22);
    const local = Buffer.concat([Buffer.from("PK\x03\x04", "latin1"), meta, n, data]);
    const tail = Buffer.alloc(14);
    tail.writeUInt32LE(offset, 10);
    central.push(Buffer.concat([Buffer.from("PK\x01\x02\x14\x00", "latin1"), meta, tail, n]));
    parts.push(local);
    offset += local.length;
  }
  const dir = Buffer.concat(central);
  const end = Buffer.alloc(22);
  end.write("PK\x05\x06", 0, "latin1");
  end.writeUInt16LE(entries.length, 8);
  end.writeUInt16LE(entries.length, 10);
  end.writeUInt32LE(dir.length, 12);
  end.writeUInt32LE(offset, 16);
  return Buffer.concat([...parts, dir, end]);
}

const esc = (s: string) => s.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;");

function column(i: number): string {
  return i < 26 ? String.fromCharCode(65 + i) : column(Math.floor(i / 26) - 1) + column(i % 26);
}

function cellXml(v: CellValue, ref: string): string {
  if (v === "") return "";
  if (typeof v === "string") return `<c r="${ref}" t="inlineStr"><is><t xml:space="preserve">${esc(v)}</t></is></c>`;
  if (typeof v === "number") return `<c r="${ref}"><v>${v}</v></c>`;
  if ("pct" in v) return `<c r="${ref}" s="2"><v>${v.pct / 100}</v></c>`;
  return `<c r="${ref}" s="1"><v>${Date.parse(`${v.date}T00:00:00Z`) / 86_400_000 + 25_569}</v></c>`;
}

export function xlsx(sheets: SheetData[]): Buffer {
  const head = '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n';
  const main = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
  const rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
  const pkg = "http://schemas.openxmlformats.org/package/2006";
  const type = "application/vnd.openxmlformats-officedocument.spreadsheetml";
  const entries: [string, string][] = [
    [
      "[Content_Types].xml",
      `${head}<Types xmlns="${pkg}/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="${type}.sheet.main+xml"/><Override PartName="/xl/styles.xml" ContentType="${type}.styles+xml"/>${sheets
        .map((_, i) => `<Override PartName="/xl/worksheets/sheet${i + 1}.xml" ContentType="${type}.worksheet+xml"/>`)
        .join("")}</Types>`,
    ],
    [
      "_rels/.rels",
      `${head}<Relationships xmlns="${pkg}/relationships"><Relationship Id="rId1" Type="${rel}/officeDocument" Target="xl/workbook.xml"/></Relationships>`,
    ],
    [
      "xl/workbook.xml",
      `${head}<workbook xmlns="${main}" xmlns:r="${rel}"><sheets>${sheets
        .map((s, i) => `<sheet name="${esc(s.name)}" sheetId="${i + 1}" r:id="rId${i + 1}"/>`)
        .join("")}</sheets></workbook>`,
    ],
    [
      "xl/_rels/workbook.xml.rels",
      `${head}<Relationships xmlns="${pkg}/relationships">${sheets
        .map((_, i) => `<Relationship Id="rId${i + 1}" Type="${rel}/worksheet" Target="worksheets/sheet${i + 1}.xml"/>`)
        .join("")}<Relationship Id="rId${sheets.length + 1}" Type="${rel}/styles" Target="styles.xml"/></Relationships>`,
    ],
    [
      "xl/styles.xml",
      `${head}<styleSheet xmlns="${main}"><fonts count="1"><font><sz val="11"/><name val="Calibri"/></font></fonts><fills count="2"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill></fills><borders count="1"><border/></borders><cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs><cellXfs count="3"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/><xf numFmtId="14" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/><xf numFmtId="9" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/></cellXfs></styleSheet>`,
    ],
  ];
  sheets.forEach((s, i) => {
    const rows = s.rows.map((r, y) => `<row r="${y + 1}">${r.map((v, x) => cellXml(v, `${column(x)}${y + 1}`)).join("")}</row>`).join("");
    entries.push([`xl/worksheets/sheet${i + 1}.xml`, `${head}<worksheet xmlns="${main}"><sheetData>${rows}</sheetData></worksheet>`]);
  });
  return zip(entries);
}

/** 12 raqamga EAN-13 nazorat raqamini qoʻshadi. */
export function ean13(first12: string): string {
  const sum = [...first12].reduce((s, d, i) => s + Number(d) * (i % 2 === 0 ? 1 : 3), 0);
  return `${first12}${(10 - (sum % 10)) % 10}`;
}

// ===== Pul (tiyin, BigInt) va sana =====

/** «61728.35» → 6172835n (float ishlatilmaydi). */
export function cents(s: string | null | undefined): bigint {
  const t = (s ?? "0").trim();
  const neg = t.startsWith("-");
  const [i, f = ""] = (neg ? t.slice(1) : t).split(".");
  const v = BigInt(i || "0") * 100n + BigInt((f + "00").slice(0, 2));
  return neg ? -v : v;
}

/** 6172835n → «61728.35» (API). */
export function plain(c: bigint): string {
  const a = c < 0n ? -c : c;
  return `${c < 0n ? "-" : ""}${a / 100n}.${(a % 100n).toString().padStart(2, "0")}`;
}

/** Odamlar Excel’ga summani har xil yozadi: 0 — «1 234,56» (oddiy boʻsh joy; U+00A0 — 10b da), 1 — «1234.56», 2 — «1.234,56», 3 — «1,234.56», 4 — son. */
export function typed(c: bigint, style: number): CellValue {
  const a = c < 0n ? -c : c;
  const sign = c < 0n ? "-" : "";
  const frac = (a % 100n).toString().padStart(2, "0");
  const group = (sep: string) => (a / 100n).toString().replace(/\B(?=(\d{3})+(?!\d))/g, sep);
  switch (style % 5) {
    case 0:
      return `${sign}${group(" ")},${frac}`;
    case 1:
      return plain(c);
    case 2:
      return `${sign}${group(".")},${frac}`;
    case 3:
      return `${sign}${group(",")}.${frac}`;
    default:
      return Number(plain(c));
  }
}

export function today(): string {
  return new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Tashkent" }).format(new Date());
}

export function shift(iso: string, days: number): string {
  const d = new Date(`${iso}T12:00:00Z`);
  d.setUTCDate(d.getUTCDate() + days);
  return d.toISOString().slice(0, 10);
}

// ===== API =====

export type Raw = { status: number; body: string };
export type Upload = { name: string; bytes: Buffer };

/**
 * Fayl soʻrovlari surʼati: server bitta foydalanuvchiga daqiqasiga 60 ta ogʻir soʻrov beradi, ketma-ket ssenariylar (10 → 13) esa
 * hammasi CEO nomidan bir daqiqaga sigʻib qoladi va navbatdagi UI amali 429 oladi. API orqali daqiqasiga 35 tadan oshmaydi —
 * qolgani brauzerdagi amallarga; oshsa — keyingi daqiqa kutiladi. Ataylab parallel yuborilgan juftlik ajratilmaydi (`active`).
 */
const FILES_PER_MINUTE = 35;
const filePaces = new Map<string, { minute: number; count: number; active: number }>();

async function paced<T>(login: string, send: () => Promise<T>): Promise<T> {
  const minute = () => Math.floor(Date.now() / 60_000);
  const pace = filePaces.get(login) ?? { minute: 0, count: 0, active: 0 };
  filePaces.set(login, pace);
  if (pace.minute === minute() && pace.count >= FILES_PER_MINUTE && pace.active === 0)
    await new Promise((r) => setTimeout(r, 60_500 - (Date.now() % 60_000)));
  if (pace.minute !== minute()) Object.assign(pace, { minute: minute(), count: 0 });
  pace.count++;
  pace.active++;
  try {
    return await send();
  } finally {
    pace.active--;
  }
}

/** Rol nomidan API sessiyasi (brauzersiz, CSRF bilan). */
export async function as(login: string, password: string) {
  const ctx: APIRequestContext = await request.newContext({ baseURL: BASE });
  const xsrf = async () => decodeURIComponent((await ctx.storageState()).cookies.find((c) => c.name === "XSRF-TOKEN")?.value ?? "");
  await ctx.get("/api/auth/csrf");
  const r = await ctx.post("/api/auth/login", { headers: { "X-XSRF-TOKEN": await xsrf() }, data: { login, password } });
  expect(r.ok(), `${login} kirishi: ${r.status()} ${await r.text()}`).toBeTruthy();
  await ctx.get("/api/auth/csrf");
  async function get<T>(url: string): Promise<T> {
    const g = await ctx.get(url);
    const body = await g.text();
    expect(g.status(), `${login} GET ${url}: ${body.slice(0, 500)}`).toBe(200);
    return JSON.parse(body) as T;
  }
  async function raw(url: string, data: unknown = {}, method: "post" | "put" = "post"): Promise<Raw> {
    const p = await ctx[method](url, { headers: { "X-XSRF-TOKEN": await xsrf() }, data });
    return { status: p.status(), body: await p.text() };
  }
  async function post<T>(url: string, data: unknown = {}, method: "post" | "put" = "post"): Promise<T> {
    const p = await raw(url, data, method);
    expect([200, 201, 204], `${login} ${method.toUpperCase()} ${url}: ${p.status} ${p.body.slice(0, 500)}`).toContain(p.status);
    return (p.body ? JSON.parse(p.body) : null) as T;
  }
  async function rawGet(url: string): Promise<Raw> {
    const g = await ctx.get(url);
    return { status: g.status(), body: await g.text() };
  }
  async function multipart(url: string, form: FormData): Promise<Raw> {
    const send = async () => ctx.post(url, { headers: { "X-XSRF-TOKEN": await xsrf() }, multipart: form, timeout: 90_000 });
    let p = await paced(login, send);
    // Shunda ham chegaraga yetilsa — server aytgancha (Retry-After) kutib, bir marta qayta yuboriladi: rad etilgan soʻrov bajarilmagan
    // (chegara handlerdan oldin). «Bir vaqtda band» (heavyBusy) — kutilmaydi.
    if (p.status() === 429 && (await p.text()).includes("error.tooManyRequests")) {
      const wait = Number(p.headers()["retry-after"]);
      expect(wait, "429 — Retry-After sarlavhasi").toBeGreaterThan(0);
      await new Promise((r) => setTimeout(r, (wait + 1) * 1000));
      p = await send();
    }
    return { status: p.status(), body: await p.text() };
  }
  return { get, raw, rawGet, post, multipart, dispose: () => ctx.dispose() };
}

export type Api = Awaited<ReturnType<typeof as>>;
export const ceo = () => as(CEO_LOGIN, CEO_PASSWORD);

export function problem(r: Raw): { code?: string; detail?: string } {
  try {
    return JSON.parse(r.body) as { code?: string; detail?: string };
  } catch {
    return {};
  }
}

export async function flag(a: Api): Promise<boolean> {
  return (await a.get<{ key: string; enabled: boolean }[]>("/api/settings/features")).find((r) => r.key === KEY)?.enabled ?? false;
}

export async function setFlag(a: Api, enabled: boolean) {
  if ((await flag(a)) !== enabled) await a.post(`/api/settings/features/${KEY}`, { enabled }, "put");
  expect(await flag(a), `«${KEY}» kaliti`).toBe(enabled);
}

// ===== Koʻchish ustasi API si =====

export type Section = "GOODS" | "CUSTOMER_DEBT" | "SUPPLIER_DEBT" | "MONEY";
export type SheetPlan = { file: number; sheet: string; kind: string; headerRow: number; mapping: Record<string, number> };
export type FileIssue = { sheet: string; row: number | null; message: string };
export type Run = {
  id: number;
  status: string;
  canApply: boolean;
  missingProducts: number;
  files: { name: string; prior: { runId: number; status: string } | null }[];
  sheets: { file: number; sheet: string; kind: string; rows: number }[];
  opening: {
    canApply: boolean;
    sections: { section: Section; rows: number; qty: number; amount: string | null }[];
    errors: FileIssue[];
    warnings: FileIssue[];
  }[];
};
export type Doc = { section: Section; id: number; number: string; rows: number; posted: boolean };
export type Applied = {
  runId: number;
  status: string;
  catalog: { kind: string; rows: number; created: number; skipped: number }[];
  documents: Doc[];
};
export type Reconcile = {
  match: boolean;
  status: string;
  rows: {
    section: Section;
    sourceRows: number;
    programRows: number;
    sourceQty: number;
    programQty: number;
    sourceAmount: string | null;
    programAmount: string | null;
    document: string | null;
    documentStatus: string | null;
    match: boolean;
  }[];
};

/** Shablon ustunlari (MigrationTemplate) va ularning import ustasi maydonlari. */
export const PRODUCT_HEAD = [
  "Kod",
  "Nomi",
  "Klassifikator nomi",
  "Ishlab chiqaruvchi",
  "Kategoriya",
  "Shtrix-kod",
  "IKPU",
  "Farm ID",
  "QQS",
];
export const CUSTOMER_HEAD = ["STIR", "Nomi", "Turi", "Hudud", "Manzil", "Telefon"];
export const SUPPLIER_HEAD = ["STIR", "Nomi", "Hudud", "Manzil", "Telefon"];
export const GOODS_HEAD = [
  "Filial",
  "Ombor",
  "Mahsulot kodi",
  "Shtrix-kod",
  "Mahsulot nomi",
  "Zona",
  "Partiya",
  "Ishlab chiqarilgan",
  "Yaroqlilik",
  "Tannarx",
  "Soni",
  "Bonus",
];
export const DEBT_HEAD = (party: string) => ["Filial", "STIR", party, "Summa", "Toʻlov muddati", "Asos №"];
export const MONEY_HEAD = ["Filial", "Hisob", "Summa"];

const FIELDS: Record<string, string[]> = {
  PRODUCTS: ["code", "name", "classifier", "maker", "cat", "barcode", "ikpu", "farmId", "vat"],
  CUSTOMERS: ["stir", "cname", "ctype", "region", "address", "phone"],
  SUPPLIERS: ["stir", "cname", "region", "address", "phone"],
};

/** Shablon ustunlari tartibidagi varaq uchun ustun moslash (usta sahifasi yuboradigan bilan bir xil). */
export function plan(kind: "PRODUCTS" | "CUSTOMERS" | "SUPPLIERS", sheet: string, file = 0): SheetPlan {
  return { file, sheet, kind, headerRow: 1, mapping: Object.fromEntries(FIELDS[kind].map((f, i) => [f, i])) };
}

function form(files: Upload[], sheets: SheetPlan[]): FormData {
  const fd = new FormData();
  for (const f of files) fd.append("files", new File([new Uint8Array(f.bytes)], f.name, { type: XLSX_MIME }));
  fd.append("plan", new File([JSON.stringify({ sheets })], "plan.json", { type: "application/json" }));
  return fd;
}

export const checkRaw = (a: Api, files: Upload[], sheets: SheetPlan[], date: string) =>
  a.multipart(`/api/migration/runs?source=TEMPLATE&date=${date}`, form(files, sheets));

export async function check(a: Api, files: Upload[], sheets: SheetPlan[], date: string): Promise<Run> {
  const r = await checkRaw(a, files, sheets, date);
  expect(r.status, `koʻchirishni tekshirish: ${r.body.slice(0, 800)}`).toBe(201);
  return JSON.parse(r.body) as Run;
}

export const applyRaw = (a: Api, run: number, files: Upload[], sheets: SheetPlan[], mode: "DRAFT" | "POST") =>
  a.multipart(`/api/migration/runs/${run}/apply?mode=${mode}`, form(files, sheets));

export async function apply(a: Api, run: number, files: Upload[], sheets: SheetPlan[], mode: "DRAFT" | "POST"): Promise<Applied> {
  const r = await applyRaw(a, run, files, sheets, mode);
  expect(r.status, `qoʻllash (${mode}): ${r.body.slice(0, 800)}`).toBe(200);
  return JSON.parse(r.body) as Applied;
}

export const reconcile = (a: Api, run: number) => a.get<Reconcile>(`/api/migration/runs/${run}/reconcile`);
