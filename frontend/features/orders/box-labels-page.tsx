"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { CircleCheck, CircleDot, Printer, Tags, TriangleAlert } from "lucide-react";
import { useTranslations } from "next-intl";
import QRCode from "qrcode";
import { useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { DayField } from "@/components/ui/day-field";
import { Modal } from "@/components/ui/modal";
import { Checkbox, Radio } from "@/components/ui/selection-controls";
import { Select } from "@/components/ui/select";
import { EmptyState, ErrorState, ForbiddenState } from "@/components/ui/system-states";
import { Table, type TableColumn } from "@/components/ui/table";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { can } from "@/features/auth/can";
import { ensureCsrf, useMe } from "@/features/auth/session";
import { describeError } from "@/features/setup/form-error";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { cn } from "@/lib/cn";
import { formatDate, formatTime } from "@/lib/format";
import { useBranchStore } from "@/lib/stores/branch";
import { kindOf, labelHtml, parseBoxes, printDocument, splitSum, type LabelData, type Split } from "./box-labels-model";

type Row = components["schemas"]["LabelOrder"];
type Sheet = components["schemas"]["LabelSheet"];

export const LABELS_PERM = "labels.print";

type Status = "all" | "notPrinted" | "printed";

function stateOf(r: Row): "noPlaces" | "printed" | "partial" | "notPrinted" {
  if (r.places == null || r.places < 1) return "noPlaces";
  if (r.printed >= r.places) return "printed";
  return r.printed > 0 ? "partial" : "notPrinted";
}

function todayIso(): string {
  const d = new Date();
  const p = new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Tashkent", year: "numeric", month: "2-digit", day: "2-digit" }).format(d);
  return p;
}

function stamp(iso: string): string {
  const d = new Date(iso);
  return `${formatDate(d)} ${formatTime(d)}`;
}

/** Chop etish: yangi oynada 57,5 × 60 mm sahifalar, brauzer orqali termoprinterga. */
async function openPrint(sheets: Sheet[], withQr: boolean, origin: string): Promise<boolean> {
  const labels: LabelData[] = [];
  for (const s of sheets) {
    const qrSvg = withQr
      ? await QRCode.toString(`${origin}/orders?open=${s.orderId}`, { type: "svg", margin: 0, errorCorrectionLevel: "M" })
      : null;
    for (const b of s.boxes) {
      labels.push({
        seller: s.seller,
        printed: stamp(s.printedAt),
        contract: s.contract ?? null,
        invoice: s.invoice ?? null,
        customer: s.customer,
        address: s.address ?? null,
        order: s.orderNumber,
        total: s.total,
        box: b.box,
        kind: b.kind,
        split: s.split,
        qrSvg,
      });
    }
  }
  const w = window.open("", "_blank", "width=420,height=600");
  if (!w) return false;
  w.document.open();
  w.document.write(printDocument(labels, sheets.map((s) => s.orderNumber).join(", ")));
  w.document.close();
  w.focus();
  setTimeout(() => w.print(), 300);
  return true;
}

/** Ombor → «Quti etiketkalari» (ET, dizayn design/etiketka/Main.dc.html): tekshiruvdan oʻtgan buyurtmalar, har qutiga etiketka. */
export function BoxLabelsPage() {
  const t = useTranslations("orders.boxLabels");
  const me = useMe();
  const qc = useQueryClient();
  const selectedBranch = useBranchStore((s) => s.branchId);
  const allowed = can(me.data, LABELS_PERM);
  const branchId = me.data?.allBranches ? (selectedBranch ?? null) : (me.data?.branchId ?? null);
  const [date, setDate] = useState(todayIso());
  const [search, setSearch] = useState("");
  const [status, setStatus] = useState<Status>("all");
  const [selected, setSelected] = useState<string[]>([]);
  const [activeId, setActiveId] = useState<number | null>(null);
  const [placesFor, setPlacesFor] = useState<Row | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const q = useQuery({
    queryKey: ["box-labels", branchId, date],
    queryFn: () => unwrap(api.GET("/api/box-labels", { params: { query: { branchId: branchId ?? undefined, date: date || undefined } } })),
    enabled: allowed,
    refetchInterval: 60_000,
  });

  if (me.data && !allowed) return <ForbiddenState />;

  const all = q.data?.orders ?? [];
  const needle = search.trim().toLowerCase();
  const rows = all.filter((r) => {
    const st = stateOf(r);
    if (status === "notPrinted" && st === "printed") return false;
    if (status === "printed" && st !== "printed") return false;
    if (!needle) return true;
    return [r.number, r.customer, r.invoice ?? "", r.contract ?? ""].some((v) => v.toLowerCase().includes(needle));
  });
  const active = all.find((r) => r.orderId === activeId) ?? rows[0] ?? null;
  const printable = selected.map((k) => all.find((r) => String(r.orderId) === k)).filter((r): r is Row => !!r && stateOf(r) !== "noPlaces");

  async function printOrders(list: { orderId: number; boxes?: number[] }[], withQr: boolean) {
    setBusy(true);
    setError(null);
    try {
      await ensureCsrf();
      const sheets: Sheet[] = [];
      for (const x of list) {
        sheets.push(
          await unwrap(
            api.POST("/api/box-labels/{orderId}/print", {
              params: { path: { orderId: x.orderId } },
              body: { boxes: x.boxes ?? undefined },
            }),
          ),
        );
      }
      const ok = await openPrint(sheets, withQr, window.location.origin);
      if (!ok) toast({ tone: "warning", title: t("popupBlocked") });
      await qc.invalidateQueries({ queryKey: ["box-labels"] });
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  }

  const err = describeError(error);
  const notPrinted = all.filter((r) => stateOf(r) === "notPrinted" || stateOf(r) === "partial").length;
  const noPlaces = all.filter((r) => stateOf(r) === "noPlaces").length;

  const cols: TableColumn<Row>[] = [
    {
      key: "number",
      title: t("cOrder"),
      render: (r) => (
        <div>
          <div className="font-mono text-table font-medium">{r.number}</div>
          <div className="text-caption text-text-secondary">
            {r.checkedAt ? t("checkedAt", { time: formatTime(new Date(r.checkedAt)) }) : t(`status.${r.status}` as "status.DOCUMENTING")}
          </div>
        </div>
      ),
    },
    {
      key: "customer",
      title: t("cCustomer"),
      wrap: true,
      render: (r) => (
        <div>
          <div className="font-semibold">{r.customer}</div>
          <div className="text-caption text-text-secondary">{r.address ?? "—"}</div>
        </div>
      ),
    },
    {
      key: "contract",
      title: t("cDocs"),
      hideBelow: "xl",
      render: (r) => (
        <div className="font-mono text-table">
          <div>{t("contractShort", { n: r.contract ?? "—" })}</div>
          <div className="text-text-secondary">{t("invoiceShort", { n: r.invoice ?? "—" })}</div>
        </div>
      ),
    },
    {
      key: "places",
      title: t("cBoxes"),
      align: "right",
      render: (r) => (r.places ? <span className="font-semibold">{r.places}</span> : <span className="font-semibold text-warning">—</span>),
    },
    {
      key: "state",
      title: t("cLabel"),
      render: (r) => {
        const st = stateOf(r);
        if (st === "noPlaces")
          return (
            <Badge tone="danger" icon={TriangleAlert}>
              {t("stNoPlaces")}
            </Badge>
          );
        if (st === "printed")
          return (
            <div>
              <Badge tone="success" icon={CircleCheck}>
                {t("stPrinted", { a: r.printed, b: r.places ?? 0 })}
              </Badge>
              {r.lastPrintedAt ? (
                <div className="mt-1 text-caption text-text-secondary">
                  {formatTime(new Date(r.lastPrintedAt))} · {r.lastPrintedBy ?? ""}
                </div>
              ) : null}
            </div>
          );
        return (
          <Badge tone="warning" icon={CircleDot}>
            {st === "partial" ? t("stPartial", { a: r.printed, b: r.places ?? 0 }) : t("stNotPrinted")}
          </Badge>
        );
      },
    },
  ];

  return (
    <div className="flex flex-col gap-5">
      <header className="flex flex-wrap items-end justify-between gap-4">
        <div>
          <h1 className="text-page-title">{t("title")}</h1>
          <p className="mt-1 text-table text-text-secondary">{t("subtitle")}</p>
        </div>
        <Button
          icon={Printer}
          disabled={printable.length === 0}
          loading={busy}
          onClick={() =>
            void printOrders(
              printable.map((r) => ({ orderId: r.orderId })),
              true,
            )
          }
        >
          {t("printSelected", { n: printable.length })}
        </Button>
      </header>

      <section aria-label={t("kpi")} className="grid grid-cols-2 gap-3 lg:grid-cols-4">
        <Kpi label={t("kNotPrinted")} value={notPrinted} unit={t("uOrders")} />
        <Kpi label={t("kPrintedToday")} value={q.data?.printedToday ?? 0} unit={t("uLabels")} />
        <Kpi label={t("kReprints")} value={q.data?.reprintsToday ?? 0} unit={t("uRequests")} />
        <Kpi label={t("kNoPlaces")} value={noPlaces} unit={t("uOrders")} warn={noPlaces > 0} />
      </section>

      {err.message ? <Alert tone="danger" title={err.message} /> : null}

      <div className="flex flex-wrap items-start gap-5">
        <section aria-label={t("listLabel")} className="min-w-0 flex-[999_1_620px]">
          {q.isError ? (
            <Card>
              <ErrorState onRetry={() => void q.refetch()} />
            </Card>
          ) : (
            <Table
              caption={t("listLabel")}
              columns={cols}
              rows={rows}
              rowKey={(r) => String(r.orderId)}
              loading={q.isLoading}
              selectable
              selectedKeys={selected}
              onSelectionChange={setSelected}
              activeKey={active ? String(active.orderId) : undefined}
              onRowClick={(r) => setActiveId(r.orderId)}
              toolbar={
                <div className="flex flex-wrap items-end gap-2">
                  <div className="min-w-[220px] flex-1">
                    <TextField label={t("search")} variant="search" placeholder={t("searchPh")} value={search} onChange={setSearch} />
                  </div>
                  <div className="w-36">
                    <DayField label={t("date")} value={date} onApply={(v) => setDate(v ?? "")} invalid={t("dateBad")} />
                  </div>
                  <div className="w-44">
                    <Select
                      label={t("statusLabel")}
                      value={status}
                      onChange={(v) => setStatus((v ?? "all") as Status)}
                      options={[
                        { value: "all", label: t("fAll") },
                        { value: "notPrinted", label: t("fNotPrinted") },
                        { value: "printed", label: t("fPrinted") },
                      ]}
                    />
                  </div>
                </div>
              }
              rowActions={(r) =>
                stateOf(r) === "noPlaces" ? (
                  <Button size="sm" variant="secondary" onClick={() => setPlacesFor(r)} disabled={!r.placesEditable}>
                    {t("enterPlaces")}
                  </Button>
                ) : (
                  <Button
                    size="sm"
                    variant="secondary"
                    icon={Printer}
                    loading={busy && active?.orderId === r.orderId}
                    onClick={() => setActiveId(r.orderId)}
                  >
                    {stateOf(r) === "printed" ? t("reprint") : t("print")}
                  </Button>
                )
              }
              emptyState={<EmptyState icon={Tags} title={t("emptyTitle")} description={t("emptyDescription")} />}
            />
          )}
        </section>
        {active ? (
          <Aside
            key={active.orderId}
            r={active}
            busy={busy}
            onPlaces={() => setPlacesFor(active)}
            onPrint={(boxes, qr) => void printOrders([{ orderId: active.orderId, boxes }], qr)}
          />
        ) : null}
      </div>
      {placesFor ? <PlacesDialog r={placesFor} onClose={() => setPlacesFor(null)} /> : null}
    </div>
  );
}

function Kpi(props: { label: string; value: number; unit: string; warn?: boolean }) {
  return (
    <div className="rounded-card border border-border bg-surface px-4 py-3.5">
      <div className="text-caption text-text-secondary">{props.label}</div>
      <div className={cn("mt-1 text-[28px] font-semibold", props.warn && "text-warning")}>
        {props.value} <span className="text-table font-medium text-text-secondary">{props.unit}</span>
      </div>
    </div>
  );
}

function Aside(props: { r: Row; busy: boolean; onPlaces: () => void; onPrint: (boxes: number[] | undefined, qr: boolean) => void }) {
  const t = useTranslations("orders.boxLabels");
  const qc = useQueryClient();
  const { r } = props;
  const total = r.places ?? 0;
  const [split, setSplit] = useState<Split>(r.split ?? { original: total, sbor: 0, bag: 0 });
  const [scope, setScope] = useState<"all" | "some">("all");
  const [boxesText, setBoxesText] = useState("");
  const [qr, setQr] = useState(true);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const sum = splitSum(split);
  const ok = total > 0 && sum === total;
  const boxes = scope === "some" ? parseBoxes(boxesText, total) : null;
  const count = scope === "all" ? total : (boxes?.length ?? 0);
  const dirty = !r.split || r.split.original !== split.original || r.split.sbor !== split.sbor || r.split.bag !== split.bag;
  const preview: LabelData = {
    seller: "—",
    printed: stamp(new Date().toISOString()),
    contract: r.contract ?? null,
    invoice: r.invoice ?? null,
    customer: r.customer,
    address: r.address ?? null,
    order: r.number,
    total: total || 1,
    box: boxes?.[0] ?? 1,
    kind: kindOf(split, boxes?.[0] ?? 1),
    split,
    qrSvg: null,
  };

  async function print() {
    setError(null);
    if (dirty) {
      setSaving(true);
      try {
        await ensureCsrf();
        await unwrap(api.PUT("/api/box-labels/{orderId}/split", { params: { path: { orderId: r.orderId } }, body: split }));
        await qc.invalidateQueries({ queryKey: ["box-labels"] });
      } catch (e) {
        setError(e);
        setSaving(false);
        return;
      }
      setSaving(false);
    }
    props.onPrint(scope === "some" ? (boxes ?? undefined) : undefined, qr);
  }

  const err = describeError(error);
  const set = (k: keyof Split) => (v: string) => setSplit((s) => ({ ...s, [k]: Math.min(999, Number(v.replace(/\D/g, "") || "0")) }));
  return (
    <aside
      aria-label={t("preview")}
      className="flex max-w-[380px] flex-[1_1_340px] flex-col gap-3.5 rounded-card border border-border bg-surface p-[18px]"
    >
      <div>
        <div className="text-caption text-text-secondary">{t("selectedOrder")}</div>
        <div className="mt-0.5 text-subtitle font-semibold">
          {r.number} · {r.customer}
        </div>
      </div>
      {total < 1 ? (
        <>
          <Alert tone="warning" title={t("stNoPlaces")} />
          <Button variant="secondary" onClick={props.onPlaces} disabled={!r.placesEditable}>
            {t("enterPlaces")}
          </Button>
        </>
      ) : (
        <>
          <fieldset className="flex flex-col gap-2">
            <legend className="mb-1.5 text-table font-semibold">{t("splitLegend", { n: total })}</legend>
            <div className="grid grid-cols-3 gap-2">
              <TextField label={t("original")} inputMode="numeric" value={String(split.original)} onChange={set("original")} />
              <TextField label={t("sbor")} inputMode="numeric" value={String(split.sbor)} onChange={set("sbor")} />
              <TextField label={t("bag")} inputMode="numeric" value={String(split.bag)} onChange={set("bag")} />
            </div>
            <div className={cn("text-caption font-semibold", ok ? "text-success" : "text-danger")}>
              {ok
                ? t("splitOk", { a: split.original, b: split.sbor, c: split.bag, n: total })
                : t("splitBad", { a: split.original, b: split.sbor, c: split.bag, s: sum, n: total })}
            </div>
            <div className="text-caption text-text-secondary">{t("order")}</div>
            {r.placesEditable ? (
              <button type="button" className="self-start text-caption text-link hover:underline" onClick={props.onPlaces}>
                {t("fixPlaces")}
              </button>
            ) : null}
          </fieldset>
          <div className="flex justify-center rounded-[10px] border border-dashed border-text-disabled bg-background p-4">
            {/* Etiketka koʻrinishi — chop etiladigan HTML bilan bir xil (sotuvchi va vaqt chop etishda qoʻyiladi) */}
            <div className="border border-text-primary" dangerouslySetInnerHTML={{ __html: labelHtml(preview) }} />
          </div>
          <fieldset className="flex flex-col gap-2">
            <legend className="mb-1.5 text-table font-semibold">{t("whatToPrint")}</legend>
            <Radio
              name="scope"
              value="all"
              checked={scope === "all"}
              onChange={() => setScope("all")}
              label={t("scopeAll", { n: total })}
            />
            <div className="ml-6 text-caption text-text-secondary">{t("scopeAllHint")}</div>
            <Radio name="scope" value="some" checked={scope === "some"} onChange={() => setScope("some")} label={t("scopeSome")} />
            {scope === "some" ? (
              <div className="ml-6 w-40">
                <TextField
                  label={t("boxNumbers")}
                  value={boxesText}
                  onChange={setBoxesText}
                  placeholder="3, 7"
                  error={boxesText && !boxes ? t("boxesBad", { n: total }) : undefined}
                />
              </div>
            ) : null}
            <Checkbox label={t("withQr")} checked={qr} onChange={setQr} />
          </fieldset>
          <div className="rounded-control bg-info-bg px-3 py-2.5 text-caption text-text-secondary">{t("printerInfo")}</div>
          {err.message ? <Alert tone="danger" title={err.message} /> : null}
          <Button size="lg" icon={Printer} disabled={!ok || count === 0} loading={saving || props.busy} onClick={() => void print()}>
            {t("printN", { n: count })}
          </Button>
        </>
      )}
    </aside>
  );
}

function PlacesDialog({ r, onClose }: { r: Row; onClose: () => void }) {
  const t = useTranslations("orders.boxLabels");
  const qc = useQueryClient();
  const [places, setPlaces] = useState(r.places ? String(r.places) : "");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const n = Number(places);
  const valid = Number.isInteger(n) && n >= 1 && n <= 999;

  async function save() {
    setBusy(true);
    setError(null);
    try {
      await ensureCsrf();
      await unwrap(api.PUT("/api/box-labels/{orderId}/places", { params: { path: { orderId: r.orderId } }, body: { places: n } }));
      await qc.invalidateQueries({ queryKey: ["box-labels"] });
      onClose();
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  }

  const err = describeError(error);
  return (
    <Modal
      open
      onClose={onClose}
      title={t("placesTitle", { order: r.number })}
      primaryAction={{ label: t("save"), onClick: () => void save(), loading: busy, disabled: !valid }}
    >
      <div className="flex flex-col gap-3">
        <p className="text-text-secondary">{t("placesText")}</p>
        <TextField
          label={t("boxesCount")}
          inputMode="numeric"
          value={places}
          onChange={(v) => setPlaces(v.replace(/\D/g, "").slice(0, 3))}
          autoFocus
        />
        {err.message ? <Alert tone="danger" title={err.message} /> : null}
      </div>
    </Modal>
  );
}
