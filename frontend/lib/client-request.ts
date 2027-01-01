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
}

/**
 * Forma (komponent) umri davomida bitta. `version` — forma holati olingan hujjat versiyasi, faqat ochilishda oʻqiladi: keyin fonda
 * yangilangan kesh versiyasi bilan almashmaydi (aks holda hamkasb tahriri eski qatorlar bilan jimgina bosib ketilardi).
 */
export function useOwnDraft(version = 0): { readonly current: OwnDraft } {
  return useRef<OwnDraft>({ version });
}

/** Mavjud qoralamani saqlash: oʻzimiz bilgan versiya ustiga; muvaffaqiyatdan keyin — javobdagi versiya. */
export async function updateOwnDraft<T extends { version: number }>(
  own: OwnDraft,
  update: (expectedVersion: number) => Promise<T>,
): Promise<T> {
  const saved = await update(own.version);
  own.version = saved.version;
  return saved;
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
  let saved: T;
  try {
    saved = await create();
  } catch (e) {
    if (!(e instanceof ApiError && e.code === "request.changed" && e.ref)) throw e;
    saved = await update(e.ref.id, own.version);
  }
  own.version = saved.version;
  return saved;
}

const DRAFT_CLOSED = new Set(["draft.changedElsewhere", "transfer.zk.notDraft", "transfer.ok.badStatus"]);

/** Qoralamaga endi yozib boʻlmaydi (boshqa joyda oʻzgargan yoki qoralama emas) — avtosaqlash toʻxtaydi; id — ochiladigan hujjat. */
export function closedDraft(e: unknown): { id: number; message: string } | null {
  return e instanceof ApiError && e.code && DRAFT_CLOSED.has(e.code) && e.ref ? { id: e.ref.id, message: e.message } : null;
}
