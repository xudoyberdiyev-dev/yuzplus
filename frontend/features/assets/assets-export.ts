import { api } from "@/lib/api/client";

/** Roʻyxat sahifasidagi joriy filtrlar (eksport roʻyxat bilan bir xil soʻrov parametrlarini oladi). */
export interface AssetsExportFilter {
  q: string;
  status: string | null;
  category: string | null;
  branchId: number | null;
  holderId: number | null;
}

/** Filtr → `/api/assets/export` soʻrov parametrlari (boʻsh qiymatlar yuborilmaydi). */
export function exportQuery(f: AssetsExportFilter) {
  return {
    q: f.q.trim() || undefined,
    status: f.status ?? undefined,
    category: f.category ?? undefined,
    branchId: f.branchId ?? undefined,
    holderId: f.holderId ?? undefined,
  };
}

/** Fayl nomi: «inventar-2026-12-24.xlsx» (Toshkent sanasi). */
export function exportFileName(now: Date = new Date()): string {
  const day = new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Tashkent" }).format(now);
  return `inventar-${day}.xlsx`;
}

function save(blob: Blob, name: string) {
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = name;
  a.click();
  URL.revokeObjectURL(url);
}

/** Inventar roʻyxati Excel (joriy filtrlar bilan). Xato boʻlsa — istisno (sahifa xabar koʻrsatadi). */
export async function downloadAssetsExcel(f: AssetsExportFilter): Promise<void> {
  const { data, error } = await api.GET("/api/assets/export", { params: { query: exportQuery(f) }, parseAs: "blob" });
  if (error !== undefined || !data) throw new Error("export");
  save(data, exportFileName());
}

/** Bitta buyumning topshirish/qaytarish tarixi Excel. */
export async function downloadAssetHistoryExcel(id: number, invNumber: string): Promise<void> {
  const { data, error } = await api.GET("/api/assets/{id}/history/export", { params: { path: { id } }, parseAs: "blob" });
  if (error !== undefined || !data) throw new Error("export");
  save(data, `inventar-tarix-${invNumber.replace(/[^A-Za-z0-9-]/g, "")}.xlsx`);
}
