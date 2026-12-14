import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";

/**
 * TZ5-1: dastur qobigʻi (me, profil, filiallar, nishonlar, xabarlar, bildirishnomalar) sahifa ochilganda bitta `GET /api/shell`
 * soʻrovida keladi. Har qism oʻz soʻrovi (useMe, useProfile …) ichida {@link fromShell} orqali olinadi: sahifa yuklanishidagi
 * birinchi chaqiruv qobiqni soʻraydi, qolganlari shu javobdan oladi (har qism bir marta). Keyingi yangilashlar (polling, SSE,
 * mutatsiyadan keyingi invalidatsiya) va qobiq xatosi — oʻsha qismning oʻz endpointi orqali (avvalgidek).
 */
export type Shell = components["schemas"]["ShellView"];
export type ShellPart = "me" | "profile" | "branches" | "badges" | "unread" | "notifications";

/** Qobiq javobi shu vaqt ichida ishlatiladi (sahifa ochilishidagi bir toʻlqin). */
export const SHELL_WINDOW_MS = 10_000;

type Loader = () => Promise<Shell>;

interface State {
  at: number;
  promise: Promise<Shell | null>;
  used: Set<ShellPart>;
}

let state: State | null = null;
let load: Loader = () => unwrap(api.GET("/api/shell"));

/**
 * Qismni qobiqdan oladi; qobiq yoʻq/eskirgan/xato boʻlsa yoki qism allaqachon olingan boʻlsa — `fallback` (oʻz endpointi).
 * `badges` faqat filial tanlanmaganda (branchId null) qobiqdan olinadi — qobiq filialsiz soʻraladi.
 */
export async function fromShell<K extends ShellPart>(
  part: K,
  fallback: () => Promise<NonNullable<Shell[K]>>,
  now: () => number = Date.now,
): Promise<NonNullable<Shell[K]>> {
  if (state === null) {
    state = { at: now(), promise: load().catch(() => null), used: new Set() };
  }
  const s = state;
  if (now() - s.at > SHELL_WINDOW_MS || s.used.has(part)) return fallback();
  s.used.add(part);
  const shell = await s.promise;
  const value = shell?.[part];
  return value == null ? fallback() : (value as NonNullable<Shell[K]>);
}

/** Kirish/chiqishda: oldingi foydalanuvchi qobigʻi ishlatilmaydi; keyingi birinchi chaqiruv yangi qobiq soʻraydi. */
export function resetShell() {
  state = null;
}

/** Faqat testlar uchun: qobiq yuklovchisini almashtirish. */
export function setShellLoaderForTests(loader: Loader | null) {
  load = loader ?? (() => unwrap(api.GET("/api/shell")));
  state = null;
}
