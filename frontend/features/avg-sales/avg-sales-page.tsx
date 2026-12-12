"use client";

import { useQuery } from "@tanstack/react-query";
import {
  CircleAlert,
  CircleCheck,
  FileDown,
  Minus,
  PackageSearch,
  Plus,
  Printer,
  Trash2,
  TrendingDown,
  TrendingUp,
  TriangleAlert,
  X,
} from "lucide-react";
import { useTranslations } from "next-intl";
import { usePathname, useRouter, useSearchParams } from "next/navigation";
import { useMemo, useState, useSyncExternalStore, type ReactNode } from "react";
import { Alert } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Icon } from "@/components/ui/icon";
import { usePhone } from "@/components/ui/mobile-action-bar";
import { Select, type SelectOption } from "@/components/ui/select";
import { EmptyState, ErrorState, ForbiddenState, Skeleton } from "@/components/ui/system-states";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { can } from "@/features/auth/can";
import { useMe, useScopeBranchId } from "@/features/auth/session";
import { useDictionary } from "@/features/dictionaries/api";
import { searchSuppliers } from "@/features/receipts/api";
import { describeError } from "@/features/setup/form-error";
import { api, unwrap } from "@/lib/api/client";
import { formatMoney, formatQuantity } from "@/lib/format";
import {
  AVGSALES_VIEW,
  downloadOrderList,
  PERIODS,
  useAvgSales,
  type AvgFilter,
  type AvgCheapest,
  type AvgPeriod,
  type AvgSalesDetail,
  type AvgSalesRow,
  type AvgSearchHit,
} from "./api";
import {
  addToOrder,
  barHeights,
  boxesOf,
  coverOverYear,
  formatDaily,
  levelTone,
  orderStorageKey,
  parseOrder,
  parseSelection,
  removeFromOrder,
  setOrderQty,
  type OrderItem,
} from "./logic";
import { ProductView } from "./product-view";
import { AvgSearchBox } from "./search-box";

const q = formatQuantity;

/** ISO sana → «13.12». */
function dayMonth(iso: string): string {
  const [, m, d] = iso.split("-");
  return `${d}.${m}`;
}

const TONE_ROW = { danger: "bg-danger-bg", warning: "bg-warning-bg", success: "", neutral: "" } as const;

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
  const params = useSearchParams();
  const router = useRouter();
  const pathname = usePathname();
  // T9: ?product=ID — bitta dori, ?products=1,2 — solishtirish (URL da saqlanadi)
  const sel = parseSelection(params.get("product"), params.get("products"));
  const [names, setNames] = useState<Record<number, string>>({});
  const f: AvgFilter = { ...base, branchId: scope, productIds: sel.multi };
  const [picked, setPicked] = useState<string[]>([]);
  const [today] = useState(() => new Date().toLocaleDateString("sv-SE", { timeZone: "Asia/Tashkent" }));
  const [supplier, setSupplier] = useState<string | null>(null);
  const [reserveText, setReserveText] = useState("30");
  const [showFilters, setShowFilters] = useState(false);
  const [order, updateOrder] = useOrder(scope);
  const [exporting, setExporting] = useState(false);
  const makers = useDictionary("MANUFACTURER");

  // Q12-5: standart davr va zaxira kunlari — Sozlamalar → Ombor (bir marta olinadi, keyin foydalanuvchi oʻzgartiradi)
  const defaults = useQuery({
    queryKey: ["avg-sales", "defaults"],
    queryFn: () => unwrap(api.GET("/api/avg-sales/defaults")),
    staleTime: Infinity,
    enabled: can(me.data, AVGSALES_VIEW),
  });
  const [adopted, setAdopted] = useState(false);
  if (defaults.data && !adopted) {
    const d = defaults.data;
    setAdopted(true);
    setF((x) => ({ ...x, period: d.period, reserveDays: d.reserveDays }));
    setReserveText(String(d.reserveDays));
  }
  const ready = adopted || defaults.isError;

  // Hisob filial boʻyicha: barcha filiallar koʻrinishida (oʻz filiali yoʻq xodim) — avval filial tanlanadi
  const needBranch = scope == null && !!me.data && me.data.branchId == null;
  const list = useAvgSales(f, !!me.data && !needBranch && sel.single == null && ready);
  if (me.data && !can(me.data, AVGSALES_VIEW)) return <ForbiddenState />;

  function add(row: AvgSalesRow, qty?: number) {
    updateOrder(addToOrder(order, row, qty));
    toast({ tone: "success", title: t("added", { name: row.name }) });
  }
  function pick(values: string[]) {
    setPicked(values);
    setF((x) => ({ ...x, manufacturerIds: values.map((v) => Number(v)) }));
  }
  function go(next: { product?: number | null; products?: number[] }) {
    const u = new URLSearchParams();
    if (next.product) u.set("product", String(next.product));
    else if (next.products && next.products.length > 0) u.set("products", next.products.join(","));
    const qs = u.toString();
    router.push(qs ? `${pathname}?${qs}` : pathname, { scroll: false });
  }
  function openOne(id: number) {
    go({ product: id });
  }
  function toggle(hit: AvgSearchHit) {
    setNames((n) => ({ ...n, [hit.productId]: hit.name }));
    const cur = sel.single ? [sel.single] : sel.multi;
    go({ products: cur.includes(hit.productId) ? cur.filter((x) => x !== hit.productId) : [...cur, hit.productId] });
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
    return (makers.data ?? [])
      .filter((m) => m.active && (needle === "" || m.name.toLowerCase().includes(needle)))
      .slice(0, 20)
      .map((m) => ({ value: String(m.id), label: m.name }));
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
        label={t("v2.manufacturer")}
        value={picked}
        onChange={pick}
        options={[]}
        loadOptions={loadPicks}
        placeholder={t("v2.allManufacturers")}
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
    <div className="flex flex-col gap-4" data-testid="avg-sales-page">
      <div className="flex flex-wrap items-baseline justify-between gap-x-4 gap-y-1">
        <h1 className="text-page-title">{t("header")}</h1>
        {d?.branchName ? <span className="text-body text-text-secondary">{d.branchName}</span> : null}
      </div>
      <section className="overflow-hidden rounded-card border border-border bg-surface">
        <div className="border-b border-border px-4 py-4 sm:px-5">
          <AvgSearchBox
            branchId={f.branchId}
            enabled={!!me.data && !needBranch}
            picked={sel.single ? [sel.single] : sel.multi}
            onOpen={(h) => openOne(h.productId)}
            onToggle={toggle}
          />
        </div>
        {sel.single != null && !needBranch ? (
          <ProductView productId={sel.single} filter={f} today={today} onAdd={(row, n) => add(row, n)}>
            {(detail) => <DetailBody detail={detail} filter={f} onAdd={(row, n) => add(row, n)} />}
          </ProductView>
        ) : null}
        {sel.multi.length > 0 ? (
          <div
            className="flex flex-wrap items-center justify-between gap-2 border-b border-border bg-background px-5 py-2.5"
            data-testid="avg-multi-bar"
          >
            <span className="text-body font-medium">{t("v2.multi.title", { n: sel.multi.length })}</span>
            <span className="flex flex-wrap gap-2">
              {sel.multi.map((id) => {
                const name = rows.find((r) => r.productId === id)?.name ?? names[id] ?? `#${id}`;
                return (
                  <button
                    key={id}
                    type="button"
                    className="inline-flex h-7 items-center gap-1 rounded-control border border-border bg-surface px-2 text-caption font-medium hover:bg-primary-soft"
                    aria-label={t("v2.multi.remove", { name })}
                    onClick={() => go({ products: sel.multi.filter((x) => x !== id) })}
                  >
                    {name}
                    <X size={14} strokeWidth={1.5} aria-hidden />
                  </button>
                );
              })}
              <button type="button" className="text-body text-link hover:underline" onClick={() => go({})}>
                {t("v2.multi.clear")}
              </button>
            </span>
          </div>
        ) : null}
        {sel.single != null ? null : phone ? (
          <div className="border-b border-border px-4 py-2">
            <Button variant="tertiary" onClick={() => setShowFilters((s) => !s)}>
              {showFilters ? t("filter.hide") : t("filter.show")}
            </Button>
          </div>
        ) : null}
        {sel.single != null ? null : !phone || showFilters ? filters : null}
        {sel.single != null ? null : needBranch ? (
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
                onOpen={() => openOne(r.productId)}
                onAdd={() => add(r)}
              />
            ))}
          </ul>
        ) : (
          <DesktopTable rows={rows} onOpen={openOne} cheapest={sel.multi.length > 0 ? (d?.cheapest ?? []) : null} />
        )}
        {sel.single == null && d?.truncated ? (
          <div className="px-5 pt-3">
            <Alert tone="info" title={t("truncatedTitle")}>
              {t("truncated")}
            </Alert>
          </div>
        ) : null}
        {sel.single == null ? <p className="px-5 py-3 text-body text-text-secondary">{t("legend")}</p> : null}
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
    </div>
  );
}

const TONE_ICON = { danger: CircleAlert, warning: TriangleAlert, success: CircleCheck, neutral: Minus } as const;

/** «Necha kunga yetadi»: holat = ikonka + soʻz + rang (Badge); 365 kundan oshsa — «1 yildan ortiq» (OS3). */
function CoverPill({ row }: { row: AvgSalesRow }) {
  const t = useTranslations("avgSales");
  const tone = levelTone(row.level);
  return (
    <Badge tone={tone} icon={TONE_ICON[tone]}>
      {coverOverYear(row.coverDays)
        ? t("coverYear")
        : row.coverDays != null && row.coverUntil
          ? t("cover", { days: q(row.coverDays), date: dayMonth(row.coverUntil) })
          : t("noSales")}
    </Badge>
  );
}

function Trend({ pct }: { pct: number | null | undefined }) {
  const t = useTranslations("avgSales");
  if (pct == null) return null;
  const icon = pct > 0 ? TrendingUp : pct < 0 ? TrendingDown : Minus;
  const tone = pct > 0 ? "text-success" : pct < 0 ? "text-danger" : "text-text-secondary";
  return (
    <span className={`inline-flex items-center gap-1 text-body font-semibold ${tone}`} aria-label={t("trend", { pct })}>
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
        <div className="text-caption">{t("surplus", { n: q(row.surplus) })}</div>
      </div>
    );
  return (
    <div className="text-right">
      <div className="text-subtitle tabular-nums text-text-primary">{q(row.orderQty)}</div>
      {row.orderBoxes != null ? <div className="text-caption text-text-secondary">{t("boxes", { n: q(row.orderBoxes) })}</div> : null}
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
      {sub ? <div className="text-caption text-text-secondary">{sub}</div> : null}
    </>
  );
}

function DesktopTable({ rows, onOpen, cheapest }: { rows: AvgSalesRow[]; onOpen: (id: number) => void; cheapest: AvgCheapest[] | null }) {
  const t = useTranslations("avgSales");
  const best = new Map((cheapest ?? []).map((c) => [c.productId, c]));
  const th = "h-10 px-3 font-medium whitespace-nowrap text-text-secondary";
  return (
    <div className="overflow-x-auto">
      <table className="w-full min-w-[1000px] border-collapse text-table">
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
            {cheapest ? <th className={`${th} text-left`}>{t("v2.multi.cheapest")}</th> : null}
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
              {cheapest ? (
                <td className="px-3 py-2.5 whitespace-nowrap">
                  {best.get(r.productId)
                    ? [
                        best.get(r.productId)?.supplier,
                        best.get(r.productId)?.price ? formatMoney(best.get(r.productId)?.price ?? "0") : null,
                      ]
                        .filter(Boolean)
                        .join(" · ")
                    : t("v2.multi.noSupplier")}
                </td>
              ) : null}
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
    <li className={`rounded-card border border-border p-3 ${TONE_ROW[levelTone(row.level)] || "bg-surface"}`}>
      <button type="button" className="w-full text-left" onClick={onOpen}>
        <ProductCell row={row} />
        <div className="mt-2 flex flex-wrap items-center gap-2 text-body">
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
    <section className="rounded-card border border-border bg-surface p-5">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <h2 className="text-subtitle">
          {t("order.title")}
          {items.length > 0 ? (
            <span className="ml-2 text-body font-normal text-text-secondary">{t("order.count", { n: items.length })}</span>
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
        <p className="mt-3 text-body text-text-secondary">{t("order.empty")}</p>
      ) : (
        <ul className="mt-3 divide-y divide-border">
          {items.map((x) => {
            const b = boxesOf(x.qty, x.boxQty);
            return (
              <li key={x.productId} className="flex flex-wrap items-center gap-3 py-2">
                <div className="min-w-48 flex-1">
                  <div className="font-medium">{x.name}</div>
                  {x.supplier ? <div className="text-body text-text-secondary">{x.supplier}</div> : null}
                </div>
                <div className="w-32">
                  <TextField
                    label={t("order.qty")}
                    value={String(x.qty)}
                    onChange={(v) => props.onQty(x.productId, Number(v.replace(/\D/g, "") || "0"))}
                    size="sm"
                  />
                </div>
                <span className="w-20 text-body text-text-secondary">{b != null ? t("boxes", { n: q(b) }) : ""}</span>
                <Button variant="icon" icon={X} aria-label={t("order.remove")} onClick={() => props.onRemove(x.productId)} />
              </li>
            );
          })}
        </ul>
      )}
    </section>
  );
}

type DetailProps = {
  filter: AvgFilter;
  onAdd: (row: AvgSalesRow, qty?: number) => void;
};

/** Pastki qism: 12 haftalik grafik, kim koʻp oladi, «Nega shuncha?» (T8-4, oʻzgarishsiz). */
function DetailBody(props: DetailProps & { detail: AvgSalesDetail }) {
  const t = useTranslations("avgSales");
  const d = props.detail;
  const [editing, setEditing] = useState(false);
  const [qtyText, setQtyText] = useState("");
  const row = d.row;
  const heights = useMemo(() => barHeights(row.weeks), [row]);
  const b = (chunks: ReactNode) => <b>{chunks}</b>;

  const total = row.leadDays + props.filter.reserveDays;
  const have = row.usable + row.inTransit;
  const stockoutIdx = row.stockoutWeeks.findIndex(Boolean);

  return (
    <>
      {
        <div className="flex flex-col gap-5">
          <div>
            <div className="mb-2 text-body text-text-secondary">{t("detail.chart")}</div>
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
            <div className="mt-1 flex justify-between gap-2 text-caption text-text-secondary">
              <span>{dayMonth(d.weekStarts[0] ?? "")}</span>
              {stockoutIdx >= 0 ? (
                <span>{t.rich("detail.stockoutWeek", { date: dayMonth(d.weekStarts[stockoutIdx] ?? ""), b })}</span>
              ) : null}
              <span>{t("detail.thisWeek")}</span>
            </div>
          </div>

          <p className="text-body">
            <b>{t("detail.customers")}</b>{" "}
            {d.topCustomers.length === 0
              ? t("detail.noCustomers")
              : d.topCustomers
                  .map((c) => `${c.customerId == null ? t("detail.others", { n: d.otherCustomers }) : c.name} — ${c.sharePct}%`)
                  .join(" · ")}
          </p>

          <section className="rounded-card border border-border">
            <h3 className="border-b border-border px-4 py-3 text-subtitle">
              {row.orderQty > 0 ? t("detail.why", { qty: q(row.orderQty) }) : t("detail.whyNone")}
            </h3>
            <ol className="flex flex-col gap-3 p-4 text-body">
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
            <div className="m-4 mt-0 flex flex-wrap items-center justify-between gap-3 rounded-card border border-primary bg-primary-soft p-4">
              <div>
                <div className="text-body text-text-secondary">{t("detail.recommendation")}</div>
                <div className="text-section-title tabular-nums">
                  {row.orderQty > 0
                    ? row.orderBoxes != null
                      ? `${t("boxes", { n: q(row.orderBoxes) })} · ${t("pieces", { n: q(row.orderQty) })}`
                      : t("pieces", { n: q(row.orderQty) })
                    : t("notNeeded")}
                </div>
                {d.estimate ? (
                  <div className="text-body text-text-secondary">{t("detail.estimate", { sum: formatMoney(d.estimate) })}</div>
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
            <p className="px-4 pb-4 text-caption text-text-secondary">{t("detail.hint")}</p>
          </section>
        </div>
      }
    </>
  );
}

function Step({ n, children }: { n: number; children: ReactNode }) {
  return (
    <li className="flex gap-3">
      <span className="flex size-7 shrink-0 items-center justify-center rounded-full bg-primary-soft text-body font-semibold text-link">
        {n}
      </span>
      <span className="pt-0.5">{children}</span>
    </li>
  );
}
