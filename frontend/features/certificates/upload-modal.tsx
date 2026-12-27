"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { FileText, Image as ImageIcon, Trash2 } from "lucide-react";
import { useTranslations } from "next-intl";
import { useRef, useState, type DragEvent } from "react";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Icon } from "@/components/ui/icon";
import { Modal } from "@/components/ui/modal";
import { tashkentDay } from "@/components/ui/multi-filter";
import { Select } from "@/components/ui/select";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { ensureCsrf } from "@/features/auth/session";
import { useQtyScale } from "@/features/qty/use-qty-scale";
import { describeError } from "@/features/setup/form-error";
import { api, unwrap } from "@/lib/api/client";
import { cn } from "@/lib/cn";
import { formatQuantity, hasExpiry } from "@/lib/format";
import { CERT_ACCEPT, dayText, fileProblem, formProblems, sizeText, toFormData, type CertField, type CertForm } from "./model";

/** Qator tugmasidan ochilsa — dori va partiya oldindan tanlangan. */
export interface UploadTarget {
  product?: { id: number; name: string };
  batch?: { id: number; number: string };
  replace?: boolean;
}

const EMPTY = { number: "", issuer: "", issued: "", valid: "", file: null };

/** Sertifikat yuklash yoki almashtirish (namuna `design/sertifikat/2-yuklash.png`): bitta sertifikat — bir nechta partiya. */
export function UploadModal({ target, onClose }: { target: UploadTarget; onClose: () => void }) {
  const t = useTranslations("certificates");
  const qc = useQueryClient();
  const { of: scaleOf } = useQtyScale();
  const input = useRef<HTMLInputElement>(null);
  const [form, setForm] = useState<CertForm>({
    ...EMPTY,
    productId: target.product ? String(target.product.id) : null,
    batchIds: target.batch ? [String(target.batch.id)] : [],
  });
  /** «Saqlash» bosilgan kun (Toshkent) — shundan keyin maydon xatolari koʻrinadi. */
  const [checkedOn, setCheckedOn] = useState<string | null>(null);
  const [drag, setDrag] = useState(false);
  const set = (patch: Partial<CertForm>) => setForm((x) => ({ ...x, ...patch }));

  const batches = useQuery({
    queryKey: ["certificates", "batches", form.productId],
    enabled: form.productId !== null,
    queryFn: () =>
      unwrap(api.GET("/api/certificates/products/{productId}/batches", { params: { path: { productId: Number(form.productId) } } })),
  });

  const save = useMutation({
    mutationFn: async () => {
      await ensureCsrf();
      return unwrap(
        api.POST("/api/certificates", {
          // Haqiqiy tana — FormData (`toFormData`); OpenAPI’da `binary` maydon turi — satr
          body: { file: form.file as unknown as string },
          bodySerializer: () => toFormData(form),
        }),
      );
    },
    onSuccess: () => {
      toast({ tone: "success", title: t("form.saved") });
      void qc.invalidateQueries({ queryKey: ["certificates"] });
      onClose();
    },
  });

  const problems = checkedOn ? formProblems(form, checkedOn) : {};
  const server = describeError(save.error);
  const serverFields = Object.values(server.fields);
  const serverText = server.message ?? (serverFields.length ? serverFields.join(" ") : null);
  const err = (k: CertField) => {
    const p = problems[k];
    return p ? t(`err.${p}`) : undefined;
  };

  const submit = () => {
    if (save.isPending) return;
    const today = tashkentDay(Date.now());
    setCheckedOn(today);
    if (Object.keys(formProblems(form, today)).length > 0) return;
    save.mutate();
  };

  const pick = (files: FileList | null) => {
    const file = files?.[0];
    if (file) set({ file });
  };
  // Tanlangan fayl notoʻgʻri boʻlsa — «Saqlash» ni kutmay darhol aytiladi
  const fileNow = form.file ? fileProblem(form.file) : null;
  const fileError = fileNow ? t(`err.${fileNow}`) : err("file");

  const known = batches.data ?? [];
  const batchOptions = known.map((b) => ({
    value: String(b.batchId),
    label: b.number,
    sub: [
      hasExpiry(b.expiryDate) ? dayText(b.expiryDate) : t("noExpiry"),
      ...(b.bonus ? [t("bonus")] : []),
      ...(b.certificateNumber ? [t("number", { number: b.certificateNumber })] : []),
    ].join(" · "),
    meta: t("form.batchMeta", { n: formatQuantity(b.qty, scaleOf(Number(form.productId))) }),
  }));
  // Roʻyxat yuklanguncha (yoki unda boʻlmasa) oldindan tanlangan partiya raqami koʻrinsin
  const preset = target.batch;
  if (preset && form.productId === String(target.product?.id) && !known.some((b) => b.batchId === preset.id))
    batchOptions.unshift({ value: String(preset.id), label: preset.number, sub: "", meta: "" });
  const replaced = [
    ...new Set(known.filter((b) => form.batchIds.includes(String(b.batchId)) && b.certificateNumber).map((b) => b.certificateNumber)),
  ];

  return (
    <Modal
      open
      size="lg"
      onClose={() => (save.isPending ? undefined : onClose())}
      title={target.replace ? t("form.replaceTitle") : t("form.title")}
      primaryAction={{ label: t("form.save"), onClick: submit, loading: save.isPending }}
      secondaryAction={{ label: t("form.cancel"), onClick: () => (save.isPending ? undefined : onClose()) }}
    >
      <div className="grid gap-4 sm:grid-cols-2">
        <Select
          label={t("form.product")}
          required
          placeholder={t("form.productPh")}
          value={form.productId}
          onChange={(v) => {
            if (v !== form.productId) set({ productId: v, batchIds: [] });
            else if (batches.isError) void batches.refetch();
          }}
          options={target.product ? [{ value: String(target.product.id), label: target.product.name }] : []}
          loadOptions={async (q) => {
            const found = await unwrap(api.GET("/api/certificates/products", { params: { query: { q: q.trim() || undefined } } }));
            return found.map((p) => ({ value: String(p.id), label: p.name, sub: p.code }));
          }}
          error={err("product")}
        />
        <Select
          multiple
          searchable
          label={t("form.batches")}
          required
          placeholder={form.productId ? t("form.batchesPh") : t("form.batchesWait")}
          disabled={!form.productId}
          loading={batches.isPending}
          value={form.batchIds}
          onChange={(batchIds) => set({ batchIds })}
          options={batchOptions}
          error={batches.isError ? t("form.batchesError") : err("batches")}
        />
        <TextField
          label={t("form.number")}
          required
          maxLength={64}
          value={form.number}
          onChange={(number) => set({ number })}
          error={err("number")}
        />
        <TextField
          label={t("form.issuer")}
          required
          maxLength={200}
          value={form.issuer}
          onChange={(issuer) => set({ issuer })}
          error={err("issuer")}
        />
        <TextField
          variant="date"
          label={t("form.issued")}
          required
          placeholder="04.10.2026"
          value={form.issued}
          onChange={(issued) => set({ issued })}
          error={err("issued")}
        />
        <TextField
          variant="date"
          label={t("form.valid")}
          required
          placeholder="04.10.2028"
          value={form.valid}
          onChange={(valid) => set({ valid })}
          error={err("valid")}
        />
      </div>

      <div className="mt-4" role="group" aria-labelledby="cert-file-label">
        <p id="cert-file-label" className="mb-1 font-medium text-text-secondary">
          {t("form.file")}
          <span className="ml-0.5 text-danger" aria-hidden>
            *
          </span>
        </p>
        <div
          onDragOver={(e: DragEvent) => {
            e.preventDefault();
            setDrag(true);
          }}
          onDragLeave={() => setDrag(false)}
          onDrop={(e: DragEvent) => {
            e.preventDefault();
            setDrag(false);
            if (!save.isPending) pick(e.dataTransfer.files);
          }}
          className={cn(
            "flex min-h-[70px] flex-col items-center justify-center rounded-card border border-dashed px-4 py-3 text-center",
            fileError ? "border-danger" : "border-primary",
            drag ? "bg-primary-soft" : "bg-primary-soft/40",
          )}
        >
          <span>
            {t("form.drop")}{" "}
            <button
              type="button"
              onClick={() => input.current?.click()}
              disabled={save.isPending}
              aria-describedby="cert-file-hint"
              className="font-semibold text-link hover:underline"
            >
              {t("form.pick")}
            </button>
          </span>
          <span id="cert-file-hint" className="text-caption text-text-secondary">
            {t("form.fileHint")}
          </span>
          <input
            ref={input}
            type="file"
            accept={CERT_ACCEPT}
            className="hidden"
            aria-label={t("form.file")}
            data-testid="certificate-file"
            onChange={(e) => {
              pick(e.target.files);
              e.target.value = "";
            }}
          />
        </div>
        {form.file ? (
          <div className="mt-2 flex items-center gap-3 rounded-card border border-border px-3 py-1.5">
            <Icon icon={/\.pdf$/i.test(form.file.name) ? FileText : ImageIcon} className="shrink-0 text-text-secondary" />
            <span className="min-w-0 flex-1 truncate" title={form.file.name}>
              {form.file.name} <span className="text-caption text-text-secondary">{sizeText(form.file.size)}</span>
            </span>
            <Button
              variant="icon"
              size="sm"
              icon={Trash2}
              aria-label={t("form.removeFile")}
              title={t("form.removeFile")}
              disabled={save.isPending}
              onClick={() => set({ file: null })}
            />
          </div>
        ) : null}
        {fileError ? (
          <p role="alert" className="mt-1 text-caption text-danger">
            {fileError}
          </p>
        ) : null}
      </div>

      <p className="mt-4 text-caption text-text-secondary">
        {form.batchIds.length > 0 ? t("form.hint", { n: form.batchIds.length }) : t("form.hintNone")}
      </p>
      {replaced.length > 0 ? (
        <Alert tone="info" className="mt-3" title={t("form.replaceNote")}>
          {t("form.replaceNoteText", { numbers: replaced.map((n) => t("number", { number: n ?? "" })).join(", ") })}
        </Alert>
      ) : null}
      {save.isError ? <Alert tone="danger" className="mt-3" title={serverText ?? t("err.required")} /> : null}
    </Modal>
  );
}
