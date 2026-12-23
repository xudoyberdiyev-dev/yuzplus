"use client";

import { useQuery } from "@tanstack/react-query";
import { Armchair } from "lucide-react";
import { useTranslations } from "next-intl";
import Link from "next/link";
import { Alert } from "@/components/ui/alert";
import { EmptyState, ErrorState } from "@/components/ui/system-states";
import { can } from "@/features/auth/can";
import { useMe } from "@/features/auth/session";
import { useFeature } from "@/features/auth/use-feature";
import { api, unwrap } from "@/lib/api/client";
import { formatMoney, formatQuantity } from "@/lib/format";
import { placeLabel } from "./assets-model";
import { StatusBadge } from "./status-badge";

/** V2-M1: xodim kartasida — undagi buyumlar (ishdan ketishda qaytarib olish uchun). Kalit yoki ruxsat boʻlmasa — koʻrinmaydi. */
export function EmployeeAssets({ employeeId, blocked }: { employeeId: number; blocked: boolean }) {
  const t = useTranslations("assets");
  const me = useMe();
  const v2 = useFeature("new_features");
  const allowed = v2 && !!me.data && (can(me.data, "assets.view") || can(me.data, "assets.manage"));
  const items = useQuery({
    queryKey: ["assets-employee", employeeId],
    enabled: allowed,
    queryFn: () => unwrap(api.GET("/api/assets/by-employee/{employeeId}", { params: { path: { employeeId } } })),
  });
  if (!allowed) return null;
  const rows = items.data ?? [];

  return (
    <section className="mt-4 max-w-[820px] rounded-card border border-border bg-surface">
      <div className="flex items-center gap-3 border-b border-border px-5 py-3">
        <h2 className="min-w-0 flex-1 text-[15px] font-semibold">{t("employee.title")}</h2>
        {rows.length ? (
          <span className="text-caption text-text-secondary">{t("employee.count", { n: formatQuantity(rows.length) })}</span>
        ) : null}
        {rows.length ? (
          <Link href={`/assets?holderId=${employeeId}`} className="text-caption font-medium text-primary hover:underline">
            {t("employee.open")}
          </Link>
        ) : null}
      </div>
      {items.isError ? (
        <ErrorState error={items.error} onRetry={() => void items.refetch()} />
      ) : items.isLoading ? (
        <p className="px-5 py-4 text-text-secondary">{t("loading")}</p>
      ) : rows.length === 0 ? (
        <EmptyState icon={Armchair} title={t("employee.empty")} description={t("employee.emptyText")} />
      ) : (
        <>
          {blocked ? (
            <div className="px-5 pt-3">
              <Alert tone="warning" title={t("employee.leaving")} />
            </div>
          ) : null}
          <ul className="divide-y divide-border">
            {rows.map((a) => (
              <li key={a.id} className="flex flex-wrap items-center gap-3 px-5 py-3">
                <span className="font-mono text-[13px]">{a.invNumber}</span>
                <span className="min-w-0 flex-1">
                  <span className="block text-body">{a.name}</span>
                  <span className="block text-caption text-text-secondary">{placeLabel(a)}</span>
                </span>
                <span className="tabular-nums">{formatMoney(a.cost)}</span>
                <StatusBadge status={a.status} />
              </li>
            ))}
          </ul>
        </>
      )}
    </section>
  );
}
