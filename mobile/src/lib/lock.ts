import { useSyncExternalStore } from "react";
import { AppState } from "react-native";
import { router } from "expo-router";
import { onAppState, type LockState } from "./lock-core";

/**
 * Ilova qulfi holati — faqat xotirada (diskka yozilmaydi): ilova qayta ishga tushsa doim qulf.
 * Ochiladi faqat: toʻgʻri PIN (checkPin), barmoq izi yoki login/parol endigina oʻtganda.
 */
let state: LockState = { unlocked: false, hiddenAt: null };
const listeners = new Set<() => void>();

function set(next: LockState): void {
  const changed = next.unlocked !== state.unlocked;
  state = next;
  if (changed) for (const l of listeners) l();
}

export function isUnlocked(): boolean {
  return state.unlocked;
}

export function markUnlocked(): void {
  set({ unlocked: true, hiddenAt: null });
}

export function lockApp(): void {
  set({ unlocked: false, hiddenAt: null });
}

export function subscribeLock(fn: () => void): () => void {
  listeners.add(fn);
  return () => void listeners.delete(fn);
}

export function useUnlocked(): boolean {
  return useSyncExternalStore(subscribeLock, isUnlocked, isUnlocked);
}

/** Fonda LOCK_AFTER_MS dan uzoq turilsa — qaytganda qulf (darvoza PIN ekraniga yoʻnaltiradi). */
export function startAutoLock(): () => void {
  const sub = AppState.addEventListener("change", (s) => set(onAppState(state, s, Date.now())));
  return () => sub.remove();
}

/**
 * PIN/barmoq izi toʻgʻri: ochiladi va darvoza ochgan PIN ekranidan oldingi ekranga qaytiladi
 * (masalan, fondan qaytganda toʻldirilayotgan xarajat yoki havola bilan ochilgan manzil), boʻlmasa — /home.
 */
export function finishUnlock(): void {
  markUnlocked();
  if (router.canGoBack()) router.back();
  else router.replace("/home");
}
