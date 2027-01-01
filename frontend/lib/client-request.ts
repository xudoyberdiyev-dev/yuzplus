"use client";

import { useCallback, useRef, useState } from "react";
import { ApiError } from "@/lib/api/errors";

/**
 * Takroriy yuborishdan himoya (20-ssenariy «uzilgan soʻrov»): soʻrov serverda bajarilib, javob yoʻlda yoʻqolsa, xodim qayta bosadi.
 * Forma ochilganda bitta kalit yaratiladi va yaratish soʻroviga `clientRequestId` boʻlib boradi — server shu kalitli hujjat bor
 * boʻlsa yangisini yaratmaydi, mavjudini qaytaradi. Kalit forma davomida OʻZGARMAYDI (qayta bosish, xato, tahrir — hammasida bitta);
 * yangi hujjat uchun (muvaffaqiyatdan keyin forma ochiq qolsa) — `renew()`.
 */
export function newClientRequestId(): string {
  const c = globalThis.crypto;
  if (typeof c?.randomUUID === "function") return c.randomUUID();
  // Xavfsiz boʻlmagan kontekst (http) — RFC 4122 v4 qoʻlda
  const b = new Uint8Array(16);
  c.getRandomValues(b);
  b[6] = (b[6]! & 0x0f) | 0x40;
  b[8] = (b[8]! & 0x3f) | 0x80;
  const h = Array.from(b, (x) => x.toString(16).padStart(2, "0")).join("");
  return `${h.slice(0, 8)}-${h.slice(8, 12)}-${h.slice(12, 16)}-${h.slice(16, 20)}-${h.slice(20)}`;
}

/** Forma (komponent) umri davomida bitta kalit; `renew` — keyingi hujjat uchun yangisi. */
export function useClientRequestId(): { key: string; renew: () => void } {
  const [key, setKey] = useState(newClientRequestId);
  const renew = useCallback(() => setKey(newClientRequestId()), []);
  return { key, renew };
}

/** Formadagi qoralamaning oʻzimiz bilgan oxirgi versiyasi (yangi qoralama — 0). */
export interface OwnDraft {
  version: number;
  /** Natijasi nomaʼlum (aloqa uzilgan yoki 5xx) oxirgi saqlash — oʻsha mazmun bilan. */
  unsure?: (expectedVersion: number) => Promise<{ version: number }>;
}

/**
 * Forma (komponent) umri davomida bitta. `version` — forma holati olingan hujjat versiyasi, faqat ochilishda oʻqiladi: keyin fonda
 * yangilangan kesh versiyasi bilan almashmaydi (aks holda hamkasb tahriri eski qatorlar bilan jimgina bosib ketilardi).
 */
export function useOwnDraft(version = 0): { readonly current: OwnDraft } {
  return useRef<OwnDraft>({ version });
}

/**
 * Mavjud qoralamani saqlash: oʻzimiz bilgan versiya ustiga; muvaffaqiyatdan keyin — javobdagi versiya. Oldingi saqlashning javobi
 * yoʻqolgan boʻlsa, avval oʻsha mazmun eski versiya bilan qayta yuboriladi: server uni yozib ulgurgan boʻlsa — «bir xil mazmun» deb
 * hozirgi versiyani beradi, hamkasb oʻzgartirgan boʻlsa — haqiqiy 409. Keyin yangi mazmun ketadi.
 */
export async function updateOwnDraft<T extends { version: number }>(
  own: OwnDraft,
  update: (expectedVersion: number) => Promise<T>,
): Promise<T> {
  if (own.unsure) {
    try {
      own.version = (await own.unsure(own.version)).version;
    } catch (e) {
      // Natija hali nomaʼlum yoki soʻrov bajarilmay qaytgan (seans, ruxsat, koʻp soʻrov) — eski mazmun keyingi safar yana yuboriladi.
      // Oʻsha mazmun rad etilgan (masalan, qoldiq yetmaydi) — demak yozilmagan, yangisini yuboramiz
      if (isUnsure(e) || notProcessed(e) || closedDraft(e)) throw e;
    }
    own.unsure = undefined;
  }
  try {
    const saved = await update(own.version);
    own.version = saved.version;
    return saved;
  } catch (e) {
    if (isUnsure(e)) own.unsure = update;
    throw e;
  }
}

/** Soʻrov serverda bajarilgan-bajarilmagani nomaʼlum: aloqa xatosi yoki 5xx. */
function isUnsure(e: unknown): boolean {
  return !(e instanceof ApiError) || e.status === 0 || e.status >= 500;
}

/** Soʻrov mazmuni koʻrilmay qaytarilgan (seans tugagan, ruxsat/CSRF, koʻp soʻrov) — rad etish emas, oldingi natija hali nomaʼlum. */
function notProcessed(e: unknown): boolean {
  return e instanceof ApiError && (e.status === 401 || e.status === 403 || e.status === 429);
}

/** Avtosaqlash kechikishi: oʻzgarishdan 0,8 s keyin; ketma-ket `fails` xatodan keyin oraliq oshadi — 1,6 → 3,2 … 30 s gacha. */
export const AUTOSAVE_DELAY_MS = 800;
export const AUTOSAVE_MAX_DELAY_MS = 30_000;
export function autosaveDelay(fails: number): number {
  return Math.min(AUTOSAVE_DELAY_MS * 2 ** Math.max(0, fails), AUTOSAVE_MAX_DELAY_MS);
}

/**
 * Avtomatik saqlanadigan qoralama: javob yoʻqolgan birinchi urinish qoralamani yaratgan, xodim esa keyin qatorlarni oʻzgartirgan boʻlsa
 * (409 `request.changed`, `ref` — oʻsha hujjat) — ikkinchi qoralama emas, mavjudi ekrandagi maʼlumot bilan yangilanadi. Yangilash faqat
 * oʻzimiz bilgan versiya ustiga: orada boshqa xodim yoki oyna oʻzgartirgan boʻlsa — server 409 `draft.changedElsewhere` beradi.
 */
export async function createOrUpdateDraft<T extends { version: number }>(
  own: OwnDraft,
  create: () => Promise<T>,
  update: (id: number, expectedVersion: number) => Promise<T>,
): Promise<T> {
  try {
    const saved = await create();
    own.version = saved.version;
    own.unsure = undefined;
    return saved;
  } catch (e) {
    if (!(e instanceof ApiError && e.code === "request.changed" && e.ref)) throw e;
    const { id } = e.ref;
    return updateOwnDraft(own, (expectedVersion) => update(id, expectedVersion));
  }
}

const DRAFT_CLOSED = new Set(["draft.changedElsewhere", "draft.changedBeforeSend", "transfer.zk.notDraft", "transfer.ok.badStatus"]);

/** Qoralamaga endi yozib boʻlmaydi (boshqa joyda oʻzgargan yoki qoralama emas) — avtosaqlash toʻxtaydi; id — ochiladigan hujjat. */
export function closedDraft(e: unknown): { id: number; message: string } | null {
  return e instanceof ApiError && e.code && DRAFT_CLOSED.has(e.code) && e.ref ? { id: e.ref.id, message: e.message } : null;
}

/**
 * Joʻnatish xatosi: hujjat boshqa joyda oʻzgargan/yopilgan boʻlsa — faqat `stop` (matn forma ogohlantirishida chiqadi,
 * toast’da takrorlanmaydi); boshqa xato — `fail` (toast).
 */
export function stopOrFail(
  e: unknown,
  stop: (closed: NonNullable<ReturnType<typeof closedDraft>>) => void,
  fail: (e: unknown) => void,
): void {
  const closed = closedDraft(e);
  if (closed) stop(closed);
  else fail(e);
}
