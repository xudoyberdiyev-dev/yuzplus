"use client";

import { Info, TriangleAlert } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Modal } from "@/components/ui/modal";
import { toast } from "@/components/ui/toast";
import { ApiError } from "@/lib/api/client";
import { formatDate, formatQuantity } from "@/lib/format";
import { AUDIT_EXPORT_MAX, downloadAuditExcel, type AuditFilter } from "./api";

const dmy = (iso: string) => formatDate(new Date(`${iso}T00:00:00+05:00`));

/** SA6-2: «Excelga eksport» oynasi (dizayn «Audit jurnali» → G, G2): davr, joriy filtrdagi son, ≤ 10 000 chegarasi. */
export function AuditExportModal({
  open,
  onClose,
  filter,
  total,
}: {
  open: boolean;
  onClose: () => void;
  filter: AuditFilter;
  /** Joriy filtr boʻyicha jami (roʻyxat javobidan); hali yuklanmagan boʻlsa — null */
  total: number | null;
}) {
  const t = useTranslations("platform");
  const [busy, setBusy] = useState(false);
  const tooMany = total !== null && total > AUDIT_EXPORT_MAX;
  const empty = total === 0;
  const period =
    filter.from || filter.to ? `${filter.from ? dmy(filter.from) : "…"} – ${filter.to ? dmy(filter.to) : "…"}` : t("auditExportPeriodAll");

  async function run() {
    setBusy(true);
    try {
      await downloadAuditExcel(filter);
      toast({ tone: "success", title: t("auditExportDone") });
      onClose();
    } catch (e) {
      toast({ tone: "danger", title: e instanceof ApiError && e.code ? e.message : t("auditExportError") });
    } finally {
      setBusy(false);
    }
  }

  return (
    <Modal
      open={open}
      onClose={onClose}
      title={t("auditExport")}
      primaryAction={{ label: t("auditExportDo"), onClick: () => void run(), loading: busy, disabled: tooMany || empty || total === null }}
    >
      <div className="flex flex-col gap-[16px]">
        <p className="text-caption text-text-secondary">{t("auditExportSub")}</p>
        <div className="flex flex-col gap-[4px]">
          <span className="text-body font-semibold">{t("auditExportPeriod")}</span>
          <span className="text-body tabular-nums">{period}</span>
          <span className="text-caption text-text-secondary">{t("auditExportPeriodHint")}</span>
        </div>
        <div className="flex flex-col gap-[4px]">
          <span className="text-body font-semibold">{t("auditExportWhich")}</span>
          <span className="text-body">{t("auditExportCount", { count: total === null ? "…" : formatQuantity(total) })}</span>
        </div>
        {tooMany ? (
          <Alert tone="warning" icon={TriangleAlert} title={t("auditExportTooMany", { max: formatQuantity(AUDIT_EXPORT_MAX) })}>
            {t("auditExportTooManyText", { count: formatQuantity(total) })}
          </Alert>
        ) : null}
        {empty ? <Alert tone="info" icon={Info} title={t("auditExportEmpty")} /> : null}
        <Alert tone="info" icon={Info} title={t("auditExportNote")} />
      </div>
    </Modal>
  );
}
