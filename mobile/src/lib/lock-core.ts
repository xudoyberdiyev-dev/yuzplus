// Ilova qulfi — sof funksiyalar (testlanadi). Holat va AppState: src/lib/lock.ts, darvoza: src/app/_layout.tsx

/** Fonda shundan uzoq turilsa (ms) — qaytganda PIN qayta soʻraladi. */
export const LOCK_AFTER_MS = 5 * 60_000;

export type GuardTarget = "/login" | "/pin" | "/pin-set";

/** Seans va PINsiz ham ochiladigan marshrutlar: boshlanish (oʻzi yoʻnaltiradi) va login. */
export const PUBLIC_ROUTES: readonly string[] = ["/", "/login"];

/** Marshrut yoʻli: soʻrov/xesh va oxirgi «/» olib tashlanadi. */
export function normalizeRoute(route: string): string {
  const path = route.split(/[?#]/)[0] ?? "";
  const trimmed = path.replace(/\/+$/, "");
  return trimmed === "" ? "/" : trimmed.startsWith("/") ? trimmed : `/${trimmed}`;
}

/**
 * Har marshrut uchun darvoza: null — ochish mumkin, aks holda — shu ekranga yoʻnaltirish.
 * - seans yoʻq → login;
 * - seans bor, PIN yoʻq: faqat login endigina oʻtgan (ochilgan) boʻlsa PIN oʻrnatish, aks holda login qayta;
 * - PIN bor, ochilmagan → PIN ekrani (pin-set ham: eski PINni bilmasdan almashtirib boʻlmaydi).
 */
export function routeGuard(route: string, hasSession: boolean, hasPin: boolean, unlocked: boolean): GuardTarget | null {
  const r = normalizeRoute(route);
  if (PUBLIC_ROUTES.includes(r)) return null;
  if (!hasSession) return "/login";
  if (!hasPin) return unlocked ? (r === "/pin-set" ? null : "/pin-set") : "/login";
  if (r === "/pin") return null;
  return unlocked ? null : "/pin";
}

export type LockState = { unlocked: boolean; hiddenAt: number | null };

/** Fonda turilgan vaqt chegaradan oshdimi (soat orqaga surilgan boʻlsa ham — qulf). */
export function shouldRelock(hiddenAt: number | null, now: number, after: number = LOCK_AFTER_MS): boolean {
  if (hiddenAt === null) return false;
  const elapsed = now - hiddenAt;
  return elapsed < 0 || elapsed >= after;
}

/** AppState oʻzgarishi: faol emas — yashiringan vaqt (birinchisi) yoziladi; faol — chegaradan oshgan boʻlsa qulf. */
export function onAppState(s: LockState, appState: string, now: number, after: number = LOCK_AFTER_MS): LockState {
  if (appState !== "active") return s.hiddenAt === null ? { ...s, hiddenAt: now } : s;
  return { unlocked: s.unlocked && !shouldRelock(s.hiddenAt, now, after), hiddenAt: null };
}
