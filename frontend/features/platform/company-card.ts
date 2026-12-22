import type { CompanyRow, TariffRow } from "./api";

/** SA2-4: kompaniya kartasining sof hisoblari (sana, limit, ogohlantirish) — vitest bilan tekshiriladi. */

const DAY = 86_400_000;
export const MAX_TRIAL_DAYS = 30;

const dayFormat = new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Tashkent", year: "numeric", month: "2-digit", day: "2-digit" });

/** Toshkent boʻyicha kalendar kuni → «YYYY-MM-DD». */
export function tashkentDay(date: Date): string {
  return dayFormat.format(date);
}

/** Ikki kalendar kuni («YYYY-MM-DD») orasidagi kunlar. */
export function daysBetween(fromDay: string, toDay: string): number {
  return Math.round((Date.parse(`${toDay}T00:00:00Z`) - Date.parse(`${fromDay}T00:00:00Z`)) / DAY);
}

/** Sinov tugashiga necha kalendar kuni qoldi (bugun tugasa — 0, oʻtib ketgan boʻlsa — manfiy). */
export function trialDaysRemaining(trialEndsAt: string, now: Date): number {
  return daysBetween(tashkentDay(now), tashkentDay(new Date(trialEndsAt)));
}

/** Sinovga +days qoʻshilgandagi yangi tugash vaqti (backend ham aniq N×24 soat qoʻshadi). */
export function addDays(iso: string, days: number): Date {
  return new Date(new Date(iso).getTime() + days * DAY);
}

/** Sinovning eng kech tugash kuni — yaratilgandan 30 kun. */
export function latestTrialEnd(createdAt: string): Date {
  return addDays(createdAt, MAX_TRIAL_DAYS);
}

/** Jami sinov kunlari (yaratilgandan tugashgacha). */
export function trialTotalDays(createdAt: string, endsAt: Date): number {
  return daysBetween(tashkentDay(new Date(createdAt)), tashkentDay(endsAt));
}

export type UsageState = "ok" | "full" | "over";

export interface Usage {
  used: number;
  limit: number | null;
  state: UsageState;
  /** Chiziq toʻlishi, 0–100. */
  pct: number;
}

/** «ishlatilgan / limit»: limitga yetdi — «full», oshdi — «over». Limit yoʻq — cheklovsiz. */
export function usage(used: number | null | undefined, limit: number | null | undefined): Usage | null {
  if (used === null || used === undefined) return null;
  if (limit === null || limit === undefined || limit <= 0) return { used, limit: null, state: "ok", pct: 0 };
  const state: UsageState = used > limit ? "over" : used >= limit ? "full" : "ok";
  return { used, limit, state, pct: Math.min(100, Math.round((used / limit) * 100)) };
}

export type LimitKind = "branches" | "users" | "warehouses";

export interface LimitExcess {
  kind: LimitKind;
  used: number;
  limit: number;
}

/** Kompaniya shu tarif limitlaridan qaysilarida oshib ketadi (tarifni pasaytirishda tekshiriladi). */
export function excessFor(company: Pick<CompanyRow, "branches" | "employees" | "warehouses">, plan: TariffRow): LimitExcess[] {
  const rows: [LimitKind, number | null | undefined, number][] = [
    ["users", company.employees, plan.maxUsers],
    ["branches", company.branches, plan.maxBranches],
    ["warehouses", company.warehouses, plan.maxWarehouses],
  ];
  return rows.flatMap(([kind, used, limit]) => (used !== null && used !== undefined && used > limit ? [{ kind, used, limit }] : []));
}

export type CompanyNotice =
  { kind: "suspended"; users: number } | { kind: "over"; excess: LimitExcess[] } | { kind: "trial"; until: string; left: number };

/** Sarlavha ostidagi ogohlantirishlar: toʻxtatilgan → limitdan oshgan → sinov. */
export function companyNotices(company: CompanyRow, plan: TariffRow | undefined, now: Date): CompanyNotice[] {
  const out: CompanyNotice[] = [];
  if (company.status === "SUSPENDED") out.push({ kind: "suspended", users: company.employees });
  // ombor limiti yaratishda qatʼiy tekshiriladi — ogohlantirish faqat filial va foydalanuvchi uchun
  const over = plan ? excessFor(company, plan).filter((e) => e.kind !== "warehouses") : [];
  if (over.length > 0) out.push({ kind: "over", excess: over });
  if (company.status === "TRIAL" && company.trialEndsAt) {
    out.push({ kind: "trial", until: company.trialEndsAt, left: trialDaysRemaining(company.trialEndsAt, now) });
  }
  return out;
}
