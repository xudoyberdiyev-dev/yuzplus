"use client";

import { useTranslations } from "next-intl";
import { useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Modal } from "@/components/ui/modal";
import { Select } from "@/components/ui/select";
import { Checkbox, Radio } from "@/components/ui/selection-controls";
import { toast } from "@/components/ui/toast";
import { useMe } from "@/features/auth/session";
import { useBranches } from "@/features/employees/api";
import { useEmployeeOptions } from "@/features/products/api";
import { useSalesZones } from "@/features/sales-zones/api";
import { formatQuantity } from "@/lib/format";
import { useAssignManagers } from "./api";
import { assignBody, scopesFor, toRequest, type AssignForm } from "./manager-model";
import { NO_MANAGER } from "./overview-model";

/**
 * V2-M2: ommaviy «Masʼul biriktirish» — tanlanganlar / hammasi / filial / savdo zonasi yoki bir xodimning barcha mijozlarini
 * boshqasiga oʻtkazish. Server xodimning filial doirasini oʻzi toraytiradi; natijada oʻzgargan mijozlar soni koʻrsatiladi.
 */
export function ManagerAssignDialog({
  open,
  onClose,
  selectedIds,
  fromOptions,
  onDone,
}: {
  open: boolean;
  onClose: () => void;
  selectedIds: number[];
  /** «Kimdan»: hozir masʼul boʻlgan xodimlar (bloklanganlari ham) — mijozlar roʻyxatidan olinadi. */
  fromOptions: { value: string; label: string; count?: number }[];
  onDone: () => void;
}) {
  const t = useTranslations("counterparties.manager");
  const me = useMe();
  const employees = useEmployeeOptions();
  const branches = useBranches();
  const zones = useSalesZones(null, true, open);
  const assign = useAssignManagers();
  const scopes = scopesFor(selectedIds.length);
  const [f, setF] = useState<AssignForm>({
    scope: scopes[0],
    employeeId: null,
    branchId: null,
    zoneId: null,
    fromEmployeeId: null,
    onlyUnassigned: false,
  });
  const set = (patch: Partial<AssignForm>) => setF((p) => ({ ...p, ...patch }));
  const people = (employees.data ?? []).map((e) => ({ value: String(e.id), label: e.fullName, sub: e.roleName }));
  const visibleBranch = (id: number) => Boolean(me.data?.allBranches) || me.data?.branchId === id;
  const branchOpts = (branches.data ?? [])
    .filter((b) => b.active && visibleBranch(b.id))
    .map((b) => ({ value: String(b.id), label: b.name }));
  const zoneOpts = (zones.data ?? [])
    .filter((z) => visibleBranch(z.branchId))
    .map((z) => ({ value: String(z.id), label: z.name, sub: z.branch }));
  const body = f.employeeId === null ? null : assignBody(f, selectedIds);

  return (
    <Modal
      open={open}
      onClose={onClose}
      title={t("title")}
      size="md"
      primaryAction={{
        label: f.employeeId === NO_MANAGER ? t("remove") : t("assign"),
        loading: assign.isPending,
        disabled: body === null,
        onClick: () => {
          if (!body) return;
          assign.mutate(toRequest(body), {
            onSuccess: (r) => {
              toast({ tone: "success", title: t("done", { count: formatQuantity(r.changed) }) });
              onDone();
            },
          });
        },
      }}
    >
      <div className="flex flex-col gap-4">
        <fieldset className="flex flex-col gap-2">
          <legend className="mb-1 text-label text-text-secondary">{t("scope")}</legend>
          {scopes.map((s) => (
            <Radio
              key={s}
              name="manager-scope"
              value={s}
              checked={f.scope === s}
              label={s === "SELECTED" ? t("scopeSELECTED", { count: formatQuantity(selectedIds.length) }) : t(`scope${s}`)}
              onChange={() => set({ scope: s })}
            />
          ))}
        </fieldset>
        {f.scope === "BRANCH" ? (
          <Select label={t("branch")} searchable value={f.branchId} onChange={(v) => set({ branchId: v })} options={branchOpts} />
        ) : null}
        {f.scope === "ZONE" ? (
          <Select
            label={t("zone")}
            searchable
            value={f.zoneId}
            onChange={(v) => set({ zoneId: v })}
            options={zoneOpts}
            loading={zones.isPending}
          />
        ) : null}
        {f.scope === "FROM_EMPLOYEE" ? (
          <Select
            label={t("from")}
            searchable
            value={f.fromEmployeeId}
            onChange={(v) => set({ fromEmployeeId: v })}
            options={fromOptions.map((o) => ({
              value: o.value,
              label: o.label,
              sub: o.count === undefined ? undefined : formatQuantity(o.count),
            }))}
            hint={t("fromHint")}
          />
        ) : null}
        <Select
          label={f.scope === "FROM_EMPLOYEE" ? t("to") : t("employee")}
          searchable
          value={f.employeeId}
          onChange={(v) => set({ employeeId: v })}
          options={[{ value: NO_MANAGER, label: t("none") }, ...people]}
          loading={employees.isPending}
          hint={t("employeeHint")}
        />
        {f.scope !== "FROM_EMPLOYEE" ? (
          <Checkbox label={t("onlyUnassigned")} checked={f.onlyUnassigned} onChange={(v) => set({ onlyUnassigned: v })} />
        ) : null}
        {assign.error ? (
          <Alert tone="danger" title={t("failed")}>
            {assign.error.message}
          </Alert>
        ) : null}
      </div>
    </Modal>
  );
}
