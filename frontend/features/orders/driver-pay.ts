// HD2–HD6 (egasi 01.12.2026): haydovchi panelida bekat toʻlovi — sof hisob-kitob. Pul — tiyinda (bigint), float yoʻq.

export type PayMode = "full" | "partial" | "debt";
export type PayMethod = "cash" | "online" | "mixed";
export type OnlineMethod = "CARD" | "CLICK" | "PAYME" | "BANK";
export const ONLINE_METHODS: OnlineMethod[] = ["CARD", "CLICK", "PAYME", "BANK"];

/** cash / online — kanonik summa satri («1250000.00») yoki boʻsh. */
export type PayInput = { mode: PayMode; method: PayMethod; cash: string; online: string; onlineMethod: OnlineMethod | null };
export type PayError = "over" | "zero" | "notPartial" | "needMethod" | "mixedBoth";
export type PayBody = { cash: string | null; online: string | null; onlineMethod: OnlineMethod | null };
export type PayPlan = { error: PayError | null; cash: bigint; online: bigint; debt: bigint; body: PayBody };

/** «25000.00» → 2500000n. Boʻsh yoki notoʻgʻri — 0n. */
export function toTiyin(v: string | null | undefined): bigint {
  if (!v) return 0n;
  const m = /^(-?)(\d+)(?:\.(\d{0,2}))?$/.exec(v.trim());
  if (!m) return 0n;
  const t = BigInt(m[2] ?? "0") * 100n + BigInt(((m[3] ?? "") + "00").slice(0, 2));
  return m[1] ? -t : t;
}

export function fromTiyin(t: bigint): string {
  const neg = t < 0n;
  const a = neg ? -t : t;
  return `${neg ? "-" : ""}${a / 100n}.${(a % 100n).toString().padStart(2, "0")}`;
}

/** Buyurtma turi boʻyicha boshlangʻich tanlov: naqd — toʻliq naqd; perechisleniye/onlayn — toʻliq qarzga. */
export function defaultPay(paymentType: string): PayInput {
  return { mode: paymentType === "CASH" ? "full" : "debt", method: "cash", cash: "", online: "", onlineMethod: null };
}

/** Tanlovdan serverga yuboriladigan summalar; ortiqcha — xato, qolgani mijoz qarziga. */
export function planPayment(due: bigint, p: PayInput): PayPlan {
  let cash = 0n;
  let online = 0n;
  if (p.mode === "full") {
    if (p.method === "cash") cash = due;
    else if (p.method === "online") online = due;
    else {
      cash = toTiyin(p.cash);
      online = due > cash ? due - cash : 0n;
    }
  } else if (p.mode === "partial") {
    if (p.method !== "online") cash = toTiyin(p.cash);
    if (p.method !== "cash") online = toTiyin(p.online);
  }
  const paid = cash + online;
  const debt = due > paid ? due - paid : 0n;
  let error: PayError | null = null;
  if (cash < 0n || online < 0n || paid > due) error = "over";
  else if (p.mode === "full" && p.method === "mixed" && (cash === 0n || online === 0n)) error = "mixedBoth";
  else if (p.mode === "partial" && paid === 0n) error = "zero";
  else if (p.mode === "partial" && p.method === "mixed" && (cash === 0n || online === 0n)) error = "mixedBoth";
  else if (p.mode === "partial" && debt === 0n) error = "notPartial";
  else if (online > 0n && !p.onlineMethod) error = "needMethod";
  return {
    error,
    cash,
    online,
    debt,
    body: {
      cash: cash > 0n ? fromTiyin(cash) : null,
      online: online > 0n ? fromTiyin(online) : null,
      onlineMethod: online > 0n ? p.onlineMethod : null,
    },
  };
}

/** HD4: naqd buyurtmani toʻliq qarzga — menejer ruxsati kerakmi va bormi. */
export function debtApproval(paymentType: string, mode: PayMode, debtRequest: string | null | undefined) {
  if (mode !== "debt" || paymentType !== "CASH") return "none" as const;
  if (debtRequest === "APPROVED") return "approved" as const;
  if (debtRequest === "PENDING") return "pending" as const;
  if (debtRequest === "REJECTED") return "rejected" as const;
  return "ask" as const;
}

type StopMoney = {
  outcome?: string | null;
  total: string;
  returnTotal?: string | null;
  cashCollected?: string | null;
  online?: { amount: string; status: string } | null;
};

/** HD6: reys yakuni — naqd (Kassirga), online (tasdiq kutmoqda / tasdiqlangan), mijozlar qarziga. Rad etilgan online — qarzga. */
export function paymentTotals(stops: readonly StopMoney[]) {
  const r = { cash: 0n, onlinePending: 0n, onlineConfirmed: 0n, debt: 0n };
  for (const s of stops) {
    if (s.outcome !== "DELIVERED" && s.outcome !== "PARTIAL") continue;
    const payable = toTiyin(s.total) - (s.outcome === "PARTIAL" ? toTiyin(s.returnTotal) : 0n);
    const cash = toTiyin(s.cashCollected);
    const online = s.online && s.online.status !== "REJECTED" ? toTiyin(s.online.amount) : 0n;
    r.cash += cash;
    if (s.online?.status === "PENDING") r.onlinePending += online;
    if (s.online?.status === "CONFIRMED") r.onlineConfirmed += online;
    if (payable - cash - online > 0n) r.debt += payable - cash - online;
  }
  return r;
}
