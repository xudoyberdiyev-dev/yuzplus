import { expect } from "@playwright/test";
import { cents, ean13, plain, problem, today, type Api, type Raw } from "./kochirish";

/**
 * «Bir kompaniya — ikki firma» ssenariylari (27, 27b) uchun umumiy maʼlumot va yordamchilar: firma A — «Toshkent», firma B —
 * «E2E Samarqand» (first-run), «Zz-27 …» mahsulot/mijoz/YB/kassalar (27-ssenariy tayyorlovi), filial devori tekshiruvlari.
 */
export const PASSWORD = "Rol-parol-2026";
export const TEMP_PASSWORD = "Vaqtincha-parol-2026";
export const PRODUCT = { name: "Zz-27 Ikki firma dori", barcode: ean13("478027000001") };
export const CUSTOMER = { tin: "310270001", name: "Zz-27 Dorixona" };
export const SUPPLIER = { tin: "310270011", name: "Zz-27 Taʼminotchi" };
export const KASSA_A = "Zz-27 kassa A";
export const KASSA_B = "Zz-27 kassa B";
export const KEEPER_B = {
  login: "keeper.s27",
  firstName: "Botir",
  lastName: "Yigirmayettiyev",
  roleCode: "WAREHOUSE_MANAGER",
  phone: "918772701",
};
export const PICKER_B = { login: "picker.s27", firstName: "Pulat", lastName: "Yigirmayettiyev", roleCode: "PICKER", phone: "918772702" };
export const MARKER_B = { login: "marker.s27", firstName: "Malika", lastName: "Yigirmayettiyeva", roleCode: "MARKER", phone: "918772704" };
export const ACC_A = { login: "acc.s27", firstName: "Barno", lastName: "Yigirmayettiyeva", roleCode: "ACCOUNTANT", phone: "918772703" };

export const ok = (r: Raw) => r.status >= 200 && r.status < 300;
export const info = (rs: Raw[]) => rs.map((r) => `${r.status} ${r.body.slice(0, 300)}`).join(" | ");
/** Kutilgan rad: aniq holat va xato kodi. */
export function refused(r: Raw, status: number, code: string, what: string) {
  expect([r.status, problem(r).code], `${what}: ${r.body.slice(0, 300)}`).toEqual([status, code]);
}
/** Boshqa filial hujjati / filiali: backend devori — 404 error.notFound (mavjudligi ham oshkor boʻlmaydi). */
export function walled(r: Raw, what: string) {
  refused(r, 404, "error.notFound", what);
}
/** Ikki marta bosish: kamida bittasi oʻtadi, 500 yoʻq (natija alohida — bir marta yozilgani tekshiriladi). */
export function twice(pair: Raw[], what: string) {
  expect(pair.some(ok), `${what}: kamida bittasi oʻtadi — ${info(pair)}`).toBe(true);
  expect(Math.max(...pair.map((r) => r.status)), `${what}: 500 emas — ${info(pair)}`).toBeLessThan(500);
}

export type Zone = { id: number; type: string };
export type Warehouse = { id: number; name: string; zones: Zone[] };
export type Firm = { id: number; code: string; wh: number; main: number; kassa: number };
export type Ids = { a: Firm; b: Firm; product: number; customer: number; supplier: number };
export async function ids(c: Api): Promise<Ids> {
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
export const numbered = (n: string, prefix: string, f: Firm) =>
  expect(n, `${prefix} raqami — ${f.code}`).toMatch(new RegExp(`^${prefix}-${f.code}-\\d{6}$`));

export type Receipt = { id: number; number: string; status: string; lines: { id: number; qty: number }[] };
export const receiptBody = (i: Ids, f: Firm, zone: number, invoice: string, qty: number, cost: bigint, batch: string) => ({
  warehouseId: f.wh,
  supplierId: i.supplier,
  receiptDate: today(),
  invoiceNumber: invoice,
  paymentType: "TRANSFER",
  prepaid: false,
  lines: [{ productId: i.product, batchNumber: batch, expiryDate: "2029-12-31", zoneId: zone, qty, bonusQty: 0, price: plain(cost) }],
});
export const receiptsIn = async (c: Api, f: Firm, i: Ids) =>
  (await c.get<{ items: { id: number; status: string }[] }>(`/api/receipts?branchId=${f.id}&supplierId=${i.supplier}&size=100`)).items;

export type Order = { id: number; number: string; status: string; total: string; lines: { id: number }[] };
export type Payment = {
  id: number;
  number: string;
  branchId: number;
  status: string;
  amount: string;
  allocations: { docId: number; amount: string }[];
};
export type OpenDocs = { debt: string; advance: string; docs: { docType: string; docId: number; docNumber: string; open: string }[] };
export const mtOpen = (c: Api, f: Firm, i: Ids) =>
  c.get<OpenDocs>(`/api/payments/customer/open-docs?branchId=${f.id}&customerId=${i.customer}`);
export const ytOpen = (c: Api, f: Firm, i: Ids) =>
  c.get<OpenDocs>(`/api/payments/supplier/open-docs?branchId=${f.id}&supplierId=${i.supplier}`);
export const mtBody = (i: Ids, f: Firm, account: number, amount: bigint) => ({
  branchId: f.id,
  customerId: i.customer,
  accountId: account,
  amount: plain(amount),
});
export const ytBody = (i: Ids, f: Firm, account: number, amount: bigint) => ({
  branchId: f.id,
  supplierId: i.supplier,
  accountId: account,
  amount: plain(amount),
});

export type Buckets = { debt: string; advance: string };
export type DebtReport = { rows: { counterpartyId: number; buckets: Buckets }[] };
/** Qarz hisoboti qatori: [qarz, avans] (filial yoki barcha filiallar). */
export async function debtRow(c: Api, side: "customers" | "suppliers", party: number, branch?: number): Promise<[bigint, bigint]> {
  const q = branch === undefined ? "" : `?branchId=${branch}`;
  const b = (await c.get<DebtReport>(`/api/debts/${side}${q}`)).rows.find((r) => r.counterpartyId === party)?.buckets;
  return [cents(b?.debt), cents(b?.advance)];
}
export async function balance(c: Api, f: Firm): Promise<bigint> {
  const acc = await c.get<{ id: number; balance: string }[]>(`/api/money-accounts?branchId=${f.id}`);
  return cents(acc.find((x) => x.id === f.kassa)?.balance);
}
export type Card = { total: number; lines: { batch: string; qty: number }[]; moves: { in: number; out: number }[] };
export const card = (c: Api, i: Ids, f?: Firm) => c.get<Card>(`/api/stock/product-card/${i.product}${f ? `?branchId=${f.id}` : ""}`);
