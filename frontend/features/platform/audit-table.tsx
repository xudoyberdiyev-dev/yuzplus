"use client";

import { CircleAlert, History, ShieldAlert, ShieldCheck } from "lucide-react";
import { useTranslations } from "next-intl";
import Link from "next/link";
import { Badge } from "@/components/ui/badge";
import { EmptyState } from "@/components/ui/system-states";
import { formatDateTime } from "@/lib/format";
import { auditActionKey, isAuditWarning, type AuditRow } from "./api";

/** Platforma auditi jadvali (karta va «Audit» sahifasi uchun umumiy). */
export function AuditTable({
  rows,
  showCompany,
  showIntegrity = false,
}: {
  rows: AuditRow[];
  showCompany: boolean;
  /** SA6-1: «Yaxlitlik» ustuni (audit jurnali sahifasi) */
  showIntegrity?: boolean;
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
          {showCompany ? <th className="px-[16px] py-[10px] font-medium">{t("colCompany")}</th> : null}
          <th className="px-[16px] py-[10px] font-medium">{t("auditColDetails")}</th>
          <th className="px-[16px] py-[10px] font-medium">{t("auditColIp")}</th>
          {showIntegrity ? <th className="px-[16px] py-[10px] font-medium">{t("auditColIntegrity")}</th> : null}
        </tr>
      </thead>
      <tbody>
        {rows.map((r) => {
          const key = auditActionKey(r.action);
          const label = key ? t(key) : r.action;
          return (
            <tr key={r.id} className="border-t border-border">
              <td className="px-[16px] py-[10px] whitespace-nowrap tabular-nums">{formatDateTime(new Date(r.occurredAt))}</td>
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
                    <Link className="text-link hover:underline" href={`/admin/companies/${r.companyId}`}>
                      {r.companyName ?? `#${r.companyId}`}
                    </Link>
                  ) : (
                    "—"
                  )}
                </td>
              ) : null}
              <td className="px-[16px] py-[10px] text-text-secondary">{r.details ?? "—"}</td>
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
