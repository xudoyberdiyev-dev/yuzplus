import * as SecureStore from "expo-secure-store";
import type { components } from "./api-schema";

// Qurilma tokeni va haydovchi maʼlumoti — faqat SecureStore'da (Android Keystore bilan shifrlangan).
const K = { token: "yuzplus.token", me: "yuzplus.me" } as const;

export type Me = components["schemas"]["MeResponse"];

// HV-2: kirish/chiqish kuzatuvchilari («Yangi imkoniyatlar» kaliti boshqa haydovchi uchun qayta oʻqilsin).
const listeners = new Set<() => void>();

export function onSessionChange(fn: () => void): () => void {
  listeners.add(fn);
  return () => listeners.delete(fn);
}

function changed(): void {
  listeners.forEach((l) => l());
}

export async function saveSession(token: string, me: Me): Promise<void> {
  await SecureStore.setItemAsync(K.token, token);
  await SecureStore.setItemAsync(K.me, JSON.stringify(me));
  changed();
}

/** Haydovchi maʼlumotini yangilash (tokenga tegmaydi) — masalan, «Yangi imkoniyatlar» kaliti yoqilganda. */
export async function saveMe(me: Me): Promise<void> {
  await SecureStore.setItemAsync(K.me, JSON.stringify(me));
}

export function getToken(): Promise<string | null> {
  return SecureStore.getItemAsync(K.token);
}

export async function getMe(): Promise<Me | null> {
  const raw = await SecureStore.getItemAsync(K.me);
  return raw ? (JSON.parse(raw) as Me) : null;
}

export async function clearSession(): Promise<void> {
  await Promise.all(Object.values(K).map((k) => SecureStore.deleteItemAsync(k)));
  changed();
}
