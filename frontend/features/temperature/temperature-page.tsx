"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { CircleAlert, CircleCheck, Clock, FileSpreadsheet, Pencil, Plus, Thermometer } from "lucide-react";
import { useTranslations } from "next-intl";
import { useSearchParams } from "next/navigation";
import { useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { DayField } from "@/components/ui/day-field";
import { Modal } from "@/components/ui/modal";
import { Select } from "@/components/ui/select";
import { EmptyState, ErrorState, ForbiddenState } from "@/components/ui/system-states";
import { Table, type TableColumn } from "@/components/ui/table";
import { Tabs } from "@/components/ui/tabs";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { can } from "@/features/auth/can";
import { ensureCsrf, useMe } from "@/features/auth/session";
import { useFeature } from "@/features/auth/use-feature";
import { describeError } from "@/features/setup/form-error";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { cn } from "@/lib/cn";
import { formatDate, formatDateTime, formatTime } from "@/lib/format";
import { exportHref, formatDegrees, outside, parseTenths, rangeLabel } from "./temperature-model";
import { downloadFile } from "@/lib/files";

type Point = components["schemas"]["TempPoint"];
type Reading = components["schemas"]["TempReading"];

const day = (iso: string) => formatDate(new Date(`${iso}T00:00:00+05:00`));

/** TK-5: Harorat jurnali (GDP) — sovutkich va xonalar, kuniga 2 marta oʻlchov («Yangi imkoniyatlar», `temp.log` / `temp.manage`). */
export function TemperaturePage() {
  const t = useTranslations("temperature");
  const me = useMe();
  const v2 = useFeature("new_features");
  const params = useSearchParams();
  const fromUrl = Number(params.get("warehouseId")) || null;
  const canLog = !!me.data && can(me.data, "temp.log");
  const canManage = !!me.data && can(me.data, "temp.manage");
  const allowed = v2 && (canLog || canManage);
  const [picked, setPicked] = useState<number | null>(fromUrl);
  const [tab, setTab] = useState<"today" | "journal">("today");
  const [editing, setEditing] = useState<Point | "new" | null>(null);

  const points = useQuery({
    queryKey: ["temperature-points", picked],
    enabled: allowed,
    queryFn: () => unwrap(api.GET("/api/temperature/points", { params: { query: { warehouseId: picked ?? undefined } } })),
  });

  if (me.data && !allowed) return <ForbiddenState />;

  const data = points.data;
  const warehouseId = data?.warehouseId ?? null;
  const active = (data?.points ?? []).filter((p) => p.active);
  const firstDue = active.find((p) => p.due)?.id ?? null;

  return (
    <>
      <div className="mb-4 flex flex-wrap items-start gap-3">
        <div className="min-w-0 flex-1">
          <h1 className="text-page-title">{t("title")}</h1>
          <p className="mt-1 text-[13px] text-text-secondary">{t("lead")}</p>
        </div>
        {canManage && warehouseId != null ? (
          <Button variant="secondary" icon={Plus} onClick={() => setEditing("new")}>
            {t("addPoint")}
          </Button>
        ) : null}
      </div>

      {data && data.warehouses.length > 1 ? (
        <div className="mb-4 max-w-90">
          <Select
            label={t("warehouse")}
            value={warehouseId == null ? null : String(warehouseId)}
            onChange={(v) => setPicked(v ? Number(v) : null)}
            options={data.warehouses.map((w) => ({ value: String(w.id), label: w.name, sub: w.branchName }))}
          />
        </div>
      ) : null}

      {canLog ? (
        <div className="mb-4">
          <Tabs
            aria-label={t("title")}
            value={tab}
            onChange={(k) => setTab(k === "journal" ? "journal" : "today")}
            items={[
              { key: "today", label: t("tabToday"), alert: data?.due ?? 0 },
              { key: "journal", label: t("tabJournal") },
            ]}
          />
        </div>
      ) : null}

      {points.isError ? (
        <Card>
          <ErrorState error={points.error} onRetry={() => void points.refetch()} />
        </Card>
      ) : tab === "journal" && warehouseId != null ? (
        <Journal warehouseId={warehouseId} />
      ) : (
        <>
          {data && data.missedMorning > 0 ? (
            <div className="mb-4">
              <Alert tone="warning" title={t("missedMorning", { n: data.missedMorning })} />
            </div>
          ) : null}
          {points.isLoading ? (
            <Card>
              <p className="text-text-secondary">{t("loading")}</p>
            </Card>
          ) : !data || warehouseId == null ? (
            <Card>
              <EmptyState icon={Thermometer} title={t("noWarehouse")} description={t("noWarehouseText")} />
            </Card>
          ) : data.points.length === 0 ? (
            <Card>
              <EmptyState
                icon={Thermometer}
                title={t("emptyTitle")}
                description={t("emptyText")}
                action={
                  canManage ? (
                    <Button icon={Plus} onClick={() => setEditing("new")}>
                      {t("addPoint")}
                    </Button>
                  ) : null
                }
              />
            </Card>
          ) : (
            <div className="grid gap-4 md:grid-cols-2 2xl:grid-cols-3">
              {data.points.map((p) => (
                <PointCard
                  key={p.id}
                  point={p}
                  slot={data.slot}
                  primary={p.id === firstDue}
                  canLog={canLog}
                  canManage={canManage}
                  onEdit={() => setEditing(p)}
                />
              ))}
            </div>
          )}
        </>
      )}

      {editing && warehouseId != null ? (
        <PointModal point={editing === "new" ? null : editing} warehouseId={warehouseId} onClose={() => setEditing(null)} />
      ) : null}
    </>
  );
}

function PointCard({
  point,
  slot,
  primary,
  canLog,
  canManage,
  onEdit,
}: {
  point: Point;
  slot: string;
  primary: boolean;
  canLog: boolean;
  canManage: boolean;
  onEdit: () => void;
}) {
  const t = useTranslations("temperature");
  const qc = useQueryClient();
  const [value, setValue] = useState("");
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [alarm, setAlarm] = useState<string | null>(null);
  const done = (point.morning ? 1 : 0) + (point.afternoon ? 1 : 0);

  async function submit() {
    const tenths = parseTenths(value);
    if (tenths == null) {
      setError(t("valueInvalid"));
      return;
    }
    setError(null);
    if (outside(tenths, point.minC, point.maxC)) {
      setAlarm(value);
      return;
    }
    setSaving(true);
    try {
      await ensureCsrf();
      await unwrap(api.POST("/api/temperature/points/{id}/readings", { params: { path: { id: point.id } }, body: { valueC: value } }));
      await qc.invalidateQueries({ queryKey: ["temperature-points"] });
      await qc.invalidateQueries({ queryKey: ["temperature-readings"] });
      toast({ tone: "success", title: t("saved", { name: point.name, value: formatDegrees(String(tenths / 10)) }) });
      setValue("");
    } catch (e) {
      setError(describeError(e).message ?? Object.values(describeError(e).fields)[0] ?? null);
    } finally {
      setSaving(false);
    }
  }

  return (
    <Card
      title={point.name}
      actions={
        <div className="flex items-center gap-2">
          <Badge tone="neutral">{rangeLabel(point.minC, point.maxC)}</Badge>
          {canManage ? (
            <Button variant="icon" size="sm" icon={Pencil} aria-label={t("editPoint", { name: point.name })} onClick={onEdit} />
          ) : null}
        </div>
      }
    >
      {!point.active ? (
        <Badge tone="neutral">{t("inactive")}</Badge>
      ) : (
        <div className="mb-3 flex items-center gap-2">
          <Badge tone={point.due ? "warning" : "success"} icon={point.due ? Clock : CircleCheck}>
            {t("todayCount", { n: done })}
          </Badge>
          <span className="text-caption text-text-secondary">
            {point.due ? t(slot === "MORNING" ? "dueMorning" : "dueAfternoon") : t("upToDate")}
          </span>
        </div>
      )}

      {point.today.length > 0 ? (
        <ul className="mb-3 flex flex-col divide-y divide-border">
          {point.today.map((r) => (
            <li key={r.id} className="flex items-center gap-3 py-1.5">
              <span className="w-12 text-caption text-text-secondary tabular-nums">{formatTime(new Date(r.measuredAt))}</span>
              <span className={cn("w-16 font-medium tabular-nums", r.outOfRange && "text-danger")}>{formatDegrees(r.valueC)} °C</span>
              <Badge tone={r.outOfRange ? "danger" : "success"} icon={r.outOfRange ? CircleAlert : CircleCheck}>
                {r.outOfRange ? t("out") : t("ok")}
              </Badge>
              <span className="min-w-0 flex-1 truncate text-right text-caption text-text-secondary">{r.by}</span>
            </li>
          ))}
        </ul>
      ) : null}

      {canLog && point.active ? (
        <div className="flex items-end gap-2">
          <div className="min-w-0 flex-1">
            <TextField
              label={t("valueLabel")}
              value={value}
              onChange={(v) => {
                setValue(v);
                setError(null);
              }}
              inputMode="decimal"
              suffix="°C"
              placeholder={t("valueHint")}
              error={error ?? undefined}
              onKeyDown={(e) => {
                if (e.key === "Enter") void submit();
              }}
            />
          </div>
          <Button
            variant={primary ? "primary" : "secondary"}
            loading={saving}
            onClick={() => void submit()}
            className={error ? "mb-5" : undefined}
          >
            {t("record")}
          </Button>
        </div>
      ) : null}

      {alarm != null ? (
        <AlarmModal
          point={point}
          value={alarm}
          onClose={() => setAlarm(null)}
          onSaved={() => {
            setAlarm(null);
            setValue("");
          }}
        />
      ) : null}
    </Card>
  );
}

/** Meʼyordan tashqarida: sabab va chora majburiy (dizayn: «Direktor va ombor mudiriga xabar ketdi. Sabab va chora yozilishi shart»). */
function AlarmModal({ point, value, onClose, onSaved }: { point: Point; value: string; onClose: () => void; onSaved: () => void }) {
  const t = useTranslations("temperature");
  const qc = useQueryClient();
  const [reason, setReason] = useState("");
  const [action, setAction] = useState("");
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [touched, setTouched] = useState(false);
  const err = describeError(error);
  const shown = formatDegrees(String((parseTenths(value) ?? 0) / 10));

  async function save() {
    setTouched(true);
    if (!reason.trim() || !action.trim()) return;
    setSaving(true);
    setError(null);
    try {
      await ensureCsrf();
      await unwrap(
        api.POST("/api/temperature/points/{id}/readings", {
          params: { path: { id: point.id } },
          body: { valueC: value, reason: reason.trim(), action: action.trim() },
        }),
      );
      await qc.invalidateQueries({ queryKey: ["temperature-points"] });
      await qc.invalidateQueries({ queryKey: ["temperature-readings"] });
      toast({ tone: "warning", title: t("savedOut", { name: point.name, value: shown }), description: t("notified") });
      onSaved();
    } catch (e) {
      setError(e);
    } finally {
      setSaving(false);
    }
  }

  const area = (label: string, hint: string, v: string, set: (s: string) => void, field: "reason" | "action") => {
    const fieldErr = err.fields[field] ?? (touched && !v.trim() ? t("required") : null);
    return (
      <label className="flex flex-col gap-1.5">
        <span className="text-caption font-medium">{label}</span>
        <textarea
          value={v}
          onChange={(e) => set(e.target.value)}
          rows={2}
          maxLength={300}
          placeholder={hint}
          aria-invalid={!!fieldErr}
          className={cn(
            "resize-y rounded-control border bg-surface px-3 py-[7px] text-body outline-none focus:border-primary",
            fieldErr ? "border-danger" : "border-border",
          )}
        />
        {fieldErr ? <span className="text-caption text-danger">{fieldErr}</span> : null}
      </label>
    );
  };

  return (
    <Modal
      open
      onClose={onClose}
      tone="danger"
      title={t("alarmTitle", { name: point.name, value: shown })}
      primaryAction={{ label: t("record"), onClick: () => void save(), loading: saving }}
    >
      <div className="flex flex-col gap-4">
        <Alert tone="danger" title={t("alarmText", { range: rangeLabel(point.minC, point.maxC) })} />
        {err.message ? <Alert tone="danger" title={err.message} /> : null}
        {area(t("reason"), t("reasonHint"), reason, setReason, "reason")}
        {area(t("action"), t("actionHint"), action, setAction, "action")}
      </div>
    </Modal>
  );
}

function PointModal({ point, warehouseId, onClose }: { point: Point | null; warehouseId: number; onClose: () => void }) {
  const t = useTranslations("temperature");
  const qc = useQueryClient();
  const [name, setName] = useState(point?.name ?? "");
  const [minC, setMin] = useState(point ? point.minC.replace(".", ",") : "2");
  const [maxC, setMax] = useState(point ? point.maxC.replace(".", ",") : "8");
  const [active, setActive] = useState(point?.active ?? true);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const err = describeError(error);

  async function save() {
    setSaving(true);
    setError(null);
    try {
      await ensureCsrf();
      const body = { warehouseId, name: name.trim(), minC, maxC, active };
      if (point) {
        await unwrap(api.PUT("/api/temperature/points/{id}", { params: { path: { id: point.id } }, body }));
      } else {
        await unwrap(api.POST("/api/temperature/points", { body }));
      }
      await qc.invalidateQueries({ queryKey: ["temperature-points"] });
      toast({ tone: "success", title: t("pointSaved", { name: name.trim() }) });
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
      title={point ? t("editPoint", { name: point.name }) : t("addPoint")}
      primaryAction={{ label: t("savePoint"), onClick: () => void save(), loading: saving }}
    >
      <div className="flex flex-col gap-4">
        {err.message ? <Alert tone="danger" title={err.message} /> : null}
        <TextField
          label={t("pointName")}
          value={name}
          onChange={setName}
          placeholder={t("pointNameHint")}
          maxLength={80}
          error={err.fields.name}
        />
        <div className="grid grid-cols-2 gap-3">
          <TextField label={t("minC")} value={minC} onChange={setMin} inputMode="decimal" suffix="°C" error={err.fields.minC} />
          <TextField label={t("maxC")} value={maxC} onChange={setMax} inputMode="decimal" suffix="°C" error={err.fields.maxC} />
        </div>
        <p className="text-caption text-text-secondary">{t("rangeHint")}</p>
        {point ? (
          <label className="flex items-center gap-2">
            <input type="checkbox" checked={active} onChange={(e) => setActive(e.target.checked)} className="size-4 accent-primary" />
            <span>{t("activeLabel")}</span>
          </label>
        ) : null}
      </div>
    </Modal>
  );
}

function Journal({ warehouseId }: { warehouseId: number }) {
  const t = useTranslations("temperature");
  const [from, setFrom] = useState<string | null>(null);
  const [to, setTo] = useState<string | null>(null);
  const journal = useQuery({
    queryKey: ["temperature-readings", warehouseId, from, to],
    queryFn: () =>
      unwrap(api.GET("/api/temperature/readings", { params: { query: { warehouseId, from: from ?? undefined, to: to ?? undefined } } })),
  });
  const rows = journal.data?.rows ?? [];
  const cols: TableColumn<Reading>[] = [
    { key: "measuredAt", title: t("col.when"), render: (r) => formatDateTime(new Date(r.measuredAt)) },
    { key: "point", title: t("col.point"), wrap: true },
    {
      key: "valueC",
      title: t("col.value"),
      align: "right",
      render: (r) => <span className={cn("tabular-nums", r.outOfRange && "font-medium text-danger")}>{formatDegrees(r.valueC)} °C</span>,
    },
    { key: "range", title: t("col.range"), hideBelow: "xl", render: (r) => rangeLabel(r.minC, r.maxC) },
    {
      key: "status",
      title: t("col.status"),
      render: (r) => (
        <Badge tone={r.outOfRange ? "danger" : "success"} icon={r.outOfRange ? CircleAlert : CircleCheck}>
          {r.outOfRange ? t("out") : t("ok")}
        </Badge>
      ),
    },
    {
      key: "reason",
      title: t("col.reason"),
      wrap: true,
      render: (r) =>
        r.outOfRange ? (
          <div className="flex flex-col gap-0.5">
            <span>{r.reason}</span>
            <span className="text-caption text-text-secondary">{t("actionShort", { action: r.action ?? "" })}</span>
          </div>
        ) : (
          <span className="text-text-secondary">—</span>
        ),
    },
    { key: "by", title: t("col.by"), hideBelow: "2xl" },
  ];

  return (
    <Card
      title={
        journal.data
          ? t("journalTitle", { from: day(journal.data.from), to: day(journal.data.to), n: rows.length, bad: journal.data.outOfRange })
          : t("tabJournal")
      }
      actions={
        <Button
          variant="secondary"
          size="sm"
          icon={FileSpreadsheet}
          onClick={() => void downloadFile(exportHref(warehouseId, from ?? journal.data?.from ?? null, to ?? journal.data?.to ?? null))}
        >
          {t("excel")}
        </Button>
      }
      flush
    >
      <div className="flex flex-wrap gap-3 border-b border-border px-5 py-3">
        <div className="w-44">
          <DayField label={t("from")} value={from ?? journal.data?.from ?? null} onApply={setFrom} invalid={t("dateInvalid")} />
        </div>
        <div className="w-44">
          <DayField label={t("to")} value={to ?? journal.data?.to ?? null} onApply={setTo} invalid={t("dateInvalid")} />
        </div>
      </div>
      {journal.data?.truncated ? (
        <div className="px-5 pt-3">
          <Alert tone="warning" title={t("truncated", { n: rows.length })} />
        </div>
      ) : null}
      {journal.isError ? (
        <ErrorState error={journal.error} onRetry={() => void journal.refetch()} />
      ) : (
        <Table
          caption={t("tabJournal")}
          columns={cols}
          rows={rows}
          rowKey={(r) => String(r.id)}
          loading={journal.isLoading}
          emptyState={<EmptyState icon={Thermometer} title={t("journalEmpty")} description={t("journalEmptyText")} />}
        />
      )}
    </Card>
  );
}
