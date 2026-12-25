import type { AttentionKey, AttentionRow } from "./director-home";

/**
 * DB2 (egasi 12.12.2026): direktor bosh sahifasi tartibi — sof funksiyalar (vitest).
 * Tasdiq turlari (backend `DirectorHome.Approval.kind`) va «Eʼtibor talab qiladi» roʻyxatining qoidalari.
 */
export const APPROVAL_KINDS = ["CASH_OUT", "YT", "DAY_CLOSE", "WRITE_OFF", "INVENTORY", "ORDER", "BELOW_COST"] as const;
export type ApprovalKind = (typeof APPROVAL_KINDS)[number];

export function isApprovalKind(k: string): k is ApprovalKind {
  return (APPROVAL_KINDS as readonly string[]).includes(k);
}

export interface ApprovalLike {
  kind: string;
  count: number;
}

/** DB2-1: koʻrsatiladigan qatorlar — faqat soni > 0, maʼlum tur, backend tartibida. */
export function visibleApprovals<T extends ApprovalLike>(rows: T[]): T[] {
  return rows.filter((r) => r.count > 0 && isApprovalKind(r.kind));
}

export function approvalsTotal(rows: ApprovalLike[]): number {
  return rows.reduce((s, r) => s + (isApprovalKind(r.kind) ? r.count : 0), 0);
}

/** «Eʼtibor» qatori → DB2-1 dagi tasdiq turi (shu tur foydalanuvchida boʻlsa, qator «Eʼtibor»dan olib tashlanadi). */
const MOVED: Partial<Record<AttentionKey, ApprovalKind>> = {
  cash: "CASH_OUT",
  dir: "ORDER",
  hc: "WRITE_OFF",
  inc: "INVENTORY",
};

export const ATTENTION_LIMIT = 6;

/** Xavf darajasi: 0 — qizil, 1 — sariq, 2 — maʼlumot (yoʻldagi koʻchirishlar). */
export function attentionRank(r: Pick<AttentionRow, "key" | "danger">): number {
  if (r.danger) return 0;
  if (r.key === "ok" || r.key === "fs") return 2;
  return 1;
}

/**
 * DB2-3: direktor «Eʼtibor talab qiladi» — tasdiq qatorlari (DB2-1 ga oʻtganlar) va «Filial rahbari tasdigʻini kutmoqda» chiqmaydi,
 * xavf boʻyicha tartib (qizil → sariq → maʼlumot), bir darajada asl tartib saqlanadi.
 */
export function directorAttention(rows: AttentionRow[], approvalKinds: readonly string[]): AttentionRow[] {
  const have = new Set(approvalKinds);
  return rows
    .filter((r) => r.key !== "br")
    .filter((r) => {
      const k = MOVED[r.key];
      return !(k && have.has(k));
    })
    .map((r, i) => ({ r, i }))
    .sort((a, b) => attentionRank(a.r) - attentionRank(b.r) || a.i - b.i)
    .map((x) => x.r);
}

/** Koʻpi bilan `limit` ta, qolgani «Yana N ta». */
export function splitAttention<T>(rows: T[], expanded: boolean, limit = ATTENTION_LIMIT): { shown: T[]; more: number } {
  if (expanded || rows.length <= limit) return { shown: rows, more: 0 };
  return { shown: rows.slice(0, limit), more: rows.length - limit };
}

/** DB2-5: yopiq boʻlimlar holati — foydalanuvchi boʻyicha brauzer xotirasida. */
export const FOLD_IDS = ["orders", "debtorsOps", "suppliers", "kk"] as const;
export type FoldId = (typeof FOLD_IDS)[number];

export function foldKey(userId: number | undefined, id: FoldId): string {
  return `yuzplus.home.fold.${userId ?? 0}.${id}`;
}

export function readFold(userId: number | undefined, id: FoldId): boolean {
  try {
    return window.localStorage.getItem(foldKey(userId, id)) === "1";
  } catch {
    return false;
  }
}

export function writeFold(userId: number | undefined, id: FoldId, open: boolean): void {
  try {
    window.localStorage.setItem(foldKey(userId, id), open ? "1" : "0");
  } catch {
    // brauzer xotirasi yopiq — holat eslab qolinmaydi
  }
}
