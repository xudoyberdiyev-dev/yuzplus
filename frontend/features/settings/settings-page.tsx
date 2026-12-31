"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import {
  Activity,
  Archive,
  CalendarClock,
  CircleCheck,
  CircleX,
  Clock,
  Eye,
  FileText,
  History,
  Lock,
  Pencil,
  Percent,
  Plus,
  Printer,
  Send,
  Shield,
  ShoppingCart,
  Sparkles,
  TriangleAlert,
  Wallet,
  Warehouse,
  type LucideIcon,
} from "lucide-react";
import Link from "next/link";
import { useTranslations } from "next-intl";
import { useEffect, useRef, useState } from "react";
import { Badge, type Tone } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Consequences, Modal } from "@/components/ui/modal";
import { Select } from "@/components/ui/select";
import { Checkbox } from "@/components/ui/selection-controls";
import { ErrorState, ForbiddenState, Skeleton } from "@/components/ui/system-states";
import { toast } from "@/components/ui/toast";
import { can } from "@/features/auth/can";
import { ensureCsrf, useMe } from "@/features/auth/session";
import { formatIsoDate, parseUzDate } from "@/features/counterparties/api";
import { describeError } from "@/features/setup/form-error";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { maskUzDate } from "@/lib/date-mask";
import { cn } from "@/lib/cn";
import { formatDate } from "@/lib/format";
import { useBranchList } from "@/features/organization/api";
import { mainBank, requisiteGaps } from "./requisites";
import { moduleShown, useFeature } from "@/features/auth/use-feature";
import { FeaturesSection } from "./features-section";
import { SystemStatusSection } from "./system-status";
import { ScreenKeysSection } from "@/features/tv/screen-keys-section";
import { displaySetting, settingChanges, settingError, vatRateValid, type SettingKind } from "./settings-form";
import { QueueSlaCard } from "@/features/orders/queue-sla";

type View = components["schemas"]["SettingsView"];
type SettingValue = components["schemas"]["SettingValue"];
type SettingKeyName = SettingValue["key"];
type SectionKey = "WH" | "SALES" | "MONEY" | "STAFF" | "TG" | "VAT" | "PRINT" | "DOCS" | "BQ" | "SEC" | "NEW";

const SECTIONS: { key: SectionKey; icon: LucideIcon; scope: "dir" | "sec" | "none" }[] = [
  { key: "WH", icon: Warehouse, scope: "dir" },
  { key: "SALES", icon: ShoppingCart, scope: "dir" },
  { key: "MONEY", icon: Wallet, scope: "dir" },
  // Q12-5 (egasi 12.12.2026): ish vaqti va jarima, Telegram
  { key: "STAFF", icon: Clock, scope: "dir" },
  { key: "TG", icon: Send, scope: "dir" },
  { key: "VAT", icon: Percent, scope: "dir" },
  { key: "PRINT", icon: Printer, scope: "dir" },
  { key: "DOCS", icon: FileText, scope: "none" },
  { key: "BQ", icon: Archive, scope: "none" },
  { key: "SEC", icon: Shield, scope: "sec" },
  // SA0-1 (V2): «Yangi imkoniyatlar» kaliti — standart oʻchiq, faqat Direktor yoqadi
  { key: "NEW", icon: Sparkles, scope: "dir" },
];

const VAT_TONE: Record<components["schemas"]["VatRow"]["status"], [Tone, LucideIcon]> = {
  ACTIVE: ["success", CircleCheck],
  FUTURE: ["info", CalendarClock],
  PAST: ["neutral", History],
};

const KEY = ["settings"];

/** Prototip Settings: chap boʻlimlar, qiymatlar «Oxirgi oʻzgarish» bilan, qoralama → tasdiq oynasi → saqlash (audit). */
export function SettingsPage() {
  const t = useTranslations("settings");
  const me = useMe();
  const qc = useQueryClient();
  const allowed = can(me.data, "settings.view");
  const q = useQuery({ queryKey: KEY, queryFn: () => unwrap(api.GET("/api/settings")), enabled: allowed });
  // Q12-5 «Hozirgi taʼsir»: oxirgi 30 kun hisoblagichlari (xato boʻlsa — izoh shunchaki chiqmaydi)
  const fx = useQuery({
    queryKey: [...KEY, "effects"],
    queryFn: () => unwrap(api.GET("/api/settings/effects")),
    enabled: allowed,
    staleTime: 5 * 60_000,
  });
  const effect = (k: SettingKeyName) => {
    const n = fx.data?.find((e) => e.key === k)?.count;
    return n === undefined ? undefined : t(`fx.${k}` as "fx.pinTries", { n });
  };
  const [sec, setSec] = useState<SectionKey>("WH");
  const newFeatures = useFeature("new_features");
  // MK2: qatʼiy rejim faqat «Yangi imkoniyatlar» (kodlar reyestri) va «Markirovka» moduli yoqilganda ishlaydi
  const strictCodesActive = newFeatures && moduleShown(me.data, "mod_marking");
  const migration = newFeatures && can(me.data, "migration.run");
  const [draft, setDraft] = useState<Partial<Record<SettingKeyName, string>>>({});
  const [confirm, setConfirm] = useState(false);
  const [roMsg, setRoMsg] = useState<string | null>(null);
  const roTimer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
  useEffect(() => () => clearTimeout(roTimer.current), []);

  const onSaved = (d: View, msg: string) => {
    qc.setQueryData(KEY, d);
    void qc.invalidateQueries({ queryKey: ["settings-thresholds"] });
    toast({ tone: "success", title: msg });
  };
  const onFail = (e: unknown) => toast({ tone: "danger", title: t("saveFailed"), description: describeError(e).message ?? undefined });

  const save = useMutation({
    mutationFn: async (values: Record<string, string>) => {
      await ensureCsrf();
      return unwrap(api.PUT("/api/settings", { body: { values } }));
    },
    onSuccess: (d, values) => {
      setDraft({});
      setConfirm(false);
      onSaved(d, t("saved", { n: Object.keys(values).length }));
    },
    onError: onFail,
  });

  if (me.data && !allowed) return <ForbiddenState description={t("forbidden")} />;
  const d = q.data;
  const values = d?.values ?? [];
  const canSec = (scope: "dir" | "sec" | "none") => (scope === "dir" ? !!d?.canEdit : scope === "sec" ? !!d?.canSecurity : false);
  const cur = SECTIONS.find((s) => s.key === sec) ?? SECTIONS[0]!;
  const editable = canSec(cur.scope);
  const changes = settingChanges(
    values.map((v) => ({ key: v.key, kind: v.kind as SettingKind, min: v.min, max: v.max, value: v.value })),
    draft,
  );
  const draftKeys = Object.keys(draft) as SettingKeyName[];
  const hasErr = draftKeys.some((k) => {
    const v = values.find((x) => x.key === k);
    const raw = draft[k];
    return !!v && raw !== undefined && !!settingError(v.kind as SettingKind, v.min, v.max, raw);
  });
  const dirtyBy = (s: SectionKey) => draftKeys.some((k) => values.find((v) => v.key === k)?.section === s);
  const unit = (kind: string) => t(`unit.${kind}` as "unit.DAY");
  const meta = (v: { updatedAt?: string | null; updatedBy?: string | null }) =>
    v.updatedAt ? t("lastChange", { t: formatDate(new Date(v.updatedAt)), n: v.updatedBy ?? t("system") }) : t("defaultVal");
  const showRo = (k: string) => {
    clearTimeout(roTimer.current);
    setRoMsg(k);
    roTimer.current = setTimeout(() => setRoMsg(null), 2600);
  };
  const setVal = (v: SettingValue, raw: string) =>
    setDraft((p) => {
      const n = { ...p, [v.key]: raw };
      if (
        !settingError(v.kind as SettingKind, v.min, v.max, raw) &&
        settingChanges([{ ...v, kind: v.kind as SettingKind }], { [v.key]: raw }).length === 0
      )
        delete n[v.key];
      return n;
    });
  const errText = (v: SettingValue, raw: string) => {
    const e = settingError(v.kind as SettingKind, v.min, v.max, raw);
    if (!e) return null;
    return e.code === "num" ? t("eNum") : e.code === "sum" ? t("eSum") : t("eRange", { a: e.min, b: e.max });
  };

  const rows = values.filter((v) => v.section === sec);

  return (
    <>
      <div className="mb-5">
        <h1 className="text-page-title">{t("title")}</h1>
        <p className="text-body text-text-secondary">{t("subtitle")}</p>
      </div>
      {q.error ? (
        <ErrorState onRetry={() => q.refetch()} />
      ) : (
        <div className={cn("grid items-start gap-4 pb-20", "grid-cols-1 lg:grid-cols-[240px_minmax(0,1fr)]")}>
          <nav
            aria-label={t("title")}
            className="flex gap-1 overflow-x-auto rounded-card border border-border bg-surface p-2 lg:sticky lg:top-0 lg:flex-col lg:gap-0.5"
          >
            {/* Q12-5: «Boshlangʻich qoldiq» (SMARTUP kesish sanasi) — koʻchirish yakunlangach (qulflangach) yashirinadi */}
            {SECTIONS.filter((x) => x.key !== "BQ" || !d?.opening.locked).map(({ key, icon: Icon }) => {
              const on = key === sec;
              return (
                <button
                  key={key}
                  type="button"
                  aria-current={on ? "page" : undefined}
                  onClick={() => setSec(key)}
                  className={cn(
                    "flex h-[38px] flex-none items-center gap-2.5 rounded-lg px-2.5 text-left text-[13px]",
                    on ? "bg-primary-soft font-semibold text-text-primary" : "font-medium text-text-primary hover:bg-background",
                  )}
                >
                  <Icon size={16} strokeWidth={1.5} aria-hidden className={on ? "text-primary" : "text-text-secondary"} />
                  <span className="flex-1 whitespace-nowrap">{t(`sec.${key}`)}</span>
                  {dirtyBy(key) ? <span aria-hidden className="size-1.5 rounded-full bg-warning" /> : null}
                </button>
              );
            })}
          </nav>
          <section className="min-w-0 overflow-hidden rounded-card border border-border bg-surface">
            <header className="flex flex-col gap-0.5 border-b border-border px-6 py-4">
              <h2 className="text-[17px] leading-6 font-semibold">{t(`sec.${sec}`)}</h2>
              {d && cur.scope !== "none" && !editable ? (
                <span className="flex items-center gap-1.5 text-[13px] leading-[18px] text-text-secondary">
                  <Eye size={14} strokeWidth={1.5} aria-hidden />
                  {cur.scope === "sec" ? t("roSec") : t("roDir")}
                </span>
              ) : null}
            </header>
            {!d ? (
              <div className="p-6">
                <Skeleton className="h-40 w-full" />
              </div>
            ) : (
              <>
                {rows.map((v) => {
                  // Q12-5: PIN ikki sozlamasi bitta «PIN himoyasi» qatorida (urinishlar + bloklash vaqti)
                  if (v.key === "pinLockMin") return null;
                  if (v.key === "pinTries") {
                    const lock = rows.find((x) => x.key === "pinLockMin");
                    const field = (x: SettingValue, label: string) => {
                      const has = draft[x.key] !== undefined;
                      const raw = draft[x.key] ?? displaySetting(x.kind as SettingKind, x.value);
                      const err = has ? errText(x, raw) : null;
                      return {
                        key: x.key,
                        label,
                        value: raw,
                        unit: unit(x.kind),
                        wide: false,
                        changed: has && !err,
                        error: err,
                        onChange: (raw2: string) => setVal(x, raw2),
                      };
                    };
                    const fields = lock ? [field(v, t("pinRow.tries")), field(lock, t("pinRow.lock"))] : [field(v, t("pinRow.tries"))];
                    const last = [v, lock]
                      .filter((x): x is SettingValue => !!x && !!x.updatedAt)
                      .sort((a, b) => (b.updatedAt ?? "").localeCompare(a.updatedAt ?? ""))[0];
                    return (
                      <SettingRow
                        key="pin"
                        name={t("pinRow.name")}
                        desc={t("pinRow.desc", { n: v.value, m: lock?.value ?? "—" })}
                        meta={meta(last ?? v)}
                        fields={fields}
                        readOnly={!editable}
                        roMsg={roMsg === "pin" ? (cur.scope === "sec" ? t("roSec") : t("roDir")) : null}
                        onRoClick={() => showRo("pin")}
                        effect={effect("pinTries")}
                      />
                    );
                  }
                  const has = draft[v.key] !== undefined;
                  const raw = draft[v.key] ?? displaySetting(v.kind as SettingKind, v.value);
                  const err = has ? errText(v, raw) : null;
                  const changed = has && !err;
                  const inactive = v.key === "markingStrictCodes" && !strictCodesActive;
                  return (
                    <SettingRow
                      key={v.key}
                      name={t(`cfg.${v.key}.name` as "cfg.pwMin.name")}
                      desc={
                        inactive
                          ? `${t("cfg.markingStrictCodes.desc")} ${t("cfg.markingStrictCodes.inactive")}`
                          : t(`cfg.${v.key}.desc` as "cfg.pwMin.desc")
                      }
                      meta={meta(v)}
                      fields={[
                        {
                          key: v.key,
                          label: t(`cfg.${v.key}.name` as "cfg.pwMin.name"),
                          value: raw,
                          unit: unit(v.kind),
                          wide: v.kind === "SUM" || v.kind === "RSUM",
                          changed,
                          error: err,
                          onChange: (x) => setVal(v, x),
                        },
                      ]}
                      readOnly={!editable || inactive}
                      roMsg={
                        roMsg === v.key
                          ? inactive
                            ? t("cfg.markingStrictCodes.inactive")
                            : cur.scope === "sec"
                              ? t("roSec")
                              : t("roDir")
                          : null
                      }
                      onRoClick={() => showRo(v.key)}
                      effect={effect(v.key)}
                    />
                  );
                })}
                {sec === "SALES" ? <QueueSlaCard /> : null}
                {sec === "TG" ? (
                  <div className="flex flex-wrap items-center justify-between gap-4 border-b border-border px-6 py-4">
                    <div className="flex min-w-0 flex-col gap-1">
                      <span className="text-[14px] font-medium">{t("tgBot.name")}</span>
                      <span className="text-[13px] text-text-secondary">{t("tgBot.desc", { n: d.telegramLinked })}</span>
                    </div>
                    {d.telegramBot ? (
                      <Badge tone="success" icon={CircleCheck}>
                        {t("tgBot.on")}
                      </Badge>
                    ) : (
                      <Badge tone="neutral" icon={CircleX}>
                        {t("tgBot.off")}
                      </Badge>
                    )}
                  </div>
                ) : null}
                {sec === "TG" ? <TelegramReportCard canEdit={d.canEdit} onFail={onFail} /> : null}
                {sec === "VAT" ? <VatSection view={d} onSaved={onSaved} onFail={onFail} /> : null}
                {sec === "PRINT" ? <PrintSection view={d} onSaved={onSaved} onFail={onFail} onRo={() => showRo("print")} /> : null}
                {sec === "DOCS" ? <DocsSection view={d} /> : null}
                {sec === "SEC" && d.canSecurity ? <SystemStatusSection /> : null}
                {/* TVM-2: televizor ekranlari kalitlari — «Yangi imkoniyatlar» ortida */}
                {sec === "SEC" && d.canSecurity && newFeatures ? <ScreenKeysSection /> : null}
                {sec === "NEW" ? <FeaturesSection canEdit={d.canEdit} /> : null}
                {sec === "BQ" ? (
                  <SettingRow
                    name={t("cfg.bqCut.name")}
                    desc={d.opening.locked ? t("bqLocked") : d.opening.cutoffDate ? t("cfg.bqCut.desc") : t("bqNone")}
                    meta={t("defaultVal")}
                    fields={[
                      {
                        key: "bq",
                        label: t("cfg.bqCut.name"),
                        value: formatIsoDate(d.opening.cutoffDate) || "—",
                        unit: unit("DATE"),
                        wide: true,
                        changed: false,
                        error: null,
                        onChange: () => undefined,
                      },
                    ]}
                    readOnly
                    roMsg={roMsg === "bq" && d.opening.locked ? t("bqLockedShort") : null}
                    onRoClick={() => showRo("bq")}
                  />
                ) : null}
                {sec === "BQ" && migration ? (
                  <div className="flex flex-wrap items-center justify-between gap-4 border-b border-border px-6 py-4">
                    <div className="flex min-w-0 flex-[1_1_320px] flex-col gap-0.5">
                      <span className="text-body font-medium">{t("migration.name")}</span>
                      <span className="text-[13px] leading-[18px] text-pretty text-text-secondary">{t("migration.desc")}</span>
                    </div>
                    <Link href="/settings/migration" className="inline-flex items-center gap-1 text-link hover:underline">
                      {t("migration.open")}
                    </Link>
                  </div>
                ) : null}
              </>
            )}
          </section>
        </div>
      )}
      {draftKeys.length > 0 ? (
        <div className="sticky bottom-0 z-10 -mx-6 -mb-6 flex h-16 items-center justify-end gap-3 border-t border-border bg-surface px-6">
          <span className="mr-auto flex items-center gap-2 text-[13px] text-warning">
            <span aria-hidden className="size-1.5 rounded-full bg-warning" />
            {t("nChanges", { n: draftKeys.length })}
          </span>
          <Button variant="secondary" onClick={() => setDraft({})}>
            {t("cancel")}
          </Button>
          <Button
            onClick={() => {
              if (hasErr) return;
              if (changes.length === 0) return setDraft({});
              setConfirm(true);
            }}
          >
            {t("save")}
          </Button>
        </div>
      ) : null}
      <Modal
        open={confirm}
        onClose={() => setConfirm(false)}
        title={t("saveTitle", { n: changes.length })}
        primaryAction={{
          label: t("save"),
          loading: save.isPending,
          onClick: () => save.mutate(Object.fromEntries(changes.map((c) => [c.key, c.to]))),
        }}
        secondaryAction={{ label: t("cancel"), onClick: () => setConfirm(false) }}
      >
        <p className="text-body text-text-secondary">{t("saveText", { n: d?.pendingOrders ?? 0 })}</p>
        <Consequences
          items={changes.map((c) => {
            const v = values.find((x) => x.key === c.key)!;
            const u = unit(v.kind);
            return t("line", {
              l: t(`cfg.${c.key}.name` as "cfg.pwMin.name"),
              a: `${displaySetting(v.kind as SettingKind, c.from)} ${u}`,
              b: `${displaySetting(v.kind as SettingKind, c.to)} ${u}`,
            });
          })}
        />
      </Modal>
    </>
  );
}

type RowField = {
  key: string;
  label: string;
  value: string;
  unit: string;
  wide: boolean;
  changed: boolean;
  error: string | null;
  onChange: (v: string) => void;
};

function SettingRow({
  name,
  desc,
  meta,
  fields,
  readOnly,
  roMsg,
  onRoClick,
  effect,
}: {
  name: string;
  desc: string;
  meta: string;
  fields: RowField[];
  readOnly: boolean;
  roMsg: string | null;
  onRoClick: () => void;
  effect?: string;
}) {
  const multi = fields.length > 1;
  return (
    <div
      className={cn(
        "flex flex-wrap items-start justify-between gap-6 border-b border-border px-6 py-4 transition-colors duration-150",
        fields.some((f) => f.changed) ? "bg-primary-soft" : "bg-surface",
      )}
    >
      <div className="flex min-w-0 flex-[1_1_320px] flex-col gap-0.5">
        <span className="text-body font-medium">{name}</span>
        <span className="text-[13px] leading-[18px] text-pretty text-text-secondary">{desc}</span>
        {effect ? (
          <span className="mt-1 flex items-center gap-1.5 text-[12px] leading-4 text-text-primary">
            <Activity size={13} strokeWidth={1.5} aria-hidden className="flex-none text-primary" />
            {effect}
          </span>
        ) : null}
        <span className="mt-1 text-[12px] leading-4 text-text-secondary">{meta}</span>
      </div>
      <div className="flex flex-none flex-col items-end gap-2">
        {fields.map((f) => (
          <div key={f.key} className="flex flex-col items-end gap-1">
            {multi ? <span className="text-[12px] leading-4 text-text-secondary">{f.label}</span> : null}
            <div
              onClick={readOnly ? onRoClick : undefined}
              className={cn(
                "flex h-[34px] items-center overflow-hidden rounded-lg border",
                f.wide ? "w-[220px]" : "w-[150px]",
                f.error ? "border-danger" : f.changed ? "border-primary" : "border-border",
                readOnly ? "bg-background" : "bg-surface",
              )}
            >
              {readOnly ? <Lock size={14} strokeWidth={1.5} aria-hidden className="ml-2.5 text-text-secondary" /> : null}
              <input
                value={f.value}
                readOnly={readOnly}
                inputMode="numeric"
                aria-label={f.label}
                aria-invalid={f.error ? true : undefined}
                onChange={(e) => f.onChange(e.target.value)}
                className={cn(
                  "h-full min-w-0 flex-1 border-0 bg-transparent px-2.5 text-right text-body tabular-nums outline-none",
                  readOnly ? "cursor-not-allowed text-text-secondary" : "text-text-primary",
                )}
              />
              <span className="flex h-full flex-none items-center border-l border-border bg-background px-2.5 text-[13px] text-text-secondary">
                {f.unit}
              </span>
            </div>
            {f.error ? <span className="text-[12px] leading-4 text-danger">{f.error}</span> : null}
          </div>
        ))}
        {roMsg ? <span className="text-[12px] leading-4 text-warning">{roMsg}</span> : null}
      </div>
    </div>
  );
}

function VatSection({ view, onSaved, onFail }: { view: View; onSaved: (d: View, msg: string) => void; onFail: (e: unknown) => void }) {
  const t = useTranslations("settings");
  const [rate, setRate] = useState("");
  const [from, setFrom] = useState("");
  const [tried, setTried] = useState(false);
  const add = useMutation({
    mutationFn: async (body: { rate: string; validFrom: string }) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/settings/vat", { body }));
    },
    onSuccess: (d, b) => {
      setRate("");
      setFrom("");
      setTried(false);
      onSaved(d, t("vatAdded", { r: b.rate.replace(".", ","), d: formatIsoDate(b.validFrom) }));
    },
    onError: onFail,
  });
  const iso = parseUzDate(from);
  const today = new Date().toLocaleDateString("sv-SE", { timeZone: "Asia/Tashkent" });
  const err = !tried
    ? null
    : !vatRateValid(rate)
      ? t("eRange", { a: 0, b: 100 })
      : !iso
        ? t("eDate")
        : iso <= today
          ? t("eFuture")
          : view.vatHistory.some((v) => v.validFrom === iso)
            ? t("eDupDate")
            : null;
  return (
    <div className="flex flex-col gap-3 border-b border-border px-6 py-4">
      <span className="text-[13px] leading-[18px] font-semibold">{t("vatHist")}</span>
      <div className="overflow-hidden rounded-lg border border-border">
        <div className="grid grid-cols-[100px_150px_minmax(0,1fr)_110px] gap-3 border-b border-border bg-table-header px-3 py-2 text-[12px] font-medium text-text-secondary">
          <span>{t("vatRate")}</span>
          <span>{t("vatFrom")}</span>
          <span>{t("vatWho")}</span>
          <span>{t("status")}</span>
        </div>
        {view.vatHistory.map((v) => (
          <div
            key={v.id}
            className="grid grid-cols-[100px_150px_minmax(0,1fr)_110px] items-center gap-3 border-b border-border px-3 py-2 text-[13px] last:border-b-0"
          >
            <span className="font-medium">{v.rate.replace(".", ",")}%</span>
            <span className="font-mono text-[12.5px]">{formatIsoDate(v.validFrom)}</span>
            <span className="text-text-secondary">{v.createdBy ?? t("system")}</span>
            <span>
              <Badge tone={VAT_TONE[v.status][0]} icon={VAT_TONE[v.status][1]}>
                {t(`vatSt.${v.status}`)}
              </Badge>
            </span>
          </div>
        ))}
      </div>
      {view.canEdit ? (
        <>
          <div className="flex flex-wrap items-end gap-2">
            <label className="flex flex-col gap-1">
              <span className="text-[12px] font-medium">{t("vatNewRate")}</span>
              <span className="flex h-[34px] w-[120px] items-center overflow-hidden rounded-lg border border-border">
                <input
                  value={rate}
                  inputMode="decimal"
                  onChange={(e) => setRate(e.target.value)}
                  className="h-full min-w-0 flex-1 border-0 bg-transparent px-2.5 text-right text-body outline-none"
                />
                <span className="px-2.5 text-[13px] text-text-secondary">%</span>
              </span>
            </label>
            <label className="flex flex-col gap-1">
              <span className="text-[12px] font-medium">{t("vatFrom")}</span>
              <input
                value={from}
                placeholder="01.01.2027"
                inputMode="numeric"
                onChange={(e) => setFrom(maskUzDate(e.target.value, from))}
                className={cn(
                  "h-[34px] w-[140px] rounded-lg border px-2.5 font-mono text-[13px] outline-none",
                  err ? "border-danger" : "border-border",
                )}
              />
            </label>
            <Button
              variant="secondary"
              icon={Plus}
              loading={add.isPending}
              onClick={() => {
                setTried(true);
                const okIso = parseUzDate(from);
                if (!vatRateValid(rate) || !okIso || okIso <= today || view.vatHistory.some((v) => v.validFrom === okIso)) return;
                add.mutate({ rate: rate.trim().replace(",", "."), validFrom: okIso });
              }}
            >
              {t("vatAdd")}
            </Button>
          </div>
          {err ? <span className="text-[12px] leading-4 text-danger">{err}</span> : null}
          <span className="text-[12px] leading-4 text-text-secondary">{t("vatHint")}</span>
          <VatBulkApply />
        </>
      ) : null}
    </div>
  );
}

/** BG1 N2 (egasi 26.11.2026): amaldagi QQS stavkasini barcha mahsulotlarga qoʻllash — aniq ogohlantirish bilan, audit jurnaliga. */
function VatBulkApply() {
  const t = useTranslations("settings");
  const qc = useQueryClient();
  const [open, setOpen] = useState(false);
  const preview = useQuery({
    queryKey: ["products", "vat-bulk", "preview"],
    queryFn: () => unwrap(api.GET("/api/products/vat-bulk/preview")),
    enabled: open,
    staleTime: 0,
  });
  const apply = useMutation({
    mutationFn: async (rate: string) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/products/vat-bulk", { body: { rate } }));
    },
    onSuccess: (r) => {
      setOpen(false);
      void qc.invalidateQueries({ queryKey: ["products"] });
      toast({ tone: "success", title: t("vatBulkDone", { n: r.changed, r: r.rate.replace(".", ",") }) });
    },
    onError: (e) => {
      void preview.refetch();
      toast({ tone: "danger", title: describeError(e).message ?? t("vatBulkFail") });
    },
  });
  const p = preview.data;
  const rate = p?.rate.replace(".", ",") ?? "";
  return (
    <div className="mt-1 flex flex-wrap items-center gap-3 border-t border-border pt-3">
      <Button variant="secondary" icon={Percent} onClick={() => setOpen(true)}>
        {t("vatBulk")}
      </Button>
      <span className="text-[12px] leading-4 text-text-secondary">{t("vatBulkHint")}</span>
      <Modal
        open={open}
        onClose={() => !apply.isPending && setOpen(false)}
        title={t("vatBulkTitle")}
        primaryAction={{
          label: t("vatBulkGo"),
          loading: apply.isPending,
          disabled: !p || p.affected === 0,
          onClick: () => p && apply.mutate(p.rate),
        }}
      >
        {preview.isError ? (
          <span className="text-danger">{describeError(preview.error).message ?? t("vatBulkFail")}</span>
        ) : !p ? (
          <Skeleton className="h-16" />
        ) : p.affected === 0 ? (
          <span>{t("vatBulkNone", { r: rate })}</span>
        ) : (
          <>
            <span className="font-medium">{t("vatBulkWhat", { n: p.affected, r: rate })}</span>
            <Consequences items={[t("vatBulkExempt", { n: p.exempt }), t("vatBulkPrices"), t("vatBulkDocs"), t("vatBulkAudit")]} />
          </>
        )}
      </Modal>
    </div>
  );
}

function Segmented<T extends string>({
  label,
  options,
  value,
  onPick,
}: {
  label: string;
  options: [T, string][];
  value: T;
  onPick: (v: T) => void;
}) {
  return (
    <div role="tablist" aria-label={label} className="flex h-[34px] gap-0.5 rounded-lg border border-border bg-background p-0.5">
      {options.map(([k, l]) => (
        <button
          key={k}
          type="button"
          role="tab"
          aria-selected={k === value}
          onClick={() => onPick(k)}
          className={cn(
            "h-7 rounded-md px-3 text-[13px] font-medium",
            k === value ? "bg-surface text-text-primary shadow-sm" : "text-text-secondary hover:text-text-primary",
          )}
        >
          {l}
        </button>
      ))}
    </div>
  );
}

function PrintSection({
  view,
  onSaved,
  onFail,
  onRo,
}: {
  view: View;
  onSaved: (d: View, msg: string) => void;
  onFail: (e: unknown) => void;
  onRo: () => void;
}) {
  const t = useTranslations("settings");
  const can = view.canEdit;
  const cfg = useMutation({
    mutationFn: async (body: components["schemas"]["PrintUpdate"]) => {
      await ensureCsrf();
      return unwrap(api.PUT("/api/settings/print", { body }));
    },
    onSuccess: (d) => onSaved(d, t("prSaved")),
    onError: onFail,
  });
  const signer = useMutation({
    mutationFn: async ({ branchId, ...body }: { branchId: number; headId?: number; accountantId?: number }) => {
      await ensureCsrf();
      return unwrap(api.PUT("/api/settings/print/signers/{branchId}", { params: { path: { branchId } }, body }));
    },
    onSuccess: (d) => onSaved(d, t("prSaved")),
    onError: onFail,
  });
  const p = view.print;
  const opts = (list: { id: number; name: string }[]) => [
    { value: "", label: t("auto") },
    ...list.map((e) => ({ value: String(e.id), label: e.name })),
  ];
  return (
    <div className="flex flex-col gap-3 border-b border-border px-6 py-4">
      <span className="text-[13px] leading-[18px] text-text-secondary">{t("prSub")}</span>
      <RequisitesCard />
      <span className="text-[13px] leading-[18px] font-semibold">{t("prSigners")}</span>
      <div className="overflow-hidden rounded-lg border border-border">
        <div className="grid grid-cols-[140px_minmax(0,1fr)_minmax(0,1fr)] gap-3 border-b border-border bg-table-header px-3 py-2 text-[12px] font-medium text-text-secondary">
          <span>{t("branch")}</span>
          <span>{t("head")}</span>
          <span>{t("acc")}</span>
        </div>
        {p.signers.map((b) => (
          <div
            key={b.branchId}
            className="grid grid-cols-[140px_minmax(0,1fr)_minmax(0,1fr)] items-start gap-3 border-b border-border px-3 py-2 text-[13px] last:border-b-0"
          >
            <span className="leading-[34px] font-medium">{b.branchName}</span>
            <div className="flex flex-col gap-0.5">
              <Select
                label={`${b.branchName} · ${t("head")}`}
                size="sm"
                options={opts(b.headOptions)}
                value={b.headId == null ? "" : String(b.headId)}
                disabled={!can}
                onChange={(v) =>
                  signer.mutate({ branchId: b.branchId, headId: v ? Number(v) : undefined, accountantId: b.accountantId ?? undefined })
                }
              />
              <span className="text-[12px] text-text-secondary">{b.autoHead ? t("autoBy", { n: b.autoHead }) : t("autoNone")}</span>
            </div>
            <div className="flex flex-col gap-0.5">
              <Select
                label={`${b.branchName} · ${t("acc")}`}
                size="sm"
                options={opts(b.accountantOptions)}
                value={b.accountantId == null ? "" : String(b.accountantId)}
                disabled={!can}
                onChange={(v) =>
                  signer.mutate({ branchId: b.branchId, headId: b.headId ?? undefined, accountantId: v ? Number(v) : undefined })
                }
              />
              <span className="text-[12px] text-text-secondary">
                {b.autoAccountant ? t("autoBy", { n: b.autoAccountant }) : t("autoNone")}
              </span>
            </div>
          </div>
        ))}
      </div>
      <div className="flex flex-wrap items-center justify-between gap-4 pt-2">
        <div className="flex flex-[1_1_280px] flex-col gap-0.5">
          <span className="text-body font-medium">{t("reprint")}</span>
          <span className="text-[13px] text-text-secondary">{t("reprintD")}</span>
        </div>
        <Segmented
          label={t("reprint")}
          options={[
            ["yes", t("yes")],
            ["no", t("no")],
          ]}
          value={p.reprintMark ? "yes" : "no"}
          onPick={(k) => (can ? cfg.mutate({ reprintMark: k === "yes" }) : onRo())}
        />
      </div>
      <div className="flex flex-wrap items-center justify-between gap-4">
        <span className="text-body font-medium">{t("nakDef")}</span>
        <Segmented
          label={t("nakDef")}
          options={[
            ["PRICE", t("vPrice")],
            ["NOPRICE", t("vNoPrice")],
          ]}
          value={p.invoiceVariant}
          onPick={(k) => (can ? cfg.mutate({ invoiceVariant: k }) : onRo())}
        />
      </div>
    </div>
  );
}

/** Q12-5 (5): Telegram kunlik hisobot — qabul qiluvchilar (Telegram bogʻlagan faol xodimlar), vaqt — yuqoridagi sozlama. */
function TelegramReportCard({ canEdit, onFail }: { canEdit: boolean; onFail: (e: unknown) => void }) {
  const t = useTranslations("settings");
  const qc = useQueryClient();
  const key = [...KEY, "telegram-report"];
  const q = useQuery({ queryKey: key, queryFn: () => unwrap(api.GET("/api/settings/telegram-report")) });
  const [picked, setPicked] = useState<number[] | null>(null);
  const save = useMutation({
    mutationFn: async (employeeIds: number[]) => {
      await ensureCsrf();
      return unwrap(api.PUT("/api/settings/telegram-report", { body: { employeeIds } }));
    },
    onSuccess: (d) => {
      qc.setQueryData(key, d);
      setPicked(null);
      toast({ tone: "success", title: t("tgRep.saved") });
    },
    onError: onFail,
  });
  const d = q.data;
  const server = d ? d.candidates.filter((c) => c.selected).map((c) => c.employeeId) : [];
  const cur = picked ?? server;
  const dirty = picked !== null && (picked.length !== server.length || picked.some((x) => !server.includes(x)));
  return (
    <div className="flex flex-col gap-3 border-b border-border px-6 py-4">
      <div className="flex flex-col gap-0.5">
        <span className="text-[14px] font-medium">{t("tgRep.name")}</span>
        <span className="text-[13px] text-text-secondary">
          {d ? t("tgRep.desc", { t: d.reportTime }) : t("tgRep.descShort")}
          {d?.lastSent ? ` ${t("tgRep.last", { d: formatIsoDate(d.lastSent) })}` : ""}
        </span>
        {d ? (
          <span className="text-[13px] text-text-secondary">
            {d.morningEnabled ? t("tgRep.morning", { t: d.morningTime }) : t("tgRep.morningOff")}
            {d.morningLastSent ? ` ${t("tgRep.morningLast", { d: formatIsoDate(d.morningLastSent) })}` : ""}
          </span>
        ) : null}
      </div>
      {q.error ? (
        <ErrorState onRetry={() => q.refetch()} />
      ) : !d ? (
        <Skeleton className="h-16 w-full" />
      ) : d.candidates.length === 0 ? (
        <span className="text-[13px] text-text-secondary">{t("tgRep.none")}</span>
      ) : (
        <div className="grid grid-cols-1 gap-1 sm:grid-cols-2">
          {d.candidates.map((c) => (
            <Checkbox
              key={c.employeeId}
              label={c.name}
              description={c.role}
              checked={cur.includes(c.employeeId)}
              disabled={!canEdit || save.isPending}
              onChange={(on) => setPicked(on ? [...cur, c.employeeId] : cur.filter((x) => x !== c.employeeId))}
            />
          ))}
        </div>
      )}
      {d && !d.botEnabled ? <span className="text-[12px] leading-4 text-warning">{t("tgRep.noBot")}</span> : null}
      {canEdit && dirty ? (
        <div className="flex justify-end gap-2">
          <Button variant="tertiary" onClick={() => setPicked(null)}>
            {t("cancel")}
          </Button>
          <Button variant="secondary" loading={save.isPending} onClick={() => save.mutate(cur)}>
            {t("tgRep.save")}
          </Button>
        </div>
      ) : null}
    </div>
  );
}

/** Q12-5 (1): kompaniya (filial) rekvizitlari — faktura, akt sverka, nakladnoy, TTN va etiketka shu maʼlumotdan chop etiladi. */
function RequisitesCard() {
  const t = useTranslations("settings");
  const me = useMe();
  const q = useBranchList();
  const canEdit = can(me.data, "branches.edit");
  const list = (q.data ?? []).filter((b) => b.active);
  return (
    <div className="flex flex-col gap-2">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <span className="text-[13px] leading-[18px] font-semibold">{t("req.title")}</span>
        {canEdit ? (
          <Link href="/settings/branches" className="flex items-center gap-1 text-[13px] font-medium text-primary hover:underline">
            <Pencil size={14} strokeWidth={1.5} aria-hidden />
            {t("req.edit")}
          </Link>
        ) : null}
      </div>
      <span className="text-[13px] leading-[18px] text-text-secondary">{t("req.desc")}</span>
      {q.error ? (
        <ErrorState onRetry={() => q.refetch()} />
      ) : q.isPending ? (
        <Skeleton className="h-24 w-full" />
      ) : list.length === 0 ? (
        <span className="text-[13px] text-text-secondary">{t("req.empty")}</span>
      ) : (
        <div className="overflow-hidden rounded-lg border border-border">
          {list.map((b) => {
            const gaps = requisiteGaps(b);
            const bank = mainBank(b);
            return (
              <div key={b.id} className="flex flex-col gap-1.5 border-b border-border px-3 py-2.5 text-[13px] last:border-b-0">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <span className="font-medium">
                    {b.name} · <span className="text-text-secondary">{b.legalName || "—"}</span>
                  </span>
                  {gaps.length === 0 ? (
                    <Badge tone="success" icon={CircleCheck}>
                      {t("req.full")}
                    </Badge>
                  ) : (
                    <Badge tone="warning" icon={TriangleAlert}>
                      {t("req.gaps", { n: gaps.length })}
                    </Badge>
                  )}
                </div>
                <dl className="grid grid-cols-1 gap-x-4 gap-y-0.5 text-[12.5px] sm:grid-cols-2">
                  <ReqItem label={t("req.f.tin")} value={b.tin} mono />
                  <ReqItem label={t("req.f.address")} value={b.address} />
                  <ReqItem label={t("req.f.bank")} value={bank?.bankName} />
                  <ReqItem label={t("req.f.account")} value={bank ? `${bank.account} · MFO ${bank.mfo}` : undefined} mono />
                  <ReqItem label={t("req.f.director")} value={b.directorName} />
                  <ReqItem label={t("req.f.accountant")} value={b.accountantName} />
                </dl>
                {gaps.length > 0 ? (
                  <span className="text-[12px] leading-4 text-warning">
                    {t("req.missing", { f: gaps.map((g) => t(`req.g.${g}`)).join(", ") })}
                  </span>
                ) : null}
              </div>
            );
          })}
        </div>
      )}
    </div>
  );
}

function ReqItem({ label, value, mono }: { label: string; value?: string | null; mono?: boolean }) {
  return (
    <div className="flex min-w-0 gap-1.5">
      <dt className="flex-none text-text-secondary">{label}:</dt>
      <dd className={cn("min-w-0 truncate", mono && "font-mono", !value && "text-text-secondary")}>{value || "—"}</dd>
    </div>
  );
}

function DocsSection({ view }: { view: View }) {
  const t = useTranslations("settings");
  return (
    <div className="flex flex-col gap-3 px-6 py-4">
      <span className="text-[13px] leading-[18px] text-text-secondary">{t("docFmt")}</span>
      <div className="overflow-hidden rounded-lg border border-border">
        <div className="grid grid-cols-[90px_minmax(0,1fr)_180px_90px] gap-3 border-b border-border bg-table-header px-3 py-2 text-[12px] font-medium text-text-secondary">
          <span>{t("docPrefix")}</span>
          <span>{t("docType")}</span>
          <span>{t("docLast")}</span>
          <span className="text-right">{t("docN")}</span>
        </div>
        {view.docs.map((r) => (
          <div
            key={r.prefix}
            className="grid grid-cols-[90px_minmax(0,1fr)_180px_90px] items-center gap-3 border-b border-border px-3 py-2 text-[13px] last:border-b-0"
          >
            <span className="font-mono font-medium">{r.prefix}</span>
            <span className="text-text-secondary">{t(`doc.${r.prefix}`)}</span>
            <span className="font-mono text-[12.5px]">{r.lastNumber ?? "—"}</span>
            <span className="text-right tabular-nums">{r.count}</span>
          </div>
        ))}
      </div>
    </div>
  );
}
