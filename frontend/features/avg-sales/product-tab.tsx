"use client";

import { ArrowRight } from "lucide-react";
import Link from "next/link";
import { useTranslations } from "next-intl";
import { type ReactNode } from "react";
import { ErrorState, Skeleton } from "@/components/ui/system-states";
import { useMe, useScopeBranchId } from "@/features/auth/session";
import { formatMoney, formatQuantity } from "@/lib/format";
import { useAvgSalesDetail } from "./api";
import { formatDaily, levelTone } from "./logic";

const PILL = {
  danger: "bg-danger-bg text-danger",
  warning: "bg-warning-bg text-warning",
  success: "bg-success-bg text-success",
  neutral: "bg-background text-text-secondary",
} as const;

/** T9-4: dori kartasidagi «Oʻrtacha sotuv» yorligʻi — qisqa koʻrinish + toʻliq sahifaga havola (avgsales.view). */
export function AvgSalesProductTab({ productId }: { productId: number }) {
  const t = useTranslations("avgSales.v2.tab");
  const ta = useTranslations("avgSales");
  const me = useMe();
  const scope = useScopeBranchId();
  const branchId = scope ?? me.data?.branchId ?? null;
  const detail = useAvgSalesDetail(branchId == null ? null : productId, {
    branchId,
    period: "M3",
    reserveDays: 30,
    productIds: [],
    manufacturerIds: [],
    supplierId: null,
  });
  const b = (chunks: ReactNode) => <b>{chunks}</b>;
  const d = detail.data;
  const open = (
    <Link
      href={`/avg-sales?product=${productId}`}
      className="inline-flex h-control-md w-fit items-center gap-1.5 rounded-control border border-border bg-surface px-3 font-medium hover:bg-background"
    >
      {t("open")}
      <ArrowRight size={16} strokeWidth={1.5} aria-hidden />
    </Link>
  );
  if (branchId == null)
    return (
      <section className="flex flex-col gap-3 rounded-card border border-border bg-surface p-4">
        <p className="text-text-secondary">{ta("pickBranch.description")}</p>
        {open}
      </section>
    );
  if (detail.isPending) return <Skeleton className="h-32 w-full" />;
  if (detail.isError || !d) return <ErrorState title={ta("error")} onRetry={() => void detail.refetch()} />;
  const row = d.row;
  const tone = levelTone(row.level);
  const cheapest = d.suppliers.find((s) => s.cheapest);
  return (
    <section className="flex flex-col gap-2 rounded-card border border-border bg-surface p-4" data-testid="avg-sales-tab">
      <p>
        {t.rich("line1", { daily: formatDaily(row.daily), weekly: formatQuantity(row.weekly), monthly: formatQuantity(row.monthly), b })}
      </p>
      <p className="flex flex-wrap items-center gap-2">
        <span>{t.rich("stock", { n: formatQuantity(row.usable), b })}</span>
        <span className={`rounded-control px-2.5 py-0.5 text-body font-semibold ${PILL[tone]}`}>
          {row.coverDays != null ? ta("v2.one.coverDays", { n: formatQuantity(row.coverDays) }) : ta("noSales")}
        </span>
      </p>
      {cheapest ? (
        <p>
          {cheapest.lastPrice
            ? t.rich("cheapestPrice", { name: cheapest.name, price: formatMoney(cheapest.lastPrice), b })
            : t.rich("cheapest", { name: cheapest.name, b })}
        </p>
      ) : null}
      <div className="mt-2">{open}</div>
    </section>
  );
}
