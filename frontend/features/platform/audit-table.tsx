"use client";

import { CircleAlert, CircleCheck, CircleX, History, ShieldAlert, ShieldCheck, TriangleAlert } from "lucide-react";
import { useTranslations } from "next-intl";
import Link from "next/link";
import { Badge } from "@/components/ui/badge";
import { EmptyState } from "@/components/ui/system-states";
import { formatDateTimeSeconds } from "@/lib/format";
import { cn } from "@/lib/cn";
import { auditActionKey, isAuditResult, isAuditWarning, type AuditResult, type AuditRow } from "./api";

const RESULT_BADGE: Record<AuditResult, { tone: "success" | "danger" | "warning"; icon: typeof CircleCheck }> = {
  done: { tone: "success", icon: CircleCheck },
  denied: { tone: "danger", icon: CircleX },
  failed: { tone: "warning", icon: TriangleAlert },
};

/** SA6-2: natija belgisi (ikonka + soʻz + rang). */
export function AuditResultBadge({ result }: { result: string }) {
  const t = useTranslations("platform");
  if (!isAuditResult(result)) return <>{result}</>;
  const b = RESULT_BADGE[result];
  return (
    <Badge tone={b.tone} icon={b.icon}>
      {t(`auditResult_${result}`)}
    </Badge>
  );
}

/** Platforma auditi jadvali (karta va «Audit» sahifasi uchun umumiy). */
export function AuditTable({
  rows,
  showCompany,
  showIntegrity = false,
  showResult = false,
  onSelect,
  selectedId,
}: {
  rows: AuditRow[];
  showCompany: boolean;
  /** SA6-1: «Yaxlitlik» ustuni (audit jurnali sahifasi) */
  showIntegrity?: boolean;
  /** SA6-2: «Natija» ustuni */
  showResult?: boolean;
  /** SA6-2: qator bosilganda — yon panel */
  onSelect?: (id: number) => void;
  selectedId?: number | null;
}) {
  const t = useTranslations("platform");
  if (rows.length === 0) return <EmptyState icon={History} title={t("auditEmptyTitle")} description={t("auditEmptyText")} />;
  return (
    <table className="w-full min-w-[720px] text-table">
      <thead className="bg-table-header text-left text-text-secondary">
        <tr>
          <th className="px-[16px] py-[10px] font-medium">{t("auditColTime")}</th>
          <th className="px-[16px] py-[10px] font-medium">{t("auditColActor")}</th>
          <th className="px-[16px] py-[10px] font-medium">{t("auditColAction")}</th>
          {showCompany ? <th className="px-[16px] py-[10px] font-medium">{t("auditColObject")}</th> : null}
          <th className="px-[16px] py-[10px] font-medium">{t("auditColDetails")}</th>
          {showResult ? <th className="px-[16px] py-[10px] font-medium">{t("auditColResult")}</th> : null}
          <th className="px-[16px] py-[10px] font-medium">{t("auditColIp")}</th>
          {showIntegrity ? <th className="px-[16px] py-[10px] font-medium">{t("auditColIntegrity")}</th> : null}
        </tr>
      </thead>
      <tbody>
        {rows.map((r) => {
          const key = auditActionKey(r.action);
          const label = key ? t(key) : r.action;
          return (
            <tr
              key={r.id}
              className={cn(
                "border-t border-border",
                onSelect && "cursor-pointer hover:bg-background",
                !r.intact && "bg-danger-bg",
                selectedId === r.id && "bg-primary-soft",
              )}
              onClick={onSelect ? () => onSelect(r.id) : undefined}
            >
              <td className="px-[16px] py-[10px] whitespace-nowrap tabular-nums">
                {onSelect ? (
                  <button
                    type="button"
                    className="text-left tabular-nums hover:underline"
                    aria-label={`${t("auditOpenRow")}: ${formatDateTimeSeconds(new Date(r.occurredAt))}`}
                    onClick={(e) => {
                      e.stopPropagation();
                      onSelect(r.id);
                    }}
                  >
                    {formatDateTimeSeconds(new Date(r.occurredAt))}
                  </button>
                ) : (
                  formatDateTimeSeconds(new Date(r.occurredAt))
                )}
              </td>
              <td className="px-[16px] py-[10px]">{r.actor ?? "—"}</td>
              <td className="px-[16px] py-[10px]">
                {isAuditWarning(r.action) ? (
                  <Badge tone="warning" icon={CircleAlert}>
                    {label}
                  </Badge>
                ) : (
                  label
                )}
              </td>
              {showCompany ? (
                <td className="px-[16px] py-[10px]">
                  {r.companyId ? (
                    <Link
                      className="font-medium text-link hover:underline"
                      href={`/admin/companies/${r.companyId}`}
                      onClick={(e) => e.stopPropagation()}
                    >
                      {r.companyName ?? `#${r.companyId}`}
                    </Link>
                  ) : (
                    "—"
                  )}
                </td>
              ) : null}
              <td className="px-[16px] py-[10px] text-text-secondary">{r.details ?? "—"}</td>
              {showResult ? (
                <td className="px-[16px] py-[10px] whitespace-nowrap">
                  <AuditResultBadge result={r.result} />
                </td>
              ) : null}
              <td className="px-[16px] py-[10px] text-text-secondary tabular-nums">{r.ip ?? "—"}</td>
              {showIntegrity ? (
                <td className="px-[16px] py-[10px] whitespace-nowrap">
                  {r.intact ? (
                    <Badge tone="success" icon={ShieldCheck}>
                      {t("auditIntact")}
                    </Badge>
                  ) : (
                    <Badge tone="danger" icon={ShieldAlert}>
                      {t("auditTampered")}
                    </Badge>
                  )}
                </td>
              ) : null}
            </tr>
          );
        })}
      </tbody>
    </table>
  );
}
