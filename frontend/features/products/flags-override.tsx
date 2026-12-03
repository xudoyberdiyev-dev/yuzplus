"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import Link from "next/link";
import { useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Modal } from "@/components/ui/modal";
import { Switch } from "@/components/ui/selection-controls";
import { Skeleton } from "@/components/ui/system-states";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { ensureCsrf } from "@/features/auth/session";
import { describeError } from "@/features/setup/form-error";
import { api, unwrap } from "@/lib/api/client";
import { formatQuantity } from "@/lib/format";

/** Markirovka…hujjatlashtirish bosqichidagi buyurtmalar roʻyxati (havola). */
export const ACTIVE_MARKING_ORDERS_HREF = "/orders?st=MARKING&st=CHECKING&st=DOCUMENTING";

/**
 * V1T-3: harakatdan keyin «Markirovka majburiy» / «Nazoratdagi» belgisini oʻzgartirish (products.flagsOverride — standart Direktor).
 * Avval ogohlantirish: qoldiq va markirovka…hujjatlashtirishdagi buyurtmalar; bunday buyurtma boʻlsa — oʻzgartirib boʻlmaydi.
 * Sabab majburiy; birlik va qadoq soni qulfda qoladi.
 */
export function FlagsOverrideDialog({
  productId,
  onClose,
  onSaved,
}: {
  productId: number;
  onClose: () => void;
  onSaved?: (d: { marked: boolean; controlled: boolean }) => void;
}) {
  const t = useTranslations("products.flags");
  const tc = useTranslations("common");
  const qc = useQueryClient();
  const check = useQuery({
    queryKey: ["products", "flags-check", productId],
    queryFn: () => unwrap(api.GET("/api/products/{id}/flags-check", { params: { path: { id: productId } } })),
  });
  const [marked, setMarked] = useState<boolean | null>(null);
  const [controlled, setControlled] = useState<boolean | null>(null);
  const [reason, setReason] = useState("");
  const [tried, setTried] = useState(false);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const d = check.data;
  const m = marked ?? d?.marked ?? false;
  const c = controlled ?? d?.controlled ?? false;
  const blocked = (d?.activeOrders ?? 0) > 0;
  const changed = d != null && (m !== d.marked || c !== d.controlled);

  async function save() {
    setTried(true);
    if (!reason.trim() || !changed || blocked) return;
    setPending(true);
    setError(null);
    try {
      await ensureCsrf();
      const saved = await unwrap(
        api.PUT("/api/products/{id}/flags", {
          params: { path: { id: productId } },
          body: { marked: m, controlled: c, reason: reason.trim() },
        }),
      );
      onSaved?.({ marked: saved.marked, controlled: saved.controlled });
      await qc.invalidateQueries({ queryKey: ["products"] });
      toast({ tone: "success", title: t("saved") });
      onClose();
    } catch (e) {
      setError(e);
    } finally {
      setPending(false);
    }
  }

  const err = describeError(error);
  return (
    <Modal
      open
      onClose={onClose}
      title={t("title")}
      primaryAction={{ label: t("action"), onClick: () => void save(), loading: pending, disabled: !changed || blocked }}
      secondaryAction={{ label: tc("cancel"), onClick: onClose }}
    >
      <div className="flex flex-col gap-4">
        {check.isPending ? <Skeleton className="h-24 w-full" /> : null}
        {check.error ? <Alert tone="danger" title={describeError(check.error).message ?? t("loadError")} /> : null}
        {d ? (
          <>
            <Alert tone="warning" title={t("warnTitle")}>
              <p>{t("warnStock", { qty: formatQuantity(d.stockQty) })}</p>
              <p>{t("warnScope")}</p>
              <p>{t("warnLocked")}</p>
            </Alert>
            {blocked ? (
              <Alert tone="danger" title={t("blocked", { n: d.activeOrders })}>
                <p className="font-mono">{d.activeOrderNumbers.join(", ")}</p>
                <Link href={ACTIVE_MARKING_ORDERS_HREF} className="text-link hover:underline">
                  {t("openOrders")}
                </Link>
              </Alert>
            ) : (
              <>
                <Switch label={t("marked")} checked={m} onChange={setMarked} />
                <Switch label={t("controlled")} checked={c} onChange={setControlled} />
                <TextField
                  label={t("reason")}
                  required
                  value={reason}
                  onChange={setReason}
                  maxLength={500}
                  error={tried && !reason.trim() ? t("reasonRequired") : undefined}
                />
              </>
            )}
          </>
        ) : null}
        {err.message ? <Alert tone="danger" title={err.message} /> : null}
      </div>
    </Modal>
  );
}
