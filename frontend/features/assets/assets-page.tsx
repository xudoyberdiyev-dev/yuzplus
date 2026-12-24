"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Armchair, FileSpreadsheet, Plus } from "lucide-react";
import { useTranslations } from "next-intl";
import { usePathname, useRouter, useSearchParams } from "next/navigation";
import { useDeferredValue, useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { FilterChip } from "@/components/ui/filter-chip";
import { Select } from "@/components/ui/select";
import { EmptyState, ErrorState, ForbiddenState } from "@/components/ui/system-states";
import { Table, type TableColumn } from "@/components/ui/table";
import { TextField } from "@/components/ui/text-field";
import { can } from "@/features/auth/can";
import { useMe, useScopeBranchId } from "@/features/auth/session";
import { useFeature } from "@/features/auth/use-feature";
import { api, unwrap } from "@/lib/api/client";
import { formatMoney, formatQuantity } from "@/lib/format";
import { AssetDrawer } from "./asset-drawer";
import { AssetFormModal } from "./asset-modals";
import { downloadAssetsExcel } from "./assets-export";
import { ASSET_STATUSES, dayText, placeLabel, type AssetRow } from "./assets-model";
import { StatusBadge } from "./status-badge";

/** V2-M1: Inventar — korxona mol-mulki («Yangi imkoniyatlar», `assets.view` / `assets.manage`). */
export function AssetsPage() {
  const t = useTranslations("assets");
  const me = useMe();
  const v2 = useFeature("new_features");
  const params = useSearchParams();
  const router = useRouter();
  const pathname = usePathname();
  const holderId = Number(params.get("holderId")) || null;
  const canView = !!me.data && (can(me.data, "assets.view") || can(me.data, "assets.manage"));
  const canManage = !!me.data && can(me.data, "assets.manage");
  const allowed = v2 && canView;
  const scope = useScopeBranchId();
  const [q, setQ] = useState("");
  const query = useDeferredValue(q.trim());
  const [status, setStatus] = useState<string | null>(null);
  const [category, setCategory] = useState<string | null>(null);
  const [branch, setBranch] = useState<string | null>(null);
  const [openId, setOpenId] = useState<number | null>(Number(params.get("id")) || null);
  const [adding, setAdding] = useState(false);
  const [exporting, setExporting] = useState(false);
  const [exportFailed, setExportFailed] = useState(false);
  const qc = useQueryClient();
  const branchId = scope ?? (branch ? Number(branch) : null);

  const list = useQuery({
    queryKey: ["assets", query, status, category, branchId, holderId],
    enabled: allowed,
    queryFn: () =>
      unwrap(
        api.GET("/api/assets", {
          params: {
            query: {
              q: query || undefined,
              status: status ?? undefined,
              category: category ?? undefined,
              branchId: branchId ?? undefined,
              holderId: holderId ?? undefined,
            },
          },
        }),
      ),
  });

  if (me.data && !allowed) return <ForbiddenState />;

  const rows = list.data?.rows ?? [];
  const branches = list.data?.branches ?? [];
  const filtered = !!(query || status || category || branch || holderId);
  const cols: TableColumn<AssetRow>[] = [
    { key: "invNumber", title: t("col.number"), mono: true },
    { key: "name", title: t("col.name"), wrap: true },
    { key: "category", title: t("col.category"), hideBelow: "xl" },
    { key: "place", title: t("col.place"), wrap: true, render: (a) => placeLabel(a) },
    {
      key: "holder",
      title: t("col.holder"),
      render: (a) => a.holderName ?? <span className="text-text-secondary">{t("noHolder")}</span>,
    },
    { key: "cost", title: t("col.cost"), align: "right", render: (a) => <span className="tabular-nums">{formatMoney(a.cost)}</span> },
    { key: "purchasedOn", title: t("col.purchased"), hideBelow: "2xl", render: (a) => dayText(a.purchasedOn) },
    { key: "status", title: t("col.status"), render: (a) => <StatusBadge status={a.status} /> },
  ];

  // Masʼul boʻyicha filtr URL'da (xodim kartasidan «Inventarda ochish»): olib tashlash — URL'dan ham
  const clearHolder = () => {
    const next = new URLSearchParams(params.toString());
    next.delete("holderId");
    const rest = next.toString();
    router.replace(rest ? `${pathname}?${rest}` : pathname, { scroll: false });
  };
  const holderName = rows.find((a) => a.holderId === holderId)?.holderName;
  const holderLabel = holderName ? t("holderChip", { name: holderName }) : t("holderChipId", { id: String(holderId ?? "") });
  // Boʻsh roʻyxatda asosiy tugma bitta — boʻsh holatdagi; sarlavhadagisi yashiriladi
  const emptyStart = !!list.data && rows.length === 0 && !filtered;

  const exportExcel = async () => {
    setExporting(true);
    setExportFailed(false);
    try {
      await downloadAssetsExcel({ q: query, status, category, branchId, holderId });
    } catch {
      setExportFailed(true);
    } finally {
      setExporting(false);
    }
  };

  const clear = () => {
    setQ("");
    setStatus(null);
    setCategory(null);
    setBranch(null);
    if (holderId) clearHolder();
  };

  return (
    <>
      <div className="mb-4 flex flex-wrap items-start gap-3">
        <div className="min-w-0 basis-full sm:basis-auto sm:flex-1">
          <h1 className="text-page-title">{t("title")}</h1>
          <p className="mt-1 text-[13px] text-text-secondary">{t("lead")}</p>
        </div>
        <div className="flex flex-wrap gap-2">
          {rows.length > 0 ? (
            <Button variant="secondary" icon={FileSpreadsheet} loading={exporting} onClick={() => void exportExcel()}>
              {t("export")}
            </Button>
          ) : null}
          {canManage && !emptyStart ? (
            <Button icon={Plus} onClick={() => setAdding(true)}>
              {t("add")}
            </Button>
          ) : null}
        </div>
      </div>
      {exportFailed ? (
        <div className="mb-4">
          <Alert tone="danger" title={t("exportFailed")} />
        </div>
      ) : null}

      <Card
        flush
        title={list.data ? t("summary", { n: formatQuantity(list.data.totalCount), total: formatMoney(list.data.totalCost) }) : t("title")}
      >
        <div className="flex flex-wrap items-end gap-3 border-b border-border px-5 py-3">
          <div className="w-[280px] max-w-full">
            <TextField
              label={t("search")}
              variant="search"
              size="sm"
              value={q}
              onChange={setQ}
              placeholder={t("search")}
              className="[&>label]:sr-only"
            />
          </div>
          <div className="w-44">
            <Select
              label={t("fStatus")}
              size="sm"
              value={status}
              onChange={setStatus}
              placeholder={t("fAll")}
              options={ASSET_STATUSES.map((s) => ({ value: s, label: t(`status.${s}`) }))}
            />
          </div>
          {(list.data?.categories.length ?? 0) > 0 ? (
            <div className="w-48">
              <Select
                label={t("fCategory")}
                size="sm"
                value={category}
                onChange={setCategory}
                placeholder={t("fAll")}
                options={(list.data?.categories ?? []).map((c) => ({ value: c, label: c }))}
              />
            </div>
          ) : null}
          {scope === null && branches.length > 1 ? (
            <div className="w-48">
              <Select
                label={t("fBranch")}
                size="sm"
                value={branch}
                onChange={setBranch}
                placeholder={t("fAll")}
                options={branches.map((b) => ({ value: String(b.id), label: b.name }))}
              />
            </div>
          ) : null}
          {holderId ? <FilterChip label={holderLabel} what={t("col.holder")} onClear={clearHolder} /> : null}
          {filtered ? (
            <Button variant="tertiary" size="sm" onClick={clear}>
              {t("clear")}
            </Button>
          ) : null}
        </div>
        {list.data?.truncated ? (
          <div className="px-5 pt-3">
            <Alert tone="warning" title={t("truncated", { n: formatQuantity(rows.length) })} />
          </div>
        ) : null}
        {list.isError ? (
          <ErrorState error={list.error} onRetry={() => void list.refetch()} />
        ) : (
          <Table
            caption={t("title")}
            columns={cols}
            rows={rows}
            rowKey={(a) => String(a.id)}
            loading={list.isLoading}
            onRowClick={(a) => setOpenId(a.id)}
            activeKey={openId ? String(openId) : undefined}
            emptyState={
              filtered ? (
                <EmptyState icon={Armchair} title={t("noResultsTitle")} description={t("noResultsText")} />
              ) : (
                <EmptyState
                  icon={Armchair}
                  title={t("emptyTitle")}
                  description={t("emptyText")}
                  action={
                    canManage ? (
                      <Button icon={Plus} onClick={() => setAdding(true)}>
                        {t("add")}
                      </Button>
                    ) : null
                  }
                />
              )
            }
          />
        )}
      </Card>

      {openId != null ? (
        <AssetDrawer
          id={openId}
          canManage={canManage}
          branches={branches}
          categories={list.data?.categories ?? []}
          onClose={() => setOpenId(null)}
        />
      ) : null}
      {adding ? (
        <AssetFormModal
          asset={null}
          branches={branches}
          defaultBranchId={branchId ?? me.data?.branchId ?? branches[0]?.id ?? null}
          categories={list.data?.categories ?? []}
          onClose={() => setAdding(false)}
          onSaved={(id) => {
            void qc.invalidateQueries({ queryKey: ["assets"] });
            setOpenId(id);
          }}
        />
      ) : null}
    </>
  );
}
