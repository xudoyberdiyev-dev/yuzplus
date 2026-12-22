"use client";

import { useQuery } from "@tanstack/react-query";
import { TriangleAlert } from "lucide-react";
import { useTranslations } from "next-intl";
import { Alert } from "@/components/ui/alert";
import { Card } from "@/components/ui/card";
import { Icon } from "@/components/ui/icon";
import { canAny } from "@/features/auth/can";
import { useMe } from "@/features/auth/session";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { formatQuantity } from "@/lib/format";

type Limits = components["schemas"]["CompanyLimits"];
type Use = components["schemas"]["LimitUse"];

const TARIFFS = ["START", "BUSINESS", "CORPORATE"] as const;
type TariffCode = (typeof TARIFFS)[number];
const isTariff = (c: string): c is TariffCode => (TARIFFS as readonly string[]).includes(c);
const PERMS = ["company.view", "company.edit", "branches.edit", "staff.edit"];

/** SA2-2: kompaniya tarif limitlari (filial/foydalanuvchi — ogohlantirish, ombor — qatʼiy). */
export function useTariffLimits() {
  const me = useMe();
  const allowed = canAny(me.data, PERMS);
  return useQuery({
    queryKey: ["company", "limits"],
    queryFn: () => unwrap(api.GET("/api/company/limits")),
    enabled: allowed,
    staleTime: 60_000,
  });
}

/** Holat: oshgan — ogohlantirish; toʻlgan — maʼlumot; aks holda — koʻrsatilmaydi. */
export function limitState(u: Use): "over" | "full" | null {
  if (u.max == null) return null;
  if (u.used > u.max) return "over";
  if (u.used === u.max) return "full";
  return null;
}

/** Filiallar / Xodimlar sahifasi tepasidagi ogohlantirish (yaratish taqiqlanmaydi). */
export function TariffLimitNotice({ kind, className }: { kind: "branches" | "users"; className?: string }) {
  const t = useTranslations("company.limits");
  const q = useTariffLimits();
  if (!q.data) return null;
  const u = q.data[kind];
  const state = limitState(u);
  if (!state) return null;
  const values = { used: formatQuantity(u.used), max: formatQuantity(u.max ?? 0) };
  const what = t(kind === "branches" ? "kindBranches" : "kindUsers");
  const title =
    state === "over"
      ? t(kind === "branches" ? "overBranches" : "overUsers", values)
      : t(kind === "branches" ? "fullBranches" : "fullUsers", values);
  return (
    <Alert tone={state === "over" ? "warning" : "info"} title={title} className={className}>
      {t(state === "over" ? "overHint" : "fullHint", { kind: what })}
    </Alert>
  );
}

/** «Kompaniya» sahifasidagi «Tarif va limitlar» kartasi. */
export function TariffLimitsCard({ className }: { className?: string }) {
  const t = useTranslations("company.limits");
  const q = useTariffLimits();
  const d: Limits | undefined = q.data;
  if (!d) return null;
  const rows: [string, Use][] = [
    [t("branches"), d.branches],
    [t("users"), d.users],
    [t("warehouses"), d.warehouses],
  ];
  return (
    <Card className={className} title={t("card")}>
      <dl className="grid grid-cols-[minmax(160px,220px)_1fr] gap-x-6 gap-y-3 text-body">
        <div className="contents">
          <dt className="text-text-secondary">{t("tariff")}</dt>
          <dd className="font-medium">{d.tariff && isTariff(d.tariff) ? t(`tariffNames.${d.tariff}`) : (d.tariff ?? t("unlimited"))}</dd>
        </div>
        {rows.map(([k, u]) => (
          <div key={k} className="contents">
            <dt className="text-text-secondary">{k}</dt>
            <dd className="font-medium tabular-nums">
              {u.max == null ? formatQuantity(u.used) : t("usage", { used: formatQuantity(u.used), max: formatQuantity(u.max) })}
              {u.over ? (
                <span className="ml-2 inline-flex items-center gap-1 text-caption font-semibold text-warning">
                  <Icon icon={TriangleAlert} size="sm" />
                  {t("over")}
                </span>
              ) : null}
            </dd>
          </div>
        ))}
      </dl>
      {d.warehouses.max != null ? <p className="mt-3 text-caption text-text-secondary">{t("warehouseHint")}</p> : null}
    </Card>
  );
}
