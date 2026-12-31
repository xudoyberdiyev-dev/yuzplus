"use client";

import {
  Banknote,
  CircleAlert,
  CircleCheck,
  Download,
  FileSpreadsheet,
  Package,
  Pill,
  RefreshCw,
  Scale,
  Truck,
  TriangleAlert,
  Users,
  X,
  type LucideIcon,
} from "lucide-react";
import Link from "next/link";
import { useTranslations } from "next-intl";
import { useQuery } from "@tanstack/react-query";
import { useRef, useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Select } from "@/components/ui/select";
import { Radio } from "@/components/ui/selection-controls";
import { Stepper } from "@/components/ui/stepper";
import { EmptyState, ForbiddenState, Skeleton } from "@/components/ui/system-states";
import { Modal } from "@/components/ui/modal";
import { Table, type TableColumn } from "@/components/ui/table";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { ensureCsrf, useMe } from "@/features/auth/session";
import { useFeature } from "@/features/auth/use-feature";
import { formatIsoDate, parseUzDate, todayTashkent } from "@/features/counterparties/api";
import { importFields, type CpImportRole } from "@/features/counterparties/import-fields";
import { MAX_FILE_MB } from "@/features/opening/smartup-import";
import { autoMap, mappingProblems, PRODUCT_FIELDS, records } from "@/features/products/import-model";
import { describeError } from "@/features/setup/form-error";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { formatDateTime, formatMoney, formatQuantity } from "@/lib/format";
import {
  applyMigrationRun,
  MIGRATION_PERM,
  getReconcile,
  listRuns,
  migrationErrorsXlsx,
  missingProductsXlsx,
  type MigrationReconcile,
  type MigrationRunRow,
  priorFiles,
  startMigrationRun,
  type MigrationApplyResult,
  type MigrationMode,
  type SheetPlan,
} from "./api";
import { emptySection, mergeSection, type Issue, type SectionSummary } from "./migration-model";
import { guessSheet, OPENING_KINDS, SHEET_KINDS, type SheetGuess, type SheetKind } from "./sheet-kind";
import { FileLink } from "@/components/ui/file-link";

type ImportFile = components["schemas"]["ImportFile"];
type Message = components["schemas"]["ImportMessage"];
type Source = "SMARTUP" | "ONE_C" | "TEMPLATE";

const READ_PERM = "products.create";
const MAX_PRODUCT_ROWS = 20_000;
const MAX_PARTY_ROWS = 5_000;

const KIND_ICON: Record<SheetKind, LucideIcon> = {
  PRODUCTS: Pill,
  CUSTOMERS: Users,
  SUPPLIERS: Truck,
  GOODS: Package,
  CUSTOMER_DEBT: Users,
  SUPPLIER_DEBT: Truck,
  MONEY: Banknote,
  UNKNOWN: CircleAlert,
};

const OPENING_SECTION: Record<string, SheetKind> = {
  GOODS: "GOODS",
  CUSTOMER_DEBT: "CUSTOMER_DEBT",
  SUPPLIER_DEBT: "SUPPLIER_DEBT",
  MONEY: "MONEY",
};

interface LoadedSheet extends SheetGuess {
  name: string;
  rows: string[][];
}

interface LoadedFile {
  file: File;
  sheets: LoadedSheet[];
}

interface CheckResult {
  sections: SectionSummary[];
  issues: Issue[];
  /** Qoldiq/qarz/kassada xato bor — qoʻllash yopiq (BQ1 qoidasi). */
  openingBlocked: boolean;
  /** Serverdagi koʻchirish (migration_run) — KOʻCH-3 qoʻllash shu id bilan. */
  runId: number;
  /** Mahsulot / mijoz / taʼminotchi varaqlari ustun moslashi (qoʻllashda shu yuboriladi). */
  plan: SheetPlan[];
  /** Qoldiq faylida boʻlib katalogda yoʻq mahsulotlar soni. */
  missingProducts: number;
}

function form(file: File) {
  const fd = new FormData();
  fd.append("file", file);
  return fd;
}

async function readFile(file: File): Promise<ImportFile> {
  await ensureCsrf();
  return unwrap(
    api.POST("/api/products/import/read", {
      body: { file: file as unknown as string },
      bodySerializer: () => form(file),
    }),
  );
}

function download(name: string, data: Blob) {
  const url = URL.createObjectURL(data);
  const a = document.createElement("a");
  a.href = url;
  a.download = name;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

/**
 * KOʻCH-1 — «Koʻchish ustasi» (docs/v2/KOCH-reja.md): manba → fayllar (varaq turi avtomatik) → tekshirish (mavjud import
 * tekshiruvlari, hech narsa yozilmaydi). Qoʻllash va solishtirish — KOʻCH-3/5 (server tomoni bitta tranzaksiya bilan).
 * «Yangi imkoniyatlar» kaliti ortida.
 */
export function MigrationWizard() {
  const t = useTranslations("migration");
  const tp = useTranslations("products.wizard");
  const tc = useTranslations("counterparties.wizard");
  const me = useMe();
  const enabled = useFeature("new_features");
  const input = useRef<HTMLInputElement>(null);
  const [step, setStep] = useState(0);
  const [source, setSource] = useState<Source>("SMARTUP");
  const [date, setDate] = useState(formatIsoDate(todayTashkent()));
  const [files, setFiles] = useState<LoadedFile[]>([]);
  const [reading, setReading] = useState(false);
  const [checking, setChecking] = useState(false);
  const [result, setResult] = useState<CheckResult | null>(null);
  const [local, setLocal] = useState<string | null>(null);
  const [mode, setMode] = useState<MigrationMode>("DRAFT");
  const [confirming, setConfirming] = useState(false);
  const [applying, setApplying] = useState(false);
  const [applied, setApplied] = useState<MigrationApplyResult | null>(null);
  const [downloading, setDownloading] = useState<"errors" | "missing" | null>(null);
  const [recon, setRecon] = useState<MigrationReconcile | null>(null);
  const [reconLoading, setReconLoading] = useState(false);
  const allowed = enabled && (me.data?.permissions ?? []).includes(MIGRATION_PERM);
  const history = useQuery({ queryKey: ["migration", "runs"], queryFn: listRuns, enabled: allowed });

  if (me.isLoading) return <Skeleton className="h-64 w-full" />;
  const perms = me.data?.permissions ?? [];
  if (!enabled)
    return (
      <EmptyState
        icon={CircleAlert}
        title={t("off.title")}
        description={t("off.text")}
        action={
          <Link href="/settings" className="text-link hover:underline">
            {t("off.link")}
          </Link>
        }
      />
    );
  if (!perms.includes(MIGRATION_PERM)) return <ForbiddenState description={t("forbidden")} />;
  const canRead = perms.includes(READ_PERM);
  const iso = parseUzDate(date);

  const steps = (["s1", "s2", "s3", "s4", "s5"] as const).map((k) => ({ key: k, label: t(`steps.${k}`) }));
  const kindLabel = (k: SheetKind) => t(`kind.${k}`);

  async function addFiles(list: FileList | null) {
    if (!list) return;
    setLocal(null);
    setResult(null);
    setReading(true);
    const added: LoadedFile[] = [];
    try {
      for (const f of Array.from(list)) {
        if (f.size > MAX_FILE_MB * 1024 * 1024) {
          setLocal(t("tooLarge", { name: f.name, mb: MAX_FILE_MB }));
          continue;
        }
        const data = await readFile(f);
        const sheets = data.sheets
          .filter((s) => s.rows.some((r) => r.some((c) => String(c ?? "").trim() !== "")))
          .map((s) => ({ name: s.name, rows: s.rows, ...guessSheet(s.name, s.rows) }));
        added.push({ file: f, sheets });
      }
      setFiles((prev) => [...prev.filter((p) => !added.some((a) => a.file.name === p.file.name)), ...added]);
    } catch (e) {
      setLocal(describeError(e).message ?? t("readFailed"));
    } finally {
      setReading(false);
      if (input.current) input.current.value = "";
    }
  }

  function setKind(fi: number, si: number, kind: SheetKind) {
    setResult(null);
    setFiles((prev) =>
      prev.map((f, i) => (i !== fi ? f : { ...f, sheets: f.sheets.map((s, j) => (j !== si ? s : { ...s, kind, confidence: "high" })) })),
    );
  }

  const msg = (m: Message, ns: "p" | "c") => {
    const p: Record<string, string> = { ...m.params };
    if (ns === "p") {
      if (p.f) p.f = tp(`f.${p.f}` as "f.name");
      return tp(`m.${m.key}` as "m.pReq", p);
    }
    if (p.f) p.f = tc(`f.${p.f}` as "f.cname");
    return tc(`m.${m.key}` as "m.cReq", p);
  };

  async function runCheck() {
    if (!iso) return setLocal(t("dateInvalid"));
    setLocal(null);
    setChecking(true);
    const sections = new Map<SheetKind, SectionSummary>();
    const add = (s: SectionSummary) => sections.set(s.kind, mergeSection(sections.get(s.kind) ?? emptySection(s.kind), s));
    const issues: Issue[] = [];
    const plan: SheetPlan[] = [];
    setApplied(null);
    try {
      for (const [fileIndex, lf] of files.entries()) {
        const fname = lf.file.name;
        for (const sh of lf.sheets) {
          if (sh.kind === "PRODUCTS" || sh.kind === "CUSTOMERS" || sh.kind === "SUPPLIERS") {
            const product = sh.kind === "PRODUCTS";
            const role: CpImportRole = sh.kind === "SUPPLIERS" ? "SUPPLIER" : "CUSTOMER";
            const fields = product ? PRODUCT_FIELDS : importFields(role);
            const headers = (sh.rows[sh.header - 1] ?? []).map(String);
            const map = autoMap<string>(fields, headers);
            const missing = mappingProblems<string>(fields, map).missing;
            if (missing.length > 0) {
              const names = missing.map((k) => (product ? tp(`f.${k}` as "f.name") : tc(`f.${k}` as "f.cname"))).join(", ");
              issues.push({ file: fname, sheet: sh.name, row: null, tone: "ERROR", message: t("mapMissing", { f: names }) });
              add({ ...emptySection(sh.kind), error: 1 });
              continue;
            }
            const rows = records(sh.rows, sh.header, map, {});
            if (rows.length > (product ? MAX_PRODUCT_ROWS : MAX_PARTY_ROWS)) {
              issues.push({ file: fname, sheet: sh.name, row: null, tone: "ERROR", message: t("tooManyRows", { n: rows.length }) });
              continue;
            }
            const mapping: Record<string, number> = {};
            for (const [k, v] of Object.entries(map)) if (typeof v === "number" && v >= 0) mapping[k] = v;
            plan.push({ file: fileIndex, sheet: sh.name, kind: sh.kind, headerRow: sh.header, mapping });
            await ensureCsrf();
            if (product) {
              const r = await unwrap(api.POST("/api/products/import/check", { params: { query: { apply: false } }, body: { rows } }));
              add({ ...emptySection("PRODUCTS"), rows: rows.length, ok: r.ok, warn: r.warn, error: r.error });
              for (const row of r.rows)
                for (const m of row.messages)
                  issues.push({ file: fname, sheet: sh.name, row: sh.header + row.row, tone: m.tone, message: msg(m, "p") });
            } else {
              const r = await unwrap(
                api.POST("/api/counterparties/import/check", { params: { query: { apply: false } }, body: { role, rows } }),
              );
              const existing = r.rows.filter((x) => x.existingId != null).length;
              add({ ...emptySection(sh.kind), rows: rows.length, ok: r.ok, warn: r.warn, error: r.error, existing });
              for (const row of r.rows)
                for (const m of row.messages)
                  issues.push({ file: fname, sheet: sh.name, row: sh.header + row.row, tone: m.tone, message: msg(m, "c") });
            }
          }
        }
      }
      // KOʻCH-2: koʻchirish serverda roʻyxatga olinadi va qoldiq/qarz/kassa tekshiriladi (shu fayldagi yangi mahsulot va
      // kontragentlar «topildi» deb sanaladi); hech narsa yaratilmaydi
      const run = await startMigrationRun(
        files.map((f) => f.file),
        source,
        iso,
        plan,
      );
      for (const p of run.opening) {
        for (const s of p.sections) {
          const kind = OPENING_SECTION[s.section] ?? "UNKNOWN";
          add({ ...emptySection(kind), rows: s.rows, qty: s.qty, amount: s.amount ?? null });
        }
        for (const e of p.errors) issues.push({ file: p.fileName, sheet: e.sheet, row: e.row ?? null, tone: "ERROR", message: e.message });
        for (const w of p.warnings) issues.push({ file: p.fileName, sheet: w.sheet, row: w.row ?? null, tone: "WARN", message: w.message });
      }
      const openingBlocked = run.opening.some((p) => !p.canApply);
      for (const p of priorFiles(run))
        issues.unshift({
          file: p.name,
          sheet: "—",
          row: null,
          tone: "WARN",
          message: t("prior", { at: formatDateTime(new Date(p.at)), by: p.by }),
        });
      setResult({
        sections: SHEET_KINDS.flatMap((k) => sections.get(k) ?? []),
        issues,
        openingBlocked,
        runId: run.id,
        plan,
        missingProducts: run.missingProducts,
      });
      setStep(2);
    } catch (e) {
      setLocal(describeError(e).message ?? t("checkFailed"));
    } finally {
      setChecking(false);
    }
  }

  async function runApply() {
    if (!result) return;
    setApplying(true);
    try {
      const r = await applyMigrationRun(
        result.runId,
        files.map((f) => f.file),
        result.plan,
        mode,
      );
      setApplied(r);
      setRecon(null);
      void history.refetch();
      setConfirming(false);
      setStep(3);
      toast({ tone: "success", title: t(r.status === "POSTED" ? "apply.donePosted" : "apply.doneDraft") });
    } catch (e) {
      setConfirming(false);
      setLocal(describeError(e).message ?? t("apply.failed"));
    } finally {
      setApplying(false);
    }
  }

  async function openReconcile() {
    if (!applied) return;
    setReconLoading(true);
    setStep(4);
    try {
      setRecon(await getReconcile(applied.runId));
    } catch (e) {
      setLocal(describeError(e).message ?? t("recon.failed"));
    } finally {
      setReconLoading(false);
    }
  }

  async function downloadIssues() {
    if (!result) return;
    setDownloading("errors");
    try {
      const errors = result.issues.map((i) => ({
        file: files.findIndex((f) => f.file.name === i.file),
        sheet: i.sheet,
        row: i.row,
        message: `${i.tone === "ERROR" ? t("tone.ERROR") : t("tone.WARN")}: ${i.message}`,
      }));
      download(
        "kochish_xatolar.xlsx",
        await migrationErrorsXlsx(
          result.runId,
          files.map((f) => f.file),
          errors,
        ),
      );
      toast({ tone: "success", title: t("downloaded", { n: result.issues.length }) });
    } catch (e) {
      setLocal(describeError(e).message ?? t("downloadFailed"));
    } finally {
      setDownloading(null);
    }
  }

  async function downloadMissing() {
    if (!result) return;
    setDownloading("missing");
    try {
      download(
        "yetishmayotgan_mahsulotlar.xlsx",
        await missingProductsXlsx(
          result.runId,
          files.map((f) => f.file),
          result.plan,
        ),
      );
    } catch (e) {
      setLocal(describeError(e).message ?? t("downloadFailed"));
    } finally {
      setDownloading(null);
    }
  }

  const sheetCount = files.reduce((n, f) => n + f.sheets.length, 0);
  const unknown = files.some((f) => f.sheets.some((s) => s.kind === "UNKNOWN"));

  const issueCols: TableColumn<Issue & { k: string }>[] = [
    { key: "sheet", title: t("col.sheet"), render: (r) => `${r.file} · ${r.sheet}`, wrap: true },
    { key: "row", title: t("col.row"), align: "right", mono: true, render: (r) => (r.row == null ? "—" : formatQuantity(r.row)) },
    {
      key: "tone",
      title: t("col.tone"),
      render: (r) =>
        r.tone === "ERROR" ? (
          <Badge tone="danger" icon={X}>
            {t("tone.ERROR")}
          </Badge>
        ) : (
          <Badge tone="warning" icon={TriangleAlert}>
            {t("tone.WARN")}
          </Badge>
        ),
    },
    { key: "message", title: t("col.message"), wrap: true, render: (r) => r.message },
  ];

  const docCols: TableColumn<MigrationApplyResult["documents"][number]>[] = [
    { key: "number", title: t("apply.col.number"), mono: true, render: (d) => d.number },
    { key: "section", title: t("apply.col.section"), render: (d) => kindLabel(OPENING_SECTION[d.section] ?? "UNKNOWN") },
    { key: "branch", title: t("apply.col.branch"), render: (d) => (d.warehouse ? `${d.branch} · ${d.warehouse}` : d.branch), wrap: true },
    { key: "rows", title: t("res.rows"), align: "right", mono: true, render: (d) => formatQuantity(d.rows) },
    {
      key: "posted",
      title: t("apply.col.status"),
      render: (d) =>
        d.posted ? (
          <Badge tone="success" icon={CircleCheck}>
            {t("apply.posted")}
          </Badge>
        ) : (
          <Badge tone="neutral" icon={FileSpreadsheet}>
            {t("apply.draft")}
          </Badge>
        ),
    },
  ];

  const money = (v: string | null | undefined) => (v == null ? "—" : formatMoney(v));
  const reconCols: TableColumn<MigrationReconcile["rows"][number]>[] = [
    { key: "section", title: t("apply.col.section"), render: (r) => kindLabel(OPENING_SECTION[r.section] ?? "UNKNOWN") },
    { key: "branch", title: t("apply.col.branch"), render: (r) => (r.warehouse ? `${r.branch} · ${r.warehouse}` : r.branch), wrap: true },
    { key: "sRows", title: t("recon.sourceRows"), align: "right", mono: true, render: (r) => formatQuantity(r.sourceRows) },
    { key: "pRows", title: t("recon.programRows"), align: "right", mono: true, render: (r) => formatQuantity(r.programRows) },
    {
      key: "qty",
      title: t("recon.qty"),
      align: "right",
      mono: true,
      render: (r) => (r.section === "GOODS" ? `${formatQuantity(r.sourceQty)} / ${formatQuantity(r.programQty)}` : "—"),
    },
    { key: "sAmount", title: t("recon.sourceAmount"), align: "right", mono: true, render: (r) => money(r.sourceAmount) },
    { key: "pAmount", title: t("recon.programAmount"), align: "right", mono: true, render: (r) => money(r.programAmount) },
    { key: "doc", title: t("apply.col.number"), mono: true, render: (r) => r.document ?? "—" },
    {
      key: "match",
      title: t("apply.col.status"),
      render: (r) =>
        r.match ? (
          <Badge tone="success" icon={CircleCheck}>
            {t("recon.match")}
          </Badge>
        ) : (
          <Badge tone="danger" icon={X}>
            {t("recon.mismatch")}
          </Badge>
        ),
    },
  ];

  const historyCols: TableColumn<MigrationRunRow>[] = [
    { key: "at", title: t("history.at"), mono: true, render: (r) => formatDateTime(new Date(r.createdAt)) },
    { key: "source", title: t("history.source"), render: (r) => t(`source.${r.source}`) },
    { key: "files", title: t("history.files"), render: (r) => r.files.join(", "), wrap: true },
    { key: "by", title: t("history.by"), render: (r) => r.createdBy },
    {
      key: "status",
      title: t("apply.col.status"),
      render: (r) =>
        r.status === "POSTED" ? (
          <Badge tone="success" icon={CircleCheck}>
            {t("history.POSTED")}
          </Badge>
        ) : r.status === "APPLIED" ? (
          <Badge tone="info" icon={FileSpreadsheet}>
            {t("history.APPLIED")}
          </Badge>
        ) : (
          <Badge tone="neutral" icon={CircleAlert}>
            {t(`history.${r.status}`)}
          </Badge>
        ),
    },
  ];

  return (
    <div className="mx-auto flex max-w-[1200px] flex-col gap-6">
      <div className="flex flex-col gap-1">
        <h1 className="text-page-title">{t("title")}</h1>
        <p className="text-text-secondary">{t("intro")}</p>
      </div>
      <Stepper steps={steps} current={step} onStepClick={(i) => setStep(i)} />
      {local ? (
        <Alert tone="danger" title={t("errorTitle")}>
          {local}
        </Alert>
      ) : null}

      {step === 0 ? (
        <section className="flex flex-col gap-4 rounded-xl border border-border bg-surface p-6">
          <h2 className="text-subtitle">{t("source.title")}</h2>
          <div className="grid grid-cols-1 gap-3 md:grid-cols-3">
            {(["SMARTUP", "ONE_C", "TEMPLATE"] as const).map((s) => (
              <Radio
                key={s}
                name="source"
                value={s}
                checked={source === s}
                label={t(`source.${s}`)}
                description={t(`source.${s}_d`)}
                onChange={(v) => setSource(v as Source)}
              />
            ))}
          </div>
          <div className="max-w-[320px]">
            <TextField variant="date" label={t("date")} hint={t("dateHint")} value={date} onChange={setDate} />
          </div>
          <div className="flex justify-end">
            <Button onClick={() => (parseUzDate(date) ? (setLocal(null), setStep(1)) : setLocal(t("dateInvalid")))}>{t("next")}</Button>
          </div>
        </section>
      ) : null}
      {step === 0 ? (
        <Table
          caption={t("history.title")}
          columns={historyCols}
          rows={history.data ?? []}
          rowKey={(r) => String(r.id)}
          loading={history.isLoading}
          density="compact"
          emptyState={<EmptyState icon={FileSpreadsheet} title={t("history.emptyTitle")} description={t("history.empty")} />}
        />
      ) : null}

      {step === 1 ? (
        <section className="flex flex-col gap-4 rounded-xl border border-border bg-surface p-6">
          <div className="flex flex-wrap items-center justify-between gap-3">
            <h2 className="text-subtitle">{t("files.title")}</h2>
            <FileLink href="/api/migration/template" className="inline-flex items-center gap-1 text-link hover:underline" download>
              <Download size={16} strokeWidth={1.5} aria-hidden />
              {t("files.template")}
            </FileLink>
          </div>
          <p className="text-text-secondary">{t(`files.help_${source}`)}</p>
          {!canRead ? (
            <Alert tone="warning" title={t("files.noReadTitle")}>
              {t("files.noRead")}
            </Alert>
          ) : (
            <div className="flex flex-wrap items-center gap-3">
              <input
                ref={input}
                type="file"
                multiple
                accept=".xlsx,.xls,application/vnd.openxmlformats-officedocument.spreadsheetml.sheet,application/vnd.ms-excel"
                className="sr-only"
                aria-label={t("files.choose")}
                onChange={(e) => void addFiles(e.target.files)}
              />
              <Button variant="secondary" icon={FileSpreadsheet} loading={reading} onClick={() => input.current?.click()}>
                {files.length ? t("files.more") : t("files.choose")}
              </Button>
              <span className="text-text-secondary">{t("files.limits", { mb: MAX_FILE_MB })}</span>
            </div>
          )}
          {files.length === 0 ? (
            <EmptyState icon={FileSpreadsheet} title={t("files.emptyTitle")} description={t("files.empty")} />
          ) : (
            <ul className="flex flex-col divide-y divide-border rounded-lg border border-border">
              {files.map((f, fi) => (
                <li key={f.file.name} className="flex flex-col gap-3 px-4 py-3">
                  <div className="flex items-center gap-3">
                    <FileSpreadsheet size={20} strokeWidth={1.5} aria-hidden className="text-text-secondary" />
                    <div className="min-w-0 flex-1">
                      <div className="truncate font-semibold">{f.file.name}</div>
                      <div className="text-caption text-text-secondary">{t("files.sheets", { n: f.sheets.length })}</div>
                    </div>
                    <Button
                      variant="icon"
                      icon={X}
                      aria-label={t("files.remove")}
                      onClick={() => (setResult(null), setFiles((p) => p.filter((_, i) => i !== fi)))}
                    />
                  </div>
                  {f.sheets.map((s, si) => (
                    <div key={s.name} className="grid grid-cols-1 items-end gap-3 pl-8 md:grid-cols-[1fr_280px]">
                      <div className="flex min-w-0 flex-col">
                        <span className="truncate">{s.name}</span>
                        <span className="text-caption text-text-secondary">
                          {t("files.sheetInfo", { hdr: s.header, n: Math.max(0, s.rows.length - s.header) })}
                          {s.confidence === "low" && s.kind !== "UNKNOWN" ? ` · ${t("files.checkKind")}` : ""}
                        </span>
                      </div>
                      <Select
                        label={t("files.kind")}
                        size="sm"
                        value={s.kind}
                        options={SHEET_KINDS.map((k) => ({ value: k, label: kindLabel(k) }))}
                        hint={s.kind === "UNKNOWN" ? t("files.unknown") : undefined}
                        onChange={(v) => setKind(fi, si, (v ?? "UNKNOWN") as SheetKind)}
                      />
                    </div>
                  ))}
                </li>
              ))}
            </ul>
          )}
          {unknown ? <Alert tone="info" title={t("files.unknownHint")} /> : null}
          <div className="flex justify-end gap-3">
            <Button variant="secondary" onClick={() => setStep(0)}>
              {t("back")}
            </Button>
            <Button loading={checking} disabled={sheetCount === 0} onClick={() => void runCheck()}>
              {t("check")}
            </Button>
          </div>
        </section>
      ) : null}

      {step >= 2 && result ? (
        <section className="flex flex-col gap-4">
          <div className="grid grid-cols-1 gap-3 md:grid-cols-2 xl:grid-cols-4">
            {result.sections.length === 0 ? (
              <EmptyState icon={CircleAlert} title={t("res.emptyTitle")} description={t("res.empty")} />
            ) : (
              result.sections.map((s) => {
                const Icon = KIND_ICON[s.kind];
                return (
                  <div key={s.kind} className="flex flex-col gap-1 rounded-xl border border-border bg-surface p-4">
                    <div className="mb-1 flex items-center gap-2 font-semibold">
                      <Icon size={18} strokeWidth={1.5} aria-hidden />
                      {kindLabel(s.kind)}
                    </div>
                    <Line label={t("res.rows")} value={formatQuantity(s.rows)} />
                    {OPENING_KINDS.includes(s.kind) ? (
                      <>
                        {s.kind === "GOODS" ? <Line label={t("res.qty")} value={formatQuantity(s.qty)} /> : null}
                        {s.amount != null ? <Line label={t("res.amount")} value={formatMoney(s.amount)} mono /> : null}
                      </>
                    ) : (
                      <>
                        <Line label={t("res.ok")} value={formatQuantity(s.ok + s.warn - s.existing)} />
                        {s.existing > 0 ? <Line label={t("res.existing")} value={formatQuantity(s.existing)} /> : null}
                        <Line label={t("res.error")} value={formatQuantity(s.error)} danger={s.error > 0} />
                      </>
                    )}
                  </div>
                );
              })
            )}
          </div>
          {result.openingBlocked ? (
            <Alert tone="danger" title={t("res.blockedTitle")}>
              {t("res.blocked")}
            </Alert>
          ) : (
            <Alert tone="success" icon={CircleCheck} title={t("res.readyTitle")}>
              {t("res.ready")}
            </Alert>
          )}
          <Table
            caption={t("res.issues")}
            columns={issueCols}
            rows={result.issues.map((i, k) => ({ ...i, k: String(k) }))}
            rowKey={(r) => r.k}
            density="compact"
            toolbar={
              <div className="flex w-full items-center gap-3">
                <span className="font-semibold">{t("res.issuesN", { n: result.issues.length })}</span>
                <span className="flex-1" />
                {result.missingProducts > 0 ? (
                  <Button variant="secondary" icon={Download} loading={downloading === "missing"} onClick={() => void downloadMissing()}>
                    {t("res.missing", { n: result.missingProducts })}
                  </Button>
                ) : null}
                <Button
                  variant="secondary"
                  icon={Download}
                  disabled={result.issues.length === 0}
                  loading={downloading === "errors"}
                  onClick={() => void downloadIssues()}
                >
                  {t("res.download")}
                </Button>
              </div>
            }
            emptyState={<EmptyState icon={CircleCheck} title={t("res.noIssuesTitle")} description={t("res.noIssues")} />}
          />
          {applied ? null : (
            <section className="flex flex-col gap-3 rounded-xl border border-border bg-surface p-6">
              <h2 className="text-subtitle">{t("apply.title")}</h2>
              <p className="text-[13px] leading-[18px] text-pretty text-text-secondary">{t("apply.text")}</p>
              <div className="grid grid-cols-1 gap-3 md:grid-cols-2">
                <Radio
                  name="mode"
                  value="DRAFT"
                  checked={mode === "DRAFT"}
                  label={t("apply.modeDraft")}
                  description={t("apply.modeDraftHint")}
                  onChange={() => setMode("DRAFT")}
                />
                <Radio
                  name="mode"
                  value="POST"
                  checked={mode === "POST"}
                  disabled={!perms.includes("opening.approve")}
                  label={t("apply.modePost")}
                  description={t(perms.includes("opening.approve") ? "apply.modePostHint" : "apply.modePostNo")}
                  onChange={() => setMode("POST")}
                />
              </div>
            </section>
          )}
          <div className="flex justify-end gap-3">
            <Button variant="secondary" onClick={() => setStep(1)}>
              {t("back")}
            </Button>
            {applied ? null : (
              <>
                <Button variant="secondary" icon={RefreshCw} loading={checking} onClick={() => void runCheck()}>
                  {t("recheck")}
                </Button>
                <Button disabled={result.openingBlocked || checking} onClick={() => setConfirming(true)}>
                  {t("apply.button")}
                </Button>
              </>
            )}
          </div>
          <Modal
            open={confirming}
            onClose={() => setConfirming(false)}
            title={t("apply.confirmTitle")}
            primaryAction={{ label: t("apply.button"), onClick: () => void runApply(), loading: applying }}
          >
            <p className="text-pretty">{t(mode === "POST" ? "apply.confirmPost" : "apply.confirmDraft")}</p>
          </Modal>
        </section>
      ) : null}
      {step === 3 && applied ? (
        <section className="flex flex-col gap-4">
          <Alert tone="success" icon={CircleCheck} title={t(applied.status === "POSTED" ? "apply.donePosted" : "apply.doneDraft")}>
            {t("apply.doneText")}
          </Alert>
          <div className="grid grid-cols-1 gap-3 md:grid-cols-3">
            {applied.catalog.map((c) => {
              const Icon = KIND_ICON[c.kind];
              return (
                <div key={c.kind} className="flex flex-col gap-1 rounded-xl border border-border bg-surface p-4">
                  <div className="mb-1 flex items-center gap-2 font-semibold">
                    <Icon size={18} strokeWidth={1.5} aria-hidden />
                    {kindLabel(c.kind)}
                  </div>
                  <Line label={t("res.rows")} value={formatQuantity(c.rows)} />
                  <Line label={t("apply.created")} value={formatQuantity(c.created)} />
                  <Line label={t("apply.skipped")} value={formatQuantity(c.skipped)} danger={c.skipped > 0} />
                </div>
              );
            })}
          </div>
          <Table
            caption={t("apply.docs")}
            columns={docCols}
            rows={applied.documents}
            rowKey={(d) => `${d.section}-${d.id}`}
            density="compact"
            emptyState={<EmptyState icon={CircleAlert} title={t("apply.noDocsTitle")} description={t("apply.noDocs")} />}
          />
          {applied.issues.length > 0 ? (
            <Table
              caption={t("apply.skippedRows")}
              columns={issueCols}
              rows={applied.issues.map((i, k) => ({
                file: files[i.file]?.file.name ?? "",
                sheet: i.sheet,
                row: i.row,
                tone: i.tone === "ERROR" ? ("ERROR" as const) : ("WARN" as const),
                message: msg(
                  { tone: i.tone === "ERROR" ? "ERROR" : "WARN", key: i.key, params: i.params },
                  i.kind === "PRODUCTS" ? "p" : "c",
                ),
                k: String(k),
              }))}
              rowKey={(r) => r.k}
              density="compact"
            />
          ) : null}
          <div className="flex justify-end">
            <Button icon={Scale} onClick={() => void openReconcile()}>
              {t("recon.open")}
            </Button>
          </div>
        </section>
      ) : null}
      {step === 4 && applied ? (
        <section className="flex flex-col gap-4">
          {recon ? (
            recon.match ? (
              <Alert tone="success" icon={CircleCheck} title={t("recon.okTitle")}>
                {t("recon.ok")}
              </Alert>
            ) : (
              <Alert tone="danger" title={t("recon.diffTitle")}>
                {t("recon.diff")}
              </Alert>
            )
          ) : null}
          <Table
            caption={t("recon.title")}
            columns={reconCols}
            rows={recon?.rows ?? []}
            rowKey={(r) => `${r.section}-${r.branchId}-${r.warehouseId ?? 0}`}
            loading={reconLoading}
            density="compact"
            emptyState={<EmptyState icon={CircleAlert} title={t("recon.emptyTitle")} description={t("recon.empty")} />}
          />
        </section>
      ) : null}
    </div>
  );
}

function Line({ label, value, mono, danger }: { label: string; value: string; mono?: boolean; danger?: boolean }) {
  return (
    <div className="flex justify-between gap-3 text-table">
      <span className="text-text-secondary">{label}</span>
      <span className={`${mono ? "font-mono" : ""} tabular whitespace-nowrap ${danger ? "font-semibold text-danger" : ""}`}>{value}</span>
    </div>
  );
}
