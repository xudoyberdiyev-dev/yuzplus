"use client";

import { Undo2, XCircle } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState, type ReactNode } from "react";
import { Alert } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Drawer } from "@/components/ui/drawer";
import { Consequences, Modal } from "@/components/ui/modal";
import { Select, type SelectOption } from "@/components/ui/select";
import { ErrorState, Skeleton } from "@/components/ui/system-states";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { formatIsoDate, parseUzDate } from "@/features/counterparties/api";
import { ApiError } from "@/lib/api/client";
import { formatDateTime, formatMoney, formatQuantity } from "@/lib/format";
import {
  MAIN_COMPANY_ID,
  useCancelInvoice,
  useCompanies,
  useCompanyBilling,
  useCreateInvoice,
  useRecordPayment,
  useRefundPayment,
} from "./api";
import {
  INVOICE_STATUS,
  MANUAL_METHODS,
  PAYMENT_METHOD,
  SOON_METHODS,
  invoicePayments,
  openInvoices,
  periodEndOf,
  refundable,
  validatePayment,
  validateInvoice,
  dueAfterPeriod,
  validateRefund,
  type BillingInvoice,
  type InvoiceFormErrors,
  type BillingPayment,
  type BillingRefundResult,
  type PaymentForm,
  type PaymentFormErrors,
  type PaymentMethod,
  type RefundErrors,
} from "./billing";

/**
 * SA3-3 (2-qism): «Toʻlovlar va hisob-fakturalar» oynalari — dizayn `design/superadmin/To'lovlar va hisob-fakturalar.dc.html`
 * (B — toʻlov tafsiloti, G — hisob-fakturani bekor qilish). Ruxsat backendda (`billing.manage`); bu yerda faqat koʻrinish.
 */

type T = ReturnType<typeof useTranslations<"platform">>;

function errorText(e: unknown, fallback: string): string {
  return e instanceof ApiError ? e.message : fallback;
}

function Row({ k, children }: { k: string; children: ReactNode }) {
  return (
    <div className="flex items-start justify-between gap-[16px] border-b border-border py-[8px] last:border-b-0">
      <dt className="text-table text-text-secondary">{k}</dt>
      <dd className="text-right text-table">{children}</dd>
    </div>
  );
}

function money(t: T, v: string) {
  return (
    <span className="tabular-nums">
      {formatMoney(v)} {t("blSum")}
    </span>
  );
}

function methodOptions(t: T): SelectOption[] {
  return [
    ...MANUAL_METHODS.map((m) => ({ value: m, label: t(PAYMENT_METHOD[m]) })),
    ...SOON_METHODS.map((m) => ({ value: m, label: t(PAYMENT_METHOD[m]), meta: t("blSoon"), disabled: true })),
  ];
}

// ===== Toʻlovni qoʻlda kiritish =====

export function PaymentDialog({
  today,
  company,
  onClose,
}: {
  today: string;
  /** SA3-4: kompaniya kartasidan — kompaniya oldindan tanlangan va oʻzgarmaydi. */
  company?: { id: number; name: string };
  onClose: () => void;
}) {
  const t = useTranslations("platform");
  const companies = useCompanies(!company);
  const record = useRecordPayment();
  const [form, setForm] = useState<PaymentForm>({
    companyId: company?.id ?? null,
    amount: "",
    method: "BANK",
    paidOn: formatIsoDate(today),
    reference: "",
    note: "",
    invoiceId: null,
  });
  const [errors, setErrors] = useState<PaymentFormErrors>({});
  const [serverError, setServerError] = useState<string | null>(null);
  const billing = useCompanyBilling(form.companyId, true);
  const open = billing.data ? openInvoices(billing.data.invoices) : [];

  const companyOptions: SelectOption[] = (companies.data?.companies ?? [])
    .filter((c) => c.id !== MAIN_COMPANY_ID)
    .map((c) => ({ value: String(c.id), label: c.name, sub: c.tin ?? undefined }));
  const invoiceOptions: SelectOption[] = [
    { value: "", label: t("blFieldInvoiceAuto") },
    ...open.map((i) => ({
      value: String(i.id),
      label: i.number,
      sub: `${formatIsoDate(i.periodStart)} – ${formatIsoDate(i.periodEnd)}`,
      meta: `${formatMoney(i.remaining)} ${t("blSum")}`,
    })),
  ];
  const companyName = company?.name ?? companyOptions.find((o) => o.value === String(form.companyId))?.label ?? "";

  function set<K extends keyof PaymentForm>(k: K, v: PaymentForm[K]) {
    setForm((f) => ({ ...f, [k]: v }));
    if (k in errors) setErrors((e) => ({ ...e, [k]: undefined }));
  }

  function submit() {
    const iso = parseUzDate(form.paidOn);
    const e = validatePayment(form, iso, today);
    setErrors(e);
    if (Object.keys(e).length > 0 || form.companyId == null || form.method == null || !iso) return;
    setServerError(null);
    record.mutate(
      {
        companyId: form.companyId,
        body: {
          amount: form.amount,
          method: form.method,
          paidOn: iso,
          reference: form.reference.trim() || undefined,
          note: form.note.trim() || undefined,
          invoiceId: form.invoiceId ?? undefined,
        },
      },
      {
        onSuccess: (p) => {
          toast({
            tone: "success",
            title: t("blPaySaved"),
            description: t("blPaySavedText", { sum: formatMoney(p.amount), company: companyName }),
          });
          onClose();
        },
        onError: (err) => setServerError(errorText(err, t("blPayNotSaved"))),
      },
    );
  }

  return (
    <Modal
      open
      onClose={onClose}
      title={t("blPayTitle")}
      size="md"
      primaryAction={{ label: t("blPayAction"), onClick: submit, loading: record.isPending }}
      secondaryAction={{ label: t("back"), onClick: onClose }}
    >
      <div className="flex flex-col gap-[16px]" data-testid="payment-dialog">
        <p className="text-body text-text-secondary">{t("blPaySub")}</p>
        {serverError ? (
          <Alert tone="danger" title={t("blPayNotSaved")}>
            {serverError}
          </Alert>
        ) : null}
        {company ? (
          <dl data-testid="payment-company">
            <Row k={t("blFieldCompany")}>
              <span className="font-semibold">{company.name}</span>
            </Row>
          </dl>
        ) : (
          <Select
            label={t("blFieldCompany")}
            placeholder={t("blFieldCompanyPh")}
            searchable
            required
            loading={companies.isPending}
            options={companyOptions}
            value={form.companyId == null ? null : String(form.companyId)}
            onChange={(v) => {
              set("companyId", v ? Number(v) : null);
              set("invoiceId", null);
            }}
            error={errors.companyId ? t(errors.companyId) : undefined}
          />
        )}
        <div className="grid grid-cols-1 gap-[12px] sm:grid-cols-2">
          <TextField
            variant="amount"
            label={t("blFieldAmount")}
            suffix={t("blSum")}
            required
            value={form.amount}
            onChange={(v) => set("amount", v)}
            error={errors.amount ? t(errors.amount) : undefined}
          />
          <Select
            label={t("blFieldMethod")}
            required
            options={methodOptions(t)}
            value={form.method}
            onChange={(v) => set("method", (v as PaymentMethod | null) ?? null)}
            error={errors.method ? t(errors.method) : undefined}
          />
          <TextField
            variant="date"
            label={t("blFieldDate")}
            required
            placeholder="04.10.2026"
            value={form.paidOn}
            onChange={(v) => set("paidOn", v)}
            error={errors.paidOn ? t(errors.paidOn) : undefined}
          />
          <TextField
            label={t("blFieldReference")}
            maxLength={64}
            value={form.reference}
            onChange={(v) => set("reference", v)}
            hint={t("blFieldReferenceHint")}
          />
        </div>
        {form.companyId != null ? (
          billing.isError ? (
            <Alert tone="danger" title={t("blInvoicesNotLoaded")}>
              {errorText(billing.error, t("blTryAgain"))}
            </Alert>
          ) : (
            <Select
              label={t("blFieldInvoice")}
              loading={billing.isPending}
              options={invoiceOptions}
              value={form.invoiceId == null ? "" : String(form.invoiceId)}
              onChange={(v) => set("invoiceId", v ? Number(v) : null)}
              hint={billing.data && open.length === 0 ? t("blNoOpenInvoices") : t("blFieldInvoiceHint")}
            />
          )
        ) : null}
        <TextField label={t("blFieldNote")} maxLength={500} value={form.note} onChange={(v) => set("note", v)} />
      </div>
    </Modal>
  );
}

// ===== Hisob-faktura paneli =====

export function InvoiceDrawer({
  invoice,
  companyName,
  tariffName,
  canManage,
  onClose,
}: {
  invoice: BillingInvoice;
  companyName: string;
  /** Tarif nomi (kod emas); berilmasa — kod. */
  tariffName?: string;
  canManage: boolean;
  onClose: () => void;
}) {
  const t = useTranslations("platform");
  const summary = useCompanyBilling(invoice.companyId, true);
  const [cancelling, setCancelling] = useState(false);
  const fresh = summary.data?.invoices.find((i) => i.id === invoice.id) ?? invoice;
  const s = INVOICE_STATUS[fresh.status];
  const rows = summary.data ? invoicePayments(fresh.id, summary.data.payments) : [];
  const cancellable = canManage && fresh.status !== "CANCELLED";
  const tariff = tariffName ?? fresh.tariff;

  return (
    <>
      <Drawer
        open
        onClose={onClose}
        size="lg"
        kind={t("blInvoiceKind")}
        title={companyName}
        subtitle={fresh.number}
        status={
          <Badge tone={s.tone} icon={s.icon}>
            {t(s.label)}
          </Badge>
        }
        actions={
          <>
            <Button variant="secondary" onClick={onClose}>
              {t("back")}
            </Button>
            {cancellable ? (
              <Button variant="danger" icon={XCircle} onClick={() => setCancelling(true)}>
                {t("blCancelAction")}
              </Button>
            ) : null}
          </>
        }
      >
        <div className="flex flex-col gap-[20px]" data-testid="invoice-drawer">
          {fresh.status === "CANCELLED" && fresh.cancelReason ? (
            <Alert tone="info" title={t("blCancelledOn", { date: fresh.cancelledAt ? formatDateTime(new Date(fresh.cancelledAt)) : "" })}>
              {fresh.cancelReason}
            </Alert>
          ) : null}
          <dl>
            <Row k={t("blColPeriod")}>
              {formatIsoDate(fresh.periodStart)} – {formatIsoDate(fresh.periodEnd)}
            </Row>
            <Row k={t("blColDue")}>{formatIsoDate(fresh.dueDate)}</Row>
            <Row k={t("blInvTariff")}>{tariff}</Row>
            <Row k={t("blColAmount")}>{money(t, fresh.amount)}</Row>
            <Row k={t("blInvPaid")}>{money(t, fresh.paid)}</Row>
            <Row k={t("blColRemaining")}>{money(t, fresh.remaining)}</Row>
            {fresh.note ? <Row k={t("blFieldNote")}>{fresh.note}</Row> : null}
          </dl>
          <section className="flex flex-col gap-[8px]">
            <h3 className="text-section-title">{t("blInvLines")}</h3>
            <dl>
              {fresh.lines.map((l, i) => (
                <Row key={i} k={l.kind === "TARIFF" ? t("blLineTariff", { tariff }) : t(`blLine_${l.kind}`)}>
                  <span className="text-text-secondary">
                    {formatQuantity(l.qty)} × {formatMoney(l.unitPrice)} ={" "}
                  </span>
                  {money(t, l.amount)}
                </Row>
              ))}
            </dl>
          </section>
          <section className="flex flex-col gap-[8px]">
            <h3 className="text-section-title">{t("blInvPayments")}</h3>
            {summary.isError ? (
              <ErrorState error={summary.error} onRetry={() => void summary.refetch()} />
            ) : !summary.data ? (
              <Skeleton className="h-[80px] w-full" />
            ) : rows.length === 0 ? (
              <p className="text-table text-text-secondary">{t("blInvNoPayments")}</p>
            ) : (
              <dl data-testid="invoice-payments">
                {rows.map((r, i) => (
                  <Row
                    key={`${r.paymentId}-${i}`}
                    k={`${formatIsoDate(r.paidOn)} · ${t(PAYMENT_METHOD[r.method])}${r.reference ? ` · ${r.reference}` : ""}`}
                  >
                    {money(t, r.amount)}
                    {r.amount.startsWith("-") ? <span className="block text-caption text-text-secondary">{t("blInvReverse")}</span> : null}
                  </Row>
                ))}
              </dl>
            )}
          </section>
          <p className="text-caption text-text-secondary">{t("blCreatedAt", { date: formatDateTime(new Date(fresh.createdAt)) })}</p>
        </div>
      </Drawer>
      {cancelling ? <CancelInvoiceDialog invoice={fresh} companyName={companyName} onClose={() => setCancelling(false)} /> : null}
    </>
  );
}

export function CancelInvoiceDialog({
  invoice,
  companyName,
  onClose,
}: {
  invoice: BillingInvoice;
  companyName: string;
  onClose: () => void;
}) {
  const t = useTranslations("platform");
  const cancel = useCancelInvoice();
  const [reason, setReason] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [serverError, setServerError] = useState<string | null>(null);
  const paid = !/^0+(\.0+)?$/.test(invoice.paid);

  function submit() {
    if (!reason.trim()) {
      setError(t("reasonRequired"));
      return;
    }
    setError(null);
    setServerError(null);
    cancel.mutate(
      { id: invoice.id, reason: reason.trim() },
      {
        onSuccess: () => {
          toast({ tone: "success", title: t("blCancelled"), description: invoice.number });
          onClose();
        },
        onError: (e) => setServerError(errorText(e, t("blCancelFailed"))),
      },
    );
  }

  return (
    <Modal
      open
      onClose={onClose}
      tone="danger"
      size="sm"
      title={t("blCancelTitle")}
      primaryAction={{ label: t("blCancelAction"), onClick: submit, loading: cancel.isPending }}
      secondaryAction={{ label: t("back"), onClick: onClose }}
    >
      <div className="flex flex-col gap-[12px]" data-testid="cancel-dialog">
        <p className="text-body text-text-secondary">
          {invoice.number} · {companyName}
        </p>
        {serverError ? (
          <Alert tone="danger" title={t("blCancelFailed")}>
            {serverError}
          </Alert>
        ) : null}
        <div className="text-body">
          {t("blCancelIf")}
          <Consequences
            items={[
              t("blCancelCons1", { sum: formatMoney(invoice.remaining) }),
              ...(paid ? [t("blCancelCons2", { sum: formatMoney(invoice.paid) })] : []),
              t("blCancelCons3"),
            ]}
          />
        </div>
        <TextField
          label={t("reasonRequiredLabel")}
          value={reason}
          onChange={setReason}
          placeholder={t("blCancelReasonPh")}
          error={error ?? undefined}
          required
          maxLength={500}
        />
      </div>
    </Modal>
  );
}

// ===== Toʻlov paneli va qaytarish =====

export function PaymentDrawer({
  payment,
  companyName,
  canManage,
  onClose,
  onRefunded,
}: {
  payment: BillingPayment;
  companyName: string;
  canManage: boolean;
  onClose: () => void;
  onRefunded: (r: BillingRefundResult) => void;
}) {
  const t = useTranslations("platform");
  const [refunding, setRefunding] = useState(false);
  const max = refundable(payment);
  const canRefund = canManage && !/^0+(\.0+)?$/.test(max);
  const numbers = [...new Set(payment.allocations.filter((a) => !a.amount.startsWith("-")).map((a) => a.invoiceNumber))];

  return (
    <>
      <Drawer
        open
        onClose={onClose}
        kind={t("blPaymentKind")}
        title={companyName}
        subtitle={payment.reference ?? undefined}
        status={<span className="text-subtitle tabular-nums">{money(t, payment.amount)}</span>}
        actions={
          <>
            <Button variant="secondary" onClick={onClose}>
              {t("back")}
            </Button>
            {canRefund ? (
              <Button variant="danger" icon={Undo2} onClick={() => setRefunding(true)}>
                {t("blRefundAction")}
              </Button>
            ) : null}
          </>
        }
      >
        <div className="flex flex-col gap-[20px]" data-testid="payment-drawer">
          <dl>
            <Row k={t("blColDate")}>{formatIsoDate(payment.paidOn)}</Row>
            <Row k={t("blColMethod")}>{t(PAYMENT_METHOD[payment.method])}</Row>
            <Row k={t("blColNumber")}>{numbers.join(", ") || "—"}</Row>
            <Row k={t("blPayAllocated")}>{money(t, payment.allocated)}</Row>
            <Row k={t("blColUnallocated")}>{money(t, payment.unallocated)}</Row>
            <Row k={t("blColRefunded")}>{money(t, payment.refunded)}</Row>
            {payment.note ? <Row k={t("blFieldNote")}>{payment.note}</Row> : null}
            <Row k={t("blPayCreatedBy")}>
              {[payment.createdBy, formatDateTime(new Date(payment.createdAt))].filter(Boolean).join(" · ")}
            </Row>
          </dl>
          <section className="flex flex-col gap-[8px]">
            <h3 className="text-section-title">{t("blRefunds")}</h3>
            {payment.refunds.length === 0 ? (
              <p className="text-table text-text-secondary">{t("blNoRefunds")}</p>
            ) : (
              <dl data-testid="payment-refunds">
                {payment.refunds.map((r) => (
                  <Row key={r.id} k={`${formatIsoDate(r.refundedOn)}${r.createdBy ? ` · ${r.createdBy}` : ""} — ${r.reason}`}>
                    {money(t, r.amount)}
                  </Row>
                ))}
              </dl>
            )}
          </section>
        </div>
      </Drawer>
      {refunding ? (
        <RefundDialog
          payment={payment}
          companyName={companyName}
          onClose={() => setRefunding(false)}
          onDone={(r) => {
            setRefunding(false);
            onRefunded(r);
          }}
        />
      ) : null}
    </>
  );
}

export function RefundDialog({
  payment,
  companyName,
  onClose,
  onDone,
}: {
  payment: BillingPayment;
  companyName: string;
  onClose: () => void;
  onDone: (r: BillingRefundResult) => void;
}) {
  const t = useTranslations("platform");
  const refund = useRefundPayment();
  const max = refundable(payment);
  const [amount, setAmount] = useState(max);
  const [reason, setReason] = useState("");
  const [errors, setErrors] = useState<RefundErrors>({});
  const [serverError, setServerError] = useState<string | null>(null);

  function submit() {
    const e = validateRefund(amount, reason, max);
    setErrors(e);
    if (Object.keys(e).length > 0) return;
    setServerError(null);
    refund.mutate(
      { id: payment.id, amount, reason: reason.trim() },
      {
        onSuccess: (r) => {
          toast({
            tone: "success",
            title: t("blRefunded"),
            description: t("blPaySavedText", { sum: formatMoney(amount), company: companyName }),
          });
          onDone(r);
        },
        onError: (err) => setServerError(errorText(err, t("blRefundFailed"))),
      },
    );
  }

  return (
    <Modal
      open
      onClose={onClose}
      tone="danger"
      size="sm"
      title={t("blRefundTitle")}
      primaryAction={{ label: t("blRefundAction"), onClick: submit, loading: refund.isPending }}
      secondaryAction={{ label: t("back"), onClick: onClose }}
    >
      <div className="flex flex-col gap-[12px]" data-testid="refund-dialog">
        <p className="text-body text-text-secondary">
          {companyName} · {formatIsoDate(payment.paidOn)} · {formatMoney(payment.amount)} {t("blSum")}
        </p>
        {serverError ? (
          <Alert tone="danger" title={t("blRefundFailed")}>
            {serverError}
          </Alert>
        ) : null}
        <div className="text-body">
          {t("blRefundIf")}
          <Consequences items={[t("blRefundCons1"), t("blRefundCons2")]} />
        </div>
        <TextField
          variant="amount"
          label={t("blRefundAmount")}
          suffix={t("blSum")}
          required
          value={amount}
          onChange={(v) => {
            setAmount(v);
            setErrors((e) => ({ ...e, amount: undefined }));
          }}
          hint={t("blRefundHint", { max: formatMoney(max) })}
          error={errors.amount ? t(errors.amount, { max: formatMoney(max) }) : undefined}
        />
        <TextField
          label={t("reasonRequiredLabel")}
          value={reason}
          onChange={(v) => {
            setReason(v);
            setErrors((e) => ({ ...e, reason: undefined }));
          }}
          placeholder={t("blRefundReasonPh")}
          error={errors.reason ? t(errors.reason) : undefined}
          required
          maxLength={500}
        />
      </div>
    </Modal>
  );
}

// ===== SA3-4: hisob-faktura yaratish (kompaniya kartasidan) =====

export function CreateInvoiceDialog({
  company,
  suggestion,
  tariffName,
  onClose,
}: {
  company: { id: number; name: string };
  /** Taklif (ISO): keyingi davr boshi va muddat. */
  suggestion: { periodStart: string; dueDate: string };
  tariffName: string;
  onClose: () => void;
}) {
  const t = useTranslations("platform");
  const create = useCreateInvoice();
  const [form, setForm] = useState({
    periodStart: formatIsoDate(suggestion.periodStart),
    dueDate: formatIsoDate(suggestion.dueDate),
    note: "",
  });
  const [errors, setErrors] = useState<InvoiceFormErrors>({});
  const [serverError, setServerError] = useState<string | null>(null);
  const startIso = parseUzDate(form.periodStart);

  function set(k: keyof typeof form, v: string) {
    setForm((f) => ({ ...f, [k]: v }));
    if (k in errors) setErrors((e) => ({ ...e, [k]: undefined }));
  }

  function submit() {
    const start = parseUzDate(form.periodStart);
    const due = parseUzDate(form.dueDate);
    const e = validateInvoice(start, due);
    setErrors(e);
    if (Object.keys(e).length > 0 || !start || !due) return;
    setServerError(null);
    create.mutate(
      { companyId: company.id, body: { periodStart: start, dueDate: due, note: form.note.trim() || undefined } },
      {
        onSuccess: (inv) => {
          toast({
            tone: "success",
            title: t("blInvCreated"),
            description: t("blInvCreatedText", { number: inv.number, sum: formatMoney(inv.amount) }),
          });
          onClose();
        },
        onError: (err) => setServerError(errorText(err, t("blInvNotCreated"))),
      },
    );
  }

  return (
    <Modal
      open
      onClose={onClose}
      title={t("blInvCreateTitle")}
      size="md"
      primaryAction={{ label: t("blInvCreateAction"), onClick: submit, loading: create.isPending }}
      secondaryAction={{ label: t("back"), onClick: onClose }}
    >
      <div className="flex flex-col gap-[16px]" data-testid="invoice-create-dialog">
        <p className="text-body text-text-secondary">{t("blInvCreateSub")}</p>
        {serverError ? (
          <Alert tone="danger" title={t("blInvNotCreated")}>
            {serverError}
          </Alert>
        ) : null}
        <dl>
          <Row k={t("blFieldCompany")}>
            <span className="font-semibold">{company.name}</span>
          </Row>
          <Row k={t("blInvTariff")}>{tariffName}</Row>
        </dl>
        <div className="grid grid-cols-1 gap-[12px] sm:grid-cols-2">
          <TextField
            variant="date"
            label={t("blFieldPeriodStart")}
            required
            placeholder="04.10.2026"
            value={form.periodStart}
            onChange={(v) => set("periodStart", v)}
            hint={startIso ? t("blPeriodHint", { end: formatIsoDate(periodEndOf(startIso)) }) : undefined}
            error={errors.periodStart ? t(errors.periodStart) : undefined}
          />
          <TextField
            variant="date"
            label={t("blFieldDue")}
            required
            placeholder="04.10.2026"
            value={form.dueDate}
            onChange={(v) => set("dueDate", v)}
            hint={dueAfterPeriod(startIso, parseUzDate(form.dueDate)) ? t("blDueLateHint") : undefined}
            error={errors.dueDate ? t(errors.dueDate) : undefined}
          />
        </div>
        <TextField label={t("blFieldNote")} maxLength={500} value={form.note} onChange={(v) => set("note", v)} />
        <p className="text-caption text-text-secondary">{t("blInvCreateNote")}</p>
      </div>
    </Modal>
  );
}
