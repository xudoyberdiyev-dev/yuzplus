"use client";

import { keepPreviousData, useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { ensureCsrf, useScopeBranchId } from "@/features/auth/session";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import type { MutationHandlers } from "@/lib/api/mutation-handlers";

export type Employee = components["schemas"]["Employee"];
export type CreateEmployeeRequest = components["schemas"]["CreateEmployeeRequest"];
export type UpdateEmployeeRequest = components["schemas"]["UpdateEmployeeRequest"];

const KEY = ["employees"] as const;

/** Xodimlar (F1): standart — tepada tanlangan filial xodimlari; `all` — koʻrish mumkin boʻlgan barchasi. */
export function useEmployees(scope: "selected" | "all" = "selected") {
  const selected = useScopeBranchId();
  const branchId = scope === "all" ? null : selected;
  return useQuery({
    queryKey: [...KEY, "list", branchId ?? "all"],
    queryFn: () => unwrap(api.GET("/api/employees", { params: { query: branchId === null ? {} : { branchId } } })),
  });
}

/** `handlers` — mutatsiya darajasidagi natija (oyna yopilsa ham ishlaydi); berilsa, mutatsiya keshda qolmaydi (`gcTime: 0`). */
function useEmployeeMutation<T, R = Employee>(fn: (v: T) => Promise<R>, handlers?: MutationHandlers<T, R>) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (v: T) => {
      await ensureCsrf();
      return fn(v);
    },
    ...(handlers ? { gcTime: 0, onError: handlers.onError, onSettled: handlers.onSettled } : {}),
    onSuccess: async (data: R, v: T) => {
      // Avval natija xabari, keyin roʻyxatlar yangilanadi
      handlers?.onSuccess?.(data, v);
      // Xodim roʻyxati usta holatida, oʻrinlarda va kassalarda ham koʻrinadi
      await Promise.all([
        qc.invalidateQueries({ queryKey: KEY }),
        qc.invalidateQueries({ queryKey: ["setup"] }),
        qc.invalidateQueries({ queryKey: ["money-accounts"] }),
      ]);
    },
  });
}

export const useUpdateEmployee = () =>
  useEmployeeMutation(({ id, body }: { id: number; body: UpdateEmployeeRequest }) =>
    unwrap(api.PUT("/api/employees/{id}", { params: { path: { id } }, body })),
  );

/** XB5: kompaniya boʻyicha jami oʻrinlar; {@code branchId} berilsa — shu filialdagisi ham. */
export function useSeats(branchId: number | null = null) {
  return useQuery({
    queryKey: [...KEY, "seats", branchId ?? "all"],
    queryFn: () => unwrap(api.GET("/api/employees/seats", { params: { query: branchId === null ? {} : { branchId } } })),
  });
}

/** XB3: rollar boʻyicha qisqa maʼlumot (staff.view bilan) — qamrov va rol filtri uchun, matritsasiz. */
export function useRoleSummary() {
  return useQuery({ queryKey: ["roles", "summary"], queryFn: () => unwrap(api.GET("/api/roles/summary")) });
}

/** Login taklifi (ism + familiya) va kiritilgan login boʻshligi — serverda tekshiriladi. */
export function useLoginCheck(q: { firstName: string; lastName: string; login: string; exceptId?: number; branchId?: number } | null) {
  return useQuery({
    queryKey: [...KEY, "login-check", q],
    enabled: q !== null,
    staleTime: 5_000,
    placeholderData: keepPreviousData,
    queryFn: () =>
      unwrap(
        api.GET("/api/employees/login-check", {
          params: {
            query: {
              firstName: q?.firstName || undefined,
              lastName: q?.lastName || undefined,
              login: q?.login || undefined,
              exceptId: q?.exceptId,
              branchId: q?.branchId,
            },
          },
        }),
      ),
  });
}

export const useCreateEmployee = () => useEmployeeMutation((body: CreateEmployeeRequest) => unwrap(api.POST("/api/employees", { body })));

export const useBlockEmployee = () =>
  useEmployeeMutation(({ id, reason }: { id: number; reason: string }) =>
    unwrap(api.POST("/api/employees/{id}/block", { params: { path: { id } }, body: { reason } })),
  );

export const useUnblockEmployee = () =>
  useEmployeeMutation((id: number) => unwrap(api.POST("/api/employees/{id}/unblock", { params: { path: { id } } })));

export type ResetPasswordBody = { id: number; temporaryPassword: string };

/**
 * Xodimga yangi vaqtinchalik parol. Natija mutatsiya darajasida (`handlers`): `mutate(…, { onSuccess })` dagi chaqiruv
 * callback’lari keyingi `mutate`/`reset()` da yoʻqoladi — ikki marta bosishda parol almashib, oyna chiqmasdi (29.12).
 * `gcTime: 0` — vaqtinchalik parol (oʻzgaruvchilar) mutatsiya keshida qolmaydi.
 */
export function useResetPassword(handlers: MutationHandlers<ResetPasswordBody, Employee> = {}) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, temporaryPassword }: ResetPasswordBody) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/employees/{id}/reset-password", { params: { path: { id } }, body: { temporaryPassword } }));
    },
    gcTime: 0,
    ...handlers,
    onSuccess: async (saved, v) => {
      // Avval natija (parol oynasi), keyin roʻyxatlar yangilanadi
      handlers.onSuccess?.(saved, v);
      await Promise.all([qc.invalidateQueries({ queryKey: KEY }), qc.invalidateQueries({ queryKey: ["setup"] })]);
    },
  });
}

/** E3: Buxgalterga barcha filiallar doirasi — faqat Direktor. */
export const useSetAllBranches = () =>
  useEmployeeMutation(({ id, enabled }: { id: number; enabled: boolean }) =>
    unwrap(api.POST("/api/employees/{id}/all-branches", { params: { path: { id } }, body: { enabled } })),
  );

/** Qidiruv: ism, login yoki rol boʻyicha (katta-kichik harf farqsiz). */
export type EmployeeJournal = components["schemas"]["Journal"];

/** Xodim kartasi (prototip AdminStaff): kirishlar, harakatlar, ochiq sessiyalar, PIN holati. */
export function useEmployeeJournal(id: number) {
  return useQuery({
    queryKey: [...KEY, "journal", id],
    queryFn: () => unwrap(api.GET("/api/employees/{id}/journal", { params: { path: { id } } })),
  });
}

export const useEndSessions = (handlers?: MutationHandlers<number, { ended: number }>) =>
  useEmployeeMutation((id: number) => unwrap(api.POST("/api/employees/{id}/end-sessions", { params: { path: { id } } })), handlers);

export const useResetPin = (handlers?: MutationHandlers<number, Employee>) =>
  useEmployeeMutation((id: number) => unwrap(api.POST("/api/employees/{id}/reset-pin", { params: { path: { id } } })), handlers);

export function filterEmployees(list: Employee[], query: string): Employee[] {
  const q = query.trim().toLocaleLowerCase("uz");
  if (!q) return list;
  return list.filter((e) => [e.fullName, e.login, e.roleName].some((v) => v.toLocaleLowerCase("uz").includes(q)));
}

export function useBranches() {
  return useQuery({ queryKey: ["branches"], queryFn: () => unwrap(api.GET("/api/branches")) });
}
