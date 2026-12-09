"use client";

import { useTranslations } from "next-intl";
import { useState, type ReactNode } from "react";
import { Alert } from "@/components/ui/alert";
import { Modal } from "@/components/ui/modal";
import { Skeleton } from "@/components/ui/system-states";
import { toast } from "@/components/ui/toast";
import { describeError } from "@/features/setup/form-error";
import { formatQuantity } from "@/lib/format";
import type { components } from "@/lib/api/schema";
import { useMergePreview, useMergeProducts } from "./api";

type Side = components["schemas"]["DupSide"];

/** V5-1 (DP2): asosiy kartani tanlash → oldindan koʻrish (natija) → «Birlashtirish» (tasdiq oynasi; faqat products.merge). */
export function MergeDialog({ a, b, onClose }: { a: Side; b: Side; onClose: () => void }) {
  const t = useTranslations("products.merge");
  const [mainId, setMainId] = useState(a.stock >= b.stock ? a.id : b.id);
  const other = mainId === a.id ? b.id : a.id;
  const preview = useMergePreview(mainId, [other]);
  const merge = useMergeProducts();
  const p = preview.data;
  const strong = (chunks: ReactNode) => <b>{chunks}</b>;
  const blocked = !p || p.conflicts.length > 0;
  return (
    <Modal
      open
      onClose={onClose}
      size="lg"
      tone="danger"
      title={t("title")}
      primaryAction={{
        label: t("action"),
        loading: merge.isPending,
        disabled: blocked,
        onClick: () =>
          merge.mutate(
            { mainId, mergedIds: [other] },
            {
              onSuccess: () => {
                toast({ tone: "success", title: t("done") });
                onClose();
              },
              onError: (e) => toast({ tone: "danger", title: t("failed"), description: describeError(e).message ?? undefined }),
            },
          ),
      }}
    >
      <fieldset className="mb-4 flex flex-col gap-2">
        <legend className="mb-1 font-semibold">{t("pickMain")}</legend>
        {[a, b].map((s) => (
          <label key={s.id} className="flex cursor-pointer items-center gap-2">
            <input type="radio" name="merge-main" checked={mainId === s.id} onChange={() => setMainId(s.id)} className="size-4" />
            <span>
              <b>{s.name}</b> <span className="font-mono text-text-secondary">{s.code}</span>
            </span>
          </label>
        ))}
      </fieldset>
      {preview.isPending ? (
        <Skeleton className="h-24 w-full" />
      ) : preview.isError || !p ? (
        <Alert tone="danger" title={describeError(preview.error).message ?? t("failed")} />
      ) : (
        <div className="flex flex-col gap-2" data-testid="merge-preview">
          <p>{t.rich("main", { name: p.main.name, codes: p.main.barcodes.join(", ") || "—", b: strong })}</p>
          <p>
            {t("merged")}{" "}
            {p.merged.map((m) => (
              <s key={m.id} className="text-text-secondary">
                {m.name}
              </s>
            ))}
          </p>
          <p className="rounded-control bg-background px-3 py-2">
            {t.rich("result", {
              stock: formatQuantity(p.stock),
              monthly: formatQuantity(p.monthlySales),
              receipts: formatQuantity(p.receiptLines),
              sales: formatQuantity(p.saleLines),
              b: strong,
            })}
          </p>
          {p.conflicts.length > 0 ? (
            <Alert tone="danger" title={t("conflict")}>
              {p.conflicts.map((c) => c.document).join(", ")}
            </Alert>
          ) : (
            <p className="text-sm text-text-secondary">{t("note")}</p>
          )}
        </div>
      )}
    </Modal>
  );
}
