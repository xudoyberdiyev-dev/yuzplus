"use client";

import { useTranslations } from "next-intl";
import type { LineError } from "./api";
import { formatQuantity } from "@/lib/format";

/** `LineError` → foydalanuvchi tilidagi matn (ZK, OK, FS, HC, QY formalarida umumiy). */
export function useLineErrorText(): (e: LineError) => string {
  const t = useTranslations("zoneTransfers.lineError");
  return (e) =>
    e.code === "overFree"
      ? t("overFree", {
          product: e.product,
          batch: e.batch,
          free: formatQuantity(e.free, e.scale ?? 0),
          got: formatQuantity(e.got, e.scale ?? 0),
        })
      : t("notPositiveInt", { product: e.product, batch: e.batch });
}
