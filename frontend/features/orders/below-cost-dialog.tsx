"use client";

import { useTranslations } from "next-intl";
import { useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Modal } from "@/components/ui/modal";
import { Radio } from "@/components/ui/selection-controls";
import { cn } from "@/lib/cn";

/** TK-9: tannarxdan past sotuv sababi (backend `BelowCostReason`). */
export const BELOW_COST_REASONS = ["NEAR_EXPIRY", "PROMO", "REGULAR", "OTHER"] as const;
export type BelowCostReason = (typeof BELOW_COST_REASONS)[number];

export interface BelowCostChoice {
  belowCostReason: BelowCostReason;
  belowCostNote?: string;
}

/** «Boshqa» — izoh majburiy (server ham tekshiradi). */
export function belowCostValid(reason: BelowCostReason | null, note: string): boolean {
  if (reason == null) return false;
  return reason !== "OTHER" || note.trim() !== "";
}

/**
 * TK-9: yuborishdan oldin — sotuv narxi tannarxdan past qator bor, operator sababni tanlaydi. Tannarx koʻrsatilmaydi,
 * faqat «Direktor tasdigʻi kerak».
 */
export function BelowCostDialog({
  open,
  pending,
  onClose,
  onConfirm,
}: {
  open: boolean;
  pending: boolean;
  onClose: () => void;
  onConfirm: (choice: BelowCostChoice) => void;
}) {
  const t = useTranslations("orders.belowCost");
  const [reason, setReason] = useState<BelowCostReason | null>(null);
  const [note, setNote] = useState("");
  const [tried, setTried] = useState(false);
  const valid = belowCostValid(reason, note);
  const noteMissing = tried && reason === "OTHER" && note.trim() === "";

  function confirm() {
    setTried(true);
    if (!valid || reason == null) return;
    onConfirm(reason === "OTHER" ? { belowCostReason: reason, belowCostNote: note.trim() } : { belowCostReason: reason });
  }

  return (
    <Modal
      open={open}
      onClose={onClose}
      title={t("title")}
      size="sm"
      primaryAction={{ label: t("send"), onClick: confirm, loading: pending }}
    >
      <div className="flex flex-col gap-4">
        <Alert tone="warning" title={t("hint")} />
        <fieldset className="flex flex-col gap-2">
          <legend className="mb-1 text-caption font-medium">
            {t("reason")} <span className="text-danger">*</span>
          </legend>
          {BELOW_COST_REASONS.map((r) => (
            <Radio
              key={r}
              name="below-cost-reason"
              value={r}
              label={t(`reasons.${r}`)}
              checked={reason === r}
              onChange={(v) => setReason(v as BelowCostReason)}
            />
          ))}
          {tried && reason == null ? <p className="text-caption text-danger">{t("reasonRequired")}</p> : null}
        </fieldset>
        {reason === "OTHER" ? (
          <label className="flex flex-col gap-1.5">
            <span className="text-caption font-medium">
              {t("note")} <span className="text-danger">*</span>
            </span>
            <textarea
              value={note}
              onChange={(e) => setNote(e.target.value)}
              rows={2}
              maxLength={300}
              aria-invalid={noteMissing}
              className={cn(
                "resize-y rounded-control border bg-surface px-3 py-[7px] text-body outline-none focus:border-primary",
                noteMissing ? "border-danger" : "border-border",
              )}
            />
            {noteMissing ? <span className="text-caption text-danger">{t("noteRequired")}</span> : null}
          </label>
        ) : null}
      </div>
    </Modal>
  );
}
