// HD2 (egasi 01.12.2026): bekatda toʻlov — sof hisob-kitob (testlar bilan). Pul — tiyinda (bigint), float yoʻq.
import { digitsToTiyin, tiyinToApi } from "./stop-view.ts";

/** «Toʻliq toʻlov» / «Qisman toʻlov» / «Toʻliq qarzga». */
export type PayMode = "full" | "partial" | "debt";
/** Usul: naqd / online / aralash (naqd + online). */
export type PayMethod = "cash" | "online" | "mixed";
export type OnlineMethod = "CARD" | "CLICK" | "PAYME" | "BANK";
export const ONLINE_METHODS: OnlineMethod[] = ["CARD", "CLICK", "PAYME", "BANK"];

export type PayInput = {
  mode: PayMode;
  method: PayMethod;
  /** Kiritilgan naqd (faqat raqamlar, soʻm). */
  cash: string;
  /** Kiritilgan online (faqat raqamlar, soʻm). */
  online: string;
  onlineMethod: OnlineMethod | null;
};

export type PayError = "over" | "zero" | "notPartial" | "needMethod" | "mixedBoth";

export type PayBody = {
  cash: string | null;
  online: string | null;
  onlineMethod: OnlineMethod | null;
};

export type PayPlan = {
  error: PayError | null;
  cash: bigint;
  online: bigint;
  debt: bigint;
  body: PayBody;
};

/** Buyurtma turi boʻyicha boshlangʻich tanlov: naqd — toʻliq naqd; perechisleniye/onlayn — toʻliq qarzga (shartnoma boʻyicha). */
export function defaultPay(paymentType: string): PayInput {
  return paymentType === "CASH"
    ? { mode: "full", method: "cash", cash: "", online: "", onlineMethod: null }
    : {
        mode: "debt",
        method: "cash",
        cash: "",
        online: "",
        onlineMethod: null,
      };
}

/**
 * Tanlovdan serverga yuboriladigan summalar. Toʻliq toʻlovda summa aniq (tiyin bilan) yuboriladi; aralash toʻliqda online = qolgani.
 * Ortiqcha summa — xato; qolgan summa mijoz qarziga (server limitni tekshiradi).
 */
export function planPayment(due: bigint, p: PayInput): PayPlan {
  let cash = 0n;
  let online = 0n;
  if (p.mode === "full") {
    if (p.method === "cash") cash = due;
    else if (p.method === "online") online = due;
    else {
      cash = digitsToTiyin(p.cash);
      online = due > cash ? due - cash : 0n;
    }
  } else if (p.mode === "partial") {
    if (p.method !== "online") cash = digitsToTiyin(p.cash);
    if (p.method !== "cash") online = digitsToTiyin(p.online);
  }
  const paid = cash + online;
  const debt = due > paid ? due - paid : 0n;
  let error: PayError | null = null;
  if (paid > due) error = "over";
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
      cash: tiyinToApi(cash),
      online: tiyinToApi(online),
      onlineMethod: online > 0n ? p.onlineMethod : null,
    },
  };
}

/** HD4: naqd buyurtmani toʻliq qarzga — menejer ruxsati kerakmi va bormi. */
export function debtApproval(
  paymentType: string,
  mode: PayMode,
  debtRequest: string | null | undefined,
): "none" | "ask" | "pending" | "approved" | "rejected" {
  if (mode !== "debt" || paymentType !== "CASH") return "none";
  if (debtRequest === "APPROVED") return "approved";
  if (debtRequest === "PENDING") return "pending";
  if (debtRequest === "REJECTED") return "rejected";
  return "ask";
}

/** HV-5: «Toʻlov» qadami xulosasi — mijozdan nima olinadi (naqd / online / aralash), hammasi qarzga yoki kiritish xato. */
export function payStepView(plan: PayPlan): { label: "cash" | "online" | "mixed" | "debt" | "check"; amount: bigint } {
  // Kiritish xato (ortiqcha, nol, usul tanlanmagan …) — summa koʻrsatilmaydi, «Toʻlovni tekshiring»
  if (plan.error) return { label: "check", amount: 0n };
  if (plan.cash > 0n && plan.online > 0n) return { label: "mixed", amount: plan.cash + plan.online };
  if (plan.cash > 0n) return { label: "cash", amount: plan.cash };
  if (plan.online > 0n) return { label: "online", amount: plan.online };
  return { label: "debt", amount: plan.debt };
}
