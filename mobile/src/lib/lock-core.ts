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

/** Bir lahzadagi ikki soat: devor (`Date.now()`) va monoton (`performance.now()`; boʻlmasa NaN). */
export type Clock = { wall: number; mono: number };

export type LockState = { unlocked: boolean; hidden: Clock | null };

/** Devor soati monoton soatdan shuncha (ms) ortda qolsa — soat orqaga surilgan deb hisoblanadi. */
export const CLOCK_SKEW_MS = 30_000;

/**
 * Fonda turilgan vaqt chegaradan oshdimi. Qulf (xavfsiz tomonga), agar:
 * - devor YOKI monoton soat boʻyicha oʻtgan vaqt ≥ chegara;
 * - biror soat orqaga ketgan (oʻtgan vaqt < 0);
 * - devor soati boʻyicha oʻtgan vaqt monotondan CLOCK_SKEW_MS dan koʻp kam (soat orqaga surilgan).
 * Monoton soat nomaʼlum (NaN) boʻlsa — faqat devor soati tekshiriladi.
 *
 * Qolgan xavf (native modulsiz yopib boʻlmaydi): RN `performance.now()` qurilma chuqur uyquda
 * (ekran oʻchgan, Doze/iOS suspend) turganda deyarli oʻsmaydi. Shu paytda soat ham orqaga surilsa,
 * ikkala soat ham «kam vaqt oʻtdi» deydi va qulf tushmaydi. Buning uchun qurilmaning oʻz ekran qulfini
 * ochish kerak (OS himoyasi); toʻliq yechim — SystemClock.elapsedRealtime / CLOCK_BOOTTIME (native).
 */
export function shouldRelock(hidden: Clock | null, now: Clock, after: number = LOCK_AFTER_MS): boolean {
  if (hidden === null) return false;
  const wall = now.wall - hidden.wall;
  if (!(wall >= 0) || wall >= after) return true;
  const mono = now.mono - hidden.mono;
  if (Number.isNaN(mono)) return false;
  return mono < 0 || mono >= after || wall < mono - CLOCK_SKEW_MS;
}

/** AppState oʻzgarishi: faol emas — yashiringan vaqt (birinchisi) yoziladi; faol — chegaradan oshgan boʻlsa qulf. */
export function onAppState(s: LockState, appState: string, now: Clock, after: number = LOCK_AFTER_MS): LockState {
  if (appState !== "active") return s.hidden === null ? { ...s, hidden: now } : s;
  return { unlocked: s.unlocked && !shouldRelock(s.hidden, now, after), hidden: null };
}
