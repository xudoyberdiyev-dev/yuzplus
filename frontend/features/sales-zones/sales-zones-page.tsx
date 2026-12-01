"use client";

import { CircleCheck, CirclePause, Clock, MapPinned, Pencil, Plus, Power, PowerOff, UserCheck, Users } from "lucide-react";
import Link from "next/link";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Modal } from "@/components/ui/modal";
import { RowMenu } from "@/components/ui/row-menu";
import { Select } from "@/components/ui/select";
import { EmptyState, ErrorState, ForbiddenState, NoResultsState } from "@/components/ui/system-states";
import { Table, type TableColumn } from "@/components/ui/table";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { can, canAny } from "@/features/auth/can";
import { useMe } from "@/features/auth/session";
import { useBranchList } from "@/features/organization/api";
import { describeError } from "@/features/setup/form-error";
import { formatQuantity } from "@/lib/format";
import { matchesSearch } from "@/lib/search";
import { formatIsoDate, parseUzDate, todayTashkent } from "@/features/counterparties/api";
import { formatDateTime } from "@/lib/format";
import {
  SALES_ZONES_ASSIGN,
  useAssignZoneOwner,
  useCancelTempZone,
  useTempZone,
  useZoneOperatorOptions,
  useZoneOperators,
  SALES_ZONES_EDIT,
  SALES_ZONES_VIEW,
  useSalesZones,
  useSaveSalesZone,
  useToggleSalesZone,
  useZoneCustomers,
  type SalesZone,
  type ZoneCustomer,
} from "./api";

function StatusBadge({ active }: { active: boolean }) {
  const t = useTranslations("salesZones");
  return active ? (
    <Badge tone="success" icon={CircleCheck}>
      {t("active")}
    </Badge>
  ) : (
    <Badge tone="neutral" icon={CirclePause}>
      {t("inactive")}
    </Badge>
  );
}

/** Savdo zonalari (O6): roʻyxat, yaratish/tahrirlash, faolsizlantirish, zona mijozlari. */
export function SalesZonesPage() {
  const t = useTranslations("salesZones");
  const me = useMe();
  const canEdit = can(me.data, SALES_ZONES_EDIT);
  // OK1: zona → operator — faqat Direktor (salesZones.assign)
  const canAssign = can(me.data, SALES_ZONES_ASSIGN);
  const [assigning, setAssigning] = useState<SalesZone | null>(null);
  const list = useSalesZones();
  const toggle = useToggleSalesZone();
  const [query, setQuery] = useState("");
  const [creating, setCreating] = useState(false);
  const [editing, setEditing] = useState<SalesZone | null>(null);
  const [opened, setOpened] = useState<SalesZone | null>(null);
  const multiBranch = !!me.data?.allBranches || new Set((list.data ?? []).map((z) => z.branchId)).size > 1;
  const rows = (list.data ?? []).filter((z) => matchesSearch(query, [z.name, z.branch, z.note ?? ""]));
  if (me.data && !canAny(me.data, [SALES_ZONES_VIEW, SALES_ZONES_EDIT])) return <ForbiddenState />;

  const columns: TableColumn<SalesZone>[] = [
    {
      key: "name",
      title: t("col.name"),
      render: (z) => (
        <div className="flex flex-col">
          <span className="font-medium">{z.name}</span>
          {z.note ? <span className="text-caption text-text-secondary">{z.note}</span> : null}
        </div>
      ),
    },
    ...(multiBranch ? [{ key: "branch", title: t("col.branch"), render: (z: SalesZone) => z.branch }] : []),
    {
      key: "operator",
      title: t("op.operator"),
      render: (z: SalesZone) =>
        z.operator ? (
          <span className="flex flex-wrap items-center gap-1.5">
            {z.operator}
            {z.owner !== z.operator ? (
              <Badge tone="warning" icon={Clock}>
                {t("op.temp")}
              </Badge>
            ) : null}
          </span>
        ) : (
          <span className="text-warning">{t("op.noOperator")}</span>
        ),
    },
    { key: "customers", title: t("col.customers"), align: "right" as const, render: (z: SalesZone) => formatQuantity(z.customers) },
    { key: "active", title: t("col.status"), render: (z: SalesZone) => <StatusBadge active={z.active} /> },
  ];

  return (
    <>
      <div className="mb-4 flex items-center justify-between gap-4">
        <div>
          <h1 className="text-page-title">{t("title")}</h1>
          <p className="text-caption text-text-secondary">{t("subtitle")}</p>
        </div>
        {canEdit ? (
          <Button icon={Plus} onClick={() => setCreating(true)}>
            {t("add")}
          </Button>
        ) : null}
      </div>
      {list.error ? (
        <ErrorState error={list.error} onRetry={() => list.refetch()} />
      ) : (
        <Table
          caption={t("title")}
          columns={columns}
          rows={rows}
          rowKey={(z) => String(z.id)}
          loading={list.isPending}
          onRowClick={setOpened}
          toolbar={
            <div className="w-80">
              <TextField
                label={t("search")}
                variant="search"
                size="sm"
                value={query}
                onChange={setQuery}
                placeholder={t("searchPlaceholder")}
                className="[&>label]:sr-only"
              />
            </div>
          }
          rowActions={
            canEdit || canAssign
              ? (z) => (
                  <RowMenu
                    items={[
                      ...(canAssign
                        ? [
                            {
                              key: "assign",
                              label: t("op.assign"),
                              icon: <UserCheck size={16} strokeWidth={1.5} aria-hidden />,
                              onSelect: () => setAssigning(z),
                            },
                          ]
                        : []),
                      ...(canEdit
                        ? [
                            {
                              key: "edit",
                              label: t("edit"),
                              icon: <Pencil size={16} strokeWidth={1.5} aria-hidden />,
                              onSelect: () => setEditing(z),
                            },
                            {
                              key: z.active ? "deactivate" : "activate",
                              label: z.active ? t("deactivate") : t("activate"),
                              icon: z.active ? (
                                <PowerOff size={16} strokeWidth={1.5} aria-hidden />
                              ) : (
                                <Power size={16} strokeWidth={1.5} aria-hidden />
                              ),
                              onSelect: () =>
                                toggle.mutate(
                                  { id: z.id, active: !z.active },
                                  {
                                    onSuccess: () =>
                                      toast({ tone: "success", title: z.active ? t("deactivated") : t("activated"), description: z.name }),
                                  },
                                ),
                            },
                          ]
                        : []),
                    ]}
                  />
                )
              : undefined
          }
          emptyState={
            query ? (
              <NoResultsState onClearFilters={() => setQuery("")} />
            ) : (
              <EmptyState
                icon={MapPinned}
                title={t("emptyTitle")}
                description={t("emptyDescription")}
                action={
                  canEdit ? (
                    <Button icon={Plus} onClick={() => setCreating(true)}>
                      {t("add")}
                    </Button>
                  ) : undefined
                }
              />
            )
          }
        />
      )}
      {creating || editing ? <ZoneDialog zone={editing} onClose={() => (setEditing(null), setCreating(false))} /> : null}
      {opened ? <ZoneCustomersDialog zone={opened} onClose={() => setOpened(null)} /> : null}
      {assigning ? <AssignDialog zone={assigning} onClose={() => setAssigning(null)} /> : null}
    </>
  );
}

function ZoneDialog({ zone, onClose }: { zone: SalesZone | null; onClose: () => void }) {
  const t = useTranslations("salesZones");
  const me = useMe();
  const branches = useBranchList();
  const save = useSaveSalesZone();
  const active = (branches.data ?? []).filter((b) => b.active && (me.data?.allBranches || b.id === me.data?.branchId));
  const [branchId, setBranchId] = useState<string | null>(
    zone ? String(zone.branchId) : me.data?.branchId ? String(me.data.branchId) : active.length === 1 ? String(active[0].id) : null,
  );
  const [name, setName] = useState(zone?.name ?? "");
  const [note, setNote] = useState(zone?.note ?? "");
  const [local, setLocal] = useState<{ branchId?: string; name?: string }>({});
  const err = describeError(save.error);

  function submit() {
    const errors = { branchId: branchId ? undefined : t("branchError"), name: name.trim() ? undefined : t("nameError") };
    setLocal(errors);
    if (errors.branchId || errors.name || !branchId) return;
    save.mutate(
      { id: zone?.id, branchId: Number(branchId), name: name.trim(), note: note.trim() || undefined },
      { onSuccess: (z) => (toast({ tone: "success", title: zone ? t("saved") : t("created"), description: z.name }), onClose()) },
    );
  }

  return (
    <Modal
      open
      onClose={onClose}
      title={zone ? t("titleEdit", { name: zone.name }) : t("titleNew")}
      primaryAction={{ label: t("save"), loading: save.isPending, onClick: submit }}
    >
      <div className="grid grid-cols-1 gap-4">
        <Select
          label={t("branch")}
          required
          value={branchId}
          onChange={setBranchId}
          error={local.branchId ?? err.fields.branchId}
          disabled={active.length <= 1 && !!branchId}
          options={active.map((b) => ({ value: String(b.id), label: b.name, sub: b.code }))}
        />
        <TextField
          label={t("name")}
          value={name}
          onChange={setName}
          error={local.name ?? err.fields.name}
          placeholder={t("namePlaceholder")}
          hint={t("nameHint")}
          required
          autoFocus
        />
        <TextField label={t("note")} value={note} onChange={setNote} error={err.fields.note} placeholder={t("notePlaceholder")} />
        {err.message ? <Alert tone="danger" title={err.message} /> : null}
      </div>
    </Modal>
  );
}

function ZoneCustomersDialog({ zone, onClose }: { zone: SalesZone; onClose: () => void }) {
  const t = useTranslations("salesZones");
  const list = useZoneCustomers(zone.id);
  const columns: TableColumn<ZoneCustomer>[] = [
    {
      key: "name",
      title: t("customers.name"),
      render: (c) => (
        <Link href={`/customers/${c.id}`} className="text-primary hover:underline">
          {c.name}
        </Link>
      ),
    },
    { key: "tin", title: t("customers.tin"), mono: true, render: (c) => c.tin ?? "—" },
    { key: "region", title: t("customers.region"), render: (c) => c.region ?? "—" },
    { key: "active", title: t("col.status"), render: (c) => <StatusBadge active={c.active} /> },
  ];
  return (
    <Modal
      open
      size="lg"
      onClose={onClose}
      title={t("customers.title", { name: zone.name })}
      primaryAction={{ label: t("close"), onClick: onClose }}
    >
      {list.error ? (
        <ErrorState error={list.error} onRetry={() => list.refetch()} />
      ) : (
        <Table
          caption={t("customers.title", { name: zone.name })}
          columns={columns}
          rows={list.data ?? []}
          rowKey={(c) => String(c.id)}
          loading={list.isPending}
          emptyState={<EmptyState icon={Users} title={t("customers.emptyTitle")} description={t("customers.emptyDescription")} />}
        />
      )}
    </Modal>
  );
}

/** OK1: zona operatori — doimiy biriktirish, muddatli vaqtincha oʻtkazish va tarix (faqat qoʻshiladi). */
function AssignDialog({ zone, onClose }: { zone: SalesZone; onClose: () => void }) {
  const t = useTranslations("salesZones");
  const ops = useZoneOperatorOptions(true);
  const history = useZoneOperators(zone.id);
  const owner = useAssignZoneOwner();
  const temp = useTempZone();
  const cancel = useCancelTempZone();
  const today = todayTashkent();
  const [ownerId, setOwnerId] = useState<string | null>(null);
  const [ownerFrom, setOwnerFrom] = useState(formatIsoDate(today));
  const [tempId, setTempId] = useState<string | null>(null);
  const [tempFrom, setTempFrom] = useState(formatIsoDate(today));
  const [tempTo, setTempTo] = useState("");
  const [tempNote, setTempNote] = useState("");
  const [tempTried, setTempTried] = useState(false);
  const err = describeError(owner.error ?? temp.error ?? cancel.error);
  const options = [
    { value: "none", label: t("op.ownerNone") },
    ...(ops.data ?? []).map((o) => ({ value: String(o.id), label: o.name, sub: o.branch ?? undefined })),
  ];
  const tf = parseUzDate(tempFrom);
  const tt = parseUzDate(tempTo);
  const tempBad = !tempId || !tf || !tt || tt < tf;

  return (
    <Modal
      open
      size="lg"
      onClose={onClose}
      title={t("op.assignT", { name: zone.name })}
      primaryAction={{ label: t("close"), onClick: onClose }}
    >
      <div className="flex flex-col gap-5">
        <section className="flex flex-col gap-3">
          <h3 className="text-table font-semibold">{t("op.owner")}</h3>
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-[1fr_160px_auto] sm:items-end">
            <Select label={t("op.owner")} value={ownerId} onChange={setOwnerId} options={options} />
            <TextField variant="date" label={t("op.ownerFrom")} value={ownerFrom} onChange={setOwnerFrom} placeholder="KK.OO.YYYY" />
            <Button
              loading={owner.isPending}
              disabled={!ownerId || !parseUzDate(ownerFrom)}
              onClick={() =>
                ownerId &&
                owner.mutate(
                  { id: zone.id, employeeId: ownerId === "none" ? null : Number(ownerId), validFrom: parseUzDate(ownerFrom) ?? undefined },
                  { onSuccess: () => (toast({ tone: "success", title: t("op.assigned"), description: zone.name }), setOwnerId(null)) },
                )
              }
            >
              {t("op.ownerSave")}
            </Button>
          </div>
        </section>
        <section className="flex flex-col gap-3 border-t border-border pt-4">
          <h3 className="text-table font-semibold">{t("op.tempT")}</h3>
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-3">
            <Select
              label={t("op.tempEmp")}
              value={tempId}
              onChange={setTempId}
              options={options.filter((o) => o.value !== "none")}
              error={tempTried && !tempId ? t("op.tempReq") : undefined}
            />
            <TextField variant="date" label={t("op.tempFrom")} value={tempFrom} onChange={setTempFrom} placeholder="KK.OO.YYYY" />
            <TextField
              variant="date"
              label={t("op.tempTo")}
              value={tempTo}
              onChange={setTempTo}
              placeholder="KK.OO.YYYY"
              error={tempTried && (!tt || (tf && tt < tf)) ? t("op.tempReq") : undefined}
            />
          </div>
          <div className="flex flex-wrap items-end gap-3">
            <div className="min-w-[260px] flex-1">
              <TextField label={t("op.tempNote")} value={tempNote} onChange={setTempNote} />
            </div>
            <Button
              variant="secondary"
              loading={temp.isPending}
              onClick={() => {
                setTempTried(true);
                if (tempBad || !tempId || !tf || !tt) return;
                temp.mutate(
                  { id: zone.id, employeeId: Number(tempId), validFrom: tf, validTo: tt, note: tempNote.trim() || undefined },
                  {
                    onSuccess: () => (
                      toast({ tone: "success", title: t("op.tempDone"), description: zone.name }),
                      setTempId(null),
                      setTempTo(""),
                      setTempNote(""),
                      setTempTried(false)
                    ),
                  },
                );
              }}
            >
              {t("op.tempSave")}
            </Button>
          </div>
        </section>
        {err.message ? <Alert tone="danger" title={err.message} /> : null}
        <section className="flex flex-col gap-2 border-t border-border pt-4">
          <h3 className="text-table font-semibold">{t("op.history")}</h3>
          {history.error ? (
            <ErrorState error={history.error} onRetry={() => history.refetch()} />
          ) : (history.data ?? []).length === 0 && !history.isPending ? (
            <p className="text-body text-text-secondary">{t("op.historyEmpty")}</p>
          ) : (
            <ul className="divide-y divide-border rounded-card border border-border">
              {(history.data ?? []).map((h) => (
                <li key={h.id} className="flex flex-wrap items-center justify-between gap-2 px-3 py-2 text-body">
                  <span className="flex flex-wrap items-center gap-2">
                    <Badge tone={h.kind === "TEMP" ? "warning" : "neutral"}>
                      {h.kind === "TEMP" ? t("op.kindTEMP") : t("op.kindOWNER")}
                    </Badge>
                    <span className="font-medium">{h.employee ?? t("op.ownerNone")}</span>
                    <span className="tabular-nums text-text-secondary">
                      {formatIsoDate(h.validFrom)}
                      {h.validTo ? ` – ${formatIsoDate(h.validTo)}` : ""}
                    </span>
                    {h.note ? <span className="text-text-secondary">· {h.note}</span> : null}
                    {h.cancelled ? <Badge tone="neutral">{t("op.cancelledTemp")}</Badge> : null}
                  </span>
                  <span className="flex items-center gap-2 text-caption text-text-secondary">
                    {t("op.by", { n: h.createdBy, d: formatDateTime(new Date(h.createdAt)) })}
                    {h.kind === "TEMP" && !h.cancelled ? (
                      <Button
                        variant="tertiary"
                        size="sm"
                        loading={cancel.isPending}
                        onClick={() =>
                          cancel.mutate(
                            { id: zone.id, rowId: h.id },
                            { onSuccess: () => toast({ tone: "success", title: t("op.tempCancelled") }) },
                          )
                        }
                      >
                        {t("op.cancelTemp")}
                      </Button>
                    ) : null}
                  </span>
                </li>
              ))}
            </ul>
          )}
        </section>
      </div>
    </Modal>
  );
}
