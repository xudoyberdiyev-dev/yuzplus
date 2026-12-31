import { Wrench, type LucideIcon } from "lucide-react";
import { dismissToast, toast } from "@/components/ui/toast";
import { ApiError, fallbackErrorText, networkErrorText, toApiError } from "./api/errors";

/**
 * Server fayllari (PDF, Excel, rasm …) — yagona yoʻl.
 * `openFile` (PDF, rasm): yangi oyna haqiqiy `/api/…` manziliga ochiladi — koʻruvchi faylni server bergan nom bilan saqlaydi; xatoda
 * (429, 503, 403, 401 …) server brauzer oynasiga tushunarli HTML sahifa beradi (backend `ErrorPage`).
 * `downloadFile` (Excel, ZIP): `fetch` bilan olinadi, xato — toast (nima boʻldi + nima qilish kerak).
 */
export interface FileTexts {
  preparing: string;
  downloadFailed: string;
  tooMany: string;
  /** 503: texnik ishlar / xizmat vaqtincha ishlamayapti. */
  unavailable: string;
  unavailableText: string;
  unavailableRetry: (seconds: number) => string;
  unauthorized: string;
  forbidden: string;
  retryIn: (seconds: number) => string;
}

let texts: FileTexts | null = null;

/** Tarjimalar `FileMessages` (app/providers.tsx) orqali beriladi — yordamchilar hook'siz ham chaqiriladi. */
export function setFileTexts(next: FileTexts | null) {
  texts = next;
}

/** Fayl nomi `Content-Disposition` sarlavhasidan (filename* yoki filename); boʻlmasa — `fallback`. */
export function fileNameFrom(header: string | null, fallback: string): string {
  if (!header) return fallback;
  const star = /filename\*=UTF-8''([^;]+)/i.exec(header)?.[1];
  if (star) {
    try {
      return decodeURIComponent(star);
    } catch {
      /* notoʻgʻri kodlash — oddiy nomga oʻtamiz */
    }
  }
  return /filename="?([^";]+)"?/i.exec(header)?.[1] ?? fallback;
}

/** `Retry-After`: soniya yoki HTTP sana → soniya (kamida 1); yoʻq yoki notoʻgʻri boʻlsa — null. */
export function retryAfterSeconds(header: string | null, now: number = Date.now()): number | null {
  if (!header?.trim()) return null;
  if (/^\s*\d+\s*$/.test(header)) return Math.max(1, Number(header));
  const at = Date.parse(header);
  return Number.isNaN(at) ? null : Math.max(1, Math.ceil((at - now) / 1000));
}

/** 429, 503: qancha kutish kerakligi bilan (`Retry-After`). */
class FileError extends ApiError {
  constructor(
    source: ApiError,
    readonly retryAfter: number | null,
    readonly hasServerText: boolean,
  ) {
    super(source.status, { detail: source.message, code: source.code });
  }
}

interface Loaded {
  blob: Blob;
  name: string;
}

async function load(url: string, fallbackName: string): Promise<Loaded> {
  const res = await fetch(url, { credentials: "same-origin" });
  if (!res.ok) {
    const body: unknown = await res.json().catch(() => undefined);
    const detail = typeof body === "object" && body !== null && "detail" in body && Boolean(body.detail);
    throw new FileError(toApiError(res.status, body), retryAfterSeconds(res.headers.get("Retry-After")), detail);
  }
  return { blob: await res.blob(), name: fileNameFrom(res.headers.get("Content-Disposition"), fallbackName) };
}

function report(error: unknown) {
  let title = texts?.downloadFailed ?? fallbackErrorText();
  let description: string | undefined;
  let icon: LucideIcon | undefined;
  if (error instanceof FileError) {
    description = error.message;
    if (error.status === 503) {
      // Texnik ishlar: server matni (tugash vaqti bilan) bor boʻlsa — u, aks holda Retry-After boʻyicha yoki umumiy matn
      title = texts?.unavailable ?? title;
      icon = Wrench;
      if (!error.hasServerText && texts) {
        description = error.retryAfter !== null ? texts.unavailableRetry(error.retryAfter) : texts.unavailableText;
      }
    } else if (error.status === 429) {
      title = texts?.tooMany ?? title;
      if (error.retryAfter !== null && texts) description = texts.retryIn(error.retryAfter);
    } else if (!error.hasServerText) {
      if (error.isUnauthorized) description = texts?.unauthorized ?? description;
      if (error.isForbidden) description = texts?.forbidden ?? description;
    }
  } else {
    description = networkErrorText();
  }
  toast({ tone: "danger", title, description, icon });
}

/** Oxirgi yoʻl boʻlagi — server nom bermagan holat uchun. */
function nameFromUrl(url: string): string {
  return url.split("?")[0]?.split("/").filter(Boolean).pop() ?? "100plus";
}

function save(blob: Blob, name: string) {
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = name;
  a.style.display = "none";
  // Firefox/Safari: havola hujjatda boʻlishi kerak; URL yuklab olish boshlangach boʻshatiladi
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), REVOKE_DELAY);
}

const REVOKE_DELAY = 10_000;
const PREPARING_DELAY = 800;
/** Shu vaqt ichida hali yuklanayotgan oynaga takror bosish — yangi soʻrov emas (chegara bekorga sarflanmasin). */
const LOADING_GUARD = 10_000;

/** Ochilayotgan oynalar: manzil → oyna va bosilgan vaqt. */
const opening = new Map<string, { win: Window; at: number }>();

/** Oynada hali hujjat koʻrsatilmagan (server javobi kutilmoqda). */
function loading(win: Window): boolean {
  if (win.closed) return false;
  try {
    return win.location.href === "about:blank";
  } catch {
    return false;
  }
}

/**
 * PDF yoki rasmni yangi oynada ochadi — oyna toʻgʻridan-toʻgʻri server manziliga boradi (bitta soʻrov, fayl nomi server bergani).
 * `before` — fayldan oldingi ish (masalan, tuzatishni saqlash): oyna bosish paytida ochiladi (popup bloklanmaydi), ish yiqilsa
 * yopiladi, xabarini chaqiruvchi koʻrsatadi. Oyna bloklangan boʻlsa — fayl yuklab olinadi.
 */
export async function openFile(url: string, before?: () => Promise<void>): Promise<void> {
  const active = opening.get(url);
  if (active && Date.now() - active.at < LOADING_GUARD && loading(active.win)) {
    active.win.focus();
    return;
  }
  opening.delete(url);
  if (!before) {
    const win = window.open(url, "_blank");
    if (!win) return downloadFile(url);
    win.opener = null;
    opening.set(url, { win, at: Date.now() });
    return;
  }
  // PDF koʻruvchi yoʻq: fayl baribir yuklanadi — «tayyorlanmoqda» oynasi ochiq qolib ketmasin
  const win = navigator.pdfViewerEnabled === false ? null : window.open("", "_blank");
  if (win) {
    win.opener = null;
    win.document.title = texts?.preparing ?? "100+";
    win.document.body.textContent = texts?.preparing ?? "";
    opening.set(url, { win, at: Date.now() });
  }
  try {
    await before();
  } catch {
    opening.delete(url);
    win?.close();
    return;
  }
  if (!win) return downloadFile(url);
  if (!win.closed) win.location.replace(url);
}

/** Bir faylga takror bosish — ikkinchi soʻrov yuborilmaydi (chegara bekorga sarflanmasin). */
const running = new Set<string>();

/** Faylni (Excel, ZIP …) yuklab oladi. Tayyorlanishi choʻzilsa — «tayyorlanmoqda» xabari. */
export async function downloadFile(url: string, fallbackName?: string): Promise<void> {
  if (running.has(url)) return;
  running.add(url);
  let note: number | null = null;
  const timer = setTimeout(() => {
    if (texts) note = toast({ tone: "info", title: texts.preparing, duration: 600_000 });
  }, PREPARING_DELAY);
  const done = () => {
    clearTimeout(timer);
    if (note !== null) dismissToast(note);
  };
  try {
    const file = await load(url, fallbackName ?? nameFromUrl(url));
    done();
    save(file.blob, file.name);
  } catch (e) {
    done();
    report(e);
  } finally {
    running.delete(url);
  }
}
