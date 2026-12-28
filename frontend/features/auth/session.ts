"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { api, unwrap } from "@/lib/api/client";
import { syncBrowserCompanyScope } from "@/lib/company-scope";
import { fromShell, resetShell } from "@/lib/api/shell";
import { clearMaintenance } from "@/lib/api/query-client";
import { useBranchStore } from "@/lib/stores/branch";
import { CSRF_COOKIE, CSRF_HEADER, readCookie } from "@/lib/api/csrf";
import type { components } from "@/lib/api/schema";
import type { MutationHandlers } from "@/lib/api/mutation-handlers";

export type Me = components["schemas"]["MeResponse"];

export const ME_QUERY_KEY = ["auth", "me"] as const;

/** XSRF-TOKEN cookie'sini o'rnatadi (login va boshqa POST'lardan oldin bir marta). */
export async function ensureCsrf(): Promise<void> {
  if (typeof document !== "undefined" && readCookie(document.cookie, CSRF_COOKIE)) return;
  await unwrap(api.GET("/api/auth/csrf"));
}

/** Logout Spring Security filtri — OpenAPI'da yo'q, shuning uchun oddiy fetch. */

/**
 * F1: maʼlumot doirasi uchun filial — «Barcha filiallar» huquqli foydalanuvchi tepada tanlagan filial
 * (`null` — barcha filiallar). Bir filiallik xodim uchun `null`: server baribir oʻz filiali bilan cheklaydi.
 */
export function useScopeBranchId(): number | null {
  const me = useMe();
  const selected = useBranchStore((s) => s.branchId);
  return me.data?.allBranches ? selected : null;
}

/** Joriy foydalanuvchi. 401 — sessiya yo'q (xato sifatida qaytadi, qayta urinilmaydi). */
export function useMe() {
  return useQuery({
    queryKey: ME_QUERY_KEY,
    queryFn: async () => {
      const me = await fromShell("me", () => unwrap(api.GET("/api/auth/me")));
      syncBrowserCompanyScope(me.company?.id); // SA0-3: boshqa kompaniyaning qoralamalari ochilmasin
      return me;
    },
    staleTime: 5 * 60_000,
  });
}

export function useLogin() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (body: { login: string; password: string }) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/auth/login", { body }));
    },
    onSuccess: (me) => {
      syncBrowserCompanyScope(me.company?.id);
      resetShell();
      clearMaintenance(qc);
      qc.setQueryData(ME_QUERY_KEY, me);
    },
  });
}

export type ChangePasswordBody = { currentPassword: string; newPassword: string };

/**
 * Natija — mutatsiya darajasida (`handlers`): `mutate(…, { onSuccess })` dagi chaqiruv callback’lari keyingi `mutate`, `reset()`
 * yoki oyna yopilganda yoʻqoladi (ikki marta bosish — parol almashadi, xabar chiqmaydi; sinovchi, 29.12).
 */
export function useChangePassword(handlers: MutationHandlers<ChangePasswordBody> = {}) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (body: ChangePasswordBody) => {
      await ensureCsrf();
      await unwrap(api.POST("/api/auth/password", { body }));
    },
    // Parol (oʻzgaruvchilar) mutatsiya keshida qolmasin: tugashi bilan oʻchiriladi.
    gcTime: 0,
    onError: handlers.onError,
    onSettled: handlers.onSettled,
    // Keshni darhol yangilaymiz: aks holda AuthGate eski `mustChangePassword` ni koʻrib, /password ga qaytaradi.
    onSuccess: (data, variables) => {
      qc.setQueryData<Me>(ME_QUERY_KEY, (me) => (me ? { ...me, mustChangePassword: false } : me));
      handlers.onSuccess?.(data, variables);
      return qc.invalidateQueries({ queryKey: ME_QUERY_KEY });
    },
  });
}

export function useLogout() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async () => {
      await ensureCsrf();
      const res = await fetch("/api/auth/logout", {
        method: "POST",
        credentials: "same-origin",
        headers: csrfHeader(),
      });
      if (!res.ok && res.status !== 401) throw new Error("logout");
      resetShell();
    },
    onSettled: () => qc.clear(),
  });
}

function csrfHeader(): Record<string, string> {
  const token = readCookie(document.cookie, CSRF_COOKIE);
  return token ? { [CSRF_HEADER]: token } : {};
}

/** Login sahifasidan keyin qaytish uchun xavfsiz ichki yo'l (ochiq yo'naltirishdan himoya). */
export function safeNext(next: string | null | undefined): string {
  if (!next || !next.startsWith("/") || next.startsWith("//") || next.startsWith("/login")) return "/";
  // XV-17: teskari slesh (`/\evil.com`) va boshqaruv belgilari — brauzerlar `\` ni `/` deb oʻqiydi (tashqi manzil)
  if (/[\\\u0000-\u001f\u007f]/.test(next)) return "/";
  try {
    const base = "http://yuzplus.invalid";
    const url = new URL(next, base);
    if (url.origin !== base) return "/";
  } catch {
    return "/";
  }
  return next;
}
