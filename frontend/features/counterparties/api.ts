"use client";

import { keepPreviousData, useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { ensureCsrf } from "@/features/auth/session";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";

export type CounterpartyRow = components["schemas"]["CounterpartyRow"];
export type CounterpartyDetail = components["schemas"]["CounterpartyDetail"];
export type CounterpartyRequest = components["schemas"]["CounterpartyRequest"];
export type License = components["schemas"]["License"];
export type Contract = components["schemas"]["Contract"];
export type Terms = components["schemas"]["Terms"];
export type TermsRequest = components["schemas"]["TermsRequest"];
export type OverviewRow = components["schemas"]["OverviewRow"];
export type CounterpartyOverviewPage = components["schemas"]["CounterpartyOverviewPage"];
export type CounterpartyRole = "CUSTOMER" | "SUPPLIER";
export type CounterpartyStatus = "ACTIVE" | "BLOCKED" | "INACTIVE" | "ALL";

/** Kartani oʻzgartirish (1.3): mijoz tomoni — clients.create, YB tomoni — suppliers.create (ikkalasi boʻlsa ikkalasi). */
export function canEditCard(perms: string[] | undefined, customer: boolean, supplier: boolean): boolean {
  const p = perms ?? [];
  return (customer || supplier) && (!customer || p.includes("clients.create")) && (!supplier || p.includes("suppliers.create"));
}
import { formatDate, formatMoney, tashkentIsoDate } from "@/lib/format";
export function canBlockCard(perms: string[] | undefined, customer: boolean, supplier: boolean): boolean {
  const p = perms ?? [];
  return (customer && p.includes("clients.block")) || (supplier && p.includes("suppliers.block"));
}

/** Toʻlov turlari; nomi UI'da `counterparties.paymentType.<qiymat>` dan. */
export const PAYMENT_TYPE_VALUES = ["TRANSFER", "CASH", "ONLINE"] as const;

export const PAYMENT_TYPES = [
  { value: "TRANSFER", label: "Perechisleniye" },
  { value: "CASH", label: "Naqd" },
  { value: "ONLINE", label: "Online" },
];

const KEY = ["counterparties"] as const;

export interface CounterpartyQuery {
  q: string;
  role: CounterpartyRole;
  status: CounterpartyStatus;
  regionId: number | null;
  sort: CounterpartySort;
  desc: boolean;
  page: number;
  size: 20 | 25 | 50 | 100;
}

export type CounterpartySort = "NAME" | "TIN" | "REGION" | "LICENSE";

export function useCounterparties(f: CounterpartyQuery, enabled = true) {
  return useQuery({
    enabled,
    queryKey: [...KEY, "list", f],
    queryFn: () =>
      unwrap(
        api.GET("/api/counterparties", {
          params: {
            query: {
              q: f.q.trim() || undefined,
              role: f.role,
              status: f.status,
              regionId: f.regionId ?? undefined,
              sort: f.sort,
              desc: f.desc || undefined,
              page: f.page - 1,
              size: f.size,
            },
          },
        }),
      ),
    placeholderData: keepPreviousData,
  });
}

/** «Mijozlar» / «Yetkazib beruvchilar» roʻyxati (prototip Counterparties) — toʻliq, filtrlar brauzerda. */
export function useCounterpartyOverview(role: CounterpartyRole, branchId: number | null) {
  return useQuery({
    queryKey: [...KEY, "list", "overview", role, branchId],
    queryFn: () => unwrap(api.GET("/api/counterparties/overview", { params: { query: { role, branchId: branchId ?? undefined } } })),
    placeholderData: keepPreviousData,
  });
}

/** Kartochka oʻng paneli: filiallar boʻyicha qarz, limit, oxirgi sotuv/kirim va toʻlov. */
export function useCounterpartySummary(id: number, role: CounterpartyRole) {
  return useQuery({
    queryKey: [...KEY, "one", id, "summary", role],
    queryFn: () => unwrap(api.GET("/api/counterparties/{id}/summary", { params: { path: { id }, query: { role } } })),
  });
}

export function useCounterparty(id: number | null) {
  return useQuery({
    queryKey: [...KEY, "one", id],
    queryFn: () => unwrap(api.GET("/api/counterparties/{id}", { params: { path: { id: id ?? 0 } } })),
    enabled: id !== null,
  });
}

export function usePriceTypes() {
  return useQuery({ queryKey: ["price-types"], queryFn: () => unwrap(api.GET("/api/price-types")), staleTime: 30_000 });
}

function useCpMutation<T>(fn: (v: T) => Promise<CounterpartyDetail>) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (v: T) => {
      await ensureCsrf();
      return fn(v);
    },
    onSuccess: (c) => {
      qc.setQueryData([...KEY, "one", c.id], c);
      return qc.invalidateQueries({ queryKey: [...KEY, "list"] });
    },
  });
}

export const useSaveCounterparty = () =>
  useCpMutation(({ id, body }: { id?: number; body: CounterpartyRequest }) =>
    id
      ? unwrap(api.PUT("/api/counterparties/{id}", { params: { path: { id } }, body }))
      : unwrap(api.POST("/api/counterparties", { body })),
  );

/** V2-M2: mijozning masʼul menejeri (NULL — olib tashlash). */
export const useSetCounterpartyManager = () =>
  useCpMutation(({ id, employeeId }: { id: number; employeeId: number | null }) =>
    unwrap(api.PUT("/api/counterparties/{id}/manager", { params: { path: { id } }, body: { employeeId: employeeId ?? undefined } })),
  );

export type ManagerAssignRequest = components["schemas"]["ManagerAssignRequest"];

/** V2-M2: ommaviy biriktirish / boshqa xodimga oʻtkazish. */
export function useAssignManagers() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (body: ManagerAssignRequest) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/counterparties/managers/assign", { body }));
    },
    onSuccess: () => qc.invalidateQueries({ queryKey: KEY }),
  });
}

/**
 * V2-M2: ommaviy biriktirishdan oldin — nechta mijozga taʼsir qilishi (server «dryRun», xuddi shu doira va ruxsat; hech narsa
 * oʻzgarmaydi). {@code body} null — soʻralmaydi.
 */
export function useManagerAssignPreview(body: ManagerAssignRequest | null) {
  return useQuery({
    queryKey: [...KEY, "manager-preview", body],
    queryFn: async () => {
      if (body === null) throw new Error("body");
      await ensureCsrf();
      return unwrap(api.POST("/api/counterparties/managers/assign", { body: { ...body, dryRun: true } }));
    },
    enabled: body !== null,
    staleTime: 0,
    retry: false,
  });
}

/** HT-1: xaritadagi nuqtani qoʻlda belgilash. */
export const useSetCounterpartyPoint = () =>
  useCpMutation(({ id, lat, lng }: { id: number; lat: string; lng: string }) =>
    unwrap(api.PUT("/api/counterparties/{id}/point", { params: { path: { id } }, body: { lat: Number(lat), lng: Number(lng) } })),
  );

export const useBlockCounterparty = () =>
  useCpMutation(({ id, reason }: { id: number; reason: string | null }) =>
    reason === null
      ? unwrap(api.POST("/api/counterparties/{id}/unblock", { params: { path: { id } } }))
      : unwrap(api.POST("/api/counterparties/{id}/block", { params: { path: { id } }, body: { reason } })),
  );

export const useActivateCounterparty = () =>
  useCpMutation(({ id, reason }: { id: number; reason: string | null }) =>
    reason === null
      ? unwrap(api.POST("/api/counterparties/{id}/activate", { params: { path: { id } } }))
      : unwrap(api.POST("/api/counterparties/{id}/deactivate", { params: { path: { id } }, body: { reason } })),
  );

export const useSaveLicense = () =>
  useCpMutation(
    ({
      id,
      licenseId,
      body,
    }: {
      id: number;
      licenseId?: number;
      body: { number: string; kind: string; issuedOn?: string; validUntil?: string; controlledAllowed: boolean };
    }) =>
      licenseId
        ? unwrap(api.PUT("/api/counterparties/{id}/licenses/{licenseId}", { params: { path: { id, licenseId } }, body }))
        : unwrap(api.POST("/api/counterparties/{id}/licenses", { params: { path: { id } }, body })),
  );

export const useSaveContract = () =>
  useCpMutation(
    ({
      id,
      contractId,
      body,
    }: {
      id: number;
      contractId?: number;
      body: { branchId: number; number: string; signedOn?: string; validUntil?: string; note?: string };
    }) =>
      contractId
        ? unwrap(api.PUT("/api/counterparties/{id}/contracts/{contractId}", { params: { path: { id, contractId } }, body }))
        : unwrap(api.POST("/api/counterparties/{id}/contracts", { params: { path: { id } }, body })),
  );

export const useSaveTerms = () =>
  useCpMutation(({ id, branchId, body }: { id: number; branchId: number; body: TermsRequest }) =>
    unwrap(api.PUT("/api/counterparties/{id}/terms/{branchId}", { params: { path: { id, branchId } }, body })),
  );

/** «04.10.2026» ↔ «2026-10-04». Notoʻgʻri sana — `null`. */
export function parseUzDate(input: string): string | undefined | null {
  const t = input.trim();
  if (!t) return undefined;
  const m = /^(\d{2})\.(\d{2})\.(\d{4})$/.exec(t);
  if (!m) return null;
  const [, d, mo, y] = m;
  const date = new Date(`${y}-${mo}-${d}T00:00:00Z`);
  if (Number.isNaN(date.getTime()) || date.getUTCDate() !== Number(d) || date.getUTCMonth() + 1 !== Number(mo)) return null;
  return `${y}-${mo}-${d}`;
}

export function formatIsoDate(iso: string | null | undefined): string {
  if (!iso) return "";
  const [y, m, d] = iso.split("-");
  return `${d}.${m}.${y}`;
}

/** Litsenziya holati: muddati oʻtgan / 30 kun ichida tugaydi / amal qiladi / yoʻq. */
export function licenseState(validUntil: string | null | undefined, today: string): "none" | "expired" | "expiring" | "valid" {
  if (!validUntil) return "none";
  if (validUntil < today) return "expired";
  const in30 = new Date(`${today}T00:00:00Z`);
  in30.setUTCDate(in30.getUTCDate() + 30);
  return validUntil <= in30.toISOString().slice(0, 10) ? "expiring" : "valid";
}

/** Bugungi sana Toshkent vaqtida (YYYY-MM-DD). */
export function todayTashkent(now = new Date()): string {
  return tashkentIsoDate(now);
}

/** Summa: «15.000.000» yoki «15000000,50» → «15000000.50»; boʻsh — undefined; xato — null. */
export function parseMoneyInput(input: string): string | undefined | null {
  const t = input.replace(/\s/g, "");
  if (!t) return undefined;
  const normalized = t.includes(",") ? t.replace(/\./g, "").replace(",", ".") : /^\d{1,3}(\.\d{3})+$/.test(t) ? t.replace(/\./g, "") : t;
  return /^\d{1,16}(\.\d{1,2})?$/.test(normalized) ? normalized : null;
}

/** Kartochka hujjat yorligʻi: oxirgi 100 ta hujjat (Buyurtmalar, Sotuvlar, Toʻlovlar, Qaytarishlar, Kirimlar). */
export function useCounterpartyDocuments(
  id: number,
  role: CounterpartyRole,
  section: components["schemas"]["CounterpartyDocumentsPage"]["section"],
  enabled: boolean,
) {
  return useQuery({
    queryKey: [...KEY, "one", id, "documents", role, section],
    queryFn: () => unwrap(api.GET("/api/counterparties/{id}/documents", { params: { path: { id }, query: { role, section } } })),
    enabled,
  });
}

/** Kartochka «Tarix» — audit jurnalidan, yangisi birinchi. */
export function useCounterpartyHistory(id: number, role: CounterpartyRole) {
  return useQuery({
    queryKey: [...KEY, "one", id, "history", role],
    queryFn: () => unwrap(api.GET("/api/counterparties/{id}/history", { params: { path: { id }, query: { role } } })),
  });
}

/** YB kartochkasi «Mahsulotlar»: davr — oxirgi N kun (30, 90) yoki hammasi. */
export function useSupplierProducts(id: number, days: number | null, enabled: boolean) {
  return useQuery({
    queryKey: [...KEY, "one", id, "products", days],
    queryFn: () => unwrap(api.GET("/api/counterparties/{id}/products", { params: { path: { id }, query: { days: days ?? undefined } } })),
    enabled,
    placeholderData: keepPreviousData,
  });
}
