"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { CircleAlert, FileSpreadsheet, ScanBarcode, Trash2 } from "lucide-react";
import { useTranslations } from "next-intl";
import { useRef, useState, type KeyboardEvent } from "react";
import { Alert } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { EmptyState, ErrorState, Skeleton } from "@/components/ui/system-states";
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
  CODE_STATUS_TONE,
  cleanScan,
  codesTotals,
  importErrors,
  type MarkCodeImportResult,
  type ReceiptMarkCode,
} from "./marking-codes-model";

const GS = "\u001d";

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

  const query = useQuery({
    queryKey: codesKey(receiptId),
    queryFn: () =>
      unwrap(api.GET("/api/marking/receipts/{id}/codes", { params: { path: { id: receiptId }, query: { page: 0, size: 100 } } })),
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
        <Badge tone={CODE_STATUS_TONE[r.status]}>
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
        {canAdd ? (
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
            {uploadErr.message ?? t("fileFailedHint")}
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
        {query.isPending ? (
          <div className="flex flex-col gap-2" aria-busy>
            <Skeleton className="h-5 w-1/2" />
            <Skeleton className="h-5 w-full" />
            <Skeleton className="h-5 w-full" />
          </div>
        ) : query.isError ? (
          <ErrorState error={query.error} onRetry={() => void query.refetch()} />
        ) : data ? (
          <>
            {data.products.length > 0 ? (
              <ul className="flex flex-col gap-1">
                {data.products.map((p) => (
                  <li key={p.productId} className="flex flex-wrap justify-between gap-2">
                    <span>{p.productName}</span>
                    <span className={p.codes < p.qty ? "text-warning tabular-nums" : "text-success tabular-nums"}>
                      {t("progress", { codes: formatQuantity(p.codes), qty: formatQuantity(p.qty) })}
                    </span>
                  </li>
                ))}
              </ul>
            ) : null}
            <Table
              caption={t("title")}
              density="compact"
              columns={columns}
              rows={data.codes}
              rowKey={(r) => String(r.id)}
              emptyState={
                <EmptyState icon={ScanBarcode} title={t("emptyTitle")} description={canAdd ? t("emptyHint") : t("emptyHintRead")} />
              }
            />
            {data.total > data.codes.length ? (
              <p className="text-text-secondary tabular-nums">
                {t("shown", { n: formatQuantity(data.codes.length), total: formatQuantity(data.total) })}
              </p>
            ) : null}
          </>
        ) : null}
      </div>
      {removing ? (
        <ReasonDialog
          title={t("removeTitle")}
          action={t("remove")}
          onSubmit={(reason) => removeCode(removing, reason)}
          onClose={() => setRemoving(null)}
        />
      ) : null}
    </Card>
  );
}
