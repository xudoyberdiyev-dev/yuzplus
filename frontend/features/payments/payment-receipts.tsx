"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { FileText, Image as ImageIcon, Paperclip, Trash2 } from "lucide-react";
import { useTranslations } from "next-intl";
import { useRef } from "react";
import { Button } from "@/components/ui/button";
import { Icon } from "@/components/ui/icon";
import { ErrorState, Skeleton } from "@/components/ui/system-states";
import { toast } from "@/components/ui/toast";
import { ensureCsrf } from "@/features/auth/session";
import { describeError } from "@/features/setup/form-error";
import { api, unwrap } from "@/lib/api/client";
import { formatDateTime } from "@/lib/format";
import { receiptProblem, RECEIPT_ACCEPT, RECEIPT_MAX_FILES } from "./receipts-model";

type Status = "DRAFT" | "PENDING" | "POSTED" | "CANCELLED";

/**
 * V2-M4-8: MT ga chek skrinshoti / bank hujjati (dalil). Qoʻshish — `payments.mt`, bekor qilinmagan MT da;
 * oʻchirish — faqat qoralamada (server ham, baza trigger’i ham tekshiradi).
 */
export function PaymentReceipts({ paymentId, status, canEdit }: { paymentId: number; status: Status; canEdit: boolean }) {
  const t = useTranslations("payments.doc");
  const qc = useQueryClient();
  const input = useRef<HTMLInputElement>(null);
  const key = ["payments", "mt", "receipts", paymentId];
  const q = useQuery({
    queryKey: key,
    queryFn: () => unwrap(api.GET("/api/payments/customer/{id}/receipts", { params: { path: { id: paymentId } } })),
  });
  const refresh = () => {
    void qc.invalidateQueries({ queryKey: key });
    void qc.invalidateQueries({ queryKey: ["payments", "mt", "history", paymentId] });
  };
  const add = useMutation({
    mutationFn: async (file: File) => {
      await ensureCsrf();
      return unwrap(
        api.POST("/api/payments/customer/{id}/receipts", {
          params: { path: { id: paymentId } },
          body: { file: file as unknown as string },
          bodySerializer: () => {
            const fd = new FormData();
            fd.append("file", file);
            return fd;
          },
        }),
      );
    },
    onSuccess: () => (toast({ tone: "success", title: t("rcAdded") }), refresh()),
    onError: (e) => toast({ tone: "danger", title: describeError(e).message ?? t("rcLoadErr") }),
  });
  const del = useMutation({
    mutationFn: async (receiptId: number) => {
      await ensureCsrf();
      return unwrap(api.DELETE("/api/payments/customer/{id}/receipts/{receiptId}", { params: { path: { id: paymentId, receiptId } } }));
    },
    onSuccess: () => (toast({ tone: "success", title: t("rcDeleted") }), refresh()),
    onError: (e) => toast({ tone: "danger", title: describeError(e).message ?? t("rcLoadErr") }),
  });

  const items = q.data ?? [];
  const canAdd = canEdit && status !== "CANCELLED" && items.length < RECEIPT_MAX_FILES;
  const canDelete = canEdit && status === "DRAFT";

  function pick(files: FileList | null) {
    const file = files?.[0];
    if (input.current) input.current.value = "";
    if (!file) return;
    const problem = receiptProblem(file);
    if (problem) return toast({ tone: "danger", title: t(problem === "size" ? "rcTooBig" : "rcBadType") });
    add.mutate(file);
  }

  return (
    <section className="rounded-card border border-border bg-surface p-4" aria-labelledby={`rc-${paymentId}`}>
      <div className="mb-1 flex items-center gap-2">
        <Icon icon={Paperclip} size={16} className="text-text-secondary" />
        <h3 id={`rc-${paymentId}`} className="text-subtitle">
          {t("rcTitle")}
        </h3>
        {items.length ? <span className="ml-auto text-[13px] text-text-secondary">{items.length}</span> : null}
      </div>
      <p className="mb-3 text-[13px] text-text-secondary">{t("rcHint")}</p>
      {q.isPending ? (
        <div className="flex flex-col gap-2" aria-busy>
          <Skeleton className="h-8" />
          <Skeleton className="h-8" />
        </div>
      ) : q.isError ? (
        <ErrorState title={t("rcLoadErr")} error={q.error} onRetry={() => void q.refetch()} />
      ) : items.length === 0 ? (
        <p className="rounded-card border border-dashed border-border px-3 py-3 text-center text-[13px] text-text-secondary">
          {t("rcEmpty")}
        </p>
      ) : (
        <ul className="flex flex-col gap-2">
          {items.map((r) => {
            const pdf = r.contentType === "application/pdf";
            return (
              <li key={r.id} className="flex items-center gap-2 rounded-card border border-border px-3 py-2">
                <Icon icon={pdf ? FileText : ImageIcon} size={16} className="shrink-0 text-text-secondary" />
                <div className="min-w-0 flex-1">
                  <a
                    href={`/api/payments/customer/${paymentId}/receipts/${r.id}`}
                    target="_blank"
                    rel="noopener noreferrer"
                    className="text-[14px] text-link hover:underline"
                  >
                    {pdf ? t("rcPdf") : t("rcImage")} · {t("rcOpen")}
                  </a>
                  <div className="truncate text-[12px] text-text-secondary">
                    {t("rcMeta", { who: r.createdBy, at: formatDateTime(new Date(r.createdAt)) })}
                  </div>
                </div>
                {canDelete ? (
                  <Button
                    variant="icon"
                    size="sm"
                    icon={Trash2}
                    aria-label={t("rcDelete")}
                    loading={del.isPending && del.variables === r.id}
                    onClick={() => del.mutate(r.id)}
                  />
                ) : null}
              </li>
            );
          })}
        </ul>
      )}
      {canEdit && status !== "CANCELLED" ? (
        <div className="mt-3 flex items-center gap-3">
          <input
            ref={input}
            type="file"
            accept={RECEIPT_ACCEPT}
            className="hidden"
            data-testid="receipt-input"
            onChange={(e) => pick(e.target.files)}
          />
          <Button
            variant="secondary"
            size="sm"
            icon={Paperclip}
            loading={add.isPending}
            disabled={!canAdd}
            onClick={() => input.current?.click()}
          >
            {t("rcAdd")}
          </Button>
          {status === "POSTED" && items.length ? <span className="text-[12px] text-text-secondary">{t("rcLocked")}</span> : null}
          {items.length >= RECEIPT_MAX_FILES ? (
            <span className="text-[12px] text-text-secondary">{t("rcLimit", { n: RECEIPT_MAX_FILES })}</span>
          ) : null}
        </div>
      ) : null}
    </section>
  );
}
