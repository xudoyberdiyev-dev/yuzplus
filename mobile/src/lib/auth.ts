import Constants from "expo-constants";
import { Platform } from "react-native";
import { api, ApiError } from "./api";
import { loginErrorKind, type LoginErrorKind } from "./api-errors";
import { clearPin } from "./pin-store";
import type { components } from "./api-schema";
import { clearSession, getMe, getToken, saveMe, saveSession, type Me } from "./session";
import { unregisterPush } from "./push";
import { outboxItems, reloadOutbox, wipeOutbox } from "./chat";
import { pending, reloadQueue, wipeQueue } from "./queue";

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

/** Oflayn navbat va chat chiqish qutisi telefondan oʻchiriladi. */
export async function wipeLocal(): Promise<void> {
  await wipeQueue();
  await wipeOutbox();
}

/** Chiqishdan oldin: yuborilmagan amallar va xabarlar soni (boʻlsa — tasdiq soʻraladi). */
export async function unsentCount(): Promise<number> {
  try {
    return (await pending()).length + (await outboxItems()).length;
  } catch {
    return 0;
  }
}

/** Yangi sessiya: boshqa xodim kirdi — avvalgisining mahalliy navbati oʻchiriladi; aks holda navbat qayta oʻqiladi. */
async function startSession(token: string, me: Me): Promise<void> {
  const prev = await getMe().catch(() => null);
  if (prev !== null && prev.id !== me.id) await wipeLocal();
  await saveSession(token, me);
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

/** Chiqish: server tokenni bekor qiladi (internet boʻlmasa ham telefondagi maʼlumot oʻchiriladi). */
export async function logout(): Promise<void> {
  await unregisterPush();
  try {
    await api("/api/mobile/auth/logout", { method: "POST" });
  } catch {
    // tarmoq yoʻq yoki token allaqachon yaroqsiz — baribir mahalliy tozalaymiz
  }
  await clearSession();
  await clearPin();
  await wipeLocal();
}
