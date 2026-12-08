"use client";

import { FileDown, Minus, PackageSearch, Plus, Printer, Trash2, TrendingDown, TrendingUp, X } from "lucide-react";
import { useTranslations } from "next-intl";
import { useMemo, useState, useSyncExternalStore, type ReactNode } from "react";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Drawer } from "@/components/ui/drawer";
import { Icon } from "@/components/ui/icon";
import { usePhone } from "@/components/ui/mobile-action-bar";
import { Select, type SelectOption } from "@/components/ui/select";
import { EmptyState, ErrorState, ForbiddenState, Skeleton } from "@/components/ui/system-states";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { can } from "@/features/auth/can";
import { useMe, useScopeBranchId } from "@/features/auth/session";
import { useDictionary } from "@/features/dictionaries/api";
import { searchProducts } from "@/features/prices/api";
import { searchSuppliers } from "@/features/receipts/api";
import { describeError } from "@/features/setup/form-error";
import { formatMoney, formatQuantity } from "@/lib/format";
import {
  AVGSALES_VIEW,
  downloadOrderList,
  PERIODS,
  useAvgSales,
  useAvgSalesDetail,
  type AvgFilter,
  type AvgPeriod,
  type AvgSalesRow,
} from "./api";
import {
  addToOrder,
  barHeights,
  boxesOf,
  formatDaily,
  levelTone,
  orderStorageKey,
  parseOrder,
  removeFromOrder,
  setOrderQty,
  type OrderItem,
} from "./logic";

const q = formatQuantity;

/** ISO sana → «13.12». */
function dayMonth(iso: string): string {
  const [, m, d] = iso.split("-");
  return `${d}.${m}`;
}

const TONE_ROW = { danger: "bg-danger-bg", warning: "bg-warning-bg", success: "", neutral: "" } as const;
const TONE_PILL = {
  danger: "bg-danger-bg text-danger",
  warning: "bg-warning-bg text-warning",
  success: "bg-success-bg text-success",
  neutral: "bg-background text-text-secondary",
} as const;
const TONE_DOT = { danger: "bg-danger", warning: "bg-warning", success: "bg-success", neutral: "bg-text-disabled" } as const;

const ORDER_EVENT = "yuzplus:avg-sales-order";

function subscribeOrder(cb: () => void): () => void {
  window.addEventListener("storage", cb);
  window.addEventListener(ORDER_EVENT, cb);
  return () => {
    window.removeEventListener("storage", cb);
    window.removeEventListener(ORDER_EVENT, cb);
  };
}

function readRaw(key: string): string | null {
  try {
    return window.localStorage.getItem(key);
  } catch {
    return null;
  }
}

function writeOrder(key: string, list: OrderItem[]) {
  try {
    window.localStorage.setItem(key, JSON.stringify(list));
  } catch {
    /* saqlab boʻlmasa ham sahifa ishlayveradi */
  }
  window.dispatchEvent(new Event(ORDER_EVENT));
}

/** Buyurtma roʻyxati — brauzerda (filial boʻyicha), server render'da boʻsh. */
function useOrder(branchId: number | null): [OrderItem[], (next: OrderItem[]) => void] {
  const key = orderStorageKey(branchId);
  const raw = useSyncExternalStore(
    subscribeOrder,
    () => readRaw(key),
    () => null,
  );
  const items = useMemo(() => parseOrder(raw), [raw]);
  return [items, (next) => writeOrder(key, next)];
}

/**
 * T8-4 «Oʻrtacha sotuv» (Ombor guruhi; design/takliflar-0812/ortacha-sotuv*): har dori boʻyicha kunlik/haftalik/oylik oʻrtacha,
 * 12 haftalik grafik, omborda / yoʻlda, necha kunga yetadi va buyurtma tavsiyasi. Telefonda jadval kartalarga aylanadi.
 */
export function AvgSalesPage() {
  const t = useTranslations("avgSales");
  const me = useMe();
  const scope = useScopeBranchId();
  const phone = usePhone();
  const [base, setF] = useState<Omit<AvgFilter, "branchId">>({
    period: "M3",
    reserveDays: 30,
    productIds: [],
    manufacturerIds: [],
    supplierId: null,
  });
  const f: AvgFilter = { ...base, branchId: scope };
  const [picked, setPicked] = useState<string[]>([]);
  const [supplier, setSupplier] = useState<string | null>(null);
  const [reserveText, setReserveText] = useState("30");
  const [openId, setOpenId] = useState<number | null>(null);
  const [showFilters, setShowFilters] = useState(false);
  const [order, updateOrder] = useOrder(scope);
  const [exporting, setExporting] = useState(false);
  const makers = useDictionary("MANUFACTURER");

  // Hisob filial boʻyicha: barcha filiallar koʻrinishida (oʻz filiali yoʻq xodim) — avval filial tanlanadi
  const needBranch = scope == null && !!me.data && me.data.branchId == null;
  const list = useAvgSales(f, !!me.data && !needBranch);
  if (me.data && !can(me.data, AVGSALES_VIEW)) return <ForbiddenState />;

  function add(row: AvgSalesRow, qty?: number) {
    updateOrder(addToOrder(order, row, qty));
    toast({ tone: "success", title: t("added", { name: row.name }) });
  }
  function pick(values: string[]) {
    setPicked(values);
    setF((x) => ({
      ...x,
      productIds: values.filter((v) => v.startsWith("p:")).map((v) => Number(v.slice(2))),
      manufacturerIds: values.filter((v) => v.startsWith("m:")).map((v) => Number(v.slice(2))),
    }));
  }
  function reserve(text: string) {
    const digits = text.replace(/\D/g, "").slice(0, 3);
    setReserveText(digits);
    const n = Number(digits);
    if (digits !== "" && n >= 0 && n <= 365) setF((x) => ({ ...x, reserveDays: n }));
  }
  async function exportExcel() {
    setExporting(true);
    try {
      await downloadOrderList(
        f.branchId,
        order.filter((x) => x.qty > 0).map((x) => ({ productId: x.productId, qty: x.qty })),
      );
    } catch {
      toast({ tone: "danger", title: t("order.excelError") });
    } finally {
      setExporting(false);
    }
  }

  const loadPicks = async (text: string): Promise<SelectOption[]> => {
    const needle = text.trim().toLowerCase();
    const ms = (makers.data ?? [])
      .filter((m) => m.active && (needle === "" || m.name.toLowerCase().includes(needle)))
      .slice(0, 8)
      .map((m) => ({ value: `m:${m.id}`, label: m.name, group: t("filter.manufacturerGroup") }));
    const ps = needle.length >= 2 ? await searchProducts(text) : [];
    return [...ms, ...ps.map((p) => ({ ...p, value: `p:${p.value}`, group: t("filter.productGroup") }))];
  };

  const d = list.data;
  const rows = d?.rows ?? [];
  const inOrder = new Set(order.map((x) => x.productId));
  const periodOptions = PERIODS.map((p) => ({ value: p, label: t(`period.${p}`) }));
  const errorMessage = list.error ? describeError(list.error).message : null;

  const filters = (
    <div className="grid gap-3 border-b border-border px-5 py-4 sm:grid-cols-[minmax(220px,2fr)_minmax(160px,1fr)_minmax(150px,1fr)_190px_auto] sm:items-end">
      <Select
        multiple
        label={t("filter.products")}
        value={picked}
        onChange={pick}
        options={[]}
        loadOptions={loadPicks}
        placeholder={t("filter.productsPlaceholder")}
      />
      <Select
        label={t("filter.supplier")}
        value={supplier}
        onChange={(v) => {
          setSupplier(v);
          setF((x) => ({ ...x, supplierId: v ? Number(v) : null }));
        }}
        options={[]}
        loadOptions={searchSuppliers}
        placeholder={t("filter.allSuppliers")}
      />
      <Select
        label={t("filter.period")}
        value={f.period}
        onChange={(v) => setF((x) => ({ ...x, period: (v ?? "M3") as AvgPeriod }))}
        options={periodOptions}
      />
      <TextField label={t("filter.reserve")} value={reserveText} onChange={reserve} suffix={t("days")} />
      <Button variant="secondary" icon={FileDown} onClick={() => void exportExcel()} loading={exporting} disabled={order.length === 0}>
        {t("order.excel")}
      </Button>
    </div>
  );

  return (
    <div className="flex flex-col gap-5">
      <section className="overflow-hidden rounded-lg border border-border bg-surface shadow-sm">
        <div className="flex items-center justify-between gap-3 bg-brand-900 px-5 py-3 text-white">
          <h1 className="text-base font-semibold">{t("header")}</h1>
          <span className="text-sm font-semibold">{d?.branchName ?? ""}</span>
        </div>
        {phone ? (
          <div className="border-b border-border px-4 py-2">
            <Button variant="tertiary" onClick={() => setShowFilters((s) => !s)}>
              {showFilters ? t("filter.hide") : t("filter.show")}
            </Button>
          </div>
        ) : null}
        {!phone || showFilters ? filters : null}
        {needBranch ? (
          <EmptyState icon={PackageSearch} title={t("pickBranch.title")} description={t("pickBranch.description")} />
        ) : list.isPending ? (
          <div className="flex flex-col gap-2 p-5">
            {[0, 1, 2, 3].map((i) => (
              <Skeleton key={i} className="h-12 w-full" />
            ))}
          </div>
        ) : list.isError ? (
          <ErrorState title={t("error")} description={errorMessage ?? undefined} onRetry={() => void list.refetch()} />
        ) : rows.length === 0 ? (
          <EmptyState icon={PackageSearch} title={t("empty.title")} description={t("empty.description")} />
        ) : phone ? (
          <ul className="flex flex-col gap-3 p-3">
            {rows.map((r) => (
              <PhoneCard
                key={r.productId}
                row={r}
                inList={inOrder.has(r.productId)}
                onOpen={() => setOpenId(r.productId)}
                onAdd={() => add(r)}
              />
            ))}
          </ul>
        ) : (
          <DesktopTable rows={rows} onOpen={(id) => setOpenId(id)} />
        )}
        {d?.truncated ? (
          <div className="px-5 pt-3">
            <Alert tone="info" title={t("truncatedTitle")}>
              {t("truncated")}
            </Alert>
          </div>
        ) : null}
        <p className="px-5 py-3 text-sm text-text-secondary">{t("legend")}</p>
      </section>

      <OrderList
        items={order}
        branchName={d?.branchName ?? ""}
        exporting={exporting}
        onQty={(id, n) => updateOrder(setOrderQty(order, id, n))}
        onRemove={(id) => updateOrder(removeFromOrder(order, id))}
        onClear={() => updateOrder([])}
        onExcel={() => void exportExcel()}
      />

      <DetailDrawer productId={openId} filter={f} onClose={() => setOpenId(null)} onAdd={(row, qty) => add(row, qty)} />
    </div>
  );
}

function CoverPill({ row }: { row: AvgSalesRow }) {
  const t = useTranslations("avgSales");
  const tone = levelTone(row.level);
  return (
    <span
      className={`inline-flex items-center gap-1.5 rounded-full px-2.5 py-0.5 text-sm font-semibold whitespace-nowrap ${TONE_PILL[tone]}`}
    >
      <span aria-hidden className={`size-2 rounded-full ${TONE_DOT[tone]}`} />
      {row.coverDays != null && row.coverUntil ? t("cover", { days: q(row.coverDays), date: dayMonth(row.coverUntil) }) : t("noSales")}
    </span>
  );
}

function Trend({ pct }: { pct: number | null | undefined }) {
  const t = useTranslations("avgSales");
  if (pct == null) return null;
  const icon = pct > 0 ? TrendingUp : pct < 0 ? TrendingDown : Minus;
  const tone = pct > 0 ? "text-success" : pct < 0 ? "text-danger" : "text-text-secondary";
  return (
    <span className={`inline-flex items-center gap-1 text-sm font-semibold ${tone}`} aria-label={t("trend", { pct })}>
      <Icon icon={icon} />
      {Math.abs(pct)}%
    </span>
  );
}

function Spark({ weeks, stockout }: { weeks: number[]; stockout: boolean[] }) {
  const h = barHeights(weeks);
  return (
    <span aria-hidden className="inline-flex h-7 items-end gap-0.5">
      {h.map((v, i) => (
        <span
          key={i}
          className={`w-1.5 rounded-sm ${stockout[i] ? "border border-dashed border-text-disabled bg-background" : "bg-primary-button"}`}
          style={{ height: `${Math.max(v, stockout[i] ? 30 : 0)}%` }}
        />
      ))}
    </span>
  );
}

function OrderCell({ row }: { row: AvgSalesRow }) {
  const t = useTranslations("avgSales");
  if (row.orderQty <= 0)
    return (
      <div className="text-right text-text-secondary">
        <div>{t("notNeeded")}</div>
        <div className="text-xs">{t("surplus", { n: q(row.surplus) })}</div>
      </div>
    );
  return (
    <div className="text-right">
      <div className="text-lg font-bold text-text-primary">{q(row.orderQty)}</div>
      {row.orderBoxes != null ? <div className="text-xs text-text-secondary">{t("boxes", { n: q(row.orderBoxes) })}</div> : null}
    </div>
  );
}

function ProductCell({ row }: { row: AvgSalesRow }) {
  const t = useTranslations("avgSales");
  const sub = [row.supplier ?? row.manufacturer, row.boxQty && row.boxQty > 1 ? t("perBox", { n: q(row.boxQty) }) : null]
    .filter(Boolean)
    .join(" · ");
  return (
    <>
      <div className="font-semibold text-text-primary">{row.name}</div>
      {sub ? <div className="text-sm text-text-secondary">{sub}</div> : null}
    </>
  );
}

function DesktopTable({ rows, onOpen }: { rows: AvgSalesRow[]; onOpen: (id: number) => void }) {
  const t = useTranslations("avgSales");
  const th = "px-3 py-2 text-sm font-semibold text-text-secondary";
  return (
    <div className="overflow-x-auto">
      <table className="w-full min-w-[1000px] border-collapse">
        <thead className="bg-table-header">
          <tr className="border-b border-border">
            <th className={`${th} text-left`}>{t("col.product")}</th>
            <th className={`${th} text-right`}>{t("col.daily")}</th>
            <th className={`${th} text-right`}>{t("col.weekly")}</th>
            <th className={`${th} text-right`}>{t("col.monthly")}</th>
            <th className={`${th} text-left`}>{t("col.weeks")}</th>
            <th className={`${th} text-right`}>{t("col.onHand")}</th>
            <th className={`${th} text-right`}>{t("col.inTransit")}</th>
            <th className={`${th} text-left`}>{t("col.cover")}</th>
            <th className={`${th} text-right`}>{t("col.order")}</th>
          </tr>
        </thead>
        <tbody>
          {rows.map((r) => (
            <tr key={r.productId} className={`border-b border-border ${TONE_ROW[levelTone(r.level)]}`}>
              <td className="px-3 py-2.5">
                <button type="button" className="text-left hover:underline" onClick={() => onOpen(r.productId)}>
                  <ProductCell row={r} />
                </button>
              </td>
              <td className="px-3 py-2.5 text-right tabular-nums">{formatDaily(r.daily)}</td>
              <td className="px-3 py-2.5 text-right tabular-nums">{q(r.weekly)}</td>
              <td className="px-3 py-2.5 text-right tabular-nums">{q(r.monthly)}</td>
              <td className="px-3 py-2.5">
                <span className="inline-flex items-end gap-2">
                  <Spark weeks={r.weeks} stockout={r.stockoutWeeks} />
                  <Trend pct={r.trendPct} />
                </span>
              </td>
              <td className="px-3 py-2.5 text-right tabular-nums">{q(r.onHand)}</td>
              <td className="px-3 py-2.5 text-right tabular-nums">{q(r.inTransit)}</td>
              <td className="px-3 py-2.5">
                <CoverPill row={r} />
              </td>
              <td className="px-3 py-2.5">
                <OrderCell row={r} />
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

function PhoneCard({ row, inList, onOpen, onAdd }: { row: AvgSalesRow; inList: boolean; onOpen: () => void; onAdd: () => void }) {
  const t = useTranslations("avgSales");
  const qty =
    row.orderQty > 0 ? (row.orderBoxes != null ? t("boxes", { n: q(row.orderBoxes) }) : t("pieces", { n: q(row.orderQty) })) : null;
  return (
    <li className={`rounded-lg border border-border p-3 ${TONE_ROW[levelTone(row.level)] || "bg-surface"}`}>
      <button type="button" className="w-full text-left" onClick={onOpen}>
        <ProductCell row={row} />
        <div className="mt-2 flex flex-wrap items-center gap-2 text-sm">
          <span className="text-text-secondary">{t("perDay", { n: formatDaily(row.daily) })}</span>
          <CoverPill row={row} />
        </div>
      </button>
      <div className="mt-3 flex items-center justify-between gap-2">
        <span className="font-semibold">
          {qty ? t("mobileOrder", { qty }) : `${t("notNeeded")} · ${t("surplus", { n: q(row.surplus) })}`}
        </span>
        <Button size="lg" variant="secondary" icon={Plus} onClick={onAdd} disabled={inList}>
          {inList ? t("inList") : t("add")}
        </Button>
      </div>
    </li>
  );
}

function OrderList(props: {
  items: OrderItem[];
  branchName: string;
  exporting: boolean;
  onQty: (id: number, n: number) => void;
  onRemove: (id: number) => void;
  onClear: () => void;
  onExcel: () => void;
}) {
  const t = useTranslations("avgSales");
  const { items } = props;

  function print() {
    const esc = (s: string) => s.replace(/[&<>"]/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" })[c] ?? c);
    const today = new Date().toLocaleDateString("ru-RU", { timeZone: "Asia/Tashkent" });
    const body = items
      .map((x, i) => {
        const b = boxesOf(x.qty, x.boxQty);
        return `<tr><td>${i + 1}</td><td>${esc(x.name)}</td><td>${esc(x.supplier ?? "")}</td><td style="text-align:right">${esc(q(x.qty))}</td><td style="text-align:right">${b ?? ""}</td></tr>`;
      })
      .join("");
    const w = window.open("", "_blank");
    if (!w) return;
    w.document.write(
      `<!doctype html><html><head><meta charset="utf-8"><title>${esc(t("order.title"))}</title><style>body{font-family:Arial,sans-serif;padding:24px}table{border-collapse:collapse;width:100%}td,th{border:1px solid #999;padding:6px 8px;font-size:13px}th{text-align:left}</style></head><body><h2>${esc(
        t("order.printTitle", { branch: props.branchName, date: today }),
      )}</h2><table><thead><tr><th>${esc(t("order.no"))}</th><th>${esc(t("col.product"))}</th><th>${esc(t("filter.supplier"))}</th><th>${esc(
        t("order.qty"),
      )}</th><th>${esc(t("order.boxesCol"))}</th></tr></thead><tbody>${body}</tbody></table></body></html>`,
    );
    w.document.close();
    w.focus();
    w.print();
  }

  return (
    <section className="rounded-lg border border-border bg-surface p-5 shadow-sm">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <h2 className="text-base font-semibold">
          {t("order.title")}
          {items.length > 0 ? (
            <span className="ml-2 text-sm font-normal text-text-secondary">{t("order.count", { n: items.length })}</span>
          ) : null}
        </h2>
        {items.length > 0 ? (
          <div className="flex flex-wrap gap-2">
            <Button variant="tertiary" icon={Trash2} onClick={props.onClear}>
              {t("order.clear")}
            </Button>
            <Button variant="secondary" icon={Printer} onClick={print}>
              {t("order.print")}
            </Button>
            <Button variant="secondary" icon={FileDown} onClick={props.onExcel} loading={props.exporting}>
              {t("order.excel")}
            </Button>
          </div>
        ) : null}
      </div>
      {items.length === 0 ? (
        <p className="mt-3 text-sm text-text-secondary">{t("order.empty")}</p>
      ) : (
        <ul className="mt-3 divide-y divide-border">
          {items.map((x) => {
            const b = boxesOf(x.qty, x.boxQty);
            return (
              <li key={x.productId} className="flex flex-wrap items-center gap-3 py-2">
                <div className="min-w-48 flex-1">
                  <div className="font-medium">{x.name}</div>
                  {x.supplier ? <div className="text-sm text-text-secondary">{x.supplier}</div> : null}
                </div>
                <div className="w-32">
                  <TextField
                    label={t("order.qty")}
                    value={String(x.qty)}
                    onChange={(v) => props.onQty(x.productId, Number(v.replace(/\D/g, "") || "0"))}
                    size="sm"
                  />
                </div>
                <span className="w-20 text-sm text-text-secondary">{b != null ? t("boxes", { n: q(b) }) : ""}</span>
                <Button variant="icon" icon={X} aria-label={t("order.remove")} onClick={() => props.onRemove(x.productId)} />
              </li>
            );
          })}
        </ul>
      )}
    </section>
  );
}

function Kpi({ label, value, sub }: { label: string; value: string; sub?: ReactNode }) {
  return (
    <div className="rounded-lg border border-border bg-surface p-3">
      <div className="text-sm text-text-secondary">{label}</div>
      <div className="text-2xl font-bold tabular-nums">{value}</div>
      {sub}
    </div>
  );
}

type DetailProps = {
  productId: number | null;
  filter: AvgFilter;
  onClose: () => void;
  onAdd: (row: AvgSalesRow, qty?: number) => void;
};

function DetailDrawer(props: DetailProps) {
  const detail = useAvgSalesDetail(props.productId, props.filter);
  const row = detail.data?.row;
  return (
    <Drawer
      open={props.productId !== null}
      onClose={props.onClose}
      size="lg"
      title={row?.name ?? ""}
      subtitle={row?.supplier ?? row?.manufacturer ?? undefined}
    >
      <DetailBody key={props.productId ?? 0} {...props} detail={detail} />
    </Drawer>
  );
}

function DetailBody(props: DetailProps & { detail: ReturnType<typeof useAvgSalesDetail> }) {
  const t = useTranslations("avgSales");
  const { detail } = props;
  const [editing, setEditing] = useState(false);
  const [qtyText, setQtyText] = useState("");
  const d = detail.data;
  const row = d?.row;
  const heights = useMemo(() => barHeights(row?.weeks ?? []), [row]);
  const b = (chunks: ReactNode) => <b>{chunks}</b>;

  const total = row ? row.leadDays + props.filter.reserveDays : 0;
  const have = row ? row.usable + row.inTransit : 0;
  const stockoutIdx = row ? row.stockoutWeeks.findIndex(Boolean) : -1;

  return (
    <>
      {detail.isPending ? (
        <div className="flex flex-col gap-3">
          <Skeleton className="h-20 w-full" />
          <Skeleton className="h-48 w-full" />
        </div>
      ) : detail.isError || !d || !row ? (
        <ErrorState title={t("error")} onRetry={() => void detail.refetch()} />
      ) : (
        <div className="flex flex-col gap-5">
          <div className="grid grid-cols-2 gap-3 sm:grid-cols-4">
            <Kpi label={t("detail.daily")} value={formatDaily(row.daily)} />
            <Kpi label={t("detail.weekly")} value={q(row.weekly)} />
            <Kpi label={t("detail.monthly")} value={q(row.monthly)} />
            <Kpi
              label={t("detail.lastYear")}
              value={q(d.lastYearMonth)}
              sub={
                d.lastYearPct != null ? (
                  <div className={`text-sm font-semibold ${d.lastYearPct >= 0 ? "text-success" : "text-danger"}`}>
                    {t("detail.lastYearPct", { pct: `${d.lastYearPct > 0 ? "+" : ""}${d.lastYearPct}` })}
                  </div>
                ) : null
              }
            />
          </div>

          <div>
            <div className="mb-2 text-sm text-text-secondary">{t("detail.chart")}</div>
            <div className="flex h-40 items-end gap-1.5" role="img" aria-label={t("detail.chart")}>
              {heights.map((h, i) => (
                <div
                  key={i}
                  title={`${dayMonth(d.weekStarts[i] ?? "")}: ${q(row.weeks[i] ?? 0)}`}
                  className={`flex-1 rounded-t ${
                    row.stockoutWeeks[i]
                      ? "border border-dashed border-text-disabled bg-background"
                      : i >= heights.length - 3
                        ? "bg-primary-button"
                        : "bg-primary-soft"
                  }`}
                  style={{ height: `${row.stockoutWeeks[i] ? 25 : Math.max(h, 2)}%` }}
                />
              ))}
            </div>
            <div className="mt-1 flex justify-between gap-2 text-xs text-text-secondary">
              <span>{dayMonth(d.weekStarts[0] ?? "")}</span>
              {stockoutIdx >= 0 ? (
                <span>{t.rich("detail.stockoutWeek", { date: dayMonth(d.weekStarts[stockoutIdx] ?? ""), b })}</span>
              ) : null}
              <span>{t("detail.thisWeek")}</span>
            </div>
          </div>

          <p className="text-sm">
            <b>{t("detail.customers")}</b>{" "}
            {d.topCustomers.length === 0
              ? t("detail.noCustomers")
              : d.topCustomers
                  .map((c) => `${c.customerId == null ? t("detail.others", { n: d.otherCustomers }) : c.name} — ${c.sharePct}%`)
                  .join(" · ")}
          </p>

          <section className="rounded-lg border border-border">
            <h3 className="rounded-t-lg bg-brand-900 px-4 py-2.5 text-sm font-semibold text-white">
              {row.orderQty > 0 ? t("detail.why", { qty: q(row.orderQty) }) : t("detail.whyNone")}
            </h3>
            <ol className="flex flex-col gap-3 p-4 text-sm">
              <Step n={1}>
                {t.rich("detail.step1", { daily: formatDaily(row.daily), period: t(`periodLower.${props.filter.period}`), b })}
              </Step>
              <Step n={2}>
                {t.rich("detail.step2", {
                  lead: row.leadDays,
                  reserve: props.filter.reserveDays,
                  total,
                  daily: formatDaily(row.daily),
                  need: q(row.need),
                  b,
                })}
              </Step>
              <Step n={3}>
                {t.rich("detail.step3", {
                  onHand: q(row.onHand),
                  inTransit: q(row.inTransit),
                  reserved: q(row.reserved),
                  usable: q(row.usable),
                  b,
                })}
              </Step>
              <Step n={4}>
                {row.orderQty <= 0
                  ? t.rich("detail.step4None", { need: q(row.need), have: q(have), surplus: q(row.surplus), b })
                  : row.orderBoxes != null && row.boxQty != null
                    ? t.rich("detail.step4", {
                        need: q(row.need),
                        have: q(have),
                        diff: q(row.need - have),
                        box: q(row.boxQty),
                        boxes: q(row.orderBoxes),
                        b,
                      })
                    : t.rich("detail.step4NoBox", { need: q(row.need), have: q(have), diff: q(row.need - have), b })}
              </Step>
            </ol>
            <div className="m-4 mt-0 flex flex-wrap items-center justify-between gap-3 rounded-lg border border-primary bg-primary-soft p-4">
              <div>
                <div className="text-sm text-text-secondary">{t("detail.recommendation")}</div>
                <div className="text-2xl font-bold">
                  {row.orderQty > 0
                    ? row.orderBoxes != null
                      ? `${t("boxes", { n: q(row.orderBoxes) })} · ${t("pieces", { n: q(row.orderQty) })}`
                      : t("pieces", { n: q(row.orderQty) })
                    : t("notNeeded")}
                </div>
                {d.estimate ? (
                  <div className="text-sm text-text-secondary">{t("detail.estimate", { sum: formatMoney(d.estimate) })}</div>
                ) : null}
              </div>
              <div className="flex flex-col gap-2">
                {editing ? (
                  <TextField
                    label={t("detail.qtyLabel")}
                    value={qtyText}
                    onChange={(v) => setQtyText(v.replace(/\D/g, "").slice(0, 7))}
                    size="sm"
                  />
                ) : null}
                <Button
                  icon={Plus}
                  onClick={() => {
                    const n = Number(qtyText);
                    props.onAdd(row, editing && n > 0 ? n : undefined);
                  }}
                >
                  {t("add")}
                </Button>
                {!editing ? (
                  <Button
                    variant="secondary"
                    onClick={() => {
                      setQtyText(String(row.orderQty));
                      setEditing(true);
                    }}
                  >
                    {t("detail.changeQty")}
                  </Button>
                ) : null}
              </div>
            </div>
            <p className="px-4 pb-4 text-xs text-text-secondary">{t("detail.hint")}</p>
          </section>
        </div>
      )}
    </>
  );
}

function Step({ n, children }: { n: number; children: ReactNode }) {
  return (
    <li className="flex gap-3">
      <span className="flex size-7 shrink-0 items-center justify-center rounded-full bg-primary-button text-sm font-semibold text-white">
        {n}
      </span>
      <span className="pt-0.5">{children}</span>
    </li>
  );
}
