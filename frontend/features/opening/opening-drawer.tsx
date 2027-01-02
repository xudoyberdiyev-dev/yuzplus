"use client";

import { Check, CircleAlert, Download, FileSpreadsheet, Trash2, Upload, X } from "lucide-react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { useRouter } from "next/navigation";
import { useRef, useState } from "react";
import { FileLink } from "@/components/ui/file-link";
import { Alert } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { DocumentHeader } from "@/components/ui/document-header";
import { Drawer } from "@/components/ui/drawer";
import { HistoryTimeline } from "@/components/ui/history-timeline";
import { Modal } from "@/components/ui/modal";
import { RowMenu } from "@/components/ui/row-menu";
import { Select } from "@/components/ui/select";
import { Checkbox } from "@/components/ui/selection-controls";
import { ErrorState, ForbiddenState, Skeleton } from "@/components/ui/system-states";
import { Tabs } from "@/components/ui/tabs";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { can, canAny } from "@/features/auth/can";
import { useMe } from "@/features/auth/session";
import { moduleShown } from "@/features/auth/use-feature";
import { formatIsoDate, parseMoneyInput, parseUzDate, todayTashkent } from "@/features/counterparties/api";
import { DeactivateDialog } from "@/features/organization/deactivate-dialog";
import { useBranchList, useWarehouses, zoneLabel, useWarehouseOptions } from "@/features/organization/api";
import { Steps } from "@/features/payments/payment-doc-page";
import { InfoRow } from "@/features/warehouse-transfers/transfer-doc-page";
import { searchProducts } from "@/features/prices/api";
import { describeError } from "@/features/setup/form-error";
import { api, unwrap } from "@/lib/api/client";
import { formatMoney, formatQuantity, parseQuantity, qtyText } from "@/lib/format";
import { QtyScaleGate } from "@/features/qty/qty-scale-gate";
import { fracOf, qtyTotals, useQtyScale, type QtyScaleOf } from "@/features/qty/use-qty-scale";
import {
  OPENING_APPROVE,
  OPENING_CANCEL,
  OPENING_CREATE,
  OPENING_GOODS,
  duplicateKey,
  fetchOpening,
  lineTotal,
  openingKey,
  tiyinToMoney,
  uploadOpening,
  useCancelOpening,
  useOpening,
  usePostOpening,
  useSaveOpening,
  type DraftLine,
  type OpeningDetail,
  type OpeningImportResult,
} from "./api";
import { OpeningStatusBadge } from "./opening-page";

/**
 * Mutatsiyalar muharrirdan tashqarida: saqlash qatorlar sonini (yoki holatni) oʻzgartirsa muharrir qayta quriladi (key),
 * lekin «saqlash → oʻtkazish» zanjiri, uning xabarlari va `isPending` yoʻqolmasligi kerak.
 */
function useOpeningMutations() {
  return { save: useSaveOpening(), post: usePostOpening(), cancel: useCancelOpening() };
}
type OpeningMutations = ReturnType<typeof useOpeningMutations>;

export function OpeningDrawer(props: { id: number | null; canEdit: boolean; onClose: () => void; onCreated: (id: number) => void }) {
  const t = useTranslations("opening");
  const KIND = t("title");
  const doc = useOpening(props.id);
  const mutations = useOpeningMutations();
  if (props.id !== null && doc.error)
    return (
      <Drawer open onClose={props.onClose} size="lg" kind={KIND} title="BQ">
        <ErrorState onRetry={() => doc.refetch()} />
      </Drawer>
    );
  if (props.id !== null && !doc.data)
    return (
      <Drawer open onClose={props.onClose} size="lg" kind={KIND} title={t("drawer.loading")}>
        <Skeleton className="h-40 w-full" />
      </Drawer>
    );
  const d = doc.data ?? null;
  // Import yoki saqlashdan keyin qatorlar serverdan qayta oʻqiladi — muharrir yangidan quriladi.
  return (
    <QtyScaleGate>
      <Editor key={d ? `${d.id}-${d.status}-${d.lines.length}-${d.fileName ?? ""}` : "new"} doc={d} {...props} {...mutations} />
    </QtyScaleGate>
  );
}

/** BQ (tovar) hujjati — toʻliq sahifa (prototip `OpeningDoc`): `/opening/goods/new` va `/opening/goods/[id]`. */
export function OpeningDocPage({ id }: { id: number | null }) {
  const t = useTranslations("opening");
  const me = useMe();
  const router = useRouter();
  const doc = useOpening(id);
  const mutations = useOpeningMutations();
  if (me.data && !canAny(me.data, ["opening.list", "opening.view"])) return <ForbiddenState description={t("forbidden")} />;
  if (id !== null && doc.error) return <ErrorState onRetry={() => doc.refetch()} />;
  if (id !== null && !doc.data)
    return (
      <div className="flex flex-col gap-4" aria-label={t("drawer.loading")}>
        <Skeleton className="h-16 w-full" />
        <Skeleton className="h-64 w-full" />
      </div>
    );
  const d = doc.data ?? null;
  return (
    <QtyScaleGate>
      <Editor
        key={d ? `${d.id}-${d.status}-${d.lines.length}-${d.fileName ?? ""}` : "new"}
        doc={d}
        {...mutations}
        page
        canEdit={can(me.data, OPENING_CREATE) && can(me.data, OPENING_GOODS)}
        onClose={() => router.push("/opening")}
        onCreated={(nid) => router.replace(`/opening/goods/${nid}`)}
      />
    </QtyScaleGate>
  );
}

/** KS5: miqdor matni haqiqiy birlikda («1,5» kg) — API dagi kichik birlikdan. */
function toDraft(d: OpeningDetail, scaleOf: QtyScaleOf): DraftLine[] {
  return d.lines.map((l) => ({
    id: l.id,
    productId: l.productId,
    productCode: l.productCode,
    productName: l.productName,
    zoneId: l.zoneId,
    batchNumber: l.batchNumber,
    producedOn: formatIsoDate(l.producedOn),
    expiryDate: formatIsoDate(l.expiryDate),
    cost: l.cost ?? null,
    bonus: l.bonus,
    qty: qtyText(l.qty, scaleOf(l.productId)),
  }));
}

const emptyAdd = {
  product: null as string | null,
  zone: null as string | null,
  batch: "",
  produced: "",
  expiry: "",
  cost: "",
  qty: "",
  bonus: false,
};

function Editor({
  doc,
  canEdit,
  onClose,
  onCreated,
  page = false,
  save,
  post,
  cancel,
}: OpeningMutations & {
  doc: OpeningDetail | null;
  canEdit: boolean;
  onClose: () => void;
  onCreated: (id: number) => void;
  /** Toʻliq sahifa (prototip `OpeningDoc`): DocumentHeader, maʼlumotlar va qatorlar boʻlimlari; aks holda — drawer. */
  page?: boolean;
}) {
  const t = useTranslations("opening");
  const KIND = t("title");
  const me = useMe();
  // KS4: «Partiya va muddat» moduli oʻchiq — partiya muddatsiz (server 9999-12-31 yozadi)
  const expiryOn = moduleShown(me.data, "mod_batch_expiry");
  const scales = useQtyScale();
  /** Qator miqdori kichik birlikda (butun, ≥ 1) yoki null — notoʻgʻri kiritish. */
  const qtyOf = (productId: number, text: string): number | null => {
    const v = parseQuantity(text.trim(), scales.of(productId));
    return v !== null && v >= 1 ? v : null;
  };
  const warehouses = useWarehouses();
  const branches = useBranchList();
  const editable = canEdit && (!doc || doc.status === "DRAFT");
  const canPost = can(me.data, OPENING_APPROVE);
  const canCancelPosted = can(me.data, OPENING_CANCEL);
  const [warehouseId, setWarehouseId] = useState<string | null>(doc ? String(doc.warehouseId) : null);
  const [date, setDate] = useState(formatIsoDate(doc?.cutoffDate ?? todayTashkent()));
  const [note, setNote] = useState(doc?.note ?? "");
  const [lines, setLines] = useState<DraftLine[]>(doc ? toDraft(doc, scales.of) : []);
  const [adding, setAdding] = useState(emptyAdd);
  const [local, setLocal] = useState<string | null>(null);
  const [dialog, setDialog] = useState<"cancel" | "import" | null>(null);
  const [tab, setTab] = useState<"doc" | "hist">("doc");
  const seen = useRef(new Map<string, { code: string; name: string }>());
  const err = describeError(save.error);
  const postErr = post.error ? describeError(post.error).message : null;
  const busy = save.isPending || post.isPending;
  // Omborlar roʻyxati hali kelmagan yoki xato bergan — `body()` omborni topa olmaydi va notoʻgʻri «Omborni tanlang» chiqadi:
  // shu paytda «Qoralamani saqlash» va «Oʻtkazish» oʻchiq turadi.
  const whWait = warehouses.isPending === true;
  const whFailed = warehouses.isError === true && !warehouses.data;
  const whBlocked = whWait || whFailed;
  // `busy` keyingi chizilishda yangilanadi — tez ikkinchi bosish undan oʻtib ketadi; ref darhol qulflaydi
  const locked = useRef(false);
  // Yangi hujjat saqlandi, sahifa hali almashmadi: keyingi saqlash shu hujjatga yoziladi (ikkinchi hujjat yaratilmaydi)
  const createdId = useRef<number | undefined>(undefined);

  const activeWarehouses = (warehouses.data ?? []).filter((w) => w.active || String(w.id) === warehouseId);
  const warehouseOptions = useWarehouseOptions(activeWarehouses);
  const warehouse = activeWarehouses.find((w) => String(w.id) === warehouseId) ?? null;
  // Roʻyxat keldi, lekin tanlangan (hujjatdagi) ombor unda yoʻq — oʻchirilgan yoki tanlangan filialga kirmaydi:
  // «Omborni tanlang» emas, nima boʻlgani aytiladi; tanlov boʻsh va (qatorlar boʻlsa ham) boshqa ombor tanlash mumkin.
  const whMissing = warehouses.data !== undefined && warehouseId !== null && !warehouse;
  const zones = warehouse?.zones ?? [];
  const zoneName = (id: number) => warehouse?.zones.find((z) => z.id === id)?.name ?? doc?.lines.find((l) => l.zoneId === id)?.zone ?? "";
  const showCost = !doc || doc.totalCost != null;
  const branchName = branches.data?.find((b) => b.id === warehouse?.branchId)?.name ?? "";
  const today = todayTashkent();

  let total = 0n;
  const counted: { productId: number; qty: number }[] = [];
  for (const l of lines) {
    const c = l.bonus ? "0" : parseMoneyInput(l.cost ?? "");
    const q = qtyOf(l.productId, l.qty);
    if (q === null) continue;
    // tannarx yashirin boʻlsa ham miqdor sanaladi
    counted.push({ productId: l.productId, qty: q });
    if (c) total += lineTotal(c, q, scales.of(l.productId));
  }
  // KS5: jami miqdor birlik boʻyicha («12 · 3,5 kg»); kasr birlik boʻlsa «dona» yozilmaydi
  const qtyTotalText = qtyTotals(counted, scales.of, scales.unit);
  const qtyFrac = fracOf(counted, scales.of);
  const cutoffIso = parseUzDate(date);
  const expiredCount = lines.filter((l) => {
    const e = parseUzDate(l.expiryDate);
    return e && cutoffIso && e < cutoffIso;
  }).length;

  function body() {
    // ombor roʻyxatda yoʻq — xabar Select ostida (maydon xatosi), yuqorida takrorlanmaydi
    if (!warehouse) return (setLocal(whMissing ? null : t("errors.warehouse")), null);
    const iso = parseUzDate(date);
    if (!iso) return (setLocal(t("errors.cutoffFormat")), null);
    if (iso > today) return (setLocal(t("errors.cutoffFuture")), null);
    const out = [];
    for (const [i, l] of lines.entries()) {
      const where = t("errors.where", { row: String(i + 1), name: l.productName });
      const expiry = expiryOn ? parseUzDate(l.expiryDate) : undefined;
      if (expiryOn && !expiry) return (setLocal(t("errors.lineExpiry", { where })), null);
      const produced = parseUzDate(l.producedOn);
      if (produced === null) return (setLocal(t("errors.lineProduced", { where })), null);
      const cost = l.bonus ? "0" : l.cost === null ? undefined : parseMoneyInput(l.cost);
      if (l.cost !== null && !cost) return (setLocal(t("errors.lineCost", { where })), null);
      const qty = qtyOf(l.productId, l.qty);
      if (qty === null) return (setLocal(t("errors.lineQty", { where })), null);
      out.push({
        id: l.id,
        productId: l.productId,
        zoneId: l.zoneId,
        batchNumber: l.batchNumber.trim(),
        producedOn: produced,
        expiryDate: expiry ?? undefined,
        cost: cost ?? undefined,
        bonus: l.bonus,
        qty,
      });
    }
    setLocal(null);
    return { branchId: warehouse.branchId, warehouseId: warehouse.id, cutoffDate: iso, note: note.trim() || undefined, lines: out };
  }

  /** `then` berilsa qulfni u ochadi (saqlash → oʻtkazish — bitta amal). */
  function saveDraft(then?: (id: number) => void) {
    if (busy || locked.current) return;
    const b = body();
    if (!b) return;
    locked.current = true;
    save.mutate(
      { id: doc?.id ?? createdId.current, body: b },
      {
        onError: () => {
          locked.current = false;
        },
        onSuccess: (d) => {
          createdId.current = d.id;
          if (then) return then(d.id);
          locked.current = false;
          toast({ tone: "success", title: t("drawer.draftSaved"), description: d.number });
          if (!doc) onCreated(d.id);
        },
      },
    );
  }

  function addLine() {
    const label = adding.product ? seen.current.get(adding.product) : undefined;
    if (!adding.product || !label) return setLocal(t("errors.product"));
    if (!adding.zone) return setLocal(t("errors.zone"));
    if (!adding.batch.trim()) return setLocal(t("errors.batch"));
    if (expiryOn && !parseUzDate(adding.expiry)) return setLocal(t("errors.expiry"));
    if (!adding.bonus && !parseMoneyInput(adding.cost)) return setLocal(t("errors.cost"));
    if (qtyOf(Number(adding.product), adding.qty) === null) return setLocal(t("errors.qty"));
    const line: DraftLine = {
      productId: Number(adding.product),
      productCode: label.code,
      productName: label.name,
      zoneId: Number(adding.zone),
      batchNumber: adding.batch.trim(),
      producedOn: adding.produced.trim(),
      expiryDate: adding.expiry.trim(),
      cost: adding.bonus ? "0" : (parseMoneyInput(adding.cost) ?? ""),
      bonus: adding.bonus,
      qty: adding.qty.trim(),
    };
    if (lines.some((l) => duplicateKey(l) === duplicateKey(line))) return setLocal(t("errors.duplicate"));
    setLines((ls) => [...ls, line]);
    // Keyingi qator koʻpincha shu zona va shu mahsulotning boshqa partiyasi.
    setAdding({ ...emptyAdd, zone: adding.zone });
    setLocal(null);
  }

  const postNow = () =>
    saveDraft((id) =>
      post.mutate(id, {
        onSuccess: (d) => {
          toast({
            tone: "success",
            title: t("drawer.posted"),
            description: t("drawer.postedDescription", {
              number: d.number,
              qty: qtyTotals(d.lines, scales.of, scales.unit),
              frac: fracOf(d.lines, scales.of),
            }),
          });
          if (!doc) onCreated(d.id);
        },
        onError: () => {
          locked.current = false;
          if (!doc) onCreated(id);
        },
      }),
    );

  const actions = (
    <>
      {doc && ((doc.status === "DRAFT" && canEdit) || (doc.status === "POSTED" && canCancelPosted)) ? (
        <Button variant="tertiary" icon={X} className="mr-auto" onClick={() => (cancel.reset(), setDialog("cancel"))}>
          {t("drawer.cancelDoc")}
        </Button>
      ) : null}
      <Button variant="secondary" onClick={onClose}>
        {t("drawer.back")}
      </Button>
      {editable ? (
        <>
          <Button
            variant={canPost ? "secondary" : "primary"}
            loading={save.isPending && !post.isPending}
            disabled={post.isPending || whBlocked}
            onClick={() => saveDraft()}
          >
            {t("drawer.saveDraft")}
          </Button>
          {canPost ? (
            <Button icon={Check} loading={post.isPending} disabled={save.isPending || whBlocked} onClick={postNow}>
              {t("drawer.post")}
            </Button>
          ) : null}
        </>
      ) : null}
    </>
  );

  const content = (
    <div className="flex flex-col gap-4">
      {editable && whFailed ? <ErrorState error={warehouses.error} onRetry={() => warehouses.refetch()} /> : null}
      {doc?.status === "CANCELLED" && doc.cancelReason ? (
        <Alert tone="info" title={t("drawer.cancelledReason", { reason: doc.cancelReason })}>
          {doc.cancelledBy}
        </Alert>
      ) : null}
      {doc?.status === "POSTED" ? (
        <Alert tone="success" title={t("drawer.postedTitle")}>
          {t("drawer.postedHint")}
        </Alert>
      ) : null}
      {page && !editable && doc ? (
        <section className="rounded-card border border-border bg-surface">
          <h2 className="border-b border-border px-5 py-4 text-subtitle">{t("doc.info")}</h2>
          <dl className="flex flex-col px-5 py-2">
            <InfoRow k={t("doc.branch")} v={branchName} />
            <InfoRow k={t("drawer.warehouse")} v={warehouse?.name ?? doc.warehouse ?? "—"} />
            <InfoRow k={t("drawer.cutoffDate")} v={date} />
            <InfoRow k={t("doc.source")} v={doc.fileName ?? t("doc.manual")} />
            <InfoRow k={t("doc.createdBy")} v={doc.createdBy} />
            {doc.note ? <InfoRow k={t("drawer.note")} v={doc.note} /> : null}
          </dl>
        </section>
      ) : (
        <div
          className={
            page ? "grid grid-cols-1 gap-4 rounded-card border border-border bg-surface p-5 md:grid-cols-3" : "grid grid-cols-3 gap-4"
          }
        >
          <Select
            label={t("drawer.warehouse")}
            value={whMissing ? null : warehouseId}
            onChange={(v) => (setWarehouseId(v), setLines([]), setAdding(emptyAdd), setLocal(null))}
            disabled={!editable || (doc !== null && lines.length > 0 && !whMissing)}
            options={warehouseOptions}
            loading={whWait}
            error={editable && whMissing ? t("errors.warehouseMissing") : undefined}
            hint={editable && doc && lines.length > 0 && !whMissing ? t("drawer.warehouseLocked") : undefined}
            required
          />
          <TextField
            variant="date"
            label={t("drawer.cutoffDate")}
            value={date}
            onChange={setDate}
            placeholder={t("drawer.datePlaceholder")}
            disabled={!editable}
            required
          />
          <TextField
            label={t("drawer.note")}
            value={note}
            onChange={setNote}
            disabled={!editable}
            placeholder={t("drawer.notePlaceholder")}
          />
        </div>
      )}

      {editable && warehouse ? (
        <div className="grid grid-cols-4 items-end gap-3 rounded-card border border-border p-3">
          <Select
            label={t("drawer.product")}
            value={adding.product}
            loadOptions={async (q) => {
              const found = await searchProducts(q);
              found.forEach((o) => seen.current.set(o.value, { code: o.sub, name: o.label }));
              return found;
            }}
            onChange={(v) => setAdding((a) => ({ ...a, product: v }))}
            placeholder={t("drawer.productPlaceholder")}
            options={[]}
            className="col-span-3"
          />
          <Select
            label={t("drawer.zone")}
            value={adding.zone}
            onChange={(v) => setAdding((a) => ({ ...a, zone: v }))}
            options={zones.map((z) => ({ value: String(z.id), label: z.name, sub: zoneLabel(z.type) }))}
          />
          <TextField label={t("drawer.batch")} value={adding.batch} onChange={(v) => setAdding((a) => ({ ...a, batch: v }))} />
          <TextField
            variant="date"
            label={t("drawer.produced")}
            value={adding.produced}
            onChange={(v) => setAdding((a) => ({ ...a, produced: v }))}
            placeholder="KK.OO.YYYY"
          />
          {expiryOn ? (
            <TextField
              variant="date"
              label={t("drawer.expiry")}
              value={adding.expiry}
              onChange={(v) => setAdding((a) => ({ ...a, expiry: v }))}
              placeholder="KK.OO.YYYY"
            />
          ) : null}
          <TextField
            label={t("drawer.qty")}
            value={adding.qty}
            onChange={(v) => setAdding((a) => ({ ...a, qty: v }))}
            inputMode="numeric"
            suffix={t("drawer.unit")}
          />
          <TextField
            label={t("drawer.cost")}
            value={adding.bonus ? "0" : adding.cost}
            onChange={(v) => setAdding((a) => ({ ...a, cost: v }))}
            inputMode="decimal"
            suffix={t("drawer.currency")}
            disabled={adding.bonus}
            className="col-span-2"
          />
          <Checkbox
            label={t("drawer.bonusBatch")}
            description={t("drawer.bonusHint")}
            checked={adding.bonus}
            onChange={(v) => setAdding((a) => ({ ...a, bonus: v }))}
          />
          <Button variant="secondary" onClick={addLine}>
            {t("drawer.addLine")}
          </Button>
        </div>
      ) : null}

      {local ? <Alert tone="danger" title={local} /> : null}
      {err.message ? <Alert tone="danger" title={err.message} /> : null}
      {post.error ? (
        <Alert tone="danger" title={t("fin.postFailed")}>
          {postErr}
        </Alert>
      ) : null}
      {expiredCount > 0 ? (
        <Alert tone="warning" title={t("drawer.expiredCount", { count: expiredCount })}>
          {t("drawer.expiredHint")}
        </Alert>
      ) : null}

      <div className="flex items-center justify-between gap-3">
        <h3 className="text-subtitle">
          {t("drawer.lines", { count: formatQuantity(lines.length) })}
          <span className="ml-3 text-body font-normal text-text-secondary">
            {t("drawer.linesQty", { qty: qtyTotalText, frac: qtyFrac })}
            {showCost ? ` · ${t("drawer.linesSum", { sum: formatMoney(tiyinToMoney(total)) })}` : ""}
          </span>
        </h3>
        {editable && doc ? (
          <Button variant="tertiary" icon={Upload} onClick={() => setDialog("import")}>
            {t("drawer.importExcel")}
          </Button>
        ) : null}
      </div>
      {editable && !doc ? <p className="text-caption text-text-secondary">{t("drawer.importAfterSave")}</p> : null}
      <div className="overflow-x-auto rounded-card border border-border">
        <table className="w-full text-table">
          <thead className="bg-table-header text-left text-text-secondary">
            <tr>
              <th className="px-3 py-2 font-medium">{t("drawer.product")}</th>
              <th className="px-3 py-2 font-medium">{t("drawer.zone")}</th>
              <th className="px-3 py-2 font-medium">{t("drawer.batch")}</th>
              {expiryOn ? <th className="px-3 py-2 font-medium">{t("drawer.expiry")}</th> : null}
              <th className="px-3 py-2 text-right font-medium">{t("drawer.qty")}</th>
              {showCost ? <th className="px-3 py-2 text-right font-medium">{t("drawer.costColumn")}</th> : null}
              {editable ? <th className="w-10" /> : null}
            </tr>
          </thead>
          <tbody>
            {lines.length === 0 ? (
              <tr>
                <td colSpan={7} className="px-3 py-6 text-center text-text-secondary">
                  {editable ? (warehouse ? t("drawer.noLinesHint") : t("drawer.chooseWarehouseFirst")) : t("drawer.noLines")}
                </td>
              </tr>
            ) : (
              lines.map((l, i) => {
                const e = parseUzDate(l.expiryDate);
                const expired = Boolean(e && cutoffIso && e < cutoffIso);
                return (
                  <tr key={`${duplicateKey(l)}-${i}`} className="border-t border-border">
                    <td className="px-3 py-2">
                      <span className="font-mono text-text-secondary">{l.productCode}</span> {l.productName}
                    </td>
                    <td className="px-3 py-2">{zoneName(l.zoneId)}</td>
                    <td className="px-3 py-2 font-mono">
                      <span className="flex items-center gap-2">
                        {l.batchNumber}
                        {l.bonus ? <Badge tone="info">{t("drawer.bonus")}</Badge> : null}
                      </span>
                    </td>
                    {expiryOn ? (
                      <td className="px-3 py-2 tabular-nums">
                        {expired ? (
                          <Badge tone="danger" icon={CircleAlert}>
                            {t("drawer.expired", { date: l.expiryDate })}
                          </Badge>
                        ) : (
                          l.expiryDate
                        )}
                      </td>
                    ) : null}
                    <td className="px-3 py-2 text-right tabular-nums">
                      {(() => {
                        const v = qtyOf(l.productId, l.qty);
                        return v === null ? l.qty : formatQuantity(v, scales.of(l.productId));
                      })()}
                    </td>
                    {showCost ? (
                      <td className="px-3 py-2 text-right tabular-nums">
                        {parseMoneyInput(l.cost ?? "") ? formatMoney(parseMoneyInput(l.cost ?? "")!) : (l.cost ?? "—")}
                      </td>
                    ) : null}
                    {editable ? (
                      <td className="px-1">
                        <Button
                          variant="icon"
                          icon={Trash2}
                          aria-label={t("drawer.removeLine")}
                          onClick={() => setLines((ls) => ls.filter((_, j) => j !== i))}
                        />
                      </td>
                    ) : null}
                  </tr>
                );
              })
            )}
          </tbody>
        </table>
      </div>
    </div>
  );

  const dialogs = (
    <>
      {dialog === "import" && doc ? (
        <ImportDialog
          id={doc.id}
          onClose={() => setDialog(null)}
          // Kalit oʻzgarmasa ham (shu nom, shu qator soni) muharrir qatorlari serverdagi yangi qatorlar bilan almashadi —
          // aks holda «Oʻtkazish» eski qatorlarni saqlab oʻtkazadi (sinovchi 13-ssenariy)
          onLoaded={(fresh) => setLines(toDraft(fresh, scales.of))}
        />
      ) : null}
      {dialog === "cancel" && doc ? (
        <DeactivateDialog
          title={t("drawer.cancelTitle", { number: doc.number })}
          consequence={doc.status === "POSTED" ? t("drawer.cancelPosted") : t("drawer.cancelDraft")}
          actionLabel={t("drawer.cancelDoc")}
          pending={cancel.isPending}
          error={cancel.error}
          onClose={() => setDialog(null)}
          onConfirm={(reason) =>
            cancel.mutate(
              { id: doc.id, reason },
              { onSuccess: () => (toast({ tone: "success", title: t("drawer.cancelled"), description: doc.number }), setDialog(null)) },
            )
          }
        />
      ) : null}
    </>
  );

  if (page) {
    const cancelable = doc && ((doc.status === "DRAFT" && canEdit) || (doc.status === "POSTED" && canCancelPosted));
    const st = doc?.status ?? "DRAFT";
    return (
      <div className="flex min-w-0 flex-col gap-4 pb-12">
        <DocumentHeader
          parent={{ label: KIND, href: "/opening" }}
          crumb={doc ? doc.number : t("doc.crumbNew")}
          crumbMono={Boolean(doc)}
          title={doc ? t("type.GOODS") : t("drawer.newTitle")}
          number={doc?.number}
          status={doc ? <OpeningStatusBadge status={doc.status} /> : undefined}
          sub={warehouse ? [branchName, warehouse.name, date].filter(Boolean).join(" · ") : undefined}
          meta={
            <Steps
              steps={[
                { label: t("doc.stepDraft"), state: st === "DRAFT" ? "cur" : st === "CANCELLED" ? "fail" : "done" },
                { label: t("doc.stepPosted"), state: st === "POSTED" ? "done" : "next" },
              ]}
            />
          }
          actions={
            <>
              {cancelable ? (
                <RowMenu
                  label={t("doc.more")}
                  items={[
                    {
                      key: "cancel",
                      label: t("drawer.cancelDoc"),
                      icon: <X size={16} strokeWidth={1.5} aria-hidden />,
                      onSelect: () => (cancel.reset(), setDialog("cancel")),
                    },
                  ]}
                />
              ) : null}
              {editable ? (
                <>
                  <Button
                    variant={canPost ? "secondary" : "primary"}
                    loading={save.isPending && !post.isPending}
                    disabled={post.isPending || whBlocked}
                    onClick={() => saveDraft()}
                  >
                    {t("drawer.saveDraft")}
                  </Button>
                  {canPost ? (
                    <Button icon={Check} loading={post.isPending} disabled={save.isPending || whBlocked} onClick={postNow}>
                      {t("drawer.post")}
                    </Button>
                  ) : null}
                </>
              ) : null}
            </>
          }
        />
        <Tabs
          items={[
            { key: "doc", label: t("doc.tabDoc") },
            { key: "hist", label: t("doc.tabHist") },
          ]}
          value={tab}
          onChange={(k) => setTab(k === "hist" ? "hist" : "doc")}
        />
        {tab === "hist" ? (
          doc ? (
            <OpeningHistory id={doc.id} />
          ) : (
            <HistoryTimeline query={{ data: [], error: null, refetch: () => undefined }} label={(a) => a} />
          )
        ) : null}
        {/* Yangi hujjat shakli «Tarix»da ham saqlanib turadi (yashiriladi, oʻchirilmaydi). */}
        <div className={tab === "hist" ? "hidden" : "contents"}>{content}</div>
        {dialogs}
      </div>
    );
  }

  return (
    <Drawer
      open
      onClose={onClose}
      size="lg"
      kind={doc ? `${KIND} · ${doc.createdBy}` : KIND}
      title={doc ? doc.number : t("drawer.newTitle")}
      subtitle={doc?.fileName ? t("drawer.excelFile", { name: doc.fileName }) : undefined}
      status={doc ? <OpeningStatusBadge status={doc.status} /> : undefined}
      actions={actions}
    >
      {content}
      {dialogs}
    </Drawer>
  );
}

/** Excelʼdan qatorlar: avval tekshiriladi, xato boʻlmasa — qoralama qatorlari almashtiriladi (hammasi yoki hech narsa). */
function ImportDialog({ id, onClose, onLoaded }: { id: number; onClose: () => void; onLoaded: (fresh: OpeningDetail) => void }) {
  const t = useTranslations("opening.import");
  const input = useRef<HTMLInputElement>(null);
  const qc = useQueryClient();
  const [file, setFile] = useState<File | null>(null);
  const [result, setResult] = useState<OpeningImportResult | null>(null);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [reloadFailed, setReloadFailed] = useState(false);
  const err = describeError(error);
  const ready = result !== null && result.errors.length === 0 && result.rows > 0;

  async function run(apply: boolean) {
    if (!file) return;
    setPending(true);
    setError(null);
    try {
      const r = await uploadOpening(id, file, apply);
      setResult(r);
      if (r.applied) {
        toast({ tone: "success", title: t("loaded"), description: t("loadedDescription", { count: formatQuantity(r.rows) }) });
        await refresh();
      }
    } catch (e) {
      setError(e);
    } finally {
      setPending(false);
    }
  }

  /** Qatorlar serverda almashtirildi; muharrir yangi qatorlarni olmaguncha dialog yopilmaydi (aks holda eski qatorlar oʻtkaziladi). */
  async function refresh() {
    let fresh: OpeningDetail;
    try {
      fresh = await fetchOpening(id);
    } catch {
      setReloadFailed(true);
      return;
    }
    setReloadFailed(false);
    qc.setQueryData(openingKey(id), fresh);
    onLoaded(fresh);
    onClose();
  }

  async function retryRefresh() {
    setPending(true);
    try {
      await refresh();
    } finally {
      setPending(false);
    }
  }

  return (
    <Modal
      open
      onClose={onClose}
      size="lg"
      title={t("title")}
      primaryAction={
        reloadFailed
          ? { label: t("reloadRetry"), loading: pending, onClick: () => void retryRefresh() }
          : ready
            ? { label: t("apply", { count: formatQuantity(result.rows) }), loading: pending, onClick: () => run(true) }
            : { label: t("check"), loading: pending, disabled: !file, onClick: () => run(false) }
      }
    >
      <div className="flex flex-col gap-4">
        <p className="text-text-secondary">{t("help")}</p>
        <div className="flex flex-wrap items-center gap-3">
          <input
            ref={input}
            type="file"
            accept=".xlsx,application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            className="sr-only"
            onChange={(e) => (setFile(e.target.files?.[0] ?? null), setResult(null), setError(null))}
          />
          <Button variant="secondary" icon={FileSpreadsheet} onClick={() => input.current?.click()}>
            {file ? t("chooseOther") : t("choose")}
          </Button>
          <span className="text-text-secondary">{file ? file.name : t("noFile")}</span>
          <FileLink
            href="/api/opening-balances/import-template"
            className="ml-auto inline-flex items-center gap-1 text-primary hover:underline"
            download
          >
            <Download size={16} strokeWidth={1.5} aria-hidden />
            {t("template")}
          </FileLink>
        </div>
        {err.message ? <Alert tone="danger" title={err.message} /> : null}
        {reloadFailed ? (
          <Alert tone="danger" title={t("reloadFailed")}>
            {t("reloadFailedHint")}
          </Alert>
        ) : null}
        {result ? (
          result.errors.length > 0 ? (
            <div className="flex flex-col gap-2">
              <Alert tone="danger" title={t("errorsTitle", { count: formatQuantity(result.errors.length) })}>
                {t("errorsHint")}
              </Alert>
              <ul className="max-h-64 overflow-y-auto rounded-card border border-border">
                {result.errors.map((e) => (
                  <li key={`${e.row}-${e.message}`} className="flex gap-3 border-b border-border px-3 py-2 last:border-b-0">
                    <span className="w-20 shrink-0 font-mono text-text-secondary">{t("row", { row: String(e.row) })}</span>
                    <span>{e.message}</span>
                  </li>
                ))}
              </ul>
            </div>
          ) : (
            <Alert tone="success" title={t("ok", { count: formatQuantity(result.rows) })} />
          )
        ) : null}
      </div>
    </Modal>
  );
}

const HISTORY: Record<string, "h_create" | "h_update" | "h_import" | "h_post" | "h_cancel"> = {
  create: "h_create",
  update: "h_update",
  import: "h_import",
  post: "h_post",
  cancel: "h_cancel",
};

/** BQ «Tarix» yorligʻi (prototip `OpeningDoc` → `HistoryTimeline`): audit jurnalidan, kunlar boʻyicha. */
function OpeningHistory({ id }: { id: number }) {
  const t = useTranslations("opening.doc");
  const q = useQuery({
    queryKey: ["openings", "history", id],
    queryFn: () => unwrap(api.GET("/api/opening-balances/{id}/history", { params: { path: { id } } })),
  });
  const data = q.data?.map((e) => ({ ...e, employee: e.employee ?? undefined, reason: e.reason ?? undefined }));
  return (
    <HistoryTimeline
      query={{ data, error: q.error, refetch: q.refetch }}
      label={(a) => {
        const k = HISTORY[a.split(".").pop() ?? ""];
        return k ? t(k) : a;
      }}
    />
  );
}
