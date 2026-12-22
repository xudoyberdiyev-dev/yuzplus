"use client";

import { useTranslations } from "next-intl";
import type { ReceiveLineError } from "./api";
import { formatQuantity } from "@/lib/format";

/** `ReceiveLineError` → foydalanuvchi tilidagi matn (OK va FS qabulida umumiy). */
export function useReceiveErrorText(): (e: ReceiveLineError) => string {
  const t = useTranslations("warehouseTransfers.lineError");
  return (e) =>
    e.code === "overSent"
      ? t("overSent", {
          product: e.product,
          batch: e.batch,
          sent: formatQuantity(e.sent, e.scale ?? 0),
          got: formatQuantity(e.got, e.scale ?? 0),
        })
      : t("notInt", { product: e.product, batch: e.batch });
}
