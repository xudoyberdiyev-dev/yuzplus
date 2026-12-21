/** V2-M4-5: «Javobgarlik» paneli — sof yordamchilar (test qilinadi). */

export const CUSTODY_TABS = ["waybills", "drivers", "goods", "unallocated", "disputes"] as const;
export type CustodyTab = (typeof CUSTODY_TABS)[number];

/** «Necha kundan koʻp turgan» filtri: 0 — hammasi. */
export const MIN_DAYS = [0, 3, 7, 30] as const;

/** Taqsimlanmagan pul necha kun turgani: 0–2 — oddiy, 3–6 — ogohlantirish, 7+ — qizil. */
export function daysTone(days: number): "neutral" | "warning" | "danger" {
  if (days >= 7) return "danger";
  if (days >= 3) return "warning";
  return "neutral";
}

type Side = { fromType: string; fromId: number; toType: string; toId: number };

/** Jurnal yozuvi shu egaga nisbatan: +1 — unga keldi (javobgarligi oshdi), −1 — undan ketdi. */
export function entrySign(e: Side, holderType: string, holderId: number): 1 | -1 {
  return e.toType === holderType && e.toId === holderId ? 1 : -1;
}

/** «2026-12-21» → «21.12.2026» (vaqt mintaqasiga bogʻliq emas). */
export function formatIsoDay(day: string): string {
  const [y, m, d] = day.split("-");
  return y && m && d ? `${d}.${m}.${y}` : day;
}

/** Summa noldan katta (satr pul: «1250.00», «-3.50», «0»). */
function positive(amount: string): boolean {
  const t = amount.trim();
  return !t.startsWith("-") && /[1-9]/.test(t);
}

/** Haydovchi qoʻlida pul bor (musbat qoldiq — qizil); manfiy — oʻz choʻntagidan ortiqcha topshirgan. */
export const inHand = positive;

/** Mijozning ochiq qarzi bor (avansni hisobga olish bilan yopish mumkin). */
export const hasDebt = positive;

/** Yuk xati qarzini kim boʻyicha guruhlash (odam kartalari). */
export const DEBT_ROLES = ["manager", "driver", "cashier"] as const;
export type DebtRole = (typeof DEBT_ROLES)[number];

type DebtRow = {
  debt: string;
  overdueDays: number;
  managerId?: number | null;
  manager?: string | null;
  driverId?: number | null;
  driver?: string | null;
  cashierId?: number | null;
  cashier?: string | null;
};

export type PersonDebt = { id: number | null; name: string | null; count: number; debt: string; overdue: string };

/** «1250.5» → tiyinlar (BigInt, HALF_UP 2 xonagacha). */
function toCents(amount: string): bigint {
  const t = amount.trim();
  const neg = t.startsWith("-");
  const [i = "0", f = ""] = (neg ? t.slice(1) : t).split(".");
  const padded = (f + "000").slice(0, 3);
  let c = BigInt(i || "0") * 100n + BigInt(padded.slice(0, 2));
  if (Number(padded[2]) >= 5) c += 1n;
  return neg ? -c : c;
}

function fromCents(c: bigint): string {
  const neg = c < 0n;
  const a = neg ? -c : c;
  return `${neg ? "-" : ""}${a / 100n}.${(a % 100n).toString().padStart(2, "0")}`;
}

/** Qarzlarni odam boʻyicha yigʻish: soni, jami qarz, shundan muddati oʻtgani; eng katta qarz avval. Odami yoʻqlar — bitta «—» guruh. */
export function groupDebts(rows: DebtRow[], role: DebtRole): PersonDebt[] {
  const map = new Map<string, { id: number | null; name: string | null; count: number; debt: bigint; overdue: bigint }>();
  for (const r of rows) {
    const id = r[`${role}Id`] ?? null;
    const name = r[role] ?? null;
    const key = id == null ? "-" : String(id);
    const g = map.get(key) ?? { id, name, count: 0, debt: 0n, overdue: 0n };
    const c = toCents(r.debt);
    g.count += 1;
    g.debt += c;
    if (r.overdueDays > 0) g.overdue += c;
    map.set(key, g);
  }
  return [...map.values()]
    .sort((a, b) => (b.debt > a.debt ? 1 : b.debt < a.debt ? -1 : a.count - b.count))
    .map((g) => ({ id: g.id, name: g.name, count: g.count, debt: fromCents(g.debt), overdue: fromCents(g.overdue) }));
}

/** Muddati oʻtgan kunlar rangi: 0 — oddiy, 1–29 — ogohlantirish, 30+ — qizil. */
export function overdueTone(days: number): "neutral" | "warning" | "danger" {
  if (days >= 30) return "danger";
  if (days > 0) return "warning";
  return "neutral";
}

export const CUSTOMER_KINDS = ["PHARMACY", "CLINIC", "HOSPITAL", "DISTRIBUTOR", "MAKER"] as const;
export const PAYMENT_TYPES = ["CASH", "TRANSFER", "ONLINE"] as const;

/** Server satri maʼlum qiymatlardan birimi (tarjima kalitini xavfsiz tanlash uchun). */
export function oneOf<T extends string>(list: readonly T[], v: string | null | undefined): T | null {
  return v != null && (list as readonly string[]).includes(v) ? (v as T) : null;
}
