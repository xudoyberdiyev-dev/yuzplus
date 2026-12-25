"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { CircleAlert, CircleCheck, CircleHelp, ScanBarcode } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState, type KeyboardEvent } from "react";
import { Badge } from "@/components/ui/badge";
import { Card } from "@/components/ui/card";
import { EmptyState, ErrorState } from "@/components/ui/system-states";
import { Table, type TableColumn } from "@/components/ui/table";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { ensureCsrf } from "@/features/auth/session";
import { shortCode } from "@/features/orders/mark-import";
import { cleanScan } from "@/features/receipts/marking-codes-model";
import { describeError } from "@/features/setup/form-error";
import { api, ApiError, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { formatQuantity } from "@/lib/format";
import { COUNT_CODE_ICON, COUNT_CODE_TONE, countCodesBlind, countCodesKey, countCodesShowBook } from "./count-codes-model";

type ProductRow = components["schemas"]["CountCodeProduct"];
type Item = components["schemas"]["CountCodeItem"];

const GS = "\u001d";

/**
 * MK2 «Inventarizatsiya kod boʻyicha»: «Sanoq» holatida qadoqlarni skanerlash va reyestr bilan solishtiruv (dori boʻyicha kutilgan,
 * topildi, topilmadi, reyestrda yoʻq, boshqa joyniki). Faqat solishtiruv — sanoq miqdori alohida kiritiladi, qoldiqqa tegmaydi.
 * «Yangi imkoniyatlar» kaliti va «Markirovka» moduli ortida (chaqiruvchi tekshiradi).
 */
export function InventoryCountCodes({ countId, canScan }: { countId: number; canScan: boolean }) {
  const t = useTranslations("inventoryCounts.codes");
  const qc = useQueryClient();
  const [value, setValue] = useState("");
  const [scanError, setScanError] = useState<string | null>(null);
  const query = useQuery({
    queryKey: countCodesKey(countId),
    queryFn: () => unwrap(api.GET("/api/marking/inventory-counts/{id}/codes", { params: { path: { id: countId } } })),
  });
  const scan = useMutation({
    mutationFn: async (code: string) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/marking/inventory-counts/{id}/codes", { params: { path: { id: countId } }, body: { code } }));
    },
    onSuccess: (r) => {
      setValue("");
      setScanError(null);
      toast({
        tone: r.result === "MATCH" ? "success" : "warning",
        title: t(`result.${r.result}`),
        description: r.productName ?? undefined,
      });
      void qc.invalidateQueries({ queryKey: countCodesKey(countId) });
    },
    onError: (e) => setScanError(e instanceof ApiError ? e.message : (describeError(e).message ?? t("scanFailed"))),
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
      if (code && !scan.isPending) scan.mutate(code);
    }
  }

  const qty = (n: number | null | undefined) => (n == null ? "—" : formatQuantity(n));
  const blind = countCodesBlind(query.data);
  const columns: TableColumn<ProductRow>[] = [
    { key: "productName", title: t("col.product"), wrap: true },
    ...(!countCodesShowBook(query.data)
      ? []
      : ([
          { key: "expected", title: t("col.expected"), align: "right", render: (r) => qty(r.expected) },
          { key: "found", title: t("col.found"), align: "right", render: (r) => qty(r.found) },
          { key: "missing", title: t("col.missing"), align: "right", render: (r) => qty(r.missing) },
        ] satisfies TableColumn<ProductRow>[])),
    { key: "unknown", title: t("col.unknown"), align: "right", render: (r) => qty(r.unknown) },
    { key: "foreign", title: t("col.foreign"), align: "right", render: (r) => qty(r.foreign) },
  ];
  const itemColumns: TableColumn<Item>[] = [
    { key: "code", title: t("col.code"), mono: true, render: (r) => <span title={r.code}>{shortCode(r.code)}</span> },
    { key: "productName", title: t("col.product"), wrap: true, render: (r) => r.productName ?? "—" },
    {
      key: "result",
      title: t("col.result"),
      render: (r) =>
        r.result ? (
          <Badge tone={COUNT_CODE_TONE[r.result]} icon={COUNT_CODE_ICON[r.result]}>
            {t(`result.${r.result}`)}
          </Badge>
        ) : (
          <Badge tone="danger" icon={CircleAlert}>
            {t("notFound")}
          </Badge>
        ),
    },
  ];

  const data = query.data;
  return (
    <Card
      title={t("title")}
      actions={
        data ? (
          <span className="text-body text-text-secondary tabular-nums">
            {blind
              ? t("scannedTitle", { n: qty(data.scannedTotal) })
              : t("progress", { scanned: qty(data.scannedTotal), missing: qty(data.missingTotal) })}
          </span>
        ) : undefined
      }
    >
      <div className="flex flex-col gap-4">
        <p className="text-text-secondary">{t("about")}</p>
        {canScan && !(query.isError && !data) ? (
          <div className="max-w-xl">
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
        ) : null}
        {query.isError && !data ? (
          <ErrorState error={query.error} onRetry={() => query.refetch()} />
        ) : (
          <>
            <Table
              caption={t("title")}
              density="compact"
              columns={columns}
              rows={data?.products ?? []}
              rowKey={(r) => String(r.productId)}
              loading={query.isPending}
              emptyState={<EmptyState icon={ScanBarcode} title={t("emptyTitle")} description={t("emptyHint")} />}
            />
            {data && (data.missing.length > 0 || data.scanned.length > 0) ? (
              <div className={blind ? "grid gap-4" : "grid gap-4 lg:grid-cols-2"}>
                {blind ? null : (
                  <div className="min-w-0">
                    <h3 className="mb-2 flex items-center gap-1.5 text-body font-medium">
                      <CircleAlert size={16} strokeWidth={1.5} aria-hidden className="text-danger" />
                      {t("missingTitle", { n: qty(data.missingTotal) })}
                    </h3>
                    <Table
                      caption={t("missingTitle", { n: qty(data.missingTotal) })}
                      density="compact"
                      columns={itemColumns.slice(0, 2)}
                      rows={data.missing}
                      rowKey={(r) => `m${r.id}`}
                      emptyState={
                        <div className="flex items-center justify-center gap-1.5 px-4 py-6 text-caption text-text-secondary">
                          <CircleCheck size={16} strokeWidth={1.5} aria-hidden className="text-success" />
                          {t("noMissing")}
                        </div>
                      }
                    />
                  </div>
                )}
                <div className="min-w-0">
                  <h3 className="mb-2 flex items-center gap-1.5 text-body font-medium">
                    <CircleHelp size={16} strokeWidth={1.5} aria-hidden className="text-text-secondary" />
                    {t("scannedTitle", { n: qty(data.scannedTotal) })}
                  </h3>
                  <Table
                    caption={t("scannedTitle", { n: qty(data.scannedTotal) })}
                    density="compact"
                    columns={itemColumns}
                    rows={data.scanned}
                    rowKey={(r) => `s${r.id}`}
                    emptyState={<div className="px-4 py-6 text-center text-caption text-text-secondary">{t("noScanned")}</div>}
                  />
                </div>
              </div>
            ) : null}
          </>
        )}
        <p className="text-caption text-text-secondary">{t("note")}</p>
      </div>
    </Card>
  );
}
