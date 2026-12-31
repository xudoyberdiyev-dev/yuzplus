/** KOʻCH — koʻchish ustasi serveri (`/api/migration/*`). */
import { ensureCsrf } from "@/features/auth/session";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";

export type MigrationRun = components["schemas"]["MigrationRun"];
export type MigrationSource = MigrationRun["source"];
export type SheetPlan = components["schemas"]["SheetPlan"];
export type MigrationApplyResult = components["schemas"]["MigrationApplyResult"];
export type MigrationMode = "DRAFT" | "POST";
export type MigrationReconcile = components["schemas"]["MigrationReconcile"];
export type MigrationRunRow = components["schemas"]["MigrationRunRow"];

/** Ustaga kirish ruxsati (standart: Direktor va Bosh administrator, egasi 18.12.2026). */
export const MIGRATION_PERM = "migration.run";

/** Fayllar (`files`) va ustun moslash (`plan`, JSON) — bitta multipart soʻrov. */
function multipart(files: File[], plan: SheetPlan[]) {
  const fd = new FormData();
  for (const f of files) fd.append("files", f);
  fd.append("plan", new Blob([JSON.stringify({ sheets: plan })], { type: "application/json" }));
  return fd;
}

/**
 * Koʻchirishni roʻyxatga olish va tekshirish: server varaqlarni aniqlaydi, qoldiq/qarz/kassani BQ1 qoidasi bilan tekshiradi
 * (plan dagi yangi mahsulot va kontragentlar «topildi» deb sanaladi) va run saqlaydi. Hech narsa yaratilmaydi.
 */
export async function startMigrationRun(files: File[], source: MigrationSource, date: string, plan: SheetPlan[]): Promise<MigrationRun> {
  await ensureCsrf();
  return unwrap(
    api.POST("/api/migration/runs", {
      params: { query: { source, date } },
      body: { files: files as unknown as string[] },
      bodySerializer: () => multipart(files, plan),
    }),
  );
}

/** Qoʻllash — bitta tranzaksiyada (mahsulotlar → mijozlar → taʼminotchilar → BQ qoralamalari / oʻtkazish). */
export async function applyMigrationRun(
  runId: number,
  files: File[],
  plan: SheetPlan[],
  mode: MigrationMode,
): Promise<MigrationApplyResult> {
  await ensureCsrf();
  return unwrap(
    api.POST("/api/migration/runs/{id}/apply", {
      params: { path: { id: runId }, query: { mode } },
      body: { files: files as unknown as string[] } as never,
      bodySerializer: () => multipart(files, plan),
    }),
  );
}

export interface MigrationErrorRow {
  file: number;
  sheet: string;
  row: number | null;
  message: string;
}

/** Xatolar fayli (.xlsx): xatoli qatorlar asl ustunlari bilan + «Xato» ustuni. */
export async function migrationErrorsXlsx(runId: number, files: File[], errors: MigrationErrorRow[]): Promise<Blob> {
  await ensureCsrf();
  const { data, error } = await api.POST("/api/migration/runs/{id}/errors", {
    params: { path: { id: runId } },
    body: { files: files as unknown as string[] } as never,
    bodySerializer: () => {
      const fd = new FormData();
      for (const f of files) fd.append("files", f);
      fd.append("errors", new Blob([JSON.stringify({ errors })], { type: "application/json" }));
      return fd;
    },
    parseAs: "blob",
  });
  if (error || !data) throw error ?? new Error("errors");
  return data as Blob;
}

/** «Yetishmayotgan mahsulotlar» (.xlsx) — mahsulot shabloni ustunlarida; toʻldirib, ustaga qayta yuklanadi. */
export async function missingProductsXlsx(runId: number, files: File[], plan: SheetPlan[]): Promise<Blob> {
  await ensureCsrf();
  const { data, error } = await api.POST("/api/migration/runs/{id}/missing-products", {
    params: { path: { id: runId } },
    body: { files: files as unknown as string[] } as never,
    bodySerializer: () => multipart(files, plan),
    parseAs: "blob",
  });
  if (error || !data) throw error ?? new Error("missing");
  return data as Blob;
}

/** Yakuniy solishtirish: manba fayl ↔ dasturdagi BQ hujjatlari. */
export async function getReconcile(runId: number): Promise<MigrationReconcile> {
  return unwrap(api.GET("/api/migration/runs/{id}/reconcile", { params: { path: { id: runId } } }));
}

/** Koʻchirishlar tarixi (oxirgi 100 ta). */
export async function listRuns(): Promise<MigrationRunRow[]> {
  return unwrap(api.GET("/api/migration/runs"));
}

/** Avval shu fayl bilan koʻchirish qoʻllangan / oʻtkazilgan fayllar. */
export function priorFiles(run: MigrationRun): { name: string; at: string; by: string }[] {
  return run.files.flatMap((f) => (f.prior ? [{ name: f.name, at: f.prior.at, by: f.prior.by }] : []));
}
