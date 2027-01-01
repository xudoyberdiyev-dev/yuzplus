"use client";

import { useCallback, useState } from "react";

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
