import { useQuery } from "@tanstack/react-query";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";

export type CashOp = components["schemas"]["CashOp"];
export type CashOpStatus = CashOp["status"];
export type Transfer = components["schemas"]["Transfer"];
export type Statement = components["schemas"]["Statement"];
export type Move = components["schemas"]["Move"];
export type ClosePreview = components["schemas"]["ClosePreview"];
export type DayClose = components["schemas"]["DayClose"];

export const CASH_IO = "cash.io";
export const CASH_APPROVE = "cash.approve";
/** Q12-4: kassa nazoratchisi (barcha kassalarda ishlash) — tasdiqdan alohida. */
export const CASH_SUPERVISE = "cash.supervise";
export const CASH_CANCEL = "cash.cancel";
export const CASH_CLOSE = "cash.close";
/** Q12-3: kunni yopishni tasdiqlash — faqat Direktor va Bosh administrator. */
export const CASH_CLOSE_APPROVE = "cash.closeApprove";

/** Tasdiq chegarasining standarti (V72) — haqiqiy qiymat Sozlamalardan (`useThresholds().cashApproveLimit`). */
export const APPROVAL_LIMIT = "2000000.00";

export const OP_STATUS: Record<CashOpStatus, string> = {
  PENDING: "Tasdiqlashda",
  POSTED: "Oʻtkazilgan",
  REJECTED: "Rad etilgan",
  CANCELLED: "Bekor qilingan",
};

export type DocTitleKey = "MT" | "YT" | "KO" | "BO" | "IO" | "FIO";

/** Hujjat turi nomi (uz-Latn). UI'da tarjima: `cash.docType.<tur>` (`isDocTitleKey` bilan). */
export const DOC_TITLE: Record<DocTitleKey, string> = {
  MT: "Mijozdan toʻlov",
  YT: "Yetkazib beruvchiga toʻlov",
  KO: "Kassa operatsiyasi",
  BO: "Bank operatsiyasi",
  IO: "Oʻtkazma",
  FIO: "Filiallararo toʻlov",
};

export const isDocTitleKey = (v: string): v is DocTitleKey => Object.hasOwn(DOC_TITLE, v);

/** Xarajatlar hisoboti qatoridan oʻtish (SPEC 8): /cash?tab=ops&expenseItemId=…&item=Nomi&from=…&to=… */
export interface OpsFilter {
  expenseItemId: number;
  item: string;
  from: string | null;
  to: string | null;
}

const ISO_DATE = /^\d{4}-\d{2}-\d{2}$/;

export function opsFilterFromParams(params: Pick<URLSearchParams, "get">): OpsFilter | null {
  const id = Number(params.get("expenseItemId"));
  if (!Number.isInteger(id) || id <= 0) return null;
  const date = (k: string) => {
    const v = params.get(k);
    return v && ISO_DATE.test(v) ? v : null;
  };
  return { expenseItemId: id, item: params.get("item") ?? `#${id}`, from: date("from"), to: date("to") };
}

export function opsFilterHref(f: OpsFilter): string {
  const p = new URLSearchParams({ tab: "ops", expenseItemId: String(f.expenseItemId), item: f.item });
  if (f.from) p.set("from", f.from);
  if (f.to) p.set("to", f.to);
  return `/cash?${p.toString()}`;
}

export function useCashOps(branchId: number | null, status: CashOpStatus | null, filter: OpsFilter | null = null, anyBranch = false) {
  return useQuery({
    queryKey: ["cash-ops", branchId, anyBranch, status, filter?.expenseItemId ?? null, filter?.from ?? null, filter?.to ?? null],
    queryFn: () =>
      unwrap(
        api.GET("/api/cash-ops", {
          params: {
            query: {
              branchId: branchId ?? undefined,
              status: status ?? undefined,
              expenseItemId: filter?.expenseItemId,
              from: filter?.from ?? undefined,
              to: filter?.to ?? undefined,
            },
          },
        }),
      ),
    enabled: branchId != null || anyBranch,
  });
}

export function useTransfers(branchId: number | null) {
  return useQuery({
    queryKey: ["money-transfers", branchId],
    queryFn: () => unwrap(api.GET("/api/money-transfers", { params: { query: { branchId: branchId as number } } })),
    enabled: branchId != null,
  });
}

export function useStatement(accountId: number | null, from: string | null, to: string | null) {
  return useQuery({
    queryKey: ["money-accounts", "statement", accountId, from, to],
    queryFn: () =>
      unwrap(
        api.GET("/api/money-accounts/{id}/statement", {
          params: { path: { id: accountId as number }, query: { from: from ?? undefined, to: to ?? undefined } },
        }),
      ),
    enabled: accountId != null,
  });
}

export function useClosePreview(accountId: number | null, date: string | null) {
  return useQuery({
    queryKey: ["cash-close", "preview", accountId, date],
    queryFn: () =>
      unwrap(api.GET("/api/cash-close/preview", { params: { query: { accountId: accountId as number, date: date ?? undefined } } })),
    enabled: accountId != null,
  });
}

export function useDayCloses(branchId: number | null, enabled: boolean) {
  return useQuery({
    queryKey: ["cash-close", "list", branchId],
    queryFn: () => unwrap(api.GET("/api/cash-close", { params: { query: { branchId: branchId as number } } })),
    enabled: enabled && branchId != null,
  });
}

// ===== Pul hisobi tiyinlarda (float yoʻq) =====

export function toCents(s: string): bigint {
  const t = s.trim();
  if (!/^-?\d+(\.\d+)?$/.test(t)) return 0n;
  const [i, f = ""] = t.split(".");
  const neg = i.startsWith("-");
  const v = BigInt(neg ? i.slice(1) : i) * 100n + BigInt((f + "00").slice(0, 2));
  return neg ? -v : v;
}

export function fromCents(v: bigint): string {
  const neg = v < 0n;
  const a = (neg ? -v : v).toString().padStart(3, "0");
  return `${neg ? "-" : ""}${a.slice(0, -2)}.${a.slice(-2)}`;
}

/** Kupyuralar sanogʻi: Σ nominal × soni + mayda pul. Natija — kanonik satr («1350000.00»). */
export function countedTotal(counts: Record<number, string>, coins: string): string {
  let total = toCents(coins || "0");
  for (const [nominal, count] of Object.entries(counts)) {
    const n = /^\d+$/.test(count.trim()) ? BigInt(count.trim()) : 0n;
    total += BigInt(nominal) * 100n * n;
  }
  return fromCents(total);
}

export function isOverApprovalLimit(amount: string, limit: string = APPROVAL_LIMIT): boolean {
  return toCents(amount) > toCents(limit);
}

type AccountLike = { id: number; kind: "CASH" | "TERMINAL" | "BANK"; active: boolean; cashierId?: number };

/**
 * Kassir faqat oʻz kassasida (SPEC 3, 13; backend `CashierGuard` bilan bir xil): biriktirilgan kassa — faqat oʻz kassiriga;
 * filialda kassasi bor xodim biriktirilmagan kassani ham ishlatmaydi; nazoratchi (cash.supervise) — hammasini. Terminal va bank — cheklanmaydi.
 */
export function usableAccount(account: AccountLike, all: AccountLike[], meId: number | undefined, supervisor: boolean): boolean {
  if (account.kind !== "CASH" || supervisor) return true;
  if (account.cashierId != null) return account.cashierId === meId;
  return !all.some((a) => a.kind === "CASH" && a.active && a.cashierId != null && a.cashierId === meId);
}

export function useCashierOptions(branchId: number | null, enabled: boolean) {
  return useQuery({
    queryKey: ["money-accounts", "cashier-options", branchId],
    queryFn: () => unwrap(api.GET("/api/money-accounts/cashier-options", { params: { query: { branchId: branchId as number } } })),
    enabled: enabled && branchId != null,
  });
}
