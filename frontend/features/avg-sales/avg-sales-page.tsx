"use client";

import { useQuery } from "@tanstack/react-query";
import { ChevronDown, ChevronRight, CircleCheck, Clock, FileDown, Minus, PackageSearch, Plus, TriangleAlert, X } from "lucide-react";
import { useTranslations } from "next-intl";
import { usePathname, useRouter, useSearchParams } from "next/navigation";
import { useMemo, useState, type ReactNode } from "react";
import { Alert } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Drawer } from "@/components/ui/drawer";
import { usePhone } from "@/components/ui/mobile-action-bar";
import { Select, type SelectOption } from "@/components/ui/select";
import { Checkbox } from "@/components/ui/selection-controls";
import { EmptyState, ErrorState, ForbiddenState, Skeleton } from "@/components/ui/system-states";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { can } from "@/features/auth/can";
import { useMe, useScopeBranchId } from "@/features/auth/session";
import { useDictionary } from "@/features/dictionaries/api";
import { useBranches } from "@/features/employees/api";
import { searchSuppliers } from "@/features/receipts/api";
import { describeError } from "@/features/setup/form-error";
import { api, unwrap } from "@/lib/api/client";
import { cn } from "@/lib/cn";
import { formatMoney, formatQuantity, parseQuantity, qtyText } from "@/lib/format";
import {
  AVGSALES_VIEW,
  downloadOrderList,
  PERIODS,
  useAvgSales,
  type AvgCheapest,
  type AvgFilter,
  type AvgPeriod,
  type AvgSalesDetail,
  type AvgSalesRow,
  type AvgSearchHit,
} from "./api";
import {
  barHeights,
  boxesOf,
  byRisk,
  coverOverYear,
  formatDaily,
  groupCounts,
  isChecked,
  levelTone,
  lineQty,
  matchesGroup,
  needsOrder,
  orderSummary,
  parseSelection,
  reserveOptions,
  type AvgGroup,
} from "./logic";
import { useQtyScale } from "@/features/qty/use-qty-scale";
import { ProductView } from "./product-view";
import { AvgSearchBox } from "./search-box";

const q = formatQuantity;

/** Buyurtma roʻyxati qatori chegarasi (server: `AvgOrderLine.qty` ≤ 1 000 000, kasr birlikda — kichik birlikda). */
const MAX_ORDER_QTY = 1_000_000;

/** ISO sana → «13.12». */
function dayMonth(iso: string): string {
  const [, m, d] = iso.split("-");
  return `${d}.${m}`;
}

/**
 * V1Y-8 «Oʻrtacha sotuv» — A varianti (egasi 15.12.2026; design/ortacha-sotuv-v3/ortacha-sotuv-variant-A.png, dastur dizayn tizimi):
 * sahifa ochilishi bilan tayyor «Buyurtma berish kerak» roʻyxati — 4 ta karta (guruh filtri), katta qidiruv, 5 ustunli jadval
 * (belgilanganlar Excel’ga — taʼminotchi boʻyicha varaqlar), «Yetarli» dorilar pastda yigʻilgan. Dori nomi — batafsil yon panelda.
 * Hisob-kitob (oʻrtacha, tavsiya formulasi) serverda, oʻzgarmagan.
 */
export function AvgSalesPage() {
  const scope = useScopeBranchId();
  // Filial almashsa belgilar va qoʻlda oʻzgartirilgan sonlar tozalanadi
  return <AvgSalesInner key={scope ?? "own"} scope={scope} />;
}

function AvgSalesInner({ scope }: { scope: number | null }) {
  const t = useTranslations("avgSales");
  const ta = useTranslations("avgSales.a");
  const me = useMe();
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
  // ?product=ID — yon panelda bitta dori, ?products=1,2 — tanlangan dorilar (URL da saqlanadi)
  const sel = parseSelection(params.get("product"), params.get("products"));
  const [names, setNames] = useState<Record<number, string>>({});
  // «Barcha filiallar» rejimida (oʻz filiali yoʻq xodim) sahifaning oʻzida filial tanlanadi — standart: birinchi filial
  const allBranches = scope == null && !!me.data && me.data.branchId == null;
  const branches = useBranches();
  const [pageBranch, setPageBranch] = useState<number | null>(null);
  const branchOpts = (branches.data ?? []).map((b) => ({ value: String(b.id), label: b.name }));
  const effBranch = scope ?? (allBranches ? (pageBranch ?? branches.data?.[0]?.id ?? null) : null);
  const f: AvgFilter = { ...base, branchId: effBranch, productIds: sel.multi };
  const [picked, setPicked] = useState<string[]>([]);
  const [today] = useState(() => new Date().toLocaleDateString("sv-SE", { timeZone: "Asia/Tashkent" }));
  const [supplier, setSupplier] = useState<string | null>(null);
  const [group, setGroup] = useState<AvgGroup | null>(null);
  const [showEnough, setShowEnough] = useState(false);
  const [unchecked, setUnchecked] = useState<ReadonlySet<number>>(() => new Set());
  const [overrides, setOverrides] = useState<ReadonlyMap<number, number>>(() => new Map());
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
  }
  const ready = adopted || defaults.isError;

  // Hisob filial boʻyicha: barcha filiallar koʻrinishida (oʻz filiali yoʻq xodim) — avval filial tanlanadi
  const needBranch = allBranches && effBranch == null;
  const list = useAvgSales(f, !!me.data && !needBranch && ready);
  const pageScales = useQtyScale();

  const d = list.data;
  const rows = useMemo(() => (d?.rows ?? []).slice().sort(byRisk), [d]);
  if (me.data && !can(me.data, AVGSALES_VIEW)) return <ForbiddenState />;

  function go(next: { product?: number | null; products?: number[] }) {
    const u = new URLSearchParams();
    if (next.product) u.set("product", String(next.product));
    else if (next.products && next.products.length > 0) u.set("products", next.products.join(","));
    const qs = u.toString();
    router.push(qs ? `${pathname}?${qs}` : pathname, { scroll: false });
  }
  function openOne(id: number, name?: string) {
    if (name) setNames((n) => ({ ...n, [id]: name }));
    go({ product: id });
  }
  function toggle(hit: AvgSearchHit) {
    setNames((n) => ({ ...n, [hit.productId]: hit.name }));
    const cur = sel.single ? [sel.single] : sel.multi;
    go({ products: cur.includes(hit.productId) ? cur.filter((x) => x !== hit.productId) : [...cur, hit.productId] });
  }
  function check(id: number, on: boolean) {
    setUnchecked((s) => {
      const n = new Set(s);
      if (on) n.delete(id);
      else n.add(id);
      return n;
    });
  }
  /** Yon paneldan «Roʻyxatga qoʻshish»: belgilanadi, soni (oʻzgartirilgan boʻlsa) saqlanadi. */
  function add(row: AvgSalesRow, qty?: number) {
    const fallback =
      row.orderQty > 0 ? row.orderQty : pageScales.of(row.productId) > 0 ? 10 ** pageScales.of(row.productId) : (row.boxQty ?? 1);
    const n = Math.min(MAX_ORDER_QTY, Math.max(1, Math.round(qty ?? fallback)));
    setOverrides((m) => new Map(m).set(row.productId, n));
    check(row.productId, true);
    toast({ tone: "success", title: t("added", { name: row.name }) });
  }
  function pick(values: string[]) {
    setPicked(values);
    setF((x) => ({ ...x, manufacturerIds: values.map((v) => Number(v)) }));
  }
  const checkedRows = rows.filter((r) => isChecked(r, unchecked, overrides));
  async function exportExcel() {
    setExporting(true);
    try {
      await downloadOrderList(
        f.branchId,
        checkedRows.map((r) => ({ productId: r.productId, qty: lineQty(r, overrides) })),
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

  const counts = groupCounts(rows);
  const summary = orderSummary(rows, unchecked, overrides, pageScales.of);
  const shown = group ? rows.filter((r) => matchesGroup(r, group, unchecked, overrides)) : rows;
  const toOrder = group ? shown : shown.filter((r) => needsOrder(r) || overrides.has(r.productId));
  const enough = group ? [] : shown.filter((r) => !needsOrder(r) && !overrides.has(r.productId));
  const cheapest = sel.multi.length > 0 ? new Map((d?.cheapest ?? []).map((c) => [c.productId, c])) : null;
  const errorMessage = list.error ? describeError(list.error).message : null;
  const periodOptions = PERIODS.map((p) => ({ value: p, label: t(`period.${p}`) }));
  const reserveOpts = reserveOptions(f.reserveDays).map((n) => ({ value: String(n), label: ta("reserveOption", { n }) }));
  const panelName = sel.single != null ? (rows.find((r) => r.productId === sel.single)?.name ?? names[sel.single] ?? "") : "";
  const groupLabel: Record<AvgGroup, string> = {
    URGENT: ta("card.urgent"),
    SOON: ta("card.soon"),
    ENOUGH: ta("card.enough"),
    ORDER: ta("card.order"),
  };
  const toggleGroup = (g: AvgGroup) => setGroup((cur) => (cur === g ? null : g));
  const loaded = !needBranch && !list.isPending && !list.isError;

  const tableProps = {
    unchecked,
    overrides,
    cheapest,
    onOpen: openOne,
    onCheck: check,
  };

  return (
    <div className="flex flex-col gap-4" data-testid="avg-sales-page">
      <div className="flex flex-wrap items-end justify-between gap-3">
        <div className="min-w-0">
          <h1 className="text-page-title">{t("header")}</h1>
          {d?.branchName ? <p className="text-body text-text-secondary">{d.branchName}</p> : null}
        </div>
        <div className="grid w-full grid-cols-2 gap-2 sm:flex sm:w-auto">
          {allBranches ? (
            <Select
              className="col-span-2 sm:w-52"
              label={t("branch")}
              value={effBranch == null ? null : String(effBranch)}
              onChange={(v) => setPageBranch(v ? Number(v) : null)}
              options={branchOpts}
            />
          ) : null}
          <Select
            className="sm:w-52"
            label={ta("period")}
            value={f.period}
            onChange={(v) => setF((x) => ({ ...x, period: (v ?? "M3") as AvgPeriod }))}
            options={periodOptions}
          />
          <Select
            className="sm:w-40"
            label={ta("reserve")}
            value={String(f.reserveDays)}
            onChange={(v) => setF((x) => ({ ...x, reserveDays: v == null ? x.reserveDays : Number(v) }))}
            options={reserveOpts}
          />
        </div>
      </div>

      {loaded ? (
        <div className="grid grid-cols-2 gap-3 lg:grid-cols-4" data-testid="avg-cards">
          <GroupCard
            tone="danger"
            active={group === "URGENT"}
            label={ta("card.urgent")}
            value={ta("count", { n: counts.URGENT })}
            sub={ta("card.urgentSub")}
            onClick={() => toggleGroup("URGENT")}
          />
          <GroupCard
            tone="warning"
            active={group === "SOON"}
            label={ta("card.soon")}
            value={ta("count", { n: counts.SOON })}
            sub={ta("card.soonSub")}
            onClick={() => toggleGroup("SOON")}
          />
          <GroupCard
            tone="neutral"
            active={group === "ENOUGH"}
            label={ta("card.enough")}
            value={ta("count", { n: counts.ENOUGH })}
            sub={ta("card.enoughSub")}
            onClick={() => toggleGroup("ENOUGH")}
          />
          <GroupCard
            tone="primary"
            active={group === "ORDER"}
            label={ta("card.order")}
            value={[
              ta("count", { n: summary.products }),
              summary.boxes > 0 ? t("boxes", { n: q(summary.boxes) }) : null,
              summary.pieces > 0 ? t("pieces", { n: q(summary.pieces) }) : null,
            ]
              .filter(Boolean)
              .join(" · ")}
            sub={ta("card.orderSub", { n: summary.suppliers })}
            onClick={() => toggleGroup("ORDER")}
          />
        </div>
      ) : null}

      <div className="grid grid-cols-2 gap-3 lg:grid-cols-[minmax(0,1fr)_220px_220px] lg:items-end">
        <div className="col-span-2 lg:col-span-1">
          <AvgSearchBox
            branchId={f.branchId}
            enabled={!!me.data && !needBranch}
            picked={sel.single ? [sel.single] : sel.multi}
            onOpen={(h) => openOne(h.productId, h.name)}
            onToggle={toggle}
          />
        </div>
        <Select
          multiple
          size="sm"
          label={t("v2.manufacturer")}
          value={picked}
          onChange={pick}
          options={[]}
          loadOptions={loadPicks}
          placeholder={t("v2.allManufacturers")}
        />
        <Select
          size="sm"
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
      </div>

      {sel.multi.length > 0 ? (
        <div
          className="flex flex-wrap items-center justify-between gap-2 rounded-card border border-border bg-surface px-4 py-2.5"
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

      <section className="overflow-hidden rounded-card border border-border bg-surface" data-testid="avg-order-table">
        <div className="flex flex-wrap items-center justify-between gap-3 border-b border-border px-4 py-3 sm:px-5">
          <div className="flex min-w-0 flex-wrap items-baseline gap-x-2">
            <h2 className="text-subtitle">{group ? groupLabel[group] : ta("table.title")}</h2>
            <span className="text-body text-text-secondary">{ta("table.hint")}</span>
            {group ? (
              <button type="button" className="text-body text-link hover:underline" onClick={() => setGroup(null)}>
                {ta("clearFilter")}
              </button>
            ) : null}
          </div>
          <Button
            icon={FileDown}
            onClick={() => void exportExcel()}
            loading={exporting}
            disabled={checkedRows.length === 0}
            title={checkedRows.length === 0 ? ta("excelNone") : undefined}
          >
            {ta("excel")}
          </Button>
        </div>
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
        ) : (
          <>
            {toOrder.length === 0 ? (
              <EmptyState icon={CircleCheck} title={ta("none.title")} description={ta("none.description")} />
            ) : phone ? (
              <OrderCards rows={toOrder} {...tableProps} />
            ) : (
              <OrderTable rows={toOrder} {...tableProps} />
            )}
            {enough.length > 0 ? (
              <div className="border-t border-border" data-testid="avg-enough">
                <button
                  type="button"
                  aria-expanded={showEnough}
                  className="flex w-full items-start gap-2 px-4 py-3 text-left text-body hover:bg-background sm:px-5"
                  onClick={() => setShowEnough((v) => !v)}
                >
                  {showEnough ? (
                    <ChevronDown size={18} strokeWidth={1.5} className="mt-0.5 shrink-0" aria-hidden />
                  ) : (
                    <ChevronRight size={18} strokeWidth={1.5} className="mt-0.5 shrink-0" aria-hidden />
                  )}
                  <span>
                    <b>{ta("enough", { n: enough.length })}</b>{" "}
                    {showEnough ? null : (
                      <span className="text-text-secondary">
                        (
                        {enough
                          .slice(0, 3)
                          .map((r) => `${r.name} ${coverShort(r, ta)}`)
                          .join(", ")}
                        {enough.length > 3 ? ", …" : ""}) — {ta("enoughHint")}
                      </span>
                    )}
                  </span>
                </button>
                {showEnough ? phone ? <OrderCards rows={enough} {...tableProps} /> : <OrderTable rows={enough} {...tableProps} /> : null}
              </div>
            ) : null}
          </>
        )}
        {d?.truncated ? (
          <div className="px-5 py-3">
            <Alert tone="info" title={t("truncatedTitle")}>
              {t("truncated")}
            </Alert>
          </div>
        ) : null}
      </section>

      <Drawer open={sel.single != null && !needBranch} onClose={() => go({})} size="lg" kind={ta("panelKind")} title={panelName}>
        {sel.single != null ? (
          <ProductView inPanel productId={sel.single} filter={f} today={today} onAdd={(row, n) => add(row, n)}>
            {(detail) => <DetailBody detail={detail} filter={f} onAdd={(row, n) => add(row, n)} />}
          </ProductView>
        ) : null}
      </Drawer>
    </div>
  );
}

type Translate = ReturnType<typeof useTranslations<"avgSales.a">>;

function coverShort(r: AvgSalesRow, ta: Translate): string {
  if (coverOverYear(r.coverDays)) return ta("overYear");
  return r.coverDays != null ? ta("days", { n: q(r.coverDays) }) : ta("noSales");
}

const CARD_TONE = {
  danger: { box: "border-danger bg-danger-bg", value: "text-danger", dot: "bg-danger" },
  warning: { box: "border-warning bg-warning-bg", value: "text-warning", dot: "bg-warning" },
  neutral: { box: "border-border bg-surface", value: "text-text-primary", dot: "bg-text-secondary" },
  primary: { box: "border-primary bg-primary-soft", value: "text-link", dot: "" },
} as const;

/** Guruh kartasi — bosilsa shu guruh filtrlanadi (yana bosilsa — filtr olib tashlanadi). */
function GroupCard(props: {
  tone: keyof typeof CARD_TONE;
  active: boolean;
  label: string;
  value: string;
  sub: string;
  onClick: () => void;
}) {
  const c = CARD_TONE[props.tone];
  return (
    <button
      type="button"
      aria-pressed={props.active}
      onClick={props.onClick}
      className={cn(
        "min-w-0 rounded-card border p-3 text-left transition-shadow duration-150 ease-out hover:shadow-overlay sm:p-4",
        c.box,
        props.active && "outline-2 outline-offset-2 outline-primary",
      )}
    >
      <span className="flex items-center gap-1.5 text-body font-medium text-text-secondary">
        {c.dot ? <span aria-hidden className={cn("size-2 rounded-full", c.dot)} /> : null}
        {props.label}
      </span>
      <span className={cn("mt-0.5 block text-section-title tabular-nums", c.value)}>{props.value}</span>
      <span className="mt-0.5 block text-body text-text-secondary">{props.sub}</span>
    </button>
  );
}

type TableProps = {
  rows: AvgSalesRow[];
  unchecked: ReadonlySet<number>;
  overrides: ReadonlyMap<number, number>;
  cheapest: Map<number, AvgCheapest> | null;
  onOpen: (id: number, name?: string) => void;
  onCheck: (id: number, on: boolean) => void;
};

function subLine(row: AvgSalesRow, cheapest: TableProps["cheapest"], t: ReturnType<typeof useTranslations<"avgSales">>): string {
  const best = cheapest?.get(row.productId);
  const who = best
    ? [best.supplier, best.price ? formatMoney(best.price) : null].filter(Boolean).join(" · ")
    : (row.supplier ?? row.manufacturer);
  return [who, row.boxQty && row.boxQty > 1 ? t("perBox", { n: q(row.boxQty) }) : null].filter(Boolean).join(" · ");
}

function haveText(row: AvgSalesRow, scale = 0): string {
  return row.inTransit > 0 ? `${q(row.onHand, scale)} + ${q(row.inTransit, scale)}` : q(row.onHand, scale);
}

function OrderQty({ row, qty, phone }: { row: AvgSalesRow; qty: number; phone?: boolean }) {
  const t = useTranslations("avgSales");
  const scales = useQtyScale();
  const scale = scales.of(row.productId);
  if (scale > 0) {
    // KS5: kasr birlik (kg, l) — quti/«ta» yoʻq, miqdor birlik nomi bilan
    const unit = scales.unit(row.productId);
    const text = (n: number) => (unit ? `${q(n, scale)}\u00a0${unit}` : q(n, scale));
    return (
      <div className={phone ? "" : "text-right"}>
        {qty <= 0 ? (
          <div className="text-text-secondary">{t("notNeeded")}</div>
        ) : (
          <div className="text-section-title tabular-nums text-text-primary">{text(qty)}</div>
        )}
      </div>
    );
  }
  if (qty <= 0)
    return (
      <div className={phone ? "" : "text-right"}>
        <div className="text-text-secondary">{t("notNeeded")}</div>
        {row.surplus > 0 ? <div className="text-caption text-text-secondary">{t("surplus", { n: q(row.surplus) })}</div> : null}
      </div>
    );
  const boxes = boxesOf(qty, row.boxQty);
  return (
    <div className={phone ? "" : "text-right"}>
      <div className="text-section-title tabular-nums text-text-primary">
        {boxes != null ? t("boxes", { n: q(boxes) }) : t("pieces", { n: q(qty) })}
      </div>
      {boxes != null ? <div className="text-caption text-text-secondary">{t("pieces", { n: q(qty) })}</div> : null}
    </div>
  );
}

function OrderTable({ rows, unchecked, overrides, cheapest, onOpen, onCheck }: TableProps) {
  const scaleOf = useQtyScale().of;
  const t = useTranslations("avgSales");
  const ta = useTranslations("avgSales.a");
  const th = "h-10 px-3 font-medium whitespace-nowrap text-text-secondary";
  return (
    <div className="overflow-x-auto">
      <table className="w-full min-w-[820px] border-collapse text-table">
        <thead className="bg-table-header">
          <tr className="border-b border-border">
            <th className={`${th} w-12`}>
              <span className="sr-only">{ta("col.check")}</span>
            </th>
            <th className={`${th} text-left`}>{t("col.product")}</th>
            <th className={`${th} text-right`}>{ta("col.daily")}</th>
            <th className={`${th} text-right`}>{ta("col.have")}</th>
            <th className={`${th} text-left`}>{t("col.cover")}</th>
            <th className={`${th} text-right`}>{ta("col.order")}</th>
          </tr>
        </thead>
        <tbody>
          {rows.map((r) => {
            const qty = lineQty(r, overrides);
            const sub = subLine(r, cheapest, t);
            return (
              <tr key={r.productId} className="border-b border-border last:border-b-0">
                <td className="px-3 py-3 align-middle">
                  <Checkbox
                    aria-label={ta("select", { name: r.name })}
                    checked={isChecked(r, unchecked, overrides)}
                    disabled={qty <= 0}
                    onChange={(on) => onCheck(r.productId, on)}
                  />
                </td>
                <td className="px-3 py-3">
                  <button type="button" className="text-left hover:underline" onClick={() => onOpen(r.productId, r.name)}>
                    <span className="block font-semibold text-text-primary">{r.name}</span>
                    {sub ? <span className="block text-caption text-text-secondary">{sub}</span> : null}
                  </button>
                </td>
                <td className="px-3 py-3 text-right tabular-nums">{formatDaily(r.daily, scaleOf(r.productId))}</td>
                <td className="px-3 py-3 text-right tabular-nums">{haveText(r, scaleOf(r.productId))}</td>
                <td className="px-3 py-3">
                  <CoverPill row={r} />
                </td>
                <td className="px-3 py-3">
                  <OrderQty row={r} qty={qty} />
                </td>
              </tr>
            );
          })}
        </tbody>
      </table>
    </div>
  );
}

/** Telefon (390): jadval → kartochkalar. */
function OrderCards({ rows, unchecked, overrides, cheapest, onOpen, onCheck }: TableProps) {
  const scaleOf = useQtyScale().of;
  const t = useTranslations("avgSales");
  const ta = useTranslations("avgSales.a");
  return (
    <ul className="flex flex-col divide-y divide-border">
      {rows.map((r) => {
        const qty = lineQty(r, overrides);
        const sub = subLine(r, cheapest, t);
        return (
          <li key={r.productId} className="flex gap-3 px-4 py-3">
            <Checkbox
              className="self-start pt-1"
              aria-label={ta("select", { name: r.name })}
              checked={isChecked(r, unchecked, overrides)}
              disabled={qty <= 0}
              onChange={(on) => onCheck(r.productId, on)}
            />
            <div className="min-w-0 flex-1">
              <button type="button" className="w-full text-left" onClick={() => onOpen(r.productId, r.name)}>
                <span className="block font-semibold text-text-primary">{r.name}</span>
                {sub ? <span className="block text-caption text-text-secondary">{sub}</span> : null}
              </button>
              <div className="mt-2 flex flex-wrap items-center gap-x-3 gap-y-1 text-body text-text-secondary">
                <span>{t("perDay", { n: formatDaily(r.daily, scaleOf(r.productId)) })}</span>
                <span>{ta("haveShort", { n: haveText(r, scaleOf(r.productId)) })}</span>
                <CoverPill row={r} />
              </div>
            </div>
            <div className="shrink-0 text-right">
              <OrderQty row={r} qty={qty} />
            </div>
          </li>
        );
      })}
    </ul>
  );
}

const TONE_ICON = { danger: TriangleAlert, warning: Clock, success: CircleCheck, neutral: Minus } as const;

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

type DetailProps = {
  filter: AvgFilter;
  onAdd: (row: AvgSalesRow, qty?: number) => void;
};

/** Pastki qism: 12 haftalik grafik, kim koʻp oladi, «Nega shuncha?» (T8-4, oʻzgarishsiz). */
function DetailBody(props: DetailProps & { detail: AvgSalesDetail }) {
  const t = useTranslations("avgSales");
  const d = props.detail;
  const [editing, setEditing] = useState(false);
  const [qtyInput, setQtyInput] = useState("");
  const row = d.row;
  // KS5: kasr birlikda (kg, l) miqdorlar «1,5 kg» koʻrinishida, quti hisobi yoʻq; kiritish vergul bilan
  const scales = useQtyScale();
  const sc = scales.of(row.productId);
  const unit = scales.unit(row.productId);
  /** Miqdor: butunda «120» (soʻz «ta» xabarda), kasr birlikda birligi bilan «1,5 kg» (xabardagi «ta» — `frac: yes`). */
  const qs = (n: number) => (sc > 0 && unit ? `${q(n, sc)}\u00a0${unit}` : q(n, sc));
  const frac = sc > 0 ? "yes" : "no";
  const amount = (n: number) => (sc > 0 ? qs(n) : t("pieces", { n: q(n) }));
  const parsed = parseQuantity(qtyInput, sc);
  const inputBad = editing && qtyInput.trim() !== "" && (parsed == null || parsed <= 0 || parsed > MAX_ORDER_QTY);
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
                  title={`${dayMonth(d.weekStarts[i] ?? "")}: ${qs(row.weeks[i] ?? 0)}`}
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
              {row.orderQty > 0 ? t("detail.why", { qty: qs(row.orderQty), frac }) : t("detail.whyNone")}
            </h3>
            <ol className="flex flex-col gap-3 p-4 text-body">
              <Step n={1}>
                {t.rich("detail.step1", {
                  daily: sc > 0 && unit ? `${formatDaily(row.daily, sc)}\u00a0${unit}` : formatDaily(row.daily, sc),
                  period: t(`periodLower.${props.filter.period}`),
                  frac,
                  b,
                })}
              </Step>
              <Step n={2}>
                {t.rich("detail.step2", {
                  lead: row.leadDays,
                  reserve: props.filter.reserveDays,
                  total,
                  daily: formatDaily(row.daily, sc),
                  need: qs(row.need),
                  frac,
                  b,
                })}
              </Step>
              <Step n={3}>
                {t.rich("detail.step3", {
                  onHand: qs(row.onHand),
                  inTransit: qs(row.inTransit),
                  reserved: qs(row.reserved),
                  usable: qs(row.usable),
                  frac,
                  b,
                })}
              </Step>
              <Step n={4}>
                {row.orderQty <= 0
                  ? t.rich("detail.step4None", { need: qs(row.need), have: qs(have), surplus: qs(row.surplus), frac, b })
                  : sc === 0 && row.orderBoxes != null && row.boxQty != null
                    ? t.rich("detail.step4", {
                        need: q(row.need),
                        have: q(have),
                        diff: q(row.need - have),
                        box: q(row.boxQty),
                        boxes: q(row.orderBoxes),
                        b,
                      })
                    : t.rich("detail.step4NoBox", { need: qs(row.need), have: qs(have), diff: qs(row.need - have), frac, b })}
              </Step>
            </ol>
            <div className="m-4 mt-0 flex flex-wrap items-center justify-between gap-3 rounded-card border border-primary bg-primary-soft p-4">
              <div>
                <div className="text-body text-text-secondary">{t("detail.recommendation")}</div>
                <div className="text-section-title tabular-nums">
                  {row.orderQty > 0
                    ? sc === 0 && row.orderBoxes != null
                      ? `${t("boxes", { n: q(row.orderBoxes) })} · ${t("pieces", { n: q(row.orderQty) })}`
                      : amount(row.orderQty)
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
                    value={qtyInput}
                    onChange={(v) => setQtyInput(sc > 0 ? v.replace(/[^\d,.]/g, "").slice(0, 12) : v.replace(/\D/g, "").slice(0, 7))}
                    error={inputBad ? t("detail.qtyInvalid", { max: amount(MAX_ORDER_QTY) }) : undefined}
                    size="sm"
                  />
                ) : null}
                <Button
                  icon={Plus}
                  disabled={inputBad}
                  onClick={() => {
                    props.onAdd(row, editing && parsed != null && parsed > 0 ? parsed : undefined);
                  }}
                >
                  {t("add")}
                </Button>
                {!editing ? (
                  <Button
                    variant="secondary"
                    onClick={() => {
                      setQtyInput(row.orderQty > 0 ? qtyText(row.orderQty, sc) : "");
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
