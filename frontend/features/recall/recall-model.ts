import type { components } from "@/lib/api/schema";

type Totals = components["schemas"]["RecallTotals"];
export type RecallKpiKey = "stock" | "sellable" | "quarantine" | "atCustomers" | "customers" | "returned";

/** TK-4/1: yuqoridagi koʻrsatkichlar. Sotuvda qolgan va aptekalarda qolgan miqdor — xavf (qizil). */
export function recallKpis(t: Totals): { key: RecallKpiKey; value: number; danger: boolean }[] {
  return [
    { key: "stock", value: t.stock, danger: false },
    { key: "sellable", value: t.sellable, danger: t.sellable > 0 },
    { key: "quarantine", value: t.quarantine, danger: false },
    { key: "atCustomers", value: t.atCustomers, danger: t.atCustomers > 0 },
    { key: "customers", value: t.customers, danger: false },
    { key: "returned", value: t.returned, danger: false },
  ];
}
