"use client";

import { keepPreviousData, useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { CircleAlert, CircleCheck, CircleDashed, FileSpreadsheet, ScanBarcode, Trash2 } from "lucide-react";
import { useTranslations } from "next-intl";
import { useEffect, useRef, useState, type KeyboardEvent } from "react";
import { Alert } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import type { PageSize } from "@/components/ui/pagination";
import { Select } from "@/components/ui/select";
import { EmptyState, ErrorState, NoResultsState } from "@/components/ui/system-states";
import { Table, type TableColumn } from "@/components/ui/table";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { ensureCsrf } from "@/features/auth/session";
import { ReasonDialog } from "@/features/cash/op-dialogs";
import { shortCode } from "@/features/orders/mark-import";
import { describeError } from "@/features/setup/form-error";
import { api, ApiError, unwrap } from "@/lib/api/client";
import { formatDateTime, formatQuantity } from "@/lib/format";
import {
  CODE_FILTER_STATUSES,
  CODE_STATUS_ICON,
  CODE_STATUS_TONE,
  cleanScan,
  codesQuery,
  codesTotals,
  importErrors,
  type MarkCodeImportResult,
  type ReceiptMarkCode,
} from "./marking-codes-model";

const GS = "\u001d";

/** Kirim kodlari soʻrovlari (barcha sahifa va filtrlar) — qoʻshish/olib tashlashdan keyin hammasi yangilanadi. */
const codesKey = (id: number) => ["receipts", id, "marking-codes"] as const;

/**
 * MK1 — kirim hujjatidagi «Markirovka kodlari» bloki («Yangi imkoniyatlar» kaliti ortida): skaner maydoni, taʼminotchi fayli
 * (.xlsx/.csv, ustun «kod»), mahsulot boʻyicha «miqdor ↔ kodlar», kodlar roʻyxati va fayl xatolari. Standart — faqat
 * ogohlantirish: kod reyestri qoldiqqa tegmaydi, markirovkani toʻxtatmaydi.
 */
export function ReceiptMarkingCodes({
  receiptId,
  canAdd,
  canRemove = false,
  draft = false,
}: {
  receiptId: number;
  canAdd: boolean;
  /** Oʻtkazilmagan (qabul qilingan) kirim va qabul ruxsati — «Omborda» kodni sabab bilan olib tashlash. */
  canRemove?: boolean;
  /** Qoralama: kodlar qabul qilingandan keyin kiritiladi (izoh koʻrsatiladi). */
  draft?: boolean;
}) {
  const t = useTranslations("receipts.markingCodes");
  const qc = useQueryClient();
  const [removing, setRemoving] = useState<ReceiptMarkCode | null>(null);
  const [value, setValue] = useState("");
  const [scanError, setScanError] = useState<string | null>(null);
  const [result, setResult] = useState<MarkCodeImportResult | null>(null);
  const fileRef = useRef<HTMLInputElement>(null);
  const [q, setQ] = useState("");
  const [debounced, setDebounced] = useState("");
  const [statusFilter, setStatusFilter] = useState<string | null>(null);
  const [page, setPage] = useState(1);
  const [size, setSize] = useState<PageSize>(25);
  useEffect(() => {
    const h = setTimeout(() => setDebounced(q.trim()), 300);
    return () => clearTimeout(h);
  }, [q]);
  const params = codesQuery({ page, size, q: debounced, status: statusFilter });
  const filtered = !!params.q || !!params.status;

  const query = useQuery({
    queryKey: [...codesKey(receiptId), params],
    queryFn: () => unwrap(api.GET("/api/marking/receipts/{id}/codes", { params: { path: { id: receiptId }, query: params } })),
    placeholderData: keepPreviousData,
  });

  const add = useMutation({
    mutationFn: async (code: string) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/marking/receipts/{id}/codes", { params: { path: { id: receiptId } }, body: { code } }));
    },
    onSuccess: (r) => {
      setValue("");
      setScanError(null);
      toast({ tone: "success", title: t("added"), description: r.productName });
      void qc.invalidateQueries({ queryKey: codesKey(receiptId) });
    },
    onError: (e) => setScanError(e instanceof ApiError ? e.message : (describeError(e).message ?? t("addFailed"))),
  });

  const upload = useMutation({
    mutationFn: async (file: File) => {
      await ensureCsrf();
      return unwrap(
        api.POST("/api/marking/receipts/{id}/codes/import", {
          params: { path: { id: receiptId } },
          body: { file: file as unknown as string },
          bodySerializer: () => {
            const fd = new FormData();
            fd.append("file", file);
            return fd;
          },
        }),
      );
    },
    onSuccess: (r) => {
      setResult(r);
      toast({
        tone: r.rejected ? "warning" : "success",
        title: t("fileDone", { n: formatQuantity(r.added) }),
        description: r.rejected ? t("fileRejected", { n: formatQuantity(r.rejected) }) : undefined,
      });
      void qc.invalidateQueries({ queryKey: codesKey(receiptId) });
    },
  });

  function onKeyDown(e: KeyboardEvent<HTMLInputElement>) {
    // Baʼzi skanerlar FNC1 ni Ctrl+] sifatida yuboradi
    if (e.ctrlKey && e.key === "]") {
      e.preventDefault();
      setValue((v) => v + GS);
      return;
    }
    if (e.key === "Enter") {
      e.preventDefault();
      const code = cleanScan(value);
      if (code && !add.isPending) add.mutate(code);
    }
  }

  const columns: TableColumn<ReceiptMarkCode>[] = [
    { key: "code", title: t("col.code"), mono: true, render: (r) => <span title={r.code}>{shortCode(r.code)}</span> },
    { key: "productName", title: t("col.product"), wrap: true },
    { key: "batch", title: t("col.batch"), mono: true, hideBelow: "xl", render: (r) => r.batch ?? "—" },
    {
      key: "status",
      title: t("col.status"),
      render: (r) => (
        <Badge tone={CODE_STATUS_TONE[r.status]} icon={CODE_STATUS_ICON[r.status]}>
          {t(`status.${r.status}`)}
          {r.orderNumber ? ` · ${r.orderNumber}` : ""}
        </Badge>
      ),
    },
    { key: "source", title: t("col.source"), hideBelow: "xl", render: (r) => t(`source.${r.source === "FILE" ? "FILE" : "SCAN"}`) },
    { key: "createdAt", title: t("col.createdAt"), hideBelow: "2xl", render: (r) => formatDateTime(new Date(r.createdAt)) },
    ...(canRemove
      ? [
          {
            key: "actions",
            title: t("col.actions"),
            render: (r: ReceiptMarkCode) =>
              r.status === "IN_STOCK" ? (
                <Button variant="tertiary" size="sm" icon={Trash2} onClick={() => setRemoving(r)}>
                  {t("remove")}
                </Button>
              ) : null,
          } satisfies TableColumn<ReceiptMarkCode>,
        ]
      : []),
  ];

  async function removeCode(code: ReceiptMarkCode, reason: string) {
    await ensureCsrf();
    await unwrap(
      api.POST("/api/marking/receipts/{id}/codes/{codeId}/remove", {
        params: { path: { id: receiptId, codeId: code.id } },
        body: { reason },
      }),
    );
    toast({ tone: "success", title: t("removed") });
    await qc.invalidateQueries({ queryKey: codesKey(receiptId) });
  }

  const data = query.data;
  const totals = data ? codesTotals(data.products) : null;
  const errors = result ? importErrors(result) : [];
  const uploadErr = upload.error ? describeError(upload.error) : null;

  return (
    <Card
      title={t("title")}
      actions={
        totals ? (
          <span className="text-body text-text-secondary tabular-nums">
            {t("progress", { codes: formatQuantity(totals.codes), qty: formatQuantity(totals.qty) })}
          </span>
        ) : undefined
      }
    >
      <div className="flex flex-col gap-4">
        <p className="text-text-secondary">{t("about")}</p>
        {draft ? <Alert tone="info" title={t("draftHint")} /> : null}
        {/* Roʻyxat ochilmadi (ruxsat yoki server xatosi) — kiritish ham yopiq: natijasini koʻrib boʻlmaydi */}
        {canAdd && !(query.isError && !query.data) ? (
          <div className="flex flex-wrap items-start gap-2">
            <div className="min-w-64 flex-1">
              <TextField
                label={t("scanLabel")}
                value={value}
                onChange={(v) => {
                  setValue(v);
                  if (scanError) setScanError(null);
                }}
                onKeyDown={onKeyDown}
                hint={t("scanHint")}
                error={scanError ?? undefined}
                slashFocus={false}
                autoComplete="off"
                spellCheck={false}
              />
            </div>
            <input
              ref={fileRef}
              type="file"
              accept=".xlsx,.xls,.csv,.txt"
              className="sr-only"
              aria-label={t("file")}
              onChange={(e) => {
                const f = e.target.files?.[0];
                e.target.value = "";
                if (f) upload.mutate(f);
              }}
            />
            <Button
              variant="secondary"
              icon={FileSpreadsheet}
              loading={upload.isPending}
              onClick={() => fileRef.current?.click()}
              className="mt-6"
            >
              {t("file")}
            </Button>
          </div>
        ) : null}
        {uploadErr ? (
          <Alert tone="danger" icon={CircleAlert} title={t("fileFailed")}>
            {uploadErr.message ? <p>{uploadErr.message}</p> : null}
            <p>{t("fileFailedHint")}</p>
          </Alert>
        ) : null}
        {errors.length > 0 ? (
          <Alert tone="warning" icon={CircleAlert} title={t("fileErrors", { n: formatQuantity(errors.length) })}>
            <ul className="mt-1 flex max-h-48 flex-col gap-1 overflow-y-auto">
              {errors.map((x) => (
                <li key={`${x.row}-${x.code}`}>
                  <span className="tabular-nums">{t("row", { n: x.row })}</span> ·{" "}
                  <span className="font-mono">{shortCode(x.code, 36)}</span> — {x.error ?? x.errorCode}
                </li>
              ))}
            </ul>
          </Alert>
        ) : null}
        {query.isError && !query.data ? (
          <ErrorState error={query.error} onRetry={() => void query.refetch()} />
        ) : (
          <>
            {data && data.products.length > 0 ? (
              <ul className="flex flex-col gap-1">
                {data.products.map((p) => {
                  const done = p.codes >= p.qty;
                  return (
                    <li key={p.productId} className="flex flex-wrap justify-between gap-2">
                      <span>{p.productName}</span>
                      <span className={`inline-flex items-center gap-1.5 tabular-nums ${done ? "text-success" : "text-warning"}`}>
                        {done ? (
                          <CircleCheck size={14} strokeWidth={1.5} aria-hidden />
                        ) : (
                          <CircleDashed size={14} strokeWidth={1.5} aria-hidden />
                        )}
                        {t(done ? "productDone" : "productLeft", {
                          codes: formatQuantity(p.codes),
                          qty: formatQuantity(p.qty),
                          left: formatQuantity(Math.max(p.qty - p.codes, 0)),
                        })}
                      </span>
                    </li>
                  );
                })}
              </ul>
            ) : null}
            <Table
              caption={t("title")}
              density="compact"
              columns={columns}
              rows={data?.codes ?? []}
              rowKey={(r) => String(r.id)}
              loading={query.isPending}
              toolbar={
                <div className="flex flex-wrap items-end gap-3">
                  <div className="w-96 max-w-full">
                    <TextField
                      label={t("search")}
                      variant="search"
                      size="sm"
                      value={q}
                      onChange={(v) => (setQ(v), setPage(1))}
                      placeholder={t("searchPlaceholder")}
                      slashFocus={false}
                      autoComplete="off"
                      spellCheck={false}
                      className="[&>label]:sr-only"
                    />
                  </div>
                  <div className="w-56 max-w-full">
                    <Select
                      label={t("statusFilter")}
                      size="sm"
                      value={statusFilter}
                      onChange={(v) => (setStatusFilter(v), setPage(1))}
                      placeholder={t("allStatuses")}
                      className="[&>span:first-child]:sr-only"
                      options={CODE_FILTER_STATUSES.map((s) => ({ value: s, label: t(`status.${s}`) }))}
                    />
                  </div>
                  {query.isError ? (
                    <span className="inline-flex items-center gap-1.5 text-caption text-danger" role="alert">
                      <CircleAlert size={14} strokeWidth={1.5} aria-hidden />
                      {t("refreshFailed")}
                    </span>
                  ) : null}
                </div>
              }
              pagination={
                data
                  ? {
                      page,
                      pageSize: size,
                      total: data.total,
                      onPageChange: setPage,
                      onPageSizeChange: (s) => (setSize(s), setPage(1)),
                    }
                  : undefined
              }
              emptyState={
                filtered ? (
                  <NoResultsState onClearFilters={() => (setQ(""), setDebounced(""), setStatusFilter(null), setPage(1))} />
                ) : (
                  <EmptyState icon={ScanBarcode} title={t("emptyTitle")} description={canAdd ? t("emptyHint") : t("emptyHintRead")} />
                )
              }
            />
          </>
        )}
      </div>
      {removing ? (
        <ReasonDialog
          title={t("removeTitle")}
          action={t("remove")}
          subject={
            <div className="flex flex-col gap-0.5" data-testid="mark-code-remove-subject">
              <span className="font-mono break-all" title={removing.code}>
                {shortCode(removing.code, 48)}
              </span>
              <span className="text-text-secondary">
                {removing.productName}
                {removing.batch ? ` · ${t("col.batch")} ${removing.batch}` : ""}
              </span>
            </div>
          }
          onSubmit={(reason) => removeCode(removing, reason)}
          onClose={() => setRemoving(null)}
        />
      ) : null}
    </Card>
  );
}
