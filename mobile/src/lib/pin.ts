// PIN qoidalari — sof funksiyalar (testlanadi). Saqlash: src/lib/pin-store.ts
export const PIN_LENGTH = 4;
export const PIN_MAX_ATTEMPTS = 5;

export type PinState = { failed: number };

/** Faqat raqam, uzunligi PIN_LENGTH dan oshmaydi. */
export function pushDigit(current: string, digit: string): string {
  if (!/^\d$/.test(digit) || current.length >= PIN_LENGTH) return current;
  return current + digit;
}

export function popDigit(current: string): string {
  return current.slice(0, -1);
}

export function isComplete(pin: string): boolean {
  return pin.length === PIN_LENGTH && /^\d+$/.test(pin);
}

/** Xato urinishdan keyingi holat: qolgan urinishlar va bloklanganmi (login/parol talab qilinadi). */
export function afterFailure(state: PinState): { state: PinState; left: number; locked: boolean } {
  const failed = state.failed + 1;
  const left = Math.max(0, PIN_MAX_ATTEMPTS - failed);
  return { state: { failed }, left, locked: left === 0 };
}

/** PIN qurilmaga bogʻlangan tuz bilan xeshlanadi — PIN ochiq holda saqlanmaydi. */
export function pinMaterial(pin: string, salt: string): string {
  return `yuzplus-pin:v1:${salt}:${pin}`;
}

export type PinCheck = { ok: true } | { ok: false; left: number; locked: boolean };

/** checkPin uchun saqlash amallari (SecureStore + xesh) — testda soxta xotira beriladi. */
export type PinCheckDeps = {
  read(): Promise<{ hash: string | null; salt: string | null; failed: string | null }>;
  setFailed(failed: number): Promise<void>;
  digest(pin: string, salt: string): Promise<string>;
  clear(): Promise<void>;
};

/** Asinxron funksiyani ketma-ket bajaradi (promise zanjiri — mutex): keyingi chaqiruv oldingisi tugagach boshlanadi. */
export function serialized<A extends unknown[], R>(fn: (...args: A) => Promise<R>): (...args: A) => Promise<R> {
  let tail: Promise<unknown> = Promise.resolve();
  return (...args: A) => {
    const run = tail.then(() => fn(...args));
    tail = run.catch(() => undefined);
    return run;
  };
}

/** PIN tekshiruvi: parallel chaqiruvlar hisoblagichni bir xil oʻqimasligi uchun ketma-ket bajariladi. */
export function makeCheckPin(deps: PinCheckDeps): (pin: string) => Promise<PinCheck> {
  return serialized(async (pin: string): Promise<PinCheck> => {
    const { hash, salt, failed } = await deps.read();
    if (!hash || !salt) return { ok: false, left: 0, locked: true };
    // Hisoblagich solishtirishdan OLDIN oshiriladi: ilova tekshiruv paytida oʻldirilsa ham urinish hisobda qoladi
    const next = afterFailure({ failed: Number(failed ?? "0") || 0 });
    await deps.setFailed(next.state.failed);
    if ((await deps.digest(pin, salt)) === hash) {
      await deps.setFailed(0);
      return { ok: true };
    }
    if (next.locked) await deps.clear();
    return { ok: false, left: next.left, locked: next.locked };
  });
}
