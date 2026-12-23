import { CircleCheck, CircleX, Wrench, type LucideIcon } from "lucide-react";
import type { Tone } from "@/components/ui/badge";
import type { components } from "@/lib/api/schema";

export type AssetRow = components["schemas"]["AssetRow"];
export type AssetMovement = components["schemas"]["AssetMovement"];
export type AssetStatus = "IN_USE" | "REPAIR" | "WRITTEN_OFF";

export const ASSET_STATUSES: readonly AssetStatus[] = ["IN_USE", "REPAIR", "WRITTEN_OFF"];

/** Holat = ikonka + soʻz + rang (design/system). */
export const STATUS_META: Record<AssetStatus, { tone: Tone; icon: LucideIcon }> = {
  IN_USE: { tone: "success", icon: CircleCheck },
  REPAIR: { tone: "warning", icon: Wrench },
  WRITTEN_OFF: { tone: "neutral", icon: CircleX },
};

export function assetStatus(s: string): AssetStatus {
  return (ASSET_STATUSES as readonly string[]).includes(s) ? (s as AssetStatus) : "IN_USE";
}

/** Joyi: «Filial · xona» (xona boʻlmasa — faqat filial). */
export function placeLabel(a: Pick<AssetRow, "branchName" | "room">): string {
  return a.room ? `${a.branchName} · ${a.room}` : a.branchName;
}

/** Roʻyxat qiymatlari yigʻindisi (tiyinda, BigInt — float yoʻq) → kanonik satr «1250000.50». */
export function totalCost(rows: Pick<AssetRow, "cost">[]): string {
  let cents = 0n;
  for (const r of rows) {
    const [int, frac = ""] = r.cost.split(".");
    cents += BigInt(int) * 100n + BigInt((frac + "00").slice(0, 2));
  }
  const frac = (cents % 100n).toString().padStart(2, "0");
  return `${cents / 100n}.${frac}`;
}

/** Tarix yozuvi matni uchun kalit va oʻrinbosarlar (`assets.move.*`). */
export function movementText(
  m: Pick<AssetMovement, "kind" | "employeeName" | "prevEmployeeName" | "statusFrom" | "statusTo">,
  statusLabel: (s: AssetStatus) => string,
): { key: "ISSUE" | "ISSUE_FROM" | "RETURN" | "STATUS" | "WRITE_OFF"; values: Record<string, string> } {
  switch (m.kind) {
    case "ISSUE":
      return m.prevEmployeeName
        ? { key: "ISSUE_FROM", values: { from: m.prevEmployeeName, to: m.employeeName ?? "—" } }
        : { key: "ISSUE", values: { to: m.employeeName ?? "—" } };
    case "RETURN":
      return { key: "RETURN", values: { from: m.prevEmployeeName ?? "—" } };
    case "STATUS":
      return {
        key: "STATUS",
        values: { from: statusLabel(assetStatus(m.statusFrom ?? "")), to: statusLabel(assetStatus(m.statusTo ?? "")) },
      };
    default:
      return { key: "WRITE_OFF", values: {} };
  }
}

/** ISO kun «YYYY-MM-DD» → «DD.MM.YYYY» (Toshkent). */
export function dayText(iso: string | null | undefined): string {
  if (!iso) return "—";
  const [y, m, d] = iso.split("-");
  return `${d}.${m}.${y}`;
}
