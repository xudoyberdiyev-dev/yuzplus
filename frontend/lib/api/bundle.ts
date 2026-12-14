/**
 * TZ5-3: panel bitta yigʻma soʻrovda (masalan, `/api/marking/panel`). Har qism (useQuery) oʻz `queryFn` ida {@link Bundle.take}
 * orqali oladi: sahifa ochilishidagi birinchi chaqiruv yigʻmani soʻraydi, qolgan qismlar shu javobdan (har qism bir marta).
 * Keyingi yangilashlar (polling, SSE, mutatsiyadan keyingi invalidatsiya), yigʻma xatosi va oyna tugagach — qismning oʻz
 * endpointi (avvalgidek). Sahifa yopilganda `reset()` — keyingi ochilishda yana bitta yigʻma.
 * Qism qiymati null boʻlishi mumkin (masalan, faol ish yoʻq) — yigʻma kelgan boʻlsa null ham javob hisoblanadi.
 */
export const BUNDLE_WINDOW_MS = 10_000;

export interface Bundle<T extends object> {
  take<K extends keyof T>(part: K, fallback: () => Promise<T[K]>): Promise<T[K]>;
  reset(): void;
}

export function makeBundle<T extends object>(load: () => Promise<T>, now: () => number = Date.now): Bundle<T> {
  let state: { at: number; promise: Promise<T | null>; used: Set<keyof T> } | null = null;
  return {
    async take(part, fallback) {
      if (state === null) state = { at: now(), promise: load().catch(() => null), used: new Set() };
      const s = state;
      if (now() - s.at > BUNDLE_WINDOW_MS || s.used.has(part)) return fallback();
      s.used.add(part);
      const value = await s.promise;
      if (value === null) return fallback();
      return (value[part] ?? null) as T[typeof part];
    },
    reset() {
      state = null;
    },
  };
}
