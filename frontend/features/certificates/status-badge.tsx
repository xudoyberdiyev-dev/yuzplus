"use client";

import { CircleAlert, CircleCheck, CircleX, TriangleAlert } from "lucide-react";
import { useTranslations } from "next-intl";
import { Badge } from "@/components/ui/badge";
import type { CertRow } from "./model";

/** Sertifikat holati: ikonka + soʻz + rang; muddati yaqinda — qolgan kun. */
export function CertBadge({ row }: { row: Pick<CertRow, "status" | "certificate"> }) {
  const t = useTranslations("certificates");
  switch (row.status) {
    case "NONE":
      return (
        <Badge tone="danger" icon={CircleX}>
          {t("status.NONE")}
        </Badge>
      );
    case "EXPIRED":
      return (
        <Badge tone="danger" icon={CircleAlert}>
          {t("status.EXPIRED")}
        </Badge>
      );
    case "EXPIRING": {
      const n = row.certificate?.daysLeft ?? 0;
      return (
        <Badge tone="warning" icon={TriangleAlert}>
          {n > 0 ? t("daysLeft", { n }) : t("lastDay")}
        </Badge>
      );
    }
    default:
      return (
        <Badge tone="success" icon={CircleCheck}>
          {t("status.OK")}
        </Badge>
      );
  }
}
