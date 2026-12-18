/** KOʻCH — koʻchish ustasi serveri (`/api/migration/*`). */
import { ensureCsrf } from "@/features/auth/session";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";

export type MigrationRun = components["schemas"]["MigrationRun"];
export type MigrationSource = MigrationRun["source"];
export type SheetPlan = components["schemas"]["SheetPlan"];
export type MigrationApplyResult = components["schemas"]["MigrationApplyResult"];
export type MigrationMode = "DRAFT" | "POST";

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

/** Avval shu fayl bilan koʻchirish qoʻllangan / oʻtkazilgan fayllar. */
export function priorFiles(run: MigrationRun): { name: string; at: string; by: string }[] {
  return run.files.flatMap((f) => (f.prior ? [{ name: f.name, at: f.prior.at, by: f.prior.by }] : []));
}
