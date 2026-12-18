/** KOʻCH — koʻchish ustasi serveri (`/api/migration/*`). */
import { ensureCsrf } from "@/features/auth/session";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";

export type MigrationRun = components["schemas"]["MigrationRun"];
export type MigrationSource = MigrationRun["source"];

/** Ustaga kirish ruxsati (standart: Direktor va Bosh administrator, egasi 18.12.2026). */
export const MIGRATION_PERM = "migration.run";

/** Koʻchirishni roʻyxatga olish: server varaqlarni tekshiradi va run saqlaydi (fayl matni emas — xesh va jami). Hech narsa yaratilmaydi. */
export async function startMigrationRun(files: File[], source: MigrationSource, date: string): Promise<MigrationRun> {
  await ensureCsrf();
  return unwrap(
    api.POST("/api/migration/runs", {
      params: { query: { source, date } },
      body: { files: files as unknown as string[] },
      bodySerializer: () => {
        const fd = new FormData();
        for (const f of files) fd.append("files", f);
        return fd;
      },
    }),
  );
}

/** Avval shu fayl bilan koʻchirish qoʻllangan / oʻtkazilgan fayllar. */
export function priorFiles(run: MigrationRun): { name: string; at: string; by: string }[] {
  return run.files.flatMap((f) => (f.prior ? [{ name: f.name, at: f.prior.at, by: f.prior.by }] : []));
}
