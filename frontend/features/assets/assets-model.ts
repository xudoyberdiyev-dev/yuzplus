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

export interface AssetFormValues {
  invNumber: string;
  name: string;
  category: string;
  /** Kanonik satr («1250000.50») — `TextField variant="amount"` fokusdan chiqqanda beradi. */
  cost: string;
  branchId: string | null;
}

export type AssetFormErrors = Partial<Record<keyof AssetFormValues, "required" | "costInvalid">>;

/** Shakl tekshiruvi: majburiy maydonlar va qiymat (≥ 0, tiyingacha; manfiy yoki notoʻgʻri — `costInvalid`). */
export function validateAssetForm(v: AssetFormValues): AssetFormErrors {
  const e: AssetFormErrors = {};
  if (!v.invNumber.trim()) e.invNumber = "required";
  if (!v.name.trim()) e.name = "required";
  if (!v.category.trim()) e.category = "required";
  if (!v.branchId) e.branchId = "required";
  const cost = v.cost.trim();
  if (!cost) e.cost = "required";
  else if (!/^\d{1,16}(\.\d{1,2})?$/.test(cost)) e.cost = "costInvalid";
  return e;
}

/** Topshirish roʻyxati: buyum filiali xodimlari va «Barcha filiallar» xodimlari (server ham shuni tekshiradi). */
export function canHold(h: { branchId?: number | null; allBranches: boolean }, assetBranchId: number): boolean {
  return h.allBranches || h.branchId === assetBranchId;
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
