"use client";

import { useTranslations } from "next-intl";
import { Badge } from "@/components/ui/badge";
import { STATUS_META, assetStatus } from "./assets-model";

/** Buyum holati: ikonka + soʻz + rang. */
export function StatusBadge({ status }: { status: string }) {
  const t = useTranslations("assets");
  const s = assetStatus(status);
  const meta = STATUS_META[s];
  return (
    <Badge tone={meta.tone} icon={meta.icon}>
      {t(`status.${s}`)}
    </Badge>
  );
}
