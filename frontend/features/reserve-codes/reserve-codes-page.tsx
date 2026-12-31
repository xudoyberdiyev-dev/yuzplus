"use client";

import { Archive, ChevronDown, ChevronRight, CircleCheck, CircleSlash, FileDown, PackageCheck, ScanLine, X } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState, type KeyboardEvent } from "react";
import { Alert } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { DayField } from "@/components/ui/day-field";
import { Modal } from "@/components/ui/modal";
import type { PageSize } from "@/components/ui/pagination";
import { Button } from "@/components/ui/button";
import { Checkbox } from "@/components/ui/selection-controls";
import { Spinner } from "@/components/ui/spinner";
import { Select } from "@/components/ui/select";
import { EmptyState, ErrorState, ForbiddenState, NoResultsState } from "@/components/ui/system-states";
import { Table, type TableColumn } from "@/components/ui/table";
import { Tabs } from "@/components/ui/tabs";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { can } from "@/features/auth/can";
import { useMe } from "@/features/auth/session";
import { useBranchList } from "@/features/organization/api";
import { describeError } from "@/features/setup/form-error";
import { formatDateTime } from "@/lib/format";
import {
  downloadSelectedExcel,
  reserveExportUrl,
  useBulkCloseReserveCodes,
  useGroupCodes,
  useReserveGroups,
  ZCODES_EDIT,
  ZCODES_VIEW,
  type ReserveCoverage,
  type ReserveFilter,
  type ReserveGroup,
  type ReserveStatus,
} from "./api";
import {
  groupId,
  groupState,
  isPicked,
  matchScan,
  pickedCount,
  selectedTotal,
  setGroupIds,
  toggleCode,
  toggleGroup,
  toRequest,
  type GroupKey,
  type Selection,
} from "./selection";
import { FileLink } from "@/components/ui/file-link";

const TONE: Record<ReserveStatus, "info" | "success" | "neutral"> = { IN_RESERVE: "info", USED: "success", WRITTEN_OFF: "neutral" };
const ICON = { IN_RESERVE: Archive, USED: CircleCheck, WRITTEN_OFF: CircleSlash } as const;

export function StatusBadge({ status }: { status: ReserveStatus }) {
  const t = useTranslations("reserveCodes");
  return (
    <Badge tone={TONE[status]} icon={ICON[status]}>
      {t(`status.${status}`)}
    </Badge>
  );
}

/**
 * O10c «Zaxira kodlar» (Ombor guruhi). T8-3: kodlar dori + seriya + buyurtma boʻyicha guruhlanadi («N / jami»);
 * guruh yoki alohida kodlarni tanlab, tepadagi paneldan bir bosishda «Ishlatildi» / «Hisobdan chiqarish» / Excel.
 */
export function ReserveCodesPage() {
  const t = useTranslations("reserveCodes");
  const me = useMe();
  const branches = useBranchList();
  const [f, setF] = useState<ReserveFilter>({ status: "IN_RESERVE", branchId: null, from: null, to: null, q: "" });
  const [page, setPage] = useState(1);
  const [size, setSize] = useState<PageSize>(50);
  const [sel, setSel] = useState<Selection>({});
  const [expanded, setExpanded] = useState<string[]>([]);
  const [closing, setClosing] = useState<"use" | "writeOff" | null>(null);
  const [exporting, setExporting] = useState(false);
  const list = useReserveGroups(f, page, size);
  const canEdit = can(me.data, ZCODES_EDIT);
  if (me.data && !can(me.data, ZCODES_VIEW)) return <ForbiddenState />;

  function apply(patch: Partial<ReserveFilter>) {
    setF((x) => ({ ...x, ...patch }));
    setPage(1);
    setSel({});
    setExpanded([]);
  }
  const filtered = f.q.trim() !== "" || f.coverage != null || f.from !== null || f.to !== null || f.branchId !== null;
  const d = list.data;
  const rows = d?.items ?? [];
  const total = selectedTotal(sel);
  const selectable = canEdit && (f.status === "IN_RESERVE" || f.status === null);
  const pageKeys = rows.filter((g) => g.inReserve > 0).map((g) => groupId(keyOf(g)));
  const allOnPage = pageKeys.length > 0 && pageKeys.every((k) => groupState(sel[k]) === "all");
  const someOnPage = pageKeys.some((k) => groupState(sel[k]) !== "none");

  function selectPage() {
    if (allOnPage) {
      setSel((s) => {
        const next = { ...s };
        for (const k of pageKeys) delete next[k];
        return next;
      });
    } else {
      setSel((s) => {
        let next = s;
        for (const g of rows)
          if (g.inReserve > 0 && groupState(next[groupId(keyOf(g))]) !== "all") next = toggleGroup(next, keyOf(g), g.inReserve);
        return next;
      });
    }
  }

  async function exportSelected() {
    setExporting(true);
    try {
      await downloadSelectedExcel(toRequest(sel));
    } catch {
      toast({ tone: "danger", title: t("group.excelError") });
    } finally {
      setExporting(false);
    }
  }

  const columns: TableColumn<ReserveGroup>[] = [
    ...(selectable
      ? [
          {
            key: "pick",
            title: "",
            width: 44,
            render: (g: ReserveGroup) => {
              const st = groupState(sel[groupId(keyOf(g))]);
              return (
                <span onClick={(e) => e.stopPropagation()}>
                  <Checkbox
                    aria-label={t("group.selectGroup", { name: g.productName })}
                    checked={st === "all"}
                    indeterminate={st === "some"}
                    disabled={g.inReserve === 0}
                    onChange={() => setSel((s) => toggleGroup(s, keyOf(g), g.inReserve))}
                  />
                </span>
              );
            },
          },
        ]
      : []),
    {
      key: "group",
      title: t("col.group"),
      render: (g) => {
        const open = expanded.includes(groupId(keyOf(g)));
        const Chevron = open ? ChevronDown : ChevronRight;
        return (
          <button
            type="button"
            className="flex items-center gap-1 text-left"
            aria-expanded={open}
            aria-label={`${g.productName} · ${open ? t("group.collapse") : t("group.expand")}`}
            onClick={(e) => {
              e.stopPropagation();
              toggleExpanded(groupId(keyOf(g)));
            }}
          >
            <Chevron size={16} strokeWidth={1.5} aria-hidden className="shrink-0 text-text-secondary" />
            <span className="font-semibold">{g.productName}</span>
            <span className="font-mono text-text-secondary">· {g.batch || t("group.noBatch")}</span>
          </button>
        );
      },
    },
    {
      key: "order",
      title: t("col.order"),
      render: (g) => (
        <div className="flex flex-col">
          <span className="font-mono">{g.orderNumber}</span>
          <span className="text-caption text-text-secondary">{g.customer}</span>
        </div>
      ),
    },
    ...(me.data?.allBranches ? [{ key: "branch", title: t("col.branch"), render: (g: ReserveGroup) => g.branch }] : []),
    { key: "createdAt", title: t("col.date"), render: (g) => formatDateTime(new Date(g.createdAt)) },
    {
      key: "codes",
      title: t("col.codes"),
      align: "right",
      render: (g) =>
        selectable ? (
          <span className="tabular-nums">
            <span className="font-semibold">{pickedCount(sel[groupId(keyOf(g))])}</span> / {g.inReserve}
          </span>
        ) : (
          <span className="tabular-nums">{g.total}</span>
        ),
    },
  ];

  function toggleExpanded(k: string) {
    setExpanded((x) => (x.includes(k) ? x.filter((y) => y !== k) : [...x, k]));
  }

  return (
    <>
      <div className="mb-4 flex items-center justify-between gap-4">
        <div>
          <h1 className="text-page-title">{t("title")}</h1>
          <p className="text-caption text-text-secondary">{t("subtitle")}</p>
        </div>
        <FileLink
          href={reserveExportUrl(f)}
          download
          className="inline-flex h-control-md shrink-0 items-center gap-2 rounded-control border border-border bg-surface px-4 font-medium hover:bg-background"
        >
          <FileDown size={16} strokeWidth={1.5} aria-hidden />
          {t("excel")}
        </FileLink>
      </div>
      <Tabs
        aria-label={t("tabsAria")}
        value={f.status ?? "ALL"}
        onChange={(k) => apply({ status: k === "ALL" ? null : (k as ReserveStatus) })}
        items={[
          { key: "IN_RESERVE", label: t("status.IN_RESERVE"), count: d ? d.inReserve : undefined },
          { key: "USED", label: t("status.USED"), count: d ? d.used : undefined },
          { key: "WRITTEN_OFF", label: t("status.WRITTEN_OFF"), count: d ? d.writtenOff : undefined },
          { key: "ALL", label: t("all") },
        ]}
      />
      {selectable && total > 0 ? (
        <div
          role="region"
          aria-label={t("group.selected", { count: total })}
          className="sticky top-0 z-10 mb-2 flex flex-wrap items-center gap-2 rounded-card border border-primary bg-primary-soft px-4 py-2"
        >
          <span className="mr-auto font-semibold">{t("group.selected", { count: total })}</span>
          <Button icon={PackageCheck} onClick={() => setClosing("use")}>
            {t("status.USED")}
          </Button>
          <Button variant="secondary" icon={CircleSlash} onClick={() => setClosing("writeOff")}>
            {t("writeOff")}
          </Button>
          <Button variant="secondary" icon={FileDown} loading={exporting} onClick={exportSelected}>
            {t("excel")}
          </Button>
          <Button variant="icon" icon={X} aria-label={t("group.clear")} onClick={() => setSel({})} />
        </div>
      ) : null}
      {list.error ? (
        <ErrorState error={list.error} onRetry={() => list.refetch()} />
      ) : (
        <Table
          caption={t("title")}
          columns={columns}
          rows={rows}
          rowKey={(g) => groupId(keyOf(g))}
          loading={list.isPending}
          expandedKeys={expanded}
          renderExpanded={(g) => (
            <GroupCodes
              group={g}
              status={f.status}
              selectable={selectable}
              sel={sel}
              onChange={(ids) => setSel((s) => setGroupIds(s, keyOf(g), g.inReserve, ids))}
              onToggle={(all, id) => setSel((s) => toggleCode(s, keyOf(g), g.inReserve, all, id))}
            />
          )}
          onRowClick={(g) => toggleExpanded(groupId(keyOf(g)))}
          toolbar={
            <div className="flex flex-wrap items-end gap-3">
              {selectable ? (
                <div className="self-center">
                  <Checkbox
                    label={t("group.selectAll")}
                    checked={allOnPage}
                    indeterminate={!allOnPage && someOnPage}
                    onChange={selectPage}
                  />
                </div>
              ) : null}
              <div className="w-80">
                <TextField
                  label={t("search")}
                  variant="search"
                  size="sm"
                  value={f.q}
                  onChange={(q) => apply({ q })}
                  placeholder={t("searchPlaceholder")}
                  className="[&>label]:sr-only"
                />
              </div>
              {me.data?.allBranches ? (
                <div className="w-56">
                  <Select
                    label={t("branch")}
                    size="sm"
                    value={f.branchId === null ? null : String(f.branchId)}
                    onChange={(v) => apply({ branchId: v ? Number(v) : null })}
                    placeholder={t("allBranches")}
                    options={(branches.data ?? []).map((b) => ({ value: String(b.id), label: b.name, sub: b.code }))}
                  />
                </div>
              ) : null}
              <div className="w-44">
                <Select
                  label={t("coverage.label")}
                  size="sm"
                  value={f.coverage ?? null}
                  onChange={(v) => apply({ coverage: v ? (v as ReserveCoverage) : null })}
                  placeholder={t("coverage.all")}
                  options={(["PARTIAL", "FULL"] as const).map((c) => ({ value: c, label: t(`coverage.${c}`) }))}
                />
              </div>
              <DayField label={t("from")} value={f.from} invalid={t("dateInvalid")} onApply={(from) => apply({ from })} />
              <DayField label={t("to")} value={f.to} invalid={t("dateInvalid")} onApply={(to) => apply({ to })} />
            </div>
          }
          pagination={
            d
              ? {
                  page,
                  pageSize: size,
                  total: d.total,
                  onPageChange: (n) => (setPage(n), setExpanded([])),
                  onPageSizeChange: (s) => (setSize(s), setPage(1), setExpanded([])),
                }
              : undefined
          }
          emptyState={
            filtered ? (
              <NoResultsState onClearFilters={() => apply({ q: "", from: null, to: null, branchId: null })} />
            ) : (
              <EmptyState icon={Archive} title={t("emptyTitle")} description={t("emptyDescription")} />
            )
          }
        />
      )}
      {closing ? (
        <BulkCloseDialog
          action={closing}
          count={total}
          sel={sel}
          onClose={() => setClosing(null)}
          onDone={() => {
            setSel({});
            setClosing(null);
          }}
        />
      ) : null}
    </>
  );
}

function keyOf(g: ReserveGroup): GroupKey {
  return { orderId: g.orderId, productId: g.productId, batch: g.batch };
}

/** Ochilgan guruh: «Hammasi / Hech biri / Soni boʻyicha [N] / Skaner bilan» va kod belgilari. */
function GroupCodes({
  group,
  status,
  selectable,
  sel,
  onChange,
  onToggle,
}: {
  group: ReserveGroup;
  status: ReserveStatus | null;
  selectable: boolean;
  sel: Selection;
  onChange: (ids: number[]) => void;
  onToggle: (all: number[], id: number) => void;
}) {
  const t = useTranslations("reserveCodes");
  const codes = useGroupCodes(keyOf(group), status);
  const [count, setCount] = useState("");
  const [scanOpen, setScanOpen] = useState(false);
  const [scan, setScan] = useState("");
  const [scanError, setScanError] = useState<string | undefined>();
  const pick = sel[groupId(keyOf(group))];
  if (codes.isPending)
    return (
      <div className="flex items-center gap-2 px-4 py-3 text-text-secondary">
        <Spinner />
        {t("group.loading")}
      </div>
    );
  if (codes.error) return <Alert tone="danger" title={t("group.codesError")} className="m-3" />;
  const list = codes.data;
  const open = list.filter((c) => c.status === "IN_RESERVE").map((c) => c.id);

  function onScanKey(e: KeyboardEvent<HTMLInputElement>) {
    if (e.key !== "Enter") return;
    e.preventDefault();
    const hit = matchScan(
      list.filter((c) => c.status === "IN_RESERVE"),
      scan,
    );
    setScan("");
    if (!hit) {
      setScanError(t("group.scanNotFound"));
      return;
    }
    setScanError(undefined);
    if (!isPicked(pick, hit.id)) onToggle(open, hit.id);
    toast({ tone: "success", title: t("group.scanDone", { serial: hit.serial }) });
  }

  return (
    <div className="flex flex-col gap-3 bg-background px-4 py-3 sm:pl-14">
      {selectable && open.length > 0 ? (
        <div className="flex flex-wrap items-end gap-2">
          <span className="self-center text-text-secondary">{t("group.pick")}</span>
          <Button size="sm" variant="secondary" onClick={() => onChange(open)}>
            {t("group.pickAll")}
          </Button>
          <Button size="sm" variant="secondary" onClick={() => onChange([])}>
            {t("group.pickNone")}
          </Button>
          <form
            className="flex items-end gap-1"
            onSubmit={(e) => {
              e.preventDefault();
              const n = Math.max(0, Math.min(open.length, Number.parseInt(count, 10) || 0));
              onChange(open.slice(0, n));
            }}
          >
            <div className="w-24">
              <TextField
                label={t("group.pickCount")}
                size="sm"
                inputMode="numeric"
                value={count}
                onChange={(v) => setCount(v.replace(/\D/g, ""))}
              />
            </div>
            <Button size="sm" variant="secondary" type="submit">
              {t("group.pickCountApply")}
            </Button>
          </form>
          <Button size="sm" variant="secondary" icon={ScanLine} onClick={() => setScanOpen((x) => !x)} aria-expanded={scanOpen}>
            {t("group.scan")}
          </Button>
        </div>
      ) : null}
      {scanOpen && selectable ? (
        <div className="max-w-md">
          <TextField
            label={t("group.scanLabel")}
            size="sm"
            autoFocus
            value={scan}
            onChange={(v) => (setScan(v), setScanError(undefined))}
            onKeyDown={onScanKey}
            error={scanError}
          />
        </div>
      ) : null}
      <ul className="flex max-h-64 flex-wrap gap-x-4 gap-y-2 overflow-y-auto" aria-label={group.productName}>
        {list.map((c) => (
          <li key={c.id} className="font-mono text-caption">
            {selectable && c.status === "IN_RESERVE" ? (
              <Checkbox label={c.serial} checked={isPicked(pick, c.id)} onChange={() => onToggle(open, c.id)} />
            ) : (
              <span className="inline-flex items-center gap-2">
                {c.serial}
                <StatusBadge status={c.status} />
              </span>
            )}
          </li>
        ))}
      </ul>
    </div>
  );
}

function BulkCloseDialog({
  action,
  count,
  sel,
  onClose,
  onDone,
}: {
  action: "use" | "writeOff";
  count: number;
  sel: Selection;
  onClose: () => void;
  onDone: () => void;
}) {
  const t = useTranslations("reserveCodes");
  const close = useBulkCloseReserveCodes();
  const [note, setNote] = useState("");
  const [local, setLocal] = useState<string | undefined>();
  const err = describeError(close.error);
  function submit() {
    if (!note.trim()) {
      setLocal(t("noteError"));
      return;
    }
    close.mutate(
      { ...toRequest(sel), action, note: note.trim() },
      {
        onSuccess: (r) => {
          toast({
            tone: "success",
            title: action === "use" ? t("group.bulkUsed", { count: r.count }) : t("group.bulkWrittenOff", { count: r.count }),
          });
          onDone();
        },
      },
    );
  }
  return (
    <Modal
      open
      onClose={onClose}
      title={action === "use" ? t("group.bulkUseTitle", { count }) : t("group.bulkWriteOffTitle", { count })}
      tone={action === "writeOff" ? "danger" : undefined}
      primaryAction={{ label: action === "use" ? t("use") : t("writeOff"), loading: close.isPending, onClick: submit }}
    >
      <p className="mb-3 text-text-secondary">{t("group.bulkNoteHint")}</p>
      <TextField label={t("note")} required value={note} onChange={setNote} maxLength={300} error={local ?? err.fields.note} />
      {err.message ? <Alert tone="danger" title={err.message} className="mt-3" /> : null}
    </Modal>
  );
}
