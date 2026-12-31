"use client";

import {
  CalendarDays,
  Check,
  ChevronDown,
  ChevronUp,
  CircleAlert,
  FileDown,
  FileSpreadsheet,
  Info,
  ListPlus,
  Lock,
  Plus,
  Printer,
  RotateCcw,
  Send,
  Store,
  TriangleAlert,
  Truck,
  X,
} from "lucide-react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { useRouter } from "next/navigation";
import { useEffect, useRef, useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { DocumentHeader } from "@/components/ui/document-header";
import { Drawer } from "@/components/ui/drawer";
import { RowMenu, type RowMenuItem } from "@/components/ui/row-menu";
import { Modal } from "@/components/ui/modal";
import { Select } from "@/components/ui/select";
import { Checkbox } from "@/components/ui/selection-controls";
import { ErrorState, Skeleton } from "@/components/ui/system-states";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { can } from "@/features/auth/can";
import { useFeature } from "@/features/auth/use-feature";
import { ensureCsrf, useMe } from "@/features/auth/session";
import { formatIsoDate, parseUzDate } from "@/features/counterparties/api";
import { DeactivateDialog } from "@/features/organization/deactivate-dialog";
import { useWarehouses, useWarehouseOptions } from "@/features/organization/api";
import { searchProducts } from "@/features/prices/api";
import { describeError } from "@/features/setup/form-error";
import { api, unwrap } from "@/lib/api/client";
import { ApiError } from "@/lib/api/errors";
import { formatDateTime, formatMoney, formatQuantity, hasExpiry, parseQuantity, qtyText } from "@/lib/format";
import { qtyTotals, useQtyScale } from "@/features/qty/use-qty-scale";
import {
  APPROVE_BRANCH,
  APPROVE_DIRECTOR,
  ORDER_CANCEL,
  ORDER_CANCEL_PICK,
  ORDER_CREATE,
  ORDER_DISCOUNT,
  ORDER_MANAGE,
  canApprove,
  canCancelOrder,
  defaultPaymentType,
  loadOrder,
  searchCustomers,
  useApproveOrder,
  useCancelOrder,
  useOrder,
  useProductsStock,
  useRejectOrder,
  useReturnOrder,
  useSaveOrder,
  useSubmitOrder,
  belowCostAsked,
  useOrderAdvice,
  submitsDirectly,
  type OrderDetail,
  type OrderIssue,
  type SubmitAdvice,
  type OrderRequest,
  codesExportUrl,
} from "./api";
import { BelowCostDialog, type BelowCostChoice } from "./below-cost-dialog";
import { CatalogView } from "./catalog-dialog";
import { CLIENT_DOCS_PERMISSIONS, ClientDocsModal } from "./client-docs";
import { FORM_TYPES, InvoiceFormsModal, type FormType } from "./invoice-forms";
import { formatPct, parsePct, pctText } from "./discount";
import { OrderCardAside, OrderCardBody, OrderStepper } from "./order-card";
import { CustomerStateRow, RecentOrders, limitFact, useCustomerCredit, type LimitFact, type PreviousOrder } from "./customer-state";
import { clearOpenDraft, draftFormFor, readDraftBackup, readOpenDraft, writeDraftBackup, writeOpenDraft } from "./open-draft";
import { OrderStatusBadge, day } from "./orders-page";
import { QueuePanel } from "./queue";
import { FileLink } from "@/components/ui/file-link";
import { openFile } from "@/lib/files";

const PAYMENT_VALUES = ["TRANSFER", "CASH", "ONLINE"] as const;

type Frame = "drawer" | "page";

/**
 * Buyurtma hujjati toʻliq SAHIFA sifatida (prototip `OrderEntry` / `OrderCard`): `/orders/new`, `/orders/[id]`.
 * Yopish — roʻyxatga qaytish; yangi buyurtma saqlanganda manzil `/orders/<id>` ga almashadi.
 */
export function OrderDocumentPage({ id, preset }: { id: number | null; preset?: { customerId: number; customerLabel: string } }) {
  const router = useRouter();
  return (
    <OrderDrawer
      frame="page"
      id={id}
      preset={preset}
      onClose={() => (clearOpenDraft(), router.push("/orders"))}
      onCreated={(newId) => router.replace(`/orders/${newId}`)}
    />
  );
}

/** preset — yangi buyurtmada oldindan tanlangan mijoz (masalan, bosh sahifadagi «Mijoz holati»dan). */
export function OrderDrawer(props: {
  id: number | null;
  onClose: () => void;
  onCreated: (id: number) => void;
  preset?: { customerId: number; customerLabel: string };
  frame?: Frame;
}) {
  const t = useTranslations("orders");
  const tc = useTranslations("common");
  const doc = useOrder(props.id);
  // KS5-4: kasr birlik aniqliklari yuklanguncha tahrir ochilmaydi (aks holda «1,25» kg notoʻgʻri oʻqiladi)
  const scales = useQtyScale();
  const failed = Boolean(doc.error) || scales.error;
  const retry = () => (doc.error ? void doc.refetch() : scales.retry());
  if (props.frame === "page" && ((props.id !== null && (doc.error || !doc.data)) || !scales.ready))
    return (
      <div className="flex flex-col gap-4">
        <DocumentHeader
          parent={{ label: t("page.parent"), href: "/orders" }}
          crumb={failed ? t("page.title") : tc("loading")}
          title={t("page.title")}
        />
        {failed ? <ErrorState onRetry={retry} /> : <Skeleton className="h-40 w-full" />}
      </div>
    );
  if ((props.id !== null && doc.error) || scales.error)
    return (
      <Drawer open onClose={props.onClose} size="lg" kind={t("drawer.kind")} title="BY">
        <ErrorState onRetry={retry} />
      </Drawer>
    );
  if ((props.id !== null && !doc.data) || !scales.ready)
    return (
      <Drawer open onClose={props.onClose} size="lg" kind={t("drawer.kind")} title={tc("loading")}>
        <Skeleton className="h-40 w-full" />
      </Drawer>
    );
  const d = doc.data ?? null;
  return <Editor key={d ? `${d.id}-${d.status}` : "new"} doc={d} {...props} />;
}

interface DraftLine {
  productId: number;
  productCode: string;
  productName: string;
  qty: string;
  /** Chegirma % (E7); boʻsh — mijozning standart chegirmasi */
  discount?: string;
}

/** Toshkent boʻyicha bugun (+ kun), ISO `YYYY-MM-DD`. */
function tashkentDay(plusDays: number): string {
  return new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Tashkent" }).format(new Date(Date.now() + plusDays * 86_400_000));
}

/** Yopishda ogohlantirish: tahrirlanadigan hujjatda saqlanmagan qatorlar bor (yangi qoralama — qator qoʻshilgan boʻlsa). */
export function hasUnsavedChanges(s: { editable: boolean; isNew: boolean; dirty: boolean; lineCount: number }): boolean {
  return s.editable && (s.isNew ? s.lineCount > 0 : s.dirty);
}

function Editor({
  doc,
  onClose,
  onCreated,
  preset,
  frame = "drawer",
}: {
  doc: OrderDetail | null;
  onClose: () => void;
  onCreated: (id: number) => void;
  preset?: { customerId: number; customerLabel: string };
  frame?: Frame;
}) {
  const t = useTranslations("orders");
  const limitText = (f: LimitFact): string =>
    f.kind === "none"
      ? t("credit.notSet")
      : f.kind === "plain"
        ? formatMoney(f.limit)
        : f.kind === "over"
          ? t("catalog.fLimitOver", { limit: formatMoney(f.limit), over: formatMoney(f.over) })
          : t("catalog.fLimitFree", { limit: formatMoney(f.limit), left: formatMoney(f.left) });
  const me = useMe();
  const { of: scaleOf, unit: unitOf } = useQtyScale();
  const v2 = useFeature("new_features");
  const warehouses = useWarehouses();
  const save = useSaveOrder();
  const submit = useSubmitOrder();
  const approve = useApproveOrder();
  const back = useReturnOrder();
  const reject = useRejectOrder();
  const cancel = useCancelOrder();
  const editable = can(me.data, ORDER_CREATE) && (!doc || doc.status === "DRAFT");
  // V1T-2(c): Direktor/Admin boʻlmaganlar — avval qoralama, keyin maslahat asosida navbat yoki tasdiq
  const draftFlow = editable && !submitsDirectly(me.data?.role.code);
  // Ochiq hujjat (SPEC 208): boshqa sahifadan qaytganda saqlanmagan forma tiklanadi
  // Qoralama zaxirasi (U11): sessiyada yoʻq boʻlsa — brauzer xotirasidagi (oyna yopilgan/yangilangan) saqlanmagan forma
  const userId = me.data?.id ?? null;
  const [{ form: restored, backupAt }] = useState(() => {
    if (!editable) return { form: null, backupAt: null };
    const open = draftFormFor(readOpenDraft(), doc?.id ?? null);
    if (open) return { form: open, backupAt: null };
    const b = userId === null ? null : readDraftBackup(userId, doc?.id ?? null);
    return b ? { form: b.form, backupAt: b.at } : { form: null, backupAt: null };
  });
  const [warehouseId, setWarehouseId] = useState<string | null>(restored ? restored.warehouseId : doc ? String(doc.warehouseId) : null);
  const [customer, setCustomer] = useState<string | null>(
    restored ? restored.customer : doc ? String(doc.customerId) : preset ? String(preset.customerId) : null,
  );
  const [customerLabel, setCustomerLabel] = useState(restored?.customerLabel ?? doc?.customer ?? preset?.customerLabel ?? "");
  const [deliveryType, setDeliveryType] = useState<string | null>(restored ? restored.deliveryType : (doc?.deliveryType ?? "DELIVERY"));
  // Yangi buyurtmada yetkazish sanasi — ertaga (prototip), Toshkent vaqti
  const [deliveryDate, setDeliveryDate] = useState(
    () => restored?.deliveryDate ?? (doc ? formatIsoDate(doc.deliveryDate) : formatIsoDate(tashkentDay(1))),
  );
  const [address, setAddress] = useState(restored?.address ?? doc?.address ?? "");
  const [paymentType, setPaymentType] = useState<string | null>(restored ? restored.paymentType : (doc?.paymentType ?? "TRANSFER"));
  const [note, setNote] = useState(restored?.note ?? doc?.note ?? "");
  // Buyurtma sanasi — server qoʻyadi (yaratilgan kun, Toshkent vaqti); yangi buyurtmada bugun
  const [orderDate] = useState(() => formatIsoDate(doc?.orderDate ?? tashkentDay(0)));
  const [lines, setLines] = useState<DraftLine[]>(
    restored
      ? restored.lines
      : doc
        ? doc.lines.map((l) => ({
            productId: l.productId,
            productCode: l.productCode,
            productName: l.productName,
            qty: qtyText(l.qty, scaleOf(l.productId)),
            discount: pctText(l.discountPct),
          }))
        : [],
  );
  const [adding, setAdding] = useState<{ product: string | null; qty: string }>({ product: null, qty: "" });
  const [local, setLocal] = useState<string | null>(null);
  const [dialog, setDialog] = useState<"catalog" | "reject" | "cancel" | "discard" | null>(null);
  // TK-9: tannarxdan past sotuv sababi oynasi — qaysi qoralama yuboriladi
  const [belowCostFor, setBelowCostFor] = useState<number | null>(null);
  // O18: 5 xil faktura — oldindan koʻrish va qoʻlda tuzatish oynasi
  const [invoiceForm, setInvoiceForm] = useState<FormType | null>(null);
  const [clientDocs, setClientDocs] = useState(false);
  const seen = useRef(new Map<string, { code: string; name: string }>());
  const credit = useCustomerCredit(warehouseId ? Number(warehouseId) : null, editable && customer ? Number(customer) : null);
  const err = describeError(save.error ?? submit.error ?? approve.error ?? back.error);

  const activeWarehouses = (warehouses.data ?? []).filter((w) => w.active || String(w.id) === warehouseId);
  const warehouseOptions = useWarehouseOptions(activeWarehouses);
  // Yagona faol ombor — yangi buyurtmada avtomatik tanlanadi (prototip)
  const onlyWarehouse = editable && !doc && activeWarehouses.length === 1 ? String(activeWarehouses[0].id) : null;
  useEffect(() => {
    // eslint-disable-next-line react-hooks/set-state-in-effect -- omborlar yuklangach bir marta
    if (onlyWarehouse && warehouseId === null) setWarehouseId(onlyWarehouse);
  }, [onlyWarehouse, warehouseId]);
  const isApprover = canApprove(doc?.approvalLevel ?? null, can(me.data, APPROVE_BRANCH), can(me.data, APPROVE_DIRECTOR));
  const own = doc ? doc.createdById === me.data?.id : true;
  const cancellable =
    doc !== null &&
    canCancelOrder(doc.status, {
      own,
      cancel: can(me.data, ORDER_CANCEL),
      manage: can(me.data, ORDER_MANAGE),
      cancelPick: can(me.data, ORDER_CANCEL_PICK),
    });
  const serverLine = (productId: number) => doc?.lines.find((l) => l.productId === productId);
  // U11: saqlanmagan qatorlar va «Tez qoʻshish»da tanlangan mahsulot — joriy qoldiq, yaqin muddat, narx
  const liveIds = editable
    ? [...lines.filter((l) => !serverLine(l.productId)).map((l) => l.productId), ...(adding.product ? [Number(adding.product)] : [])]
    : [];
  const live = useProductsStock(warehouseId ? Number(warehouseId) : null, customer ? Number(customer) : null, liveIds);
  const liveOf = (productId: number) => live.data?.get(productId);
  const pickedLive = adding.product ? liveOf(Number(adding.product)) : undefined;
  const addingScale = adding.product ? scaleOf(Number(adding.product)) : 0;
  const dirty =
    doc !== null &&
    (lines.length !== doc.lines.length ||
      lines.some(
        (l, i) =>
          l.productId !== doc.lines[i]?.productId ||
          parseQuantity(l.qty, scaleOf(l.productId)) !== doc.lines[i]?.qty ||
          (l.discount ?? "") !== pctText(doc.lines[i]?.discountPct),
      ));
  const discountRight = can(me.data, ORDER_DISCOUNT);
  const unsaved = hasUnsavedChanges({ editable, isNew: doc === null, dirty, lineCount: lines.length });
  const adviceOn = draftFlow && doc !== null && doc.status === "DRAFT" && !dirty;
  const advice = useOrderAdvice(
    doc?.id ?? null,
    adviceOn,
    doc ? `${doc.total}|${doc.customerId}|${doc.lines.map((l) => `${l.productId}:${l.qty}:${l.discountPct ?? ""}`).join(",")}` : "",
  );
  // Saqlanmagan qatorlar bilan sahifani yopish / yangilash — brauzer ogohlantiradi (SPEC 6)
  useEffect(() => {
    if (!unsaved) return;
    const warn = (e: BeforeUnloadEvent) => e.preventDefault();
    window.addEventListener("beforeunload", warn);
    return () => window.removeEventListener("beforeunload", warn);
  }, [unsaved]);
  const requestClose = () => (unsaved ? setDialog("discard") : onClose());
  const discard = () => {
    if (userId !== null) writeDraftBackup(userId, doc?.id ?? null, null);
    onClose();
  };
  // Zaxiradan tiklangan qoralama — bir marta xabar; «Tashlash» formani hujjat holatiga qaytaradi
  const backupToastShown = useRef(false);
  useEffect(() => {
    if (backupAt === null || backupToastShown.current) return;
    backupToastShown.current = true;
    toast({
      tone: "info",
      title: t("drawer.draftRestored"),
      description: t("drawer.draftRestoredHint", { at: formatDateTime(new Date(backupAt)) }),
      action: {
        label: t("drawer.draftRestoredDrop"),
        onClick: () => {
          if (userId !== null) writeDraftBackup(userId, doc?.id ?? null, null);
          setWarehouseId(doc ? String(doc.warehouseId) : null);
          setCustomer(doc ? String(doc.customerId) : preset ? String(preset.customerId) : null);
          setCustomerLabel(doc?.customer ?? preset?.customerLabel ?? "");
          setDeliveryType(doc?.deliveryType ?? "DELIVERY");
          setDeliveryDate(doc ? formatIsoDate(doc.deliveryDate) : formatIsoDate(tashkentDay(1)));
          setAddress(doc?.address ?? "");
          setPaymentType(doc?.paymentType ?? "TRANSFER");
          setNote(doc?.note ?? "");
          setLines(
            doc
              ? doc.lines.map((l) => ({
                  productId: l.productId,
                  productCode: l.productCode,
                  productName: l.productName,
                  qty: qtyText(l.qty, scaleOf(l.productId)),
                  discount: pctText(l.discountPct),
                }))
              : [],
          );
        },
      },
    });
  }, [backupAt, userId, doc, preset, t, scaleOf]);
  // Sahifada Esc — roʻyxatga qaytish (ochiq oyna yoki roʻyxat tanlovi boʻlmasa; saqlanmagan boʻlsa soʻraydi)
  const requestCloseRef = useRef(requestClose);
  useEffect(() => {
    requestCloseRef.current = requestClose;
  });
  useEffect(() => {
    if (frame !== "page" || dialog) return;
    function onKey(e: KeyboardEvent) {
      // Capture fazasi: ochiq roʻyxat tanlovi (Select) yoki oyna boʻlsa — Esc ularni yopadi, sahifani emas
      if (e.key !== "Escape" || document.querySelector("dialog[open], [role='listbox']")) return;
      // Standart amal toʻxtatiladi: aks holda shu Esc yangi ochilgan «Saqlamasdan yopish» oynasini darhol yopadi
      e.preventDefault();
      requestCloseRef.current();
    }
    window.addEventListener("keydown", onKey, true);
    return () => window.removeEventListener("keydown", onKey, true);
  }, [frame, dialog]);
  // Qoralama ochiq turibdi — sahifadan chiqib qaytganda shu holatda ochiladi (yopilganda roʻyxat sahifasi tozalaydi)
  const docId = doc?.id ?? null;
  useEffect(() => {
    const form = unsaved ? { warehouseId, customer, customerLabel, deliveryType, deliveryDate, address, paymentType, note, lines } : null;
    // Faqat tahrirlanadigan qoralama eslab qolinadi; jarayondagi hujjat — roʻyxatdan qayta ochiladi
    if (!editable || (docId === null && !form)) clearOpenDraft();
    else writeOpenDraft({ id: docId, form });
    if (editable && userId !== null) writeDraftBackup(userId, docId, form);
  }, [
    editable,
    docId,
    userId,
    unsaved,
    warehouseId,
    customer,
    customerLabel,
    deliveryType,
    deliveryDate,
    address,
    paymentType,
    note,
    lines,
  ]);

  function body(): OrderRequest | null {
    if (!warehouseId) return (setLocal(t("drawer.errWarehouse")), null);
    if (!customer) return (setLocal(t("drawer.errCustomer")), null);
    const dd = parseUzDate(deliveryDate);
    if (dd === null) return (setLocal(t("drawer.errDate")), null);
    for (const [i, l] of lines.entries()) {
      const q = parseQuantity(l.qty, scaleOf(l.productId));
      if (q === null || q < 1) return (setLocal(t("drawer.errLineQty", { n: i + 1, name: l.productName })), null);
      if (parsePct(l.discount) === undefined) return (setLocal(t("entry.eDisc", { n: i + 1, name: l.productName })), null);
    }
    setLocal(null);
    return {
      warehouseId: Number(warehouseId),
      customerId: Number(customer),
      deliveryType: (deliveryType ?? "DELIVERY") as OrderRequest["deliveryType"],
      deliveryDate: dd,
      address: address.trim() || undefined,
      paymentType: (paymentType ?? "TRANSFER") as OrderRequest["paymentType"],
      note: note.trim() || undefined,
      lines: lines.map((l) => ({
        productId: l.productId,
        qty: parseQuantity(l.qty, scaleOf(l.productId)) ?? 0,
        discountPct: parsePct(l.discount) ?? undefined,
      })),
    };
  }

  async function saveDraft(): Promise<OrderDetail | null> {
    const b = body();
    if (!b) return null;
    try {
      const d = await save.mutateAsync({ id: doc?.id, body: b });
      // Serverda saqlandi — brauzerdagi zaxira endi kerak emas (yangi buyurtma zaxirasi keyingi yangisiga oʻtmasin)
      if (userId !== null) writeDraftBackup(userId, doc?.id ?? null, null);
      return d;
    } catch {
      return null;
    }
  }

  // «Takrorlash» (prototip): oldingi buyurtma qatorlari joriy buyurtmaga qoʻshiladi; bor mahsulotlar oʻtkazib yuboriladi
  const [repeatNote, setRepeatNote] = useState<string | null>(null);
  const [repeating, setRepeating] = useState(false);
  async function repeatOrder(o: PreviousOrder) {
    setRepeating(true);
    try {
      const prev = await loadOrder(o.id);
      const have = new Set(lines.map((l) => l.productId));
      const add = prev.lines.filter((l) => !have.has(l.productId));
      const dup = prev.lines.filter((l) => have.has(l.productId)).map((l) => l.productName);
      setLines((ls) => [
        ...ls,
        ...add.map((l) => ({
          productId: l.productId,
          productCode: l.productCode,
          productName: l.productName,
          qty: qtyText(l.qty, scaleOf(l.productId)),
        })),
      ]);
      const parts = [t("customer.repeated", { number: o.number, count: add.length })];
      if (dup.length) parts.push(t("customer.repeatSkipped", { count: dup.length, names: dup.join(", ") }));
      const text = parts.join(". ");
      setRepeatNote(text);
      toast({ tone: "info", title: text, description: t("drawer.linesAddedHint") });
    } catch (e) {
      setLocal(describeError(e).message ?? t("repeat.loadError"));
    } finally {
      setRepeating(false);
    }
  }

  const issueCounts = {
    errors: doc?.issues.filter((i) => i.level === "ERROR").length ?? 0,
    warnings: doc?.issues.filter((i) => i.level !== "ERROR").length ?? 0,
  };
  // KS5-5: jami birlik boʻyicha — «12 · 3,500 kg» (turli birliklar qoʻshilmaydi; notoʻgʻri kiritilgan qator — 0)
  const totalQty = qtyTotals(
    lines.map((l) => ({ productId: l.productId, qty: parseQuantity(l.qty, scaleOf(l.productId)) ?? 0 })),
    scaleOf,
    unitOf,
  );
  // «Mahsulot qoʻshish» (Alt+K) — katalog: narx va qoldiq mijoz shartiga bogʻliq, shuning uchun avval mijoz va ombor
  function openCatalog() {
    if (!customer) return toast({ tone: "warning", title: t("customer.needCustomer") });
    if (!warehouseId) return toast({ tone: "warning", title: t("drawer.errWarehouse") });
    setDialog("catalog");
  }
  // «Yuborish»: avval saqlanadi, keyin navbat yoki tasdiqqa yuboriladi
  // V1T-2(c): faqat saqlash — maslahat qoralama kartasida
  function saveOnly() {
    if (save.isPending || submit.isPending) return;
    void saveDraft().then((d) => {
      if (!d) return;
      toast({ tone: "success", title: t("drawer.draftSaved"), description: draftFlow ? t("advice.savedHint") : d.number });
      if (!doc) onCreated(d.id);
    });
  }
  function submitDraft(id: number, body?: BelowCostChoice) {
    void submit.mutateAsync({ id, body }).then(
      (s) => {
        setBelowCostFor(null);
        toast({
          tone: "success",
          title: s.status === "QUEUED" ? t("drawer.sentQueue") : t("drawer.sentApproval"),
          description: t("drawer.numberTotal", { number: s.number, amount: formatMoney(s.total) }),
        });
        if (!doc) onCreated(s.id);
      },
      (e: unknown) => {
        // TK-9: server sababni soʻradi (maslahatsiz oqim) — sabab oynasi ochiladi, xato matni koʻrsatilmaydi
        if (e instanceof ApiError && belowCostAsked(e.code)) {
          submit.reset();
          setBelowCostFor(id);
        }
        if (!doc) onCreated(id);
      },
    );
  }
  function sendOrder() {
    if (save.isPending || submit.isPending) return;
    // Qoralama oqimida: yangi/oʻzgargan — avval saqlanadi; xatoli (BLOCKED) qoralama yuborilmaydi
    if (draftFlow && (!doc || dirty || (advice.data?.outcome !== "READY" && advice.data?.outcome !== "APPROVAL"))) return saveOnly();
    void saveDraft().then((d) => {
      if (!d) return;
      // TK-9: tannarxdan past qator — avval sabab tanlanadi
      if (draftFlow && advice.data?.belowCost) return setBelowCostFor(d.id);
      submitDraft(d.id);
    });
  }
  const openCatalogRef = useRef(openCatalog);
  const sendOrderRef = useRef(sendOrder);
  const dialogRef = useRef(dialog);
  useEffect(() => {
    openCatalogRef.current = openCatalog;
    sendOrderRef.current = sendOrder;
    dialogRef.current = dialog;
  });
  useEffect(() => {
    if (!editable) return;
    function onKey(e: KeyboardEvent) {
      if (e.altKey && !e.ctrlKey && !e.metaKey && e.code === "KeyK" && dialogRef.current === null) {
        e.preventDefault();
        openCatalogRef.current();
      }
      // Ctrl+Enter — saqlash va yuborish (prototip); ochiq oyna boʻlsa — yoʻq
      if ((e.ctrlKey || e.metaKey) && e.key === "Enter" && dialogRef.current === null && !document.querySelector("dialog[open]")) {
        e.preventDefault();
        sendOrderRef.current();
      }
    }
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [editable]);

  function addLine() {
    const label = adding.product ? seen.current.get(adding.product) : undefined;
    if (!adding.product || !label) return setLocal(t("drawer.errProduct"));
    const productId = Number(adding.product);
    const addQty = parseQuantity(adding.qty, scaleOf(productId));
    if (addQty === null || addQty < 1) return setLocal(t("drawer.errQty"));
    if (lines.some((l) => l.productId === productId)) return setLocal(t("drawer.errDuplicate"));
    setLines((ls) => [...ls, { productId, productCode: label.code, productName: label.name, qty: adding.qty.trim() }]);
    setAdding({ product: null, qty: "" });
    setLocal(null);
  }

  const printItems: RowMenuItem[] = [];
  if (doc && !editable && doc.status !== "PENDING_APPROVAL" && doc.status !== "REJECTED" && doc.status !== "CANCELLED")
    printItems.push({
      key: "pick",
      label: t("print.pick"),
      icon: <Printer size={16} strokeWidth={1.5} aria-hidden />,
      onSelect: () => window.open(`/print/picking?ids=${doc.id}`, "_blank", "noopener"),
    });
  if (doc?.documents.waybillNumber)
    printItems.push({
      key: "waybill",
      label: t("docs.printWaybill"),
      icon: <Printer size={16} strokeWidth={1.5} aria-hidden />,
      onSelect: () => void openFile(`/api/orders/${doc.id}/waybill/pdf`),
    });
  if (doc?.documents.invoiceNumber && can(me.data, "orders.view"))
    printItems.push({
      key: "invoice",
      label: t("docs.printInvoice"),
      icon: <Printer size={16} strokeWidth={1.5} aria-hidden />,
      onSelect: () => void openFile(`/api/orders/${doc.id}/invoice/pdf`),
    });
  if (doc && !editable && doc.status !== "PENDING_APPROVAL" && doc.status !== "REJECTED" && doc.status !== "CANCELLED")
    for (const f of FORM_TYPES.filter((x) => !x.priced || can(me.data, "prices.view")))
      printItems.push({
        key: `form-${f.type}`,
        label: t("invoiceForms.menu", { title: f.title }),
        icon: <FileSpreadsheet size={16} strokeWidth={1.5} aria-hidden />,
        onSelect: () => setInvoiceForm(f.type),
      });
  if (doc && doc.status !== "REJECTED" && doc.status !== "CANCELLED" && CLIENT_DOCS_PERMISSIONS.every((p) => can(me.data, p)))
    printItems.push({
      key: "client-docs",
      label: t("print.clientDocs"),
      icon: <FileSpreadsheet size={16} strokeWidth={1.5} aria-hidden />,
      onSelect: () => setClientDocs(true),
    });
  const actions = (
    <>
      {frame === "page" && printItems.length ? (
        <RowMenu items={printItems} label={t("print.menu")} trigger={{ icon: Printer, text: t("print.menu") }} />
      ) : null}
      {cancellable ? (
        <Button
          variant="tertiary"
          icon={X}
          className={frame === "drawer" ? "mr-auto" : undefined}
          onClick={() => (cancel.reset(), setDialog("cancel"))}
        >
          {t("drawer.cancelOrder")}
        </Button>
      ) : null}
      {frame === "drawer" ? (
        <Button variant="secondary" onClick={requestClose}>
          {t("drawer.back")}
        </Button>
      ) : null}
      {editable && draftFlow ? (
        <>
          <Button
            variant={adviceOn ? "secondary" : "primary"}
            loading={save.isPending && !submit.isPending}
            aria-keyshortcuts={adviceOn ? undefined : "Control+Enter"}
            onClick={saveOnly}
          >
            {t("drawer.saveDraft")}
          </Button>
          {adviceOn && advice.data && advice.data.outcome !== "BLOCKED" ? (
            <Button icon={Send} loading={submit.isPending} aria-keyshortcuts="Control+Enter" onClick={sendOrder}>
              {advice.data.outcome === "READY" ? t("advice.toQueue") : t("advice.toApproval")}
            </Button>
          ) : null}
        </>
      ) : null}
      {editable && !draftFlow ? (
        <>
          <Button
            variant="secondary"
            loading={save.isPending && !submit.isPending}
            onClick={() =>
              void saveDraft().then((d) => {
                if (!d) return;
                toast({ tone: "success", title: t("drawer.draftSaved"), description: d.number });
                if (!doc) onCreated(d.id);
              })
            }
          >
            {t("drawer.saveDraft")}
          </Button>
          <Button icon={Send} loading={submit.isPending} aria-keyshortcuts="Control+Enter" onClick={sendOrder}>
            {t("drawer.submit")}
            {frame === "page" ? (
              <kbd className="ml-1 rounded-sm bg-white/15 px-1.5 font-mono text-[11px] leading-4 font-normal">Ctrl+Enter</kbd>
            ) : null}
          </Button>
        </>
      ) : null}
      {doc?.status === "PENDING_APPROVAL" && (own || isApprover) ? (
        <Button
          variant="secondary"
          icon={RotateCcw}
          loading={back.isPending}
          onClick={() =>
            void back.mutateAsync(doc.id).then(
              () => toast({ tone: "success", title: t("drawer.returnedDraft") }),
              () => undefined,
            )
          }
        >
          {t("drawer.returnDraft")}
        </Button>
      ) : null}
      {doc?.status === "PENDING_APPROVAL" && isApprover ? (
        <>
          <Button variant="secondary" onClick={() => (reject.reset(), setDialog("reject"))}>
            {t("drawer.reject")}
          </Button>
          <Button
            icon={Check}
            loading={approve.isPending}
            onClick={() =>
              void approve.mutateAsync(doc.id).then(
                (d) => toast({ tone: "success", title: t("drawer.approved"), description: d.number }),
                () => undefined,
              )
            }
          >
            {t("drawer.approve")}
          </Button>
        </>
      ) : null}
    </>
  );

  const dialogs = (
    <>
      {dialog === "discard" ? (
        <Modal
          open
          size="sm"
          tone="danger"
          title={t("drawer.discardTitle")}
          onClose={() => setDialog(null)}
          primaryAction={{ label: t("drawer.discardAction"), onClick: discard }}
          secondaryAction={{ label: t("drawer.discardKeep"), onClick: () => setDialog(null) }}
        >
          <p>{t(doc ? "drawer.discardChanged" : "drawer.discardNew")}</p>
        </Modal>
      ) : null}
      {invoiceForm && doc ? <InvoiceFormsModal orderId={doc.id} initial={invoiceForm} onClose={() => setInvoiceForm(null)} /> : null}
      {clientDocs && doc ? <ClientDocsModal orderId={doc.id} onClose={() => setClientDocs(false)} /> : null}
      {(dialog === "reject" || dialog === "cancel") && doc ? (
        <DeactivateDialog
          title={dialog === "reject" ? t("drawer.rejectTitle", { number: doc.number }) : t("drawer.cancelTitle", { number: doc.number })}
          consequence={dialog === "reject" ? t("drawer.rejectConsequence") : t("drawer.cancelConsequence")}
          actionLabel={dialog === "reject" ? t("drawer.rejectAction") : t("drawer.cancelOrder")}
          pending={dialog === "reject" ? reject.isPending : cancel.isPending}
          error={dialog === "reject" ? reject.error : cancel.error}
          onClose={() => setDialog(null)}
          onConfirm={(reason) =>
            void (dialog === "reject" ? reject : cancel).mutateAsync({ id: doc.id, reason }).then(
              () => (
                toast({
                  tone: "success",
                  title: dialog === "reject" ? t("drawer.rejected") : t("drawer.cancelled"),
                  description: doc.number,
                }),
                setDialog(null)
              ),
              () => undefined,
            )
          }
        />
      ) : null}
      {belowCostFor != null ? (
        <BelowCostDialog
          open
          pending={submit.isPending}
          onClose={() => setBelowCostFor(null)}
          onConfirm={(choice) => submitDraft(belowCostFor, choice)}
        />
      ) : null}
    </>
  );

  const content = (
    <>
      <div className="flex flex-col gap-4">
        <Decision doc={doc} />
        <QueuePanel doc={doc} />
        {adviceOn ? <AdvicePanel advice={advice.data} loading={advice.isPending} /> : null}
        {doc && doc.status === "DRAFT" ? <IssuesPanel issues={doc.issues} dirty={dirty} /> : null}
        {doc && doc.status !== "DRAFT" ? <DocumentsRow doc={doc} /> : null}
        <section className="grid grid-cols-1 items-start gap-x-5 gap-y-4 rounded-card border border-border bg-surface px-6 py-5 shadow-sm md:grid-cols-3">
          <Select
            label={t("drawer.customer")}
            value={customer}
            loadOptions={async (q) => {
              const found = await searchCustomers(q);
              found.forEach((o) => seen.current.set(`c:${o.value}`, { code: o.sub, name: o.label }));
              return found;
            }}
            onChange={(v) => {
              setCustomer(v);
              setCustomerLabel(v ? (seen.current.get(`c:${v}`)?.name ?? "") : "");
              if (v && !doc)
                void defaultPaymentType(Number(v)).then(
                  (p) => setPaymentType(p),
                  () => undefined,
                );
            }}
            placeholder={customerLabel || t("entry.customerPh")}
            options={customer && customerLabel ? [{ value: customer, label: customerLabel }] : []}
            disabled={!editable}
            required
          />
          <TextField variant="date" label={t("entry.orderDate")} value={orderDate} onChange={() => undefined} disabled />
          <Select
            label={t("entry.warehouse")}
            value={warehouseId}
            onChange={setWarehouseId}
            options={warehouseOptions}
            disabled={!editable}
            required
          />
          <div className="flex min-w-0 flex-col gap-1">
            <span id="by-delivery" className="font-medium text-text-secondary">
              {t("entry.deliveryType")}
              <span className="ml-0.5 text-danger" aria-hidden>
                *
              </span>
            </span>
            <div
              role="radiogroup"
              aria-labelledby="by-delivery"
              className="flex h-control-md gap-1 rounded-control border border-border bg-background p-0.5"
            >
              {(
                [
                  { value: "DELIVERY", label: t("list.delivery"), icon: Truck },
                  { value: "PICKUP", label: t("list.pickup"), icon: Store },
                ] as const
              ).map((o) => {
                const on = (deliveryType ?? "DELIVERY") === o.value;
                return (
                  <button
                    key={o.value}
                    type="button"
                    role="radio"
                    aria-checked={on}
                    disabled={!editable}
                    onClick={() => setDeliveryType(o.value)}
                    className={`flex min-w-0 flex-1 items-center justify-center gap-1.5 rounded-control px-1 text-caption transition-colors ${
                      on ? "bg-surface font-medium text-text-primary ring-1 ring-border" : "text-text-secondary hover:text-text-primary"
                    } disabled:cursor-default`}
                  >
                    <o.icon size={14} strokeWidth={1.5} aria-hidden className="hidden shrink-0 xl:block" />
                    <span className="truncate">{o.label}</span>
                  </button>
                );
              })}
            </div>
          </div>
          <TextField
            variant="date"
            label={t("drawer.deliveryDate")}
            value={deliveryDate}
            onChange={setDeliveryDate}
            placeholder={t("drawer.datePlaceholder")}
            disabled={!editable}
          />
          <Select
            label={t("drawer.paymentType")}
            value={paymentType}
            onChange={setPaymentType}
            options={PAYMENT_VALUES.map((v) => ({ value: v, label: t(`paymentType.${v}`) }))}
            disabled={!editable}
            required
            hint={
              !editable
                ? undefined
                : customer && credit.data
                  ? credit.data.paymentDays
                    ? t("customer.payAuto", { days: credit.data.paymentDays })
                    : t("customer.payAutoNoTerm")
                  : customer
                    ? undefined
                    : t("entry.payNone")
            }
          />
          {deliveryType !== "PICKUP" ? (
            <TextField
              label={t("drawer.address")}
              value={address}
              onChange={setAddress}
              disabled={!editable}
              hint={!doc ? t("drawer.addressHint") : undefined}
              className="md:col-span-3"
            />
          ) : null}
          <div className="flex min-w-0 flex-col gap-1 md:col-span-3">
            <label htmlFor="by-note" className="font-medium text-text-secondary">
              {t("drawer.note")}
            </label>
            <textarea
              id="by-note"
              rows={1}
              value={note}
              onChange={(e) => setNote(e.target.value)}
              disabled={!editable}
              className="min-h-control-md resize-y rounded-control border border-border bg-surface px-3 py-2 text-body outline-none hover:border-text-disabled focus:border-primary focus:ring-3 focus:ring-primary/15 disabled:bg-background disabled:text-text-secondary"
            />
          </div>
        </section>

        {editable && customer && warehouseId && credit.data ? (
          <CustomerStateRow name={customerLabel} credit={credit.data} orderTotal={doc && !dirty ? doc.total : "0"} />
        ) : doc ? (
          <CreditRow doc={doc} />
        ) : null}
        {editable && customer ? (
          <RecentOrders customerId={Number(customer)} onRepeat={(o) => void repeatOrder(o)} note={repeatNote} busy={repeating} />
        ) : null}
        {doc?.status === "QUEUED" && can(me.data, "orders.queue") ? <TimeForm doc={doc} /> : null}
        {doc?.status === "CHECKING" && can(me.data, "orders.check") ? <CheckForm doc={doc} /> : null}

        {local ? <Alert tone="danger" title={local} /> : null}
        {err.message ? <Alert tone="danger" title={err.message} /> : null}

        <section aria-label={t("entry.lines")} className="rounded-card border border-border bg-surface shadow-sm">
          <div className="flex flex-wrap items-center justify-between gap-3 border-b border-border px-4 py-3.5">
            <h3 className="flex items-baseline gap-2">
              <span className="font-semibold">{t("entry.lines")}</span>
              <span className="text-[13px] text-text-secondary tabular-nums">{formatQuantity(lines.length)}</span>
            </h3>
            <span className="flex flex-wrap items-center gap-4">
              {dirty ? <span className="text-caption text-text-secondary">{t("drawer.recalcHint")}</span> : null}
              {doc && !dirty && doc.status === "DRAFT" && issueCounts.errors > 0 ? (
                <span className="flex items-center gap-1 text-caption text-danger">
                  <CircleAlert size={14} strokeWidth={1.5} aria-hidden />
                  {t("customer.errNote", { count: issueCounts.errors })}
                </span>
              ) : null}
              {doc && !dirty && doc.status === "DRAFT" && issueCounts.warnings > 0 ? (
                <span className="flex items-center gap-1 text-caption text-warning">
                  <TriangleAlert size={14} strokeWidth={1.5} aria-hidden />
                  {t("customer.warnNote", { count: issueCounts.warnings })}
                </span>
              ) : null}
              {editable ? (
                <Button size="sm" icon={ListPlus} aria-keyshortcuts="Alt+K" onClick={openCatalog}>
                  {t("customer.pick")}
                  <span className="ml-1 text-[11px] font-normal opacity-80">Alt+K</span>
                </Button>
              ) : null}
            </span>
          </div>
          <div className="overflow-x-auto">
            <table className="w-full text-table">
              <thead className="bg-table-header text-left text-caption text-text-secondary">
                <tr>
                  <th className="w-10 px-3 py-2.5 font-medium">{t("entry.colNo")}</th>
                  <th className="px-3 py-2.5 font-medium">
                    {t("drawer.col.product")}
                    {editable ? <span className="ml-0.5 text-danger">*</span> : null}
                  </th>
                  <th className="px-3 py-2.5 text-right font-medium">{t("entry.colAvail")}</th>
                  <th className="px-3 py-2.5 text-right font-medium">
                    {t("drawer.col.qty")}
                    {editable ? <span className="ml-0.5 text-danger">*</span> : null}
                  </th>
                  <th className="px-3 py-2.5 text-right font-medium">{t("drawer.col.price")}</th>
                  <th className="px-3 py-2.5 text-right font-medium">{t("entry.colDisc")}</th>
                  <th className="px-3 py-2.5 text-right font-medium">{t("entry.colSum")}</th>
                  {editable ? <th className="w-10" /> : null}
                </tr>
              </thead>
              <tbody>
                {lines.length === 0 ? (
                  <tr>
                    <td colSpan={8} className="px-3 py-7 text-center text-text-secondary">
                      {editable ? t("entry.noLines") : t("drawer.noLines")}
                    </td>
                  </tr>
                ) : (
                  lines.map((l, i) => {
                    const s = serverLine(l.productId);
                    const ls = s ? undefined : liveOf(l.productId);
                    const avail = s?.available ?? ls?.available;
                    const nearest = s ? s.nearestExpiry : ls?.nearestExpiry;
                    const sc = scaleOf(l.productId);
                    const qty = parseQuantity(l.qty, sc);
                    const over = avail !== undefined && qty !== null && qty > avail;
                    const price = s ? (doc?.status === "DRAFT" ? s.currentPrice : s.price) : null;
                    const list = s?.listPrice && s.listPrice !== price ? s.listPrice : null;
                    return (
                      <tr key={l.productId} className="group border-t border-border hover:bg-background">
                        <td className="px-3 py-2 text-text-secondary tabular-nums">{i + 1}</td>
                        <td className="px-3 py-2">
                          <span className="font-medium">{l.productName}</span>
                          <span className="ml-2 font-mono text-caption text-text-secondary">{l.productCode}</span>
                          {s?.controlled ? (
                            <Badge tone="warning" className="ml-2">
                              {t("drawer.controlled")}
                            </Badge>
                          ) : null}
                          {v2 && s?.fefo?.near && doc?.status === "DRAFT" ? (
                            <span className="mt-1 flex items-start gap-1.5 rounded-control bg-warning-bg px-2 py-1 text-caption text-warning">
                              <TriangleAlert size={14} strokeWidth={1.5} className="mt-px shrink-0" aria-hidden />
                              {t("entry.fefoNear", {
                                days: s.fefo.daysLeft,
                                series: s.fefo.series,
                                date: day(s.fefo.expiryDate),
                                qty: formatQuantity(s.fefo.qty, sc),
                              })}
                            </span>
                          ) : null}
                          {s && s.reserved.length > 0 ? (
                            <span className="mt-1 block text-caption text-text-secondary">
                              {t("drawer.reserve")}{" "}
                              {s.reserved
                                .map(
                                  (r) =>
                                    `${r.batch} × ${formatQuantity(r.qty, sc)}${hasExpiry(r.expiryDate) ? ` · ${day(r.expiryDate)}` : ""} · ${r.zone}`,
                                )
                                .join("; ")}
                            </span>
                          ) : null}
                        </td>
                        <td className="px-3 py-2 text-right tabular-nums">
                          {avail !== undefined ? formatQuantity(avail, sc) : "—"}
                          {nearest ? (
                            <span className="block text-caption text-text-secondary">{t("entry.expiry", { d: day(nearest) })}</span>
                          ) : null}
                        </td>
                        <td className="px-3 py-1 text-right">
                          {editable ? (
                            <TextField
                              label={`${t("drawer.qty")}, ${i + 1}`}
                              size="sm"
                              value={l.qty}
                              onChange={(v) => setLines((ls) => ls.map((x, j) => (j === i ? { ...x, qty: v } : x)))}
                              inputMode={sc > 0 ? "decimal" : "numeric"}
                              error={over ? t("entry.eQty", { n: formatQuantity(avail ?? 0, sc) }) : undefined}
                              className="ml-auto w-28 [&>:first-child]:sr-only [&_input]:text-right"
                            />
                          ) : (
                            <span className="tabular-nums">{qty === null ? l.qty : formatQuantity(qty, sc)}</span>
                          )}
                        </td>
                        <td className="px-3 py-2 text-right tabular-nums">
                          {price ? (
                            <span className="inline-flex items-center gap-1.5" title={t("entry.priceLock")}>
                              {formatMoney(price)}
                              {editable ? <Lock size={13} strokeWidth={1.5} aria-hidden className="text-text-secondary" /> : null}
                            </span>
                          ) : (
                            <span className="text-text-disabled">{s ? t("drawer.noPrice") : "—"}</span>
                          )}
                          {list && !dirty ? (
                            <span className="block text-caption text-text-secondary line-through">{formatMoney(list)}</span>
                          ) : null}
                        </td>
                        <td className="px-3 py-1 text-right tabular-nums">
                          {editable && discountRight ? (
                            <TextField
                              label={`${t("entry.colDisc")}, ${i + 1}`}
                              size="sm"
                              value={l.discount ?? ""}
                              onChange={(v) => setLines((ls) => ls.map((x, j) => (j === i ? { ...x, discount: v } : x)))}
                              inputMode="decimal"
                              placeholder="0"
                              suffix="%"
                              error={parsePct(l.discount) === undefined ? t("entry.eDiscShort") : undefined}
                              className="ml-auto w-24 [&>:first-child]:sr-only [&_input]:text-right"
                            />
                          ) : (
                            <span className={s && Number(s.discountPct) > 0 ? "" : "text-text-secondary"}>
                              {s ? `${formatPct(s.discountPct)}%` : "—"}
                            </span>
                          )}
                        </td>
                        <td className="px-3 py-2 text-right font-medium tabular-nums">
                          {s?.amount && !dirty ? formatMoney(s.amount) : "—"}
                        </td>
                        {editable ? (
                          <td className="px-1">
                            <Button
                              variant="icon"
                              icon={X}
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
          {editable ? (
            <div className="flex flex-wrap items-center gap-3 border-t border-border px-4 py-2.5">
              <Select
                label={t("drawer.product")}
                value={adding.product}
                loadOptions={async (q) => {
                  const found = await searchProducts(q);
                  found.forEach((o) => seen.current.set(o.value, { code: o.sub, name: o.label }));
                  return found;
                }}
                onChange={(v) => setAdding((a) => ({ ...a, product: v }))}
                placeholder={t("entry.quickPh")}
                options={[]}
                size="sm"
                className="w-80 max-w-full [&>:first-child]:sr-only"
              />
              <TextField
                label={t("drawer.qty")}
                size="sm"
                value={adding.qty}
                onChange={(v) => setAdding((a) => ({ ...a, qty: v }))}
                inputMode={addingScale > 0 ? "decimal" : "numeric"}
                suffix={addingScale > 0 ? undefined : t("unit.pcs")}
                onKeyDown={(e) => e.key === "Enter" && (e.preventDefault(), addLine())}
                className="w-32 [&>:first-child]:sr-only [&_input]:text-right"
              />
              <Button variant="tertiary" size="sm" icon={Plus} onClick={addLine}>
                {t("drawer.addLine")}
              </Button>
              {pickedLive ? (
                <span role="status" className="text-caption tabular-nums text-text-secondary">
                  {t("entry.pickedStock", {
                    qty: formatQuantity(pickedLive.available, addingScale),
                    expiry: pickedLive.nearestExpiry ? day(pickedLive.nearestExpiry) : "—",
                    price: pickedLive.price ? formatMoney(pickedLive.price) : "—",
                  })}
                </span>
              ) : (
                <span className="text-caption text-text-secondary">{t("entry.keys")}</span>
              )}
            </div>
          ) : null}
          <dl
            aria-label={t("customer.totals")}
            className="sticky bottom-0 flex flex-wrap items-center justify-end gap-x-7 gap-y-1 rounded-b-card border-t border-border bg-table-header px-4 py-3.5"
          >
            <div className="flex gap-1.5">
              <dt className="text-text-secondary">{t("entry.tLines")}</dt>
              <dd className="tabular-nums">{formatQuantity(lines.length)}</dd>
            </div>
            <div className="flex gap-1.5">
              <dt className="text-text-secondary">{t("entry.tQty")}</dt>
              <dd className="tabular-nums">{totalQty}</dd>
            </div>
            <div className="flex gap-1.5">
              <dt className="text-text-secondary">{t("entry.tGross")}</dt>
              <dd className="tabular-nums">{doc && !dirty ? formatMoney(doc.grossTotal) : lines.length ? "—" : formatMoney("0")}</dd>
            </div>
            <div className="flex gap-1.5">
              <dt className="text-text-secondary">{t("entry.tDisc")}</dt>
              <dd className="tabular-nums">{doc && !dirty ? formatMoney(doc.discountTotal) : lines.length ? "—" : formatMoney("0")}</dd>
            </div>
            <div className="flex gap-1.5">
              <dt className="text-text-secondary">{t("entry.tVat")}</dt>
              <dd className="tabular-nums">{doc && !dirty ? formatMoney(doc.vatTotal) : lines.length ? "—" : formatMoney("0")}</dd>
            </div>
            <div className="flex items-baseline gap-2 border-l border-border pl-6">
              <dt className="text-text-secondary">{t("entry.tTotal")}</dt>
              <dd className="text-[18px] leading-6 font-semibold tabular-nums">
                {doc && !dirty ? formatMoney(doc.total) : lines.length ? "—" : formatMoney("0")}
              </dd>
            </div>
          </dl>
        </section>
      </div>
    </>
  );

  // «Mahsulot qoʻshish» (Alt+K) — hujjat oʻrnida toʻliq katalog sahifasi (prototip ProductPicker); hujjat holati saqlanadi
  if (dialog === "catalog" && warehouseId)
    return (
      <CatalogView
        warehouseId={Number(warehouseId)}
        customerId={customer ? Number(customer) : null}
        title={`${doc?.number ?? t("drawer.new")} · ${customerLabel || t("drawer.noCustomer")}`}
        facts={[
          { label: t("catalog.fCustomer"), value: customerLabel || "—" },
          { label: t("catalog.fPriceType"), value: credit.data?.priceType ?? t("credit.basePrice") },
          { label: t("catalog.fDebt"), value: credit.data ? formatMoney(credit.data.debt) : "—" },
          {
            label: t("catalog.fLimit"),
            value: limitText(limitFact(credit.data)),
          },
          { label: t("catalog.fWarehouse"), value: activeWarehouses.find((w) => String(w.id) === warehouseId)?.name ?? "—" },
          { label: t("catalog.fPay"), value: paymentType ? t(`paymentType.${paymentType as (typeof PAYMENT_VALUES)[number]}`) : "—" },
          { label: t("catalog.fDate"), value: deliveryDate || "—" },
        ]}
        onClose={() => setDialog(null)}
        onAdd={(picked) => {
          setLines((ls) => {
            const next = [...ls];
            for (const p of picked) {
              const i = next.findIndex((x) => x.productId === p.productId);
              if (i >= 0) {
                const sc = scaleOf(p.productId);
                next[i] = { ...next[i], qty: qtyText((parseQuantity(next[i].qty, sc) ?? 0) + (parseQuantity(p.qty, sc) ?? 0), sc) };
              } else next.push(p);
            }
            return next;
          });
          setDialog(null);
        }}
      />
    );
  if (frame === "page")
    return (
      <div className="flex flex-col gap-4">
        <DocumentHeader
          parent={{ label: t("page.parent"), href: "/orders" }}
          crumb={doc ? doc.number : t("drawer.new")}
          crumbMono={doc !== null}
          title={doc ? t("page.title") : t("drawer.new")}
          number={doc?.number}
          status={<OrderStatusBadge status={doc?.status ?? "DRAFT"} />}
          sub={
            doc ? (
              <>
                <span>{doc.customer}</span>
                <span className="text-text-disabled">·</span>
                <span className="inline-flex items-center gap-1">
                  {doc.deliveryType === "PICKUP" ? (
                    <Store size={14} strokeWidth={1.5} aria-hidden />
                  ) : (
                    <Truck size={14} strokeWidth={1.5} aria-hidden />
                  )}
                  {doc.deliveryType === "PICKUP" ? t("list.pickup") : t("list.delivery")}
                </span>
                {doc.deliveryDate ? (
                  <>
                    <span className="text-text-disabled">·</span>
                    <span className="inline-flex items-center gap-1 tabular-nums">
                      <CalendarDays size={14} strokeWidth={1.5} aria-hidden />
                      {day(doc.deliveryDate)}
                    </span>
                  </>
                ) : null}
                {doc.createdBy ? (
                  <>
                    <span className="text-text-disabled">·</span>
                    <span>{doc.createdBy}</span>
                  </>
                ) : null}
              </>
            ) : undefined
          }
          actions={actions}
        />
        {doc && !editable ? (
          <>
            <OrderStepper doc={doc} />
            <Decision doc={doc} />
            <QueuePanel doc={doc} />
            {doc.status === "QUEUED" && can(me.data, "orders.queue") ? <TimeForm doc={doc} /> : null}
            {doc.status === "CHECKING" && can(me.data, "orders.check") ? <CheckForm doc={doc} /> : null}
            {err.message ? <Alert tone="danger" title={err.message} /> : null}
            <div className="grid items-start gap-6 lg:grid-cols-[minmax(0,1fr)_320px]">
              <OrderCardBody doc={doc} shipping={<DocumentsRow doc={doc} />} />
              <OrderCardAside doc={doc} />
            </div>
          </>
        ) : (
          content
        )}
        {dialogs}
      </div>
    );
  return (
    <Drawer
      open
      onClose={dialog ? () => undefined : requestClose}
      size="lg"
      kind={doc ? t("drawer.kindBy", { name: doc.createdBy }) : t("drawer.kind")}
      title={doc ? doc.number : t("drawer.new")}
      subtitle={doc ? `${doc.customer}${doc.customerTin ? ` · ${doc.customerTin}` : ""}` : undefined}
      status={doc ? <OrderStatusBadge status={doc.status} /> : undefined}
      actions={actions}
    >
      {content}
      {dialogs}
    </Drawer>
  );
}

function Decision({ doc }: { doc: OrderDetail | null }) {
  const t = useTranslations("orders");
  if (!doc) return null;
  if (doc.status === "PENDING_APPROVAL")
    return (
      <Alert tone="warning" title={doc.approvalLevel === "DIRECTOR" ? t("drawer.needDirector") : t("drawer.needBranch")}>
        <ul className="list-disc pl-5">
          {doc.approvalReasons.map((r) => (
            <li key={r}>{r}</li>
          ))}
        </ul>
      </Alert>
    );
  if (doc.status === "REJECTED")
    return (
      <Alert tone="danger" title={t("drawer.rejectedReason", { reason: doc.decisionReason ?? "" })}>
        {doc.decidedBy}
      </Alert>
    );
  if (doc.status === "CANCELLED")
    return (
      <Alert tone="info" title={t("drawer.cancelledReason", { reason: doc.cancelReason ?? "" })}>
        {doc.cancelledBy}
      </Alert>
    );
  if (doc.status === "QUEUED")
    return (
      <Alert tone="info" title={t("drawer.queuedTitle")}>
        {doc.decidedBy ? t("drawer.pricesFrozenBy", { name: doc.decidedBy }) : t("drawer.pricesFrozen")}
      </Alert>
    );
  return null;
}

/** «Hozir kimda» va hujjatlar zanjiri (SPEC 5.2, 7): NK → SV / HF → QM, reys va haydovchi. */
function DocumentsRow({ doc }: { doc: OrderDetail }) {
  const t = useTranslations("orders");
  const me = useMe();
  const canExportCodes = can(me.data, "marking.export");
  const canPrintInvoice = can(me.data, "orders.view");
  const d = doc.documents;
  const items: { label: string; value: string; note?: string }[] = [];
  if (d.waybillNumber) items.push({ label: t("docs.waybill"), value: d.waybillNumber });
  if (d.tripNumber) items.push({ label: t("docs.trip"), value: d.tripNumber, note: [d.driver, d.vehicle].filter(Boolean).join(" · ") });
  if (d.saleNumber)
    items.push({
      label: d.saleStatus === "CANCELLED" ? t("docs.saleCancelled") : t("docs.sale"),
      value: d.saleNumber,
      note: d.saleTotal ? t("sum", { amount: formatMoney(d.saleTotal) }) : undefined,
    });
  if (d.invoiceNumber) items.push({ label: t("docs.invoice"), value: d.invoiceNumber });
  if (d.returnNumber)
    items.push({
      label: t("docs.return"),
      value: d.returnNumber,
      note: d.returnTotal ? t("sum", { amount: formatMoney(d.returnTotal) }) : undefined,
    });
  return (
    <div className="rounded-card border border-border p-3" aria-label={t("docs.aria")}>
      <div className="text-caption text-text-secondary">{t("docs.holder")}</div>
      <div className="mb-2">{doc.holder}</div>
      {items.length > 0 ? (
        <dl className="grid grid-cols-2 gap-x-4 gap-y-2 md:grid-cols-5">
          {items.map((i) => (
            <div key={i.label}>
              <dt className="text-caption text-text-secondary">{i.label}</dt>
              <dd className="font-mono">{i.value}</dd>
              {i.note ? <dd className="text-caption text-text-secondary">{i.note}</dd> : null}
            </div>
          ))}
        </dl>
      ) : null}
      {doc.lines.some((l) => l.marked) && canExportCodes ? (
        <FileLink
          href={codesExportUrl({ orderId: doc.id })}
          download
          className="mt-2 mr-2 inline-flex h-control-sm items-center gap-2 rounded-control px-3 text-primary hover:bg-primary-soft"
        >
          <FileDown size={16} strokeWidth={1.5} aria-hidden />
          {t("docs.exportCodes")}
        </FileLink>
      ) : null}
      {d.waybillNumber ? (
        <Button
          variant="tertiary"
          size="sm"
          icon={Printer}
          className="mt-2"
          onClick={() => void openFile(`/api/orders/${doc.id}/waybill/pdf`)}
        >
          {t("docs.printWaybill")}
        </Button>
      ) : null}
      {d.invoiceNumber && canPrintInvoice ? (
        <Button
          variant="tertiary"
          size="sm"
          icon={Printer}
          className="mt-2"
          onClick={() => void openFile(`/api/orders/${doc.id}/invoice/pdf`)}
        >
          {t("docs.printInvoice")}
        </Button>
      ) : null}
      {d.invoiceNumber && canPrintInvoice ? (
        <FileLink
          href={`/api/orders/${doc.id}/invoice/xlsx`}
          download
          className="mt-2 inline-flex items-center gap-1.5 text-[13px] font-medium text-link hover:underline"
        >
          <FileDown size={16} strokeWidth={1.5} aria-hidden />
          {t("docs.invoiceXlsx")}
        </FileLink>
      ) : null}
      {d.invoiceNumber && canPrintInvoice ? <InvoiceIkpuWarning orderId={doc.id} /> : null}
    </div>
  );
}

/** O11: HF da MXIK (IKPU) kodi boʻsh qatorlar boʻlsa — ogohlantirish (chop etishdan oldin kartochkada toʻldirish uchun). */
function InvoiceIkpuWarning({ orderId }: { orderId: number }) {
  const t = useTranslations("orders");
  const inv = useQuery({
    queryKey: ["orders", "invoice", orderId],
    queryFn: () => unwrap(api.GET("/api/orders/{id}/invoice", { params: { path: { id: orderId } } })),
    staleTime: 60_000,
  });
  const n = inv.data?.missingIkpu ?? 0;
  if (n === 0) return null;
  return (
    <div className="mt-2" data-testid="invoice-no-ikpu">
      <Alert tone="warning" title={t("docs.noIkpu", { n })} />
    </div>
  );
}

/** Mijoz qatori (SPEC 5.3): narx turi, qarz, muddati oʻtgan qarz, limit va qolgan limit. */
function CreditRow({ doc }: { doc: OrderDetail }) {
  const t = useTranslations("orders");
  const c = doc.credit;
  const overdue = c.overdueDays > 0;
  const items: { label: string; value: string; tone?: "danger" | "warning" }[] = [
    { label: t("credit.priceType"), value: c.priceType ?? t("credit.basePrice") },
    { label: t("credit.debt"), value: t("sum", { amount: formatMoney(c.debt) }) },
    {
      label: t("credit.overdue"),
      value: overdue ? t("credit.overdueValue", { amount: formatMoney(c.overdue), days: c.overdueDays }) : t("credit.none"),
      tone: overdue ? "danger" : undefined,
    },
    { label: t("credit.limit"), value: c.creditLimit ? t("sum", { amount: formatMoney(c.creditLimit) }) : t("credit.notSet") },
    {
      label: t("credit.limitLeft"),
      value: c.limitLeft ? t("sum", { amount: formatMoney(c.limitLeft) }) : "—",
      tone: c.limitLeft && c.limitLeft.startsWith("-") ? "warning" : undefined,
    },
  ];
  return (
    <div className="grid grid-cols-5 gap-3 rounded-card border border-border bg-background p-3">
      {items.map((i) => (
        <div key={i.label} className="flex flex-col">
          <span className="text-caption text-text-secondary">{i.label}</span>
          <span className={i.tone === "danger" ? "text-danger" : i.tone === "warning" ? "text-warning" : undefined}>{i.value}</span>
        </div>
      ))}
    </div>
  );
}

/** «N ta muammo» paneli: xato — yuborilmaydi, tasdiq — tasdiqqa ketadi, ogohlantirish — faqat maʼlumot. */
/** V1T-2(c): qoralama maslahati — muammo yoʻq (navbatga) / tasdiq kerak (sabablar, kim) / xato (yuborilmaydi). */
function AdvicePanel({ advice, loading }: { advice: SubmitAdvice | undefined; loading: boolean }) {
  const t = useTranslations("orders");
  if (loading) return <Skeleton className="h-14 w-full" />;
  if (!advice) return null;
  if (advice.outcome === "READY") return <Alert tone="success" title={t("advice.ready")} />;
  const list = advice.outcome === "APPROVAL" ? advice.reasons : advice.errors;
  return (
    <Alert
      tone={advice.outcome === "APPROVAL" ? "warning" : "danger"}
      title={advice.outcome === "APPROVAL" ? t("advice.approval", { who: advice.approver ?? "—" }) : t("advice.blocked")}
    >
      <ul className="mt-1 list-disc pl-5">
        {list.map((r) => (
          <li key={r}>{r}</li>
        ))}
      </ul>
    </Alert>
  );
}

function IssuesPanel({ issues, dirty }: { issues: OrderIssue[]; dirty: boolean }) {
  const t = useTranslations("orders");
  const [open, setOpen] = useState(true);
  if (issues.length === 0 && !dirty) return <Alert tone="success" title={t("issuesPanel.none")} />;
  if (issues.length === 0) return null;
  const errors = issues.filter((i) => i.level === "ERROR").length;
  const Head = errors ? CircleAlert : TriangleAlert;
  const tone = errors ? "text-danger" : "text-warning";
  // Prototip «Muammolar»: yigʻiladigan blok — sarlavha rangi eng ogʻir daraja boʻyicha
  return (
    <section className={`rounded-card border bg-surface shadow-sm ${errors ? "border-danger/30" : "border-warning/30"}`}>
      <button
        type="button"
        aria-expanded={open}
        onClick={() => setOpen((o) => !o)}
        className={`flex min-h-11 w-full items-center gap-2.5 rounded-card px-3.5 py-2 text-left ${errors ? "bg-danger-bg" : "bg-warning-bg"}`}
      >
        <Head size={16} strokeWidth={1.5} aria-hidden className={`shrink-0 ${tone}`} />
        <span className={`font-semibold whitespace-nowrap ${tone}`}>{t("entry.probTitle")}</span>
        <span className="min-w-0 flex-1 truncate text-caption text-text-secondary">
          {errors ? t("issuesPanel.countBlocking", { count: issues.length, errors }) : t("issuesPanel.count", { count: issues.length })}
          {dirty ? ` ${t("issuesPanel.stale")}` : ""}
        </span>
        {open ? (
          <ChevronUp size={16} strokeWidth={1.5} aria-hidden className="shrink-0 text-text-secondary" />
        ) : (
          <ChevronDown size={16} strokeWidth={1.5} aria-hidden className="shrink-0 text-text-secondary" />
        )}
      </button>
      {open ? (
        <ul className="flex flex-col gap-0.5 border-t border-border px-1.5 pt-1 pb-2">
          {issues.map((i) => (
            <li
              key={`${i.code}-${i.lineNo ?? "h"}-${i.message}`}
              className="flex items-start gap-2 rounded-control px-2 py-1.5 text-[13px] leading-[18px]"
            >
              {i.level === "ERROR" ? (
                <CircleAlert size={14} strokeWidth={1.5} className="mt-0.5 shrink-0 text-danger" aria-label={t("issuesPanel.error")} />
              ) : i.level === "APPROVAL" ? (
                <TriangleAlert
                  size={14}
                  strokeWidth={1.5}
                  className="mt-0.5 shrink-0 text-warning"
                  aria-label={t("issuesPanel.approval")}
                />
              ) : (
                <Info size={14} strokeWidth={1.5} className="mt-0.5 shrink-0 text-info" aria-label={t("issuesPanel.warning")} />
              )}
              <span className="min-w-0 flex-1">{i.message}</span>
            </li>
          ))}
        </ul>
      ) : null}
    </section>
  );
}

function TimeForm({ doc }: { doc: OrderDetail }) {
  const t = useTranslations("orders");
  const qc = useQueryClient();
  const marked = doc.lines.some((l) => l.marked);
  const [pick, setPick] = useState(doc.pickMinutes ? String(doc.pickMinutes) : "");
  const [mark, setMark] = useState(doc.markMinutes ? String(doc.markMinutes) : "");
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const err = describeError(error);
  async function submit() {
    setPending(true);
    setError(null);
    try {
      await ensureCsrf();
      const d = await unwrap(
        api.POST("/api/orders/{id}/time", {
          params: { path: { id: doc.id } },
          body: { pickMinutes: Number(pick), markMinutes: marked && mark ? Number(mark) : undefined },
        }),
      );
      qc.setQueryData(["orders", "one", d.id], d);
      await qc.invalidateQueries({ queryKey: ["orders", "list"] });
      toast({
        tone: "success",
        title: t("time.given"),
        description: t("time.givenHint", { number: d.number, minutes: d.pickMinutes ?? 0 }),
      });
    } catch (e) {
      setError(e);
    } finally {
      setPending(false);
    }
  }
  return (
    <div className="flex flex-wrap items-end gap-3 rounded-card border border-border p-3">
      <TextField label={t("time.pick")} value={pick} onChange={setPick} inputMode="numeric" suffix={t("unit.minutes")} className="w-40" />
      {marked ? (
        <TextField label={t("time.mark")} value={mark} onChange={setMark} inputMode="numeric" suffix={t("unit.minutes")} className="w-40" />
      ) : null}
      <Button variant="secondary" loading={pending} disabled={!/^\d+$/.test(pick)} onClick={() => void submit()}>
        {doc.pickMinutes ? t("time.change") : t("time.give")}
      </Button>
      {doc.picker ? <span className="text-text-secondary">{t("time.picker", { name: doc.picker })}</span> : null}
      {err.message ? <Alert tone="danger" title={err.message} className="w-full" /> : null}
    </div>
  );
}

/** Qaytariladigan qatorlar: belgilanmagan yoki hammasi belgilangan — null (butun buyurtma). */
export function returnLineIds(lines: { id: number }[], marked: Record<number, boolean>): number[] | null {
  const ids = lines.filter((l) => marked[l.id]).map((l) => l.id);
  return ids.length === 0 || ids.length === lines.length ? null : ids;
}

/** Hisobdan oʻtkazish (SPEC 5.2 №6): har qator «Tekshirildi», joylar soni; xato boʻlsa — «Yigʻishga qaytarish» (sabab bilan). */
function CheckForm({ doc }: { doc: OrderDetail }) {
  const t = useTranslations("orders");
  const { of: scaleOf } = useQtyScale();
  const qc = useQueryClient();
  const [checked, setChecked] = useState<Record<number, boolean>>({});
  const [places, setPlaces] = useState(doc.places ? String(doc.places) : "");
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [returning, setReturning] = useState(false);
  // «Yigʻishga qaytarish» qatorlari (SPEC 188): hech biri belgilanmasa — butun buyurtma
  const [back, setBack] = useState<Record<number, boolean>>({});
  const err = describeError(error);
  const all = doc.lines.every((l) => checked[l.id]);
  const backIds = returnLineIds(doc.lines, back);

  async function run(fn: () => Promise<OrderDetail>, title: string) {
    setPending(true);
    setError(null);
    try {
      await ensureCsrf();
      const d = await fn();
      qc.setQueryData(["orders", "one", d.id], d);
      await qc.invalidateQueries({ queryKey: ["orders", "list"] });
      toast({ tone: "success", title, description: d.number });
      setReturning(false);
    } catch (e) {
      setError(e);
    } finally {
      setPending(false);
    }
  }

  return (
    <div className="flex flex-col gap-3 rounded-card border border-border p-3">
      <h3 className="text-subtitle">{t("check.title")}</h3>
      <ul className="flex flex-col gap-2">
        {doc.lines.map((l) => (
          <li key={l.id} className="flex items-center gap-3">
            <Checkbox
              label={t("check.checked")}
              checked={Boolean(checked[l.id])}
              onChange={(v) => setChecked((m) => ({ ...m, [l.id]: v }))}
            />
            <span className="flex-1">
              {l.productName} · <span className="tabular-nums">{formatQuantity(l.qty, scaleOf(l.productId))}</span>
              {scaleOf(l.productId) > 0 ? null : ` ${t("unit.pcs")}`}
            </span>
            {doc.lines.length > 1 ? (
              <Checkbox
                label={t("check.returnLine")}
                checked={Boolean(back[l.id])}
                onChange={(v) => setBack((m) => ({ ...m, [l.id]: v }))}
              />
            ) : null}
          </li>
        ))}
      </ul>
      <div className="flex flex-wrap items-end gap-3">
        <TextField
          label={t("check.places")}
          value={places}
          onChange={setPlaces}
          inputMode="numeric"
          suffix={t("unit.box")}
          className="w-40"
        />
        <Button
          variant="secondary"
          disabled={!all || !/^\d+$/.test(places) || Number(places) < 1}
          loading={pending && !returning}
          onClick={() =>
            void run(
              () =>
                unwrap(
                  api.POST("/api/orders/{id}/check", {
                    params: { path: { id: doc.id } },
                    body: { checkedLines: doc.lines.map((l) => l.id), places: Number(places) },
                  }),
                ),
              t("check.done"),
            )
          }
        >
          {t("check.title")}
        </Button>
        <Button variant="tertiary" icon={RotateCcw} onClick={() => setReturning(true)}>
          {backIds ? t("check.returnSelected", { count: backIds.length }) : t("check.returnPick")}
        </Button>
      </div>
      {err.message ? <Alert tone="danger" title={err.message} /> : null}
      {returning ? (
        <DeactivateDialog
          title={t("check.returnTitle", { number: doc.number })}
          consequence={backIds ? t("check.returnLinesConsequence", { count: backIds.length }) : t("check.returnConsequence")}
          actionLabel={t("check.returnPick")}
          pending={pending}
          error={error}
          onClose={() => setReturning(false)}
          onConfirm={(reason) =>
            void run(
              () =>
                unwrap(
                  api.POST("/api/orders/{id}/return-to-pick", {
                    params: { path: { id: doc.id } },
                    body: { reason, lineIds: backIds ?? undefined },
                  }),
                ),
              t("check.returned"),
            )
          }
        />
      ) : null}
    </div>
  );
}
