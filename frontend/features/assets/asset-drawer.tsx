"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { ArchiveX, FileSpreadsheet, History, Pencil, Undo2, UserRoundPlus, Wrench } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Drawer } from "@/components/ui/drawer";
import { EmptyState, ErrorState } from "@/components/ui/system-states";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { formatDateTime, formatMoney } from "@/lib/format";
import { AssetActionModal, AssetFormModal } from "./asset-modals";
import { downloadAssetHistoryExcel } from "./assets-export";
import { StatusBadge } from "./status-badge";
import { type AssetStatus, assetStatus, dayText, movementText, placeLabel } from "./assets-model";

type Branch = components["schemas"]["AssetBranch"];
type Action = "issue" | "return" | "repair" | "back" | "writeOff";

/** Buyum kartasi: maʼlumotlar, harakatlar tarixi va amallar (topshirish, qaytarish, taʼmir, hisobdan chiqarish). */
export function AssetDrawer({
  id,
  canManage,
  branches,
  categories,
  onClose,
}: {
  id: number;
  canManage: boolean;
  branches: Branch[];
  /** Toifalar (tahrir shaklida tavsiya roʻyxati). */
  categories: string[];
  onClose: () => void;
}) {
  const t = useTranslations("assets");
  const qc = useQueryClient();
  const [action, setAction] = useState<Action | null>(null);
  const [editing, setEditing] = useState(false);
  const [exporting, setExporting] = useState(false);
  const [exportFailed, setExportFailed] = useState(false);
  const card = useQuery({
    queryKey: ["asset", id],
    queryFn: () => unwrap(api.GET("/api/assets/{id}", { params: { path: { id } } })),
  });
  const a = card.data?.asset;
  const status = a ? assetStatus(a.status) : null;
  const active = canManage && status !== null && status !== "WRITTEN_OFF";
  const label = (s: AssetStatus) => t(`status.${s}`);

  const exportHistory = async (invNumber: string) => {
    setExporting(true);
    setExportFailed(false);
    try {
      await downloadAssetHistoryExcel(id, invNumber);
    } catch {
      setExportFailed(true);
    } finally {
      setExporting(false);
    }
  };

  const row = (title: string, value: string) => (
    <div className="flex justify-between gap-4 border-b border-border py-2 last:border-b-0">
      <dt className="text-text-secondary">{title}</dt>
      <dd className="text-right">{value}</dd>
    </div>
  );

  return (
    <>
      <Drawer
        open
        onClose={onClose}
        kind={t("kind")}
        title={a?.name ?? t("loading")}
        subtitle={a?.invNumber}
        status={a ? <StatusBadge status={a.status} /> : undefined}
        actions={
          active && a ? (
            <div className="flex w-full flex-wrap justify-end gap-2">
              <Button variant="tertiary" size="sm" icon={ArchiveX} onClick={() => setAction("writeOff")}>
                {t("act.writeOff")}
              </Button>
              <Button variant="secondary" size="sm" icon={Wrench} onClick={() => setAction(status === "REPAIR" ? "back" : "repair")}>
                {status === "REPAIR" ? t("act.back") : t("act.repair")}
              </Button>
              <Button variant="secondary" size="sm" icon={Pencil} onClick={() => setEditing(true)}>
                {t("act.edit")}
              </Button>
              {a.holderId != null ? (
                <Button variant="secondary" size="sm" icon={Undo2} onClick={() => setAction("return")}>
                  {t("act.return")}
                </Button>
              ) : null}
              <Button size="sm" icon={UserRoundPlus} onClick={() => setAction("issue")}>
                {t("act.issue")}
              </Button>
            </div>
          ) : undefined
        }
      >
        {card.isError ? (
          <ErrorState error={card.error} onRetry={() => void card.refetch()} />
        ) : !a || !card.data ? (
          <p className="text-text-secondary">{t("loading")}</p>
        ) : (
          <div className="flex flex-col gap-5">
            {a.status === "WRITTEN_OFF" ? (
              <Alert
                tone="info"
                title={t("card.writtenOff", {
                  date: a.writtenOffAt ? formatDateTime(new Date(a.writtenOffAt)) : "—",
                  reason: a.writtenOffReason ?? "",
                })}
              />
            ) : null}
            <section>
              <h3 className="mb-1 text-section-title">{t("card.details")}</h3>
              <dl className="text-body">
                {row(t("col.category"), a.category)}
                {row(t("col.place"), placeLabel(a))}
                {row(t("col.holder"), a.holderName ?? t("noHolder"))}
                {row(t("col.cost"), formatMoney(a.cost))}
                {row(t("col.purchased"), dayText(a.purchasedOn))}
                {a.note ? row(t("card.note"), a.note) : null}
              </dl>
            </section>
            <section>
              <div className="mb-2 flex items-center justify-between gap-3">
                <h3 className="text-section-title">{t("card.history")}</h3>
                {card.data.history.length > 0 ? (
                  <Button
                    variant="tertiary"
                    size="sm"
                    icon={FileSpreadsheet}
                    loading={exporting}
                    onClick={() => void exportHistory(a.invNumber)}
                  >
                    {t("historyExport")}
                  </Button>
                ) : null}
              </div>
              {exportFailed ? (
                <div className="mb-2">
                  <Alert tone="danger" title={t("exportFailed")} />
                </div>
              ) : null}
              {card.data.history.length === 0 ? (
                <EmptyState icon={History} title={t("card.historyEmpty")} description={t("card.historyEmptyText")} />
              ) : (
                <ol className="flex flex-col gap-3">
                  {card.data.history.map((m) => {
                    const { key, values } = movementText(m, label);
                    return (
                      <li key={m.id} className="border-l-2 border-border pl-3">
                        <p className="text-body font-medium">{t(`move.${key}`, values)}</p>
                        {m.note ? <p className="text-body">{m.note}</p> : null}
                        <p className="text-caption text-text-secondary">
                          {formatDateTime(new Date(m.at))} · {m.by}
                        </p>
                      </li>
                    );
                  })}
                </ol>
              )}
            </section>
          </div>
        )}
      </Drawer>
      {action && a ? <AssetActionModal asset={a} action={action} onClose={() => setAction(null)} /> : null}
      {editing && a ? (
        <AssetFormModal
          asset={a}
          branches={branches.length ? branches : [{ id: a.branchId, name: a.branchName }]}
          defaultBranchId={a.branchId}
          categories={categories}
          onClose={() => setEditing(false)}
          onSaved={() => void qc.invalidateQueries({ queryKey: ["asset", id] })}
        />
      ) : null}
    </>
  );
}
