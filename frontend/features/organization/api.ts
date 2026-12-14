"use client";

import { toCyrillic } from "@/i18n/translit";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { ensureCsrf, useScopeBranchId } from "@/features/auth/session";
import { api, unwrap } from "@/lib/api/client";
import { fromShell } from "@/lib/api/shell";
import type { components } from "@/lib/api/schema";

export type Branch = components["schemas"]["Branch"];
export type Warehouse = components["schemas"]["Warehouse"];
export type Zone = components["schemas"]["Zone"];
export type ZoneType = Zone["type"];
export type WarehouseOverviewItem = components["schemas"]["WarehouseOverviewItem"];
export type WarehouseZoneStock = components["schemas"]["WarehouseZoneStock"];
export type WarehouseCardRequest = components["schemas"]["WarehouseCardRequest"];
export type CreateBranchRequest = components["schemas"]["CreateBranchRequest"];
export type UpdateBranchRequest = components["schemas"]["UpdateBranchRequest"];

/** Zona turi nomi joriy interfeys tilida (`<html lang>`; ro'yxat/oyna ichida, hook'siz ishlatish uchun). */
export function zoneLabel(type: ZoneType): string {
  const lang = typeof document === "undefined" ? "uz-Latn" : document.documentElement.lang;
  if (lang === "ru") return ZONE_LABELS_RU[type];
  if (lang === "uz-Cyrl") return toCyrillic(ZONE_LABELS[type]);
  return ZONE_LABELS[type];
}

const ZONE_LABELS_RU: Record<ZoneType, string> = {
  RECEIVING: "Приёмка",
  MAIN: "Основное хранение",
  QUARANTINE: "Карантин",
  SHIPPING: "Отгрузка",
  COLD: "Холод",
  SAFE: "Сейф",
};

/** Asl (uz-Latn) nomlar — standart zona nomi bilan solishtirish uchun ham. */
export const ZONE_LABELS: Record<ZoneType, string> = {
  RECEIVING: "Qabul",
  MAIN: "Asosiy saqlash",
  QUARANTINE: "Karantin",
  SHIPPING: "Joʻnatish",
  COLD: "Sovuq",
  SAFE: "Seyf",
};

/** Ombor yaratilgandan keyin qoʻshish mumkin boʻlgan zonalar (majburiylari doim bor). */
export const OPTIONAL_ZONES: ZoneType[] = ["COLD", "SAFE"];

/** Omborda bir nechta boʻlishi mumkin boʻlgan saqlash zonalari va sotuvga ochilishi mumkin turlar (E12). */
export const STORAGE_ZONES: ZoneType[] = ["MAIN", "COLD", "SAFE"];

/** Yangi zona uchun standart nom: tur nomi, band boʻlsa — «Asosiy saqlash 2». */
export function nextZoneName(base: string, names: string[]): string {
  const taken = new Set(names.map((n) => n.trim().toLocaleLowerCase("uz")));
  if (!taken.has(base.toLocaleLowerCase("uz"))) return base;
  let i = 2;
  while (taken.has(`${base} ${i}`.toLocaleLowerCase("uz"))) i++;
  return `${base} ${i}`;
}

export function missingOptionalZones(w: Warehouse): ZoneType[] {
  return OPTIONAL_ZONES.filter((t) => !w.zones.some((z) => z.type === t));
}

const BRANCHES = ["branches"] as const;
const WAREHOUSES = ["warehouses"] as const;

export function useBranchList() {
  return useQuery({
    queryKey: BRANCHES,
    queryFn: () => fromShell("branches", () => unwrap(api.GET("/api/branches"))),
    staleTime: 10 * 60_000,
  });
}

/** Filiallar roʻyxati ustunlari: rahbar, omborlar, xodimlar, mijozlar qarzi (`/api/branches/stats`). */
export function useBranchStats() {
  return useQuery({ queryKey: [...BRANCHES, "stats"], queryFn: () => unwrap(api.GET("/api/branches/stats")) });
}

/**
 * Omborlar (F1): standart — tepada tanlangan filial omborlari; `all` — koʻrish mumkin boʻlgan barcha omborlar
 * (mavjud hujjat omborini id boʻyicha topish, xodimga ombor biriktirish).
 */
export function useWarehouses(scope: "selected" | "all" = "selected") {
  const selected = useScopeBranchId();
  const branchId = scope === "all" ? null : selected;
  return useQuery({
    queryKey: [...WAREHOUSES, "list", branchId ?? "all"],
    queryFn: () => unwrap(api.GET("/api/warehouses", { params: { query: branchId === null ? {} : { branchId } } })),
  });
}

/**
 * F1: ombor tanlovi variantlari. Roʻyxatda bir nechta filial boʻlsa («Barcha filiallar») — filial boʻyicha
 * guruhlanadi (filial nomi tartibida, har variant ostida filial nomi).
 */
export function useWarehouseOptions(list: readonly Pick<Warehouse, "id" | "name" | "branchId">[]) {
  const branches = useBranchList();
  return warehouseOptions(list, branches.data ?? []);
}

export function warehouseOptions(
  list: readonly Pick<Warehouse, "id" | "name" | "branchId">[],
  branches: readonly Pick<Branch, "id" | "name">[],
): { value: string; label: string; sub?: string }[] {
  const name = (id: number) => branches.find((b) => b.id === id)?.name ?? "";
  if (new Set(list.map((w) => w.branchId)).size < 2) return list.map((w) => ({ value: String(w.id), label: w.name }));
  return [...list]
    .sort((a, b) => name(a.branchId).localeCompare(name(b.branchId), "uz") || a.name.localeCompare(b.name, "uz"))
    .map((w) => ({ value: String(w.id), label: w.name, sub: name(w.branchId) }));
}

/** Omborlar va zonalar sahifasi: filial → ombor, omborchi, zonalar qoldigʻi bilan (tanlangan filial). */
export function useWarehouseOverview() {
  const branchId = useScopeBranchId();
  return useQuery({
    queryKey: [...WAREHOUSES, "overview", branchId ?? "all"],
    queryFn: () => unwrap(api.GET("/api/warehouses/overview", { params: { query: branchId === null ? {} : { branchId } } })),
  });
}

function useMutationWith<T, R>(key: readonly string[], fn: (v: T) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (v: T) => {
      await ensureCsrf();
      return fn(v);
    },
    onSuccess: () => qc.invalidateQueries({ queryKey: key }),
  });
}

export const useCreateBranch = () => useMutationWith(BRANCHES, (body: CreateBranchRequest) => unwrap(api.POST("/api/branches", { body })));

export const useUpdateBranch = () =>
  useMutationWith(BRANCHES, ({ id, body }: { id: number; body: UpdateBranchRequest }) =>
    unwrap(api.PUT("/api/branches/{id}", { params: { path: { id } }, body })),
  );

export const useDeactivateBranch = () =>
  useMutationWith(BRANCHES, ({ id, reason }: { id: number; reason: string }) =>
    unwrap(api.POST("/api/branches/{id}/deactivate", { params: { path: { id } }, body: { reason } })),
  );

export const useActivateBranch = () =>
  useMutationWith(BRANCHES, (id: number) => unwrap(api.POST("/api/branches/{id}/activate", { params: { path: { id } } })));

export const useCreateWarehouse = () =>
  useMutationWith(WAREHOUSES, (body: { branchId: number; name: string; address?: string; extraZones?: ZoneType[] }) =>
    unwrap(api.POST("/api/warehouses", { body })),
  );

export const useUpdateWarehouse = () =>
  useMutationWith(WAREHOUSES, ({ id, name, address }: { id: number; name: string; address?: string }) =>
    unwrap(api.PUT("/api/warehouses/{id}", { params: { path: { id } }, body: { name, address } })),
  );

export const useAddZone = () =>
  useMutationWith(WAREHOUSES, ({ id, type }: { id: number; type: ZoneType }) =>
    unwrap(api.POST("/api/warehouses/{id}/zones", { params: { path: { id } }, body: { type } })),
  );

export const useCreateWarehouseCard = () =>
  useMutationWith(WAREHOUSES, (body: WarehouseCardRequest) => unwrap(api.POST("/api/warehouses/card", { body })));

export const useUpdateWarehouseCard = () =>
  useMutationWith(WAREHOUSES, ({ id, body }: { id: number; body: WarehouseCardRequest }) =>
    unwrap(api.PUT("/api/warehouses/{id}/card", { params: { path: { id } }, body })),
  );

export const useAddNamedZone = () =>
  useMutationWith(WAREHOUSES, ({ id, type, name }: { id: number; type: ZoneType; name?: string }) =>
    unwrap(api.POST("/api/warehouses/{id}/zones", { params: { path: { id } }, body: { type, name } })),
  );

export const useSetZoneActive = () =>
  useMutationWith(WAREHOUSES, ({ id, zoneId, active }: { id: number; zoneId: number; active: boolean }) =>
    active
      ? unwrap(api.POST("/api/warehouses/{id}/zones/{zoneId}/reopen", { params: { path: { id, zoneId } } }))
      : unwrap(api.POST("/api/warehouses/{id}/zones/{zoneId}/close", { params: { path: { id, zoneId } } })),
  );

export const useSetZoneSellable = () =>
  useMutationWith(WAREHOUSES, ({ id, zoneId, sellable }: { id: number; zoneId: number; sellable: boolean }) =>
    unwrap(api.PUT("/api/warehouses/{id}/zones/{zoneId}/sellable", { params: { path: { id, zoneId } }, body: { sellable } })),
  );

/** Filial → ombor daraxti (prototip AdminOrg): filial nomi va kodi, ichida omborlar. */
export function warehouseTree(
  items: WarehouseOverviewItem[],
): { branchId: number; name: string; code: string; items: WarehouseOverviewItem[] }[] {
  const groups = new Map<number, { branchId: number; name: string; code: string; items: WarehouseOverviewItem[] }>();
  for (const w of items) {
    const g = groups.get(w.branchId) ?? { branchId: w.branchId, name: w.branchName, code: w.branchCode, items: [] };
    g.items.push(w);
    groups.set(w.branchId, g);
  }
  return [...groups.values()];
}

/** Faol zonalar soni (sarlavha izohi va daraxt qatori). */
export function activeZoneCount(items: Pick<WarehouseOverviewItem, "zones">[]): number {
  return items.reduce((n, w) => n + w.zones.filter((z) => z.active).length, 0);
}

export const useRenameZone = () =>
  useMutationWith(WAREHOUSES, ({ id, zoneId, name }: { id: number; zoneId: number; name: string }) =>
    unwrap(api.PUT("/api/warehouses/{id}/zones/{zoneId}", { params: { path: { id, zoneId } }, body: { name } })),
  );

export const useDeactivateWarehouse = () =>
  useMutationWith(WAREHOUSES, ({ id, reason }: { id: number; reason: string }) =>
    unwrap(api.POST("/api/warehouses/{id}/deactivate", { params: { path: { id } }, body: { reason } })),
  );

export const useActivateWarehouse = () =>
  useMutationWith(WAREHOUSES, (id: number) => unwrap(api.POST("/api/warehouses/{id}/activate", { params: { path: { id } } })));

/** Qidiruv: nom, kod, STIR yoki yuridik nom boʻyicha. */
export function filterBranches(list: Branch[], query: string): Branch[] {
  const q = query.trim().toLocaleLowerCase("uz");
  if (!q) return list;
  return list.filter((b) => [b.name, b.code, b.tin, b.legalName].some((v) => v.toLocaleLowerCase("uz").includes(q)));
}

/** Omborlarni filial boʻyicha guruhlash (filiallar tartibida). */
export function groupByBranch(branches: Branch[], warehouses: Warehouse[]): { branch: Branch; warehouses: Warehouse[] }[] {
  return branches
    .map((branch) => ({ branch, warehouses: warehouses.filter((w) => w.branchId === branch.id) }))
    .filter((g) => g.warehouses.length > 0 || g.branch.active);
}
