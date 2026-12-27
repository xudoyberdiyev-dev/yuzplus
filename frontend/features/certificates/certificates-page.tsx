"use client";

import { keepPreviousData, useQuery } from "@tanstack/react-query";
import { Eye, FileBadge, Upload } from "lucide-react";
import Link from "next/link";
import { usePathname, useRouter, useSearchParams } from "next/navigation";
import { useTranslations } from "next-intl";
import { useEffect, useRef, useState } from "react";
import { Button } from "@/components/ui/button";
import { Select } from "@/components/ui/select";
import { EmptyState, ErrorState, ForbiddenState } from "@/components/ui/system-states";
import { Table, type TableColumn } from "@/components/ui/table";
import { Tabs } from "@/components/ui/tabs";
import { TextField } from "@/components/ui/text-field";
import { can, canOpen } from "@/features/auth/can";
import { useMe, useScopeBranchId } from "@/features/auth/session";
import { hasModule, useFeature } from "@/features/auth/use-feature";
import { useQtyScale } from "@/features/qty/use-qty-scale";
import { api, unwrap } from "@/lib/api/client";
import { formatQuantity, hasExpiry } from "@/lib/format";
import { CertificateDrawer } from "./certificate-drawer";
import {
  CERT_TABS,
  dayText,
  isFiltered,
  NO_SUPPLIER,
  parseFilters,
  serializeFilters,
  type CertFilters,
  type CertRow,
  type CertTab,
} from "./model";
import { CertBadge } from "./status-badge";
import { UploadModal, type UploadTarget } from "./upload-modal";

const ALL = "all";

/**
 * SERT (egasi 27.12.2026): har dori partiyasining sertifikati — namuna `design/sertifikat/1-royxat.png`.
 * Faqat farmatsevtika (`mod_pharma`) va «Yangi imkoniyatlar»; koʻrish — `stock.view`, yuklash — `certificates.manage`.
 */
export function CertificatesPage() {
  const t = useTranslations("certificates");
  const me = useMe();
  const v2 = useFeature("new_features");
  const { of: scaleOf } = useQtyScale();
  const router = useRouter();
  const pathname = usePathname();
  const params = useSearchParams();
  const branchId = useScopeBranchId();
  const f = parseFilters(new URLSearchParams(params.toString()));
  const [text, setText] = useState(f.q);
  const [upload, setUpload] = useState<UploadTarget | null>(null);
  const [openBatch, setOpenBatch] = useState<number | null>(null);
  const debounce = useRef<ReturnType<typeof setTimeout>>(undefined);
  useEffect(() => () => clearTimeout(debounce.current), []);

  const allowed = v2 && hasModule(me.data, "mod_pharma") && can(me.data, "stock.view");
  const canManage = allowed && can(me.data, "certificates.manage");

  // Kechiktirilgan qidiruv eski filtrlarni qaytarmasin — joriy manzildan oʻqiladi
  const apply = (patch: Partial<CertFilters>) => {
    const now = parseFilters(new URLSearchParams(window.location.search));
    const qs = serializeFilters({ ...now, page: 1, ...patch });
    router.replace(qs ? `${pathname}?${qs}` : pathname, { scroll: false });
  };

  const options = useQuery({
    queryKey: ["certificates", "options", branchId],
    enabled: allowed,
    queryFn: () => unwrap(api.GET("/api/certificates/options", { params: { query: { branchId: branchId ?? undefined } } })),
  });
  // Filial almashsa, boshqa filial ombori tanlangan holda qolmasin
  const warehouseId = options.data && !options.data.warehouses.some((w) => w.id === f.warehouseId) ? null : f.warehouseId;

  const list = useQuery({
    queryKey: ["certificates", "list", branchId, { ...f, warehouseId }],
    enabled: allowed,
    placeholderData: keepPreviousData,
    queryFn: () =>
      unwrap(
        api.GET("/api/certificates", {
          params: {
            query: {
              tab: f.tab,
              inStock: f.inStock,
              branchId: branchId ?? undefined,
              warehouseId: warehouseId === null ? undefined : [warehouseId],
              supplierId: f.supplierId === null ? undefined : [f.supplierId],
              q: f.q || undefined,
              page: f.page - 1,
              size: f.size,
            },
          },
        }),
      ),
  });

  // Oxirgi sahifadagi yagona qatorga sertifikat yuklansa — sahifa boʻsh qolmasin
  const lastPage = list.data && !list.isPlaceholderData ? Math.max(1, Math.ceil(list.data.total / f.size)) : null;
  const beyond = lastPage !== null && f.page > lastPage;
  useEffect(() => {
    if (!beyond || lastPage === null) return;
    const qs = serializeFilters({ ...parseFilters(new URLSearchParams(window.location.search)), page: lastPage });
    router.replace(qs ? `${pathname}?${qs}` : pathname, { scroll: false });
  }, [beyond, lastPage, pathname, router]);

  if (me.data && !allowed) return <ForbiddenState />;

  const rows = list.data?.items ?? [];
  const counts = list.data?.counts;
  const countOf: Record<CertTab, number | undefined> = {
    ALL: counts?.all,
    NONE: counts?.none,
    EXPIRING: counts?.expiring,
    EXPIRED: counts?.expired,
    OK: counts?.ok,
  };
  const filtered = isFiltered({ ...f, warehouseId });
  const clear = () => {
    clearTimeout(debounce.current);
    setText("");
    apply({ q: "", inStock: true, warehouseId: null, supplierId: null });
  };
  const target = (r: CertRow): UploadTarget => ({
    product: { id: r.productId, name: r.productName },
    batch: { id: r.batchId, number: r.batchNumber },
    replace: Boolean(r.certificate),
  });

  const columns: TableColumn<CertRow>[] = [
    {
      key: "productName",
      title: t("col.product"),
      wrap: true,
      render: (r) => (
        <span className="flex flex-col items-start gap-1">
          <span className="font-medium">{r.productName}</span>
          {/* Telefonda «Sertifikat» ustuni ekrandan tashqarida — holat nom ostida ham */}
          <span className="sm:hidden">
            <CertBadge row={r} />
          </span>
        </span>
      ),
    },
    {
      key: "batchNumber",
      title: t("col.batch"),
      render: (r) => (
        <span className="flex flex-col">
          <span>{r.batchNumber}</span>
          {r.bonus ? <span className="text-caption text-text-secondary">{t("bonus")}</span> : null}
        </span>
      ),
    },
    { key: "expiryDate", title: t("col.expiry"), render: (r) => (hasExpiry(r.expiryDate) ? dayText(r.expiryDate) : t("noExpiry")) },
    {
      key: "receipt",
      title: t("col.receipt"),
      render: (r) => {
        const href = r.docType === "KR" && r.docId ? `/receipts/${r.docId}` : null;
        return (
          <span className="flex flex-col">
            {href && r.docNumber && canOpen(me.data, href) ? (
              <Link href={href} onClick={(e) => e.stopPropagation()} className="hover:text-link hover:underline">
                {r.docNumber}
              </Link>
            ) : (
              <span>{r.docNumber ?? (r.docType === "BQ" ? t("opening") : "—")}</span>
            )}
            {r.docDate ? <span className="text-caption text-text-secondary">{dayText(r.docDate)}</span> : null}
          </span>
        );
      },
    },
    { key: "qty", title: t("col.qty"), align: "right", render: (r) => formatQuantity(r.qty, scaleOf(r.productId)) },
    {
      key: "certificate",
      title: t("col.certificate"),
      render: (r) => (
        <span className="flex flex-col items-start gap-0.5">
          <CertBadge row={r} />
          {r.certificate ? (
            <span className="max-w-48 truncate text-caption text-text-secondary" title={r.certificate.number}>
              {t("number", { number: r.certificate.number })}
            </span>
          ) : null}
        </span>
      ),
    },
  ];

  const rowAction = (r: CertRow) => {
    const needs = r.status === "NONE" || r.status === "EXPIRED";
    if (needs && canManage)
      return (
        <Button
          variant="secondary"
          size="sm"
          icon={Upload}
          aria-label={`${t("uploadShort")}: ${r.productName}, ${r.batchNumber}`}
          onClick={() => setUpload(target(r))}
        >
          <span className="max-sm:hidden">{t("uploadShort")}</span>
        </Button>
      );
    if (!r.certificate) return null;
    return (
      <Button
        variant="secondary"
        size="sm"
        icon={Eye}
        aria-label={`${t("view")}: ${r.productName}, ${r.batchNumber}`}
        onClick={() => setOpenBatch(r.batchId)}
      >
        <span className="max-sm:hidden">{t("view")}</span>
      </Button>
    );
  };

  return (
    <>
      <div className="mb-4 flex flex-wrap items-start gap-3">
        <div className="min-w-0 basis-full sm:flex-1 sm:basis-auto">
          <h1 className="text-page-title">{t("title")}</h1>
          <p className="mt-1 text-body text-text-secondary">{t("lead")}</p>
        </div>
        {canManage ? (
          <Button icon={Upload} onClick={() => setUpload({})}>
            {t("upload")}
          </Button>
        ) : null}
      </div>

      <Tabs
        aria-label={t("title")}
        value={f.tab}
        onChange={(k) => apply({ tab: CERT_TABS.find((x) => x === k) ?? "ALL" })}
        items={CERT_TABS.map((k) => ({ key: k, label: t(`tab.${k}`), count: countOf[k] }))}
      />

      <div className="my-4 flex flex-wrap items-end gap-3 [&_label]:sr-only [&_span[id$='-label']]:sr-only">
        <div className="w-full sm:w-[340px]">
          <TextField
            label={t("search")}
            variant="search"
            value={text}
            maxLength={100}
            placeholder={t("search")}
            onChange={(v) => {
              setText(v);
              clearTimeout(debounce.current);
              debounce.current = setTimeout(() => apply({ q: v.trim() }), 300);
            }}
          />
        </div>
        <div className="w-full sm:w-52">
          <Select
            label={t("fStock")}
            value={f.inStock ? "in" : ALL}
            onChange={(v) => apply({ inStock: v !== ALL })}
            options={[
              { value: "in", label: t("inStock") },
              { value: ALL, label: t("anyStock") },
            ]}
          />
        </div>
        <div className="w-full sm:w-52">
          <Select
            label={t("fWarehouse")}
            value={warehouseId === null ? ALL : String(warehouseId)}
            onChange={(v) => apply({ warehouseId: v && v !== ALL ? Number(v) : null })}
            loading={options.isPending}
            options={[
              { value: ALL, label: t("allWarehouses") },
              ...(options.data?.warehouses ?? []).map((w) => ({ value: String(w.id), label: w.name })),
            ]}
          />
        </div>
        <div className="w-full sm:w-[260px]">
          <Select
            label={t("fSupplier")}
            searchable
            value={f.supplierId === null ? ALL : String(f.supplierId)}
            onChange={(v) => apply({ supplierId: v && v !== ALL ? Number(v) : null })}
            loading={options.isPending}
            options={[
              { value: ALL, label: t("allSuppliers") },
              ...(options.data?.suppliers ?? []).filter((s) => s.id !== NO_SUPPLIER).map((s) => ({ value: String(s.id), label: s.name })),
              { value: String(NO_SUPPLIER), label: t("noSupplier") },
            ]}
          />
        </div>
        {filtered ? (
          <Button variant="tertiary" onClick={clear}>
            {t("clear")}
          </Button>
        ) : null}
      </div>

      {list.isError ? (
        <ErrorState error={list.error} onRetry={() => void list.refetch()} />
      ) : (
        <Table
          caption={t("title")}
          columns={columns}
          rows={rows}
          rowKey={(r) => String(r.batchId)}
          loading={list.isPending || beyond}
          onRowClick={(r) => setOpenBatch(r.batchId)}
          activeKey={openBatch === null ? undefined : String(openBatch)}
          rowActions={rowAction}
          emptyState={
            // Telefonda jadval ekrandan keng — izoh koʻrinadigan qismga sigʻsin (sahifa cheti 2×24 px + ramka)
            <div className="sticky left-0 max-sm:w-[calc(100vw-50px)] sm:static">
              {filtered ? (
                <EmptyState icon={FileBadge} title={t("noResultsTitle")} description={t("noResultsText")} />
              ) : f.tab !== "ALL" ? (
                <EmptyState icon={FileBadge} title={t("tabEmptyTitle")} description={t("tabEmptyText")} />
              ) : (
                <EmptyState icon={FileBadge} title={t("emptyTitle")} description={t("emptyText")} />
              )}
            </div>
          }
          pagination={
            list.data && list.data.total > 0
              ? {
                  page: f.page,
                  pageSize: f.size,
                  total: list.data.total,
                  onPageChange: (page) => apply({ page }),
                  onPageSizeChange: (size) => apply({ size: size === 50 || size === 100 ? size : 25 }),
                }
              : undefined
          }
        />
      )}

      {openBatch !== null ? (
        <CertificateDrawer
          batchId={openBatch}
          canManage={canManage}
          onClose={() => setOpenBatch(null)}
          onUpload={(r) => {
            setOpenBatch(null);
            setUpload(target(r));
          }}
        />
      ) : null}
      {upload ? <UploadModal target={upload} onClose={() => setUpload(null)} /> : null}
    </>
  );
}
