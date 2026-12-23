"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Alert } from "@/components/ui/alert";
import { DayField } from "@/components/ui/day-field";
import { Modal } from "@/components/ui/modal";
import { Select } from "@/components/ui/select";
import { TextField, parseAmount } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { ensureCsrf } from "@/features/auth/session";
import { describeError } from "@/features/setup/form-error";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import type { AssetRow } from "./assets-model";

type Branch = components["schemas"]["AssetBranch"];

/** Barcha inventar soʻrovlarini yangilash (roʻyxat, karta, xodimdagi buyumlar). */
export async function refreshAssets(qc: ReturnType<typeof useQueryClient>) {
  await Promise.all([
    qc.invalidateQueries({ queryKey: ["assets"] }),
    qc.invalidateQueries({ queryKey: ["asset"] }),
    qc.invalidateQueries({ queryKey: ["assets-employee"] }),
  ]);
}

export function AssetFormModal({
  asset,
  branches,
  defaultBranchId,
  categories,
  onClose,
  onSaved,
}: {
  asset: AssetRow | null;
  branches: Branch[];
  defaultBranchId: number | null;
  categories: string[];
  onClose: () => void;
  onSaved: (id: number) => void;
}) {
  const t = useTranslations("assets");
  const qc = useQueryClient();
  const [invNumber, setNumber] = useState(asset?.invNumber ?? "");
  const [name, setName] = useState(asset?.name ?? "");
  const [category, setCategory] = useState(asset?.category ?? "");
  const [cost, setCost] = useState(asset?.cost ?? "");
  const [purchasedOn, setPurchased] = useState<string | null>(asset?.purchasedOn ?? null);
  const [branchId, setBranchId] = useState<string | null>(
    asset ? String(asset.branchId) : defaultBranchId != null ? String(defaultBranchId) : null,
  );
  const [room, setRoom] = useState(asset?.room ?? "");
  const [note, setNote] = useState(asset?.note ?? "");
  const [touched, setTouched] = useState(false);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const err = describeError(error);
  const req = (v: string | null) => (touched && !v?.trim() ? t("form.required") : undefined);

  async function save() {
    setTouched(true);
    const amount = parseAmount(cost);
    if (!invNumber.trim() || !name.trim() || !category.trim() || !cost.trim() || !branchId || !amount || amount.startsWith("-")) return;
    setSaving(true);
    setError(null);
    try {
      await ensureCsrf();
      const body = {
        invNumber: invNumber.trim(),
        name: name.trim(),
        category: category.trim(),
        cost: amount,
        purchasedOn: purchasedOn ?? undefined,
        branchId: Number(branchId),
        room: room.trim() || undefined,
        note: note.trim() || undefined,
        version: asset?.version,
      };
      const r = asset
        ? await unwrap(api.PUT("/api/assets/{id}", { params: { path: { id: asset.id } }, body }))
        : await unwrap(api.POST("/api/assets", { body }));
      await refreshAssets(qc);
      toast({ tone: "success", title: t("form.saved", { name: r.asset.name }) });
      onSaved(r.asset.id);
      onClose();
    } catch (e) {
      setError(e);
    } finally {
      setSaving(false);
    }
  }

  return (
    <Modal
      open
      onClose={onClose}
      size="md"
      title={asset ? t("form.editTitle", { number: asset.invNumber }) : t("form.newTitle")}
      primaryAction={{ label: t("form.save"), onClick: () => void save(), loading: saving }}
    >
      <div className="flex flex-col gap-4">
        {err.message ? <Alert tone="danger" title={err.message} /> : null}
        <div className="grid gap-3 sm:grid-cols-2">
          <TextField
            label={t("form.number")}
            value={invNumber}
            onChange={setNumber}
            placeholder={t("form.numberHint")}
            maxLength={40}
            required
            error={err.fields.invNumber ?? req(invNumber)}
          />
          <TextField
            label={t("form.category")}
            value={category}
            onChange={setCategory}
            placeholder={t("form.categoryHint")}
            maxLength={80}
            required
            list="asset-categories"
            error={err.fields.category ?? req(category)}
          />
        </div>
        <datalist id="asset-categories">
          {categories.map((c) => (
            <option key={c} value={c} />
          ))}
        </datalist>
        <TextField
          label={t("form.name")}
          value={name}
          onChange={setName}
          placeholder={t("form.nameHint")}
          maxLength={200}
          required
          error={err.fields.name ?? req(name)}
        />
        <div className="grid gap-3 sm:grid-cols-2">
          <TextField
            label={t("form.cost")}
            variant="amount"
            value={cost}
            onChange={setCost}
            suffix="soʻm"
            required
            error={
              err.fields.cost ??
              req(cost) ??
              (touched && cost.trim() && (parseAmount(cost) ?? "-").startsWith("-") ? t("form.costInvalid") : undefined)
            }
          />
          <DayField label={t("form.purchased")} value={purchasedOn} onApply={setPurchased} invalid={t("form.dateInvalid")} />
        </div>
        <div className="grid gap-3 sm:grid-cols-2">
          <Select
            label={t("form.branch")}
            value={branchId}
            onChange={setBranchId}
            required
            options={branches.map((b) => ({ value: String(b.id), label: b.name }))}
            error={err.fields.branchId ?? req(branchId)}
          />
          <TextField label={t("form.room")} value={room} onChange={setRoom} placeholder={t("form.roomHint")} maxLength={120} />
        </div>
        <TextField label={t("form.note")} value={note} onChange={setNote} maxLength={500} error={err.fields.note} />
      </div>
    </Modal>
  );
}

type Action = "issue" | "return" | "repair" | "back" | "writeOff";

/** Topshirish, qaytarish, holat va hisobdan chiqarish oynalari — bitta shakl, `version` bilan (eskirgan karta — 409). */
export function AssetActionModal({ asset, action, onClose }: { asset: AssetRow; action: Action; onClose: () => void }) {
  const t = useTranslations("assets");
  const qc = useQueryClient();
  const [employee, setEmployee] = useState<string | null>(null);
  const [text, setText] = useState("");
  const [touched, setTouched] = useState(false);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const err = describeError(error);
  const holders = useQuery({
    queryKey: ["asset-holders"],
    enabled: action === "issue",
    queryFn: () => unwrap(api.GET("/api/assets/holders")),
  });
  const path = { params: { path: { id: asset.id } } };
  const note = text.trim() || undefined;

  async function save() {
    setTouched(true);
    if (action === "issue" && !employee) return;
    if (action === "writeOff" && !text.trim()) return;
    setSaving(true);
    setError(null);
    try {
      await ensureCsrf();
      const version = asset.version;
      let done: string;
      if (action === "issue") {
        const r = await unwrap(api.POST("/api/assets/{id}/issue", { ...path, body: { employeeId: Number(employee), note, version } }));
        done = t("issue.done", { name: r.asset.holderName ?? "" });
      } else if (action === "return") {
        await unwrap(api.POST("/api/assets/{id}/return", { ...path, body: { note, version } }));
        done = t("giveBack.done");
      } else if (action === "writeOff") {
        await unwrap(api.POST("/api/assets/{id}/write-off", { ...path, body: { reason: text.trim(), version } }));
        done = t("writeOff.done");
      } else {
        const status = action === "repair" ? "REPAIR" : "IN_USE";
        await unwrap(api.POST("/api/assets/{id}/status", { ...path, body: { status, note, version } }));
        done = t("statusChange.done");
      }
      await refreshAssets(qc);
      toast({ tone: "success", title: done });
      onClose();
    } catch (e) {
      setError(e);
    } finally {
      setSaving(false);
    }
  }

  const title =
    action === "issue"
      ? t("issue.title", { name: asset.name })
      : action === "return"
        ? t("giveBack.title", { name: asset.name })
        : action === "writeOff"
          ? t("writeOff.title", { name: asset.name })
          : t(action === "repair" ? "statusChange.repairTitle" : "statusChange.backTitle", { name: asset.name });
  const submit =
    action === "issue"
      ? t("issue.submit")
      : action === "return"
        ? t("giveBack.submit")
        : action === "writeOff"
          ? t("writeOff.submit")
          : t("statusChange.submit");

  return (
    <Modal
      open
      onClose={onClose}
      tone={action === "writeOff" ? "danger" : "default"}
      title={title}
      primaryAction={{ label: submit, onClick: () => void save(), loading: saving }}
    >
      <div className="flex flex-col gap-4">
        {err.message ? <Alert tone="danger" title={err.message} /> : null}
        {action === "return" ? <p className="text-body">{t("giveBack.text", { holder: asset.holderName ?? "—" })}</p> : null}
        {action === "writeOff" ? <Alert tone="warning" title={t("writeOff.text")} /> : null}
        {action === "issue" ? (
          <Select
            label={t("issue.employee")}
            searchable
            required
            value={employee}
            onChange={setEmployee}
            placeholder={t("issue.employeeHint")}
            loading={holders.isLoading}
            options={(holders.data ?? [])
              .filter((h) => h.id !== asset.holderId)
              .map((h) => ({ value: String(h.id), label: h.fullName, sub: h.branchName ? `${h.roleName} · ${h.branchName}` : h.roleName }))}
            error={err.fields.employeeId ?? (touched && !employee ? t("form.required") : undefined)}
          />
        ) : null}
        {action === "writeOff" ? (
          <TextField
            label={t("writeOff.reason")}
            value={text}
            onChange={setText}
            placeholder={t("writeOff.reasonHint")}
            maxLength={300}
            required
            error={err.fields.reason ?? (touched && !text.trim() ? t("form.required") : undefined)}
          />
        ) : (
          <TextField
            label={t("issue.note")}
            value={text}
            onChange={setText}
            placeholder={action === "issue" ? t("issue.noteHint") : action === "repair" ? t("statusChange.noteHint") : undefined}
            maxLength={300}
            error={err.fields.note}
          />
        )}
      </div>
    </Modal>
  );
}
