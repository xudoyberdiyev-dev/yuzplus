"use client";

import { ArrowUpRight, Plus } from "lucide-react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useTranslations } from "next-intl";
import { type ReactNode } from "react";
import { Button } from "@/components/ui/button";
import { ErrorState, Skeleton } from "@/components/ui/system-states";
import { useQtyScale } from "@/features/qty/use-qty-scale";
import { cn } from "@/lib/cn";
import { formatMoney, formatQuantity, NO_EXPIRY } from "@/lib/format";
import { useAvgSalesDetail, type AvgFilter, type AvgSalesDetail, type AvgSalesRow } from "./api";
import { coverOverYear, expiryTone, formatDaily, levelTone, monthsLeft } from "./logic";

const q = formatQuantity;

/** ISO sana → «22.01.2027». */
export function dmy(iso: string): string {
  // KS4: muddatsiz partiya (9999-12-31) — «—»
  if (iso === NO_EXPIRY) return "—";
  const [y, m, d] = iso.split("-");
  return `${d}.${m}.${y}`;
}

const TONE_CARD = {
  danger: "border-danger bg-danger-bg",
  warning: "border-warning bg-warning-bg",
  success: "border-border bg-surface",
  neutral: "border-border bg-surface",
} as const;
const TONE_TEXT = { danger: "text-danger", warning: "text-warning", success: "text-text-primary", neutral: "text-text-primary" } as const;
const TONE_PILL = {
  danger: "bg-danger-bg text-danger",
  warning: "bg-warning-bg text-warning",
  success: "bg-success-bg text-success",
} as const;
const TONE_DOT = { danger: "bg-danger", warning: "bg-warning", success: "bg-success" } as const;

function Kpi({
  label,
  value,
  sub,
  className,
  valueClass,
}: {
  label: string;
  value: ReactNode;
  sub?: ReactNode;
  className?: string;
  valueClass?: string;
}) {
  return (
    <div className={cn("min-w-0 rounded-card border p-3", className ?? "border-border bg-surface")}>
      <div className="text-body text-text-secondary">{label}</div>
      <div className={cn("text-section-title tabular-nums", valueClass)}>{value}</div>
      {sub ? <div className="mt-0.5 text-body text-text-secondary">{sub}</div> : null}
    </div>
  );
}

/**
 * T9-2: bitta dorining toʻliq koʻrinishi (design/takliflar-0912): sarlavha, KPI, taʼminotchilar (narx — faqat prices.cost), seriyalar
 * boʻyicha qoldiq (FEFO), pastda 12 haftalik grafik va «Nega shuncha?» (children).
 */
export function ProductView(props: {
  productId: number;
  filter: AvgFilter;
  today: string;
  onAdd: (row: AvgSalesRow, qty?: number) => void;
  children: (detail: AvgSalesDetail) => ReactNode;
  /** V1Y-8: yon panelda — nom panel sarlavhasida, ichki boʻshliq va ustunlar torroq. */
  inPanel?: boolean;
}) {
  const t = useTranslations("avgSales");
  const tv = useTranslations("avgSales.v2.one");
  const tf = useTranslations("products.dosageForm");
  const router = useRouter();
  const detail = useAvgSalesDetail(props.productId, props.filter);
  const scales = useQtyScale();
  /** KS5: mahsulot birligi aniqligi (kg — 3); miqdorlar kichik birlikda keladi. */
  const sc = scales.of(props.productId);
  const unit = scales.unit(props.productId);
  const qq = (n: number) => q(n, sc);
  /** «N quti» yoki «N ta»; kasr birlikda — «1,5 kg». */
  const qtyLabel = (qty: number, boxes: number | null | undefined): string =>
    sc > 0 ? (unit ? `${qq(qty)}\u00a0${unit}` : qq(qty)) : boxes != null ? t("boxes", { n: q(boxes) }) : t("pieces", { n: q(qty) });
  const d = detail.data;

  if (detail.isPending)
    return (
      <div className="flex flex-col gap-3 p-5">
        <Skeleton className="h-10 w-1/2" />
        <Skeleton className="h-28 w-full" />
        <Skeleton className="h-48 w-full" />
      </div>
    );
  if (detail.isError || !d) return <ErrorState title={tv("error")} onRetry={() => void detail.refetch()} />;

  const row = d.row;
  const tone = levelTone(row.level);
  const addQty = row.orderQty > 0 ? row.orderQty : (d.nextOrderQty ?? 0);
  const addBoxes = row.orderQty > 0 ? row.orderBoxes : d.nextOrderBoxes;
  const sub = [
    row.manufacturer ? `${row.manufacturer}${d.country ? ` (${d.country})` : ""}` : null,
    [d.dosageForm ? tf(d.dosageForm as Parameters<typeof tf>[0]) : null, d.dose].filter(Boolean).join(" ") || null,
    row.boxQty && row.boxQty > 1 ? tv("perBox", { n: q(row.boxQty) }) : null,
  ]
    .filter(Boolean)
    .join(" · ");
  const costVisible = d.suppliers.some((s) => s.lastPrice != null);
  const seriesTotal = d.series.reduce((a, s) => a + s.qty, 0);
  const seriesReserved = d.series.reduce((a, s) => a + s.reserved, 0);
  const th = "h-10 px-3 font-medium whitespace-nowrap text-text-secondary";

  return (
    <div className={cn("flex flex-col gap-4", props.inPanel ? "" : "p-4 sm:p-5")} data-testid="avg-product-view">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="min-w-0">
          {props.inPanel ? null : <h2 className="text-section-title text-text-primary">{row.name}</h2>}
          {sub ? <p className="mt-0.5 text-text-secondary">{sub}</p> : null}
        </div>
        <div className="flex flex-wrap gap-2">
          <Link
            href={`/products/${row.productId}`}
            className="inline-flex h-control-md items-center gap-1.5 rounded-control border border-border bg-surface px-3 font-medium hover:bg-background"
          >
            {tv("card")}
            <ArrowUpRight size={16} strokeWidth={1.5} aria-hidden />
          </Link>
          {addQty > 0 ? (
            <Button icon={Plus} onClick={() => props.onAdd(row, addQty)}>
              {tv("addOrder", { qty: qtyLabel(addQty, addBoxes) })}
            </Button>
          ) : null}
        </div>
      </div>

      <div className={cn("grid grid-cols-2 gap-3", props.inPanel ? "sm:grid-cols-3" : "md:grid-cols-3 xl:grid-cols-6")}>
        <Kpi label={tv("kpiDaily")} value={formatDaily(row.daily, sc)} />
        <Kpi label={tv("kpiWeekly")} value={qq(row.weekly)} />
        <Kpi
          label={tv("kpiMonthly")}
          value={qq(row.monthly)}
          sub={
            d.lastYearMonth > 0 ? (
              <>
                {tv("lastYear", { n: qq(d.lastYearMonth) })}{" "}
                {d.lastYearPct != null ? (
                  <b className={d.lastYearPct >= 0 ? "text-success" : "text-danger"}>
                    {d.lastYearPct > 0 ? "+" : ""}
                    {d.lastYearPct}%
                  </b>
                ) : null}
              </>
            ) : null
          }
        />
        <Kpi label={tv("kpiUsable")} value={qq(row.usable)} />
        <Kpi
          label={tv("kpiCover")}
          className={TONE_CARD[tone]}
          valueClass={TONE_TEXT[tone]}
          value={
            coverOverYear(row.coverDays)
              ? tv("coverYear")
              : row.coverDays != null
                ? tv("coverDays", { n: q(row.coverDays) })
                : tv("noSales")
          }
          sub={row.coverUntil && !coverOverYear(row.coverDays) ? tv("until", { date: dmy(row.coverUntil) }) : null}
        />
        <Kpi
          label={tv("kpiAdvice")}
          className="border-primary bg-primary-soft"
          valueClass="text-primary"
          value={row.orderQty > 0 ? qtyLabel(row.orderQty, row.orderBoxes) : tv("notNow")}
          sub={
            row.orderQty > 0
              ? row.orderBoxes != null && sc === 0
                ? t("pieces", { n: q(row.orderQty) })
                : null
              : d.nextOrderDate && d.nextOrderQty
                ? tv("nextOrder", { date: dmy(d.nextOrderDate).slice(0, 5), qty: qtyLabel(d.nextOrderQty, d.nextOrderBoxes) })
                : null
          }
        />
      </div>

      <div className={cn("grid gap-4", props.inPanel ? "" : "xl:grid-cols-[1.15fr_1fr]")}>
        <section className="min-w-0 rounded-card border border-border bg-surface">
          <h3 className="px-4 pt-3 pb-2 text-subtitle">{tv("suppliers")}</h3>
          {d.suppliers.length === 0 ? (
            <p className="px-4 pb-4 text-body text-text-secondary">{tv("noSuppliers", { n: d.supplierMonths })}</p>
          ) : (
            <div className="overflow-x-auto">
              <table className="w-full min-w-[560px] border-collapse text-table">
                <thead className="bg-table-header">
                  <tr className="border-y border-border">
                    <th className={`${th} text-left`}>{tv("supplier")}</th>
                    <th className={`${th} text-left`}>{tv("lastReceipt")}</th>
                    {costVisible ? <th className={`${th} text-right`}>{tv("price")}</th> : null}
                    <th className={`${th} text-right`}>{tv("qty")}</th>
                    <th className={`${th} text-right`}>{tv("total", { n: d.supplierMonths })}</th>
                    <th className={`${th} text-right`}>{tv("lead")}</th>
                  </tr>
                </thead>
                <tbody>
                  {d.suppliers.map((s) => (
                    <tr
                      key={s.supplierId}
                      className={cn("cursor-pointer border-b border-border hover:bg-background", s.cheapest ? "bg-success-bg" : "")}
                      onClick={() => router.push(`/receipts?supplierId=${s.supplierId}`)}
                    >
                      <td className="px-3 py-2.5">
                        <span className="font-semibold">{s.name}</span>
                        {s.cheapest ? (
                          <span className="ml-2 rounded-control bg-success-bg px-2 py-0.5 text-caption font-semibold whitespace-nowrap text-success">
                            {tv("cheapest")}
                          </span>
                        ) : null}
                      </td>
                      <td className="px-3 py-2.5 tabular-nums">{dmy(s.lastDate)}</td>
                      {costVisible ? (
                        <td className="px-3 py-2.5 text-right font-semibold tabular-nums">
                          {s.lastPrice ? formatMoney(s.lastPrice) : "—"}
                        </td>
                      ) : null}
                      <td className="px-3 py-2.5 text-right tabular-nums">{qq(s.lastQty)}</td>
                      <td className="px-3 py-2.5 text-right tabular-nums">{qq(s.totalQty)}</td>
                      <td className="px-3 py-2.5 text-right tabular-nums">{tv("leadDays", { n: s.leadDays })}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
          <p className="px-4 py-3 text-caption text-text-secondary">{costVisible ? tv("suppliersNote") : tv("suppliersNoteNoCost")}</p>
        </section>

        <section className="min-w-0 rounded-card border border-border bg-surface">
          <h3 className="px-4 pt-3 pb-2 text-subtitle">{tv("series")}</h3>
          {d.series.length === 0 ? (
            <p className="px-4 pb-4 text-body text-text-secondary">{tv("noSeries")}</p>
          ) : (
            <div className="overflow-x-auto">
              <table className="w-full min-w-[420px] border-collapse text-table">
                <thead className="bg-table-header">
                  <tr className="border-y border-border">
                    <th className={`${th} text-left`}>{tv("batch")}</th>
                    <th className={`${th} text-left`}>{tv("expiry")}</th>
                    <th className={`${th} text-right`}>{tv("onHand")}</th>
                    <th className={`${th} text-right`}>{tv("reserved")}</th>
                  </tr>
                </thead>
                <tbody>
                  {d.series.map((s) => {
                    const et = expiryTone(s.expiryDate, props.today, d.expiryWarnDays);
                    return (
                      <tr key={s.batchId} className={cn("border-b border-border", et === "danger" ? "bg-danger-bg" : "")}>
                        <td className="px-3 py-2.5 font-semibold">{s.number}</td>
                        <td className="px-3 py-2.5">
                          <span
                            className={cn(
                              "inline-flex items-center gap-1.5 rounded-control px-2.5 py-0.5 text-body font-semibold whitespace-nowrap",
                              TONE_PILL[et],
                            )}
                          >
                            <span aria-hidden className={cn("size-2 rounded-full", TONE_DOT[et])} />
                            {et === "success"
                              ? dmy(s.expiryDate)
                              : tv("months", { date: dmy(s.expiryDate), n: monthsLeft(s.expiryDate, props.today) })}
                          </span>
                        </td>
                        <td className="px-3 py-2.5 text-right tabular-nums">{qq(s.qty)}</td>
                        <td className="px-3 py-2.5 text-right tabular-nums">{qq(s.reserved)}</td>
                      </tr>
                    );
                  })}
                  <tr>
                    <td className="px-3 py-2.5 font-semibold" colSpan={2}>
                      {tv("sum")}
                    </td>
                    <td className="px-3 py-2.5 text-right font-semibold tabular-nums">{qq(seriesTotal)}</td>
                    <td className="px-3 py-2.5 text-right font-semibold tabular-nums">{qq(seriesReserved)}</td>
                  </tr>
                </tbody>
              </table>
            </div>
          )}
          <p className="px-4 py-3 text-caption text-text-secondary">{tv("fefo")}</p>
        </section>
      </div>

      {props.children(d)}
    </div>
  );
}
