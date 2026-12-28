import Constants from "expo-constants";
import { Platform } from "react-native";
import { api, ApiError } from "./api";
import { loginErrorKind, type LoginErrorKind } from "./api-errors";
import { runLogout, type LogoutOptions } from "./logout-core";
import { clearPin } from "./pin-store";
import { lockApp, markUnlocked } from "./lock";
import type { components } from "./api-schema";
import { clearSession, getToken, saveMe, saveSession, type Me } from "./session";
import { unregisterPush } from "./push";
import { flushChat, outboxOrphanTarget, reloadOutbox, unsentChatCount, wipeOutbox } from "./chat";
import { claimOrphanItems, discardOrphanItems, queueOrphanTargets, reloadQueue, unsentQueueCount, wipeQueue } from "./queue";

// Mobil kirish (M2): POST /api/mobile/auth/login → qurilma tokeni (faqat haydovchi). Keyin ilovada PIN.
export type { LoginErrorKind };

export class LoginError extends Error {
  /** Server matni (masalan, «Qolgan urinishlar: 3») — boʻlsa, shu koʻrsatiladi. */
  constructor(
    readonly kind: LoginErrorKind,
    readonly detail?: string,
  ) {
    super(kind);
  }
}

function deviceName(): string {
  const name = Constants.deviceName ?? "Telefon";
  return `${name} · ${Platform.OS === "android" ? "Android" : Platform.OS} ${String(Platform.Version)}`.slice(0, 160);
}

/** Aniq chiqishda (tasdiq bilan): oflayn navbat va chat chiqish qutisi telefondan oʻchiriladi (hammaniki). */
export async function wipeLocal(): Promise<void> {
  await wipeQueue();
  await wipeOutbox();
}

/**
 * Kirgandan keyin banner «Men yaratganman — yuborish»: sessiyasiz koʻchirishda egasi aniqlanmagan yozuvlar
 * (navbat, xatolar, chat) joriy xodimga bogʻlanadi va yuboriladi.
 */
export async function claimOrphans(): Promise<number> {
  const n = await claimOrphanItems([...queueOrphanTargets, outboxOrphanTarget]);
  void flushChat();
  return n;
}

/** Banner «Oʻchirish»: egasizlar oʻchiriladi; navbatga allaqachon olinganlarining (har qanday xodim) rasmlari saqlanadi. */
export function discardOrphans(): Promise<void> {
  return discardOrphanItems([...queueOrphanTargets, outboxOrphanTarget]);
}

/**
 * Chiqishdan oldin: telefondagi yuborilmagan amallar, rad etilganlar, egasi aniqlanmagan yozuvlar va xabarlar soni
 * (har qanday xodimniki — chiqishda hammasi oʻchadi; boʻlsa — tasdiq soʻraladi). Oʻqib boʻlmasa — 1 (baribir soʻraladi).
 */
export async function unsentCount(): Promise<number> {
  try {
    return (await unsentQueueCount()) + (await unsentChatCount());
  } catch {
    return 1;
  }
}

/**
 * Yangi sessiya: navbat fayldan qayta oʻqiladi — faqat kirgan xodimniki koʻrinadi va yuboriladi.
 * Boshqa xodimniki (masalan, sessiyasi tugagan A) oʻchirilmaydi: A qayta kirsa, uning nomidan yuboriladi.
 */
async function startSession(token: string, me: Me): Promise<void> {
  // Yangi kirish — yangi PIN (oldingi seansdan qolgan PIN bilan ochib boʻlmasin); login/parol oʻtdi — ilova ochiq
  await clearPin();
  await saveSession(token, me);
  markUnlocked();
  reloadQueue();
  reloadOutbox();
}

export async function login(user: string, password: string): Promise<void> {
  try {
    const r = await api<components["schemas"]["MobileLoginResponse"]>("/api/mobile/auth/login", {
      method: "POST",
      auth: false,
      body: { login: user, password, device: deviceName() },
    });
    await startSession(r.token, r.me);
  } catch (e) {
    if (e instanceof ApiError) {
      const kind = e.problem.status === 0 ? "network" : loginErrorKind(e.problem.status, e.problem.code);
      throw new LoginError(kind, kind === "credentials" || kind === "locked" ? e.problem.detail : undefined);
    }
    throw new LoginError("network");
  }
}

/** Vaqtinchalik parol bilan kirib, shu yerda yangi parol oʻrnatish → token (POST /api/mobile/auth/password). */
export async function loginWithNewPassword(user: string, currentPassword: string, newPassword: string): Promise<void> {
  try {
    const body: components["schemas"]["MobilePasswordRequest"] = { login: user, currentPassword, newPassword, device: deviceName() };
    const r = await api<components["schemas"]["MobileLoginResponse"]>("/api/mobile/auth/password", { method: "POST", auth: false, body });
    await startSession(r.token, r.me);
  } catch (e) {
    if (e instanceof ApiError) {
      const kind = e.problem.status === 0 ? "network" : loginErrorKind(e.problem.status, e.problem.code);
      throw new LoginError(kind, kind === "credentials" || kind === "locked" ? e.problem.detail : undefined);
    }
    throw new LoginError("network");
  }
}

/** Serverdan joriy maʼlumot (GET /api/auth/me) — kalitlar oʻzgarganini bilish uchun. Internet yoʻq — null. */
export async function refreshMe(): Promise<Me | null> {
  if ((await getToken()) === null) return null;
  try {
    const me = await api<Me>("/api/auth/me");
    await saveMe(me);
    return me;
  } catch {
    return null;
  }
}

export async function hasSession(): Promise<boolean> {
  return (await getToken()) !== null;
}

/**
 * Chiqish: server tokenni bekor qiladi (internet boʻlmasa ham mahalliy sessiya tozalanadi).
 * Oflayn navbat faqat {@code wipe: true} da (aniq «Chiqish», tasdiq bilan) oʻchiriladi; PIN yoʻlida saqlanadi.
 */
export function logout(opts: LogoutOptions = {}): Promise<void> {
  return runLogout(
    { unregisterPush, revoke: () => api("/api/mobile/auth/logout", { method: "POST" }), clearSession, clearPin, wipeLocal },
    opts,
  ).finally(lockApp);
}
