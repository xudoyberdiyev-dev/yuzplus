import { useSyncExternalStore } from "react";
import { AppState } from "react-native";
import { router } from "expo-router";
import { onAppState, type Clock, type LockState } from "./lock-core";

/**
 * Ilova qulfi holati — faqat xotirada (diskka yozilmaydi): ilova qayta ishga tushsa doim qulf.
 * Ochiladi faqat: toʻgʻri PIN (checkPin), barmoq izi yoki login/parol endigina oʻtganda.
 */
let state: LockState = { unlocked: false, hidden: null };
/** Qulf paytida kelgan ochish soʻrovi (bildirishnoma) — faqat oxirgisi, ochilgandan keyin bajariladi. */
let pendingOpen: (() => void) | null = null;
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
  set({ unlocked: true, hidden: null });
}

/** Seans tugadi/chiqildi: qulf va kutilayotgan ochish soʻrovi bekor (boshqa foydalanuvchiga oʻtmasin). */
export function lockApp(): void {
  pendingOpen = null;
  set({ unlocked: false, hidden: null });
}

/**
 * Bildirishnoma kabi tashqi ochish: ochiq boʻlsa — darhol; qulf boʻlsa — PIN ekrani ustiga ikkinchi
 * ekran (va ikkinchi PIN) qoʻyilmaydi, soʻrov ochilgandan keyin bajariladi.
 */
export function openWhenUnlocked(fn: () => void): void {
  if (state.unlocked) fn();
  else pendingOpen = fn;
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
  const sub = AppState.addEventListener("change", (s) => set(onAppState(state, s, clockNow())));
  return () => sub.remove();
}

/** Devor va monoton soat (soatni orqaga surib qulfni aylanib oʻtmaslik uchun; qolgan xavf — lock-core.ts). */
function clockNow(): Clock {
  const perf = (globalThis as { performance?: { now?: () => number } }).performance;
  return { wall: Date.now(), mono: typeof perf?.now === "function" ? perf.now() : NaN };
}

/** Ilova faolmi (fon/inactive — «soʻnggi ilovalar» rasmida maʼlumot koʻrinmasin, qopqoq uchun). */
let appActive = AppState.currentState === "active" || AppState.currentState == null;
const activeListeners = new Set<() => void>();
AppState.addEventListener("change", (s) => {
  const next = s === "active";
  if (next === appActive) return;
  appActive = next;
  for (const l of activeListeners) l();
});

export function useAppActive(): boolean {
  return useSyncExternalStore(
    (fn) => (activeListeners.add(fn), () => void activeListeners.delete(fn)),
    () => appActive,
    () => true,
  );
}

/**
 * PIN/barmoq izi toʻgʻri: ochiladi va darvoza ochgan PIN ekranidan oldingi ekranga qaytiladi
 * (masalan, fondan qaytganda toʻldirilayotgan xarajat yoki havola bilan ochilgan manzil), boʻlmasa — /home.
 */
export function finishUnlock(): void {
  markUnlocked();
  if (router.canGoBack()) router.back();
  else router.replace("/home");
  const open = pendingOpen;
  pendingOpen = null;
  open?.();
}
