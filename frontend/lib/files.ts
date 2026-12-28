import { dismissToast, toast } from "@/components/ui/toast";
import { ApiError, fallbackErrorText, networkErrorText, toApiError } from "./api/errors";

/**
 * Server fayllari (PDF, Excel, rasm …) — yagona yoʻl. `window.open("/api/…")` yoki oddiy havola xatoda (429, 403, 401 …) xom JSON
 * koʻrsatadi; bu yerda fayl `fetch` bilan olinadi: xato — toast (nima boʻldi + nima qilish kerak), muvaffaqiyat — yangi oynada
 * ochiladi (`openFile`: PDF, rasm — brauzerning oʻz koʻruvchisi va chop etishi) yoki yuklab olinadi (`downloadFile`: Excel, ZIP).
 */
export interface FileTexts {
  preparing: string;
  openFailed: string;
  downloadFailed: string;
  tooMany: string;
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

/** 429: qancha kutish kerakligi bilan (`Retry-After`). */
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
  attachment: boolean;
}

async function load(url: string, fallbackName: string, signal: AbortSignal): Promise<Loaded> {
  const res = await fetch(url, { credentials: "same-origin", signal });
  if (!res.ok) {
    const body: unknown = await res.json().catch(() => undefined);
    const detail = typeof body === "object" && body !== null && "detail" in body && Boolean(body.detail);
    throw new FileError(toApiError(res.status, body), retryAfterSeconds(res.headers.get("Retry-After")), detail);
  }
  const disposition = res.headers.get("Content-Disposition");
  return {
    blob: await res.blob(),
    name: fileNameFrom(disposition, fallbackName),
    attachment: /^\s*attachment/i.test(disposition ?? ""),
  };
}

function report(error: unknown, kind: "open" | "download") {
  let title = (kind === "open" ? texts?.openFailed : texts?.downloadFailed) ?? fallbackErrorText();
  let description: string | undefined;
  if (error instanceof FileError) {
    description = error.message;
    if (error.status === 429) {
      title = texts?.tooMany ?? title;
      if (error.retryAfter !== null && texts) description = texts.retryIn(error.retryAfter);
    } else if (!error.hasServerText) {
      if (error.isUnauthorized) description = texts?.unauthorized ?? description;
      if (error.isForbidden) description = texts?.forbidden ?? description;
    }
  } else {
    description = networkErrorText();
  }
  toast({ tone: "danger", title, description });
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
const CLOSED_CHECK = 2_000;
const PREPARING_DELAY = 800;

/**
 * Oynada koʻrsatish mumkin boʻlgan turlar. blob: manzil dastur domenida ishlaydi — HTML/SVG kabi skript bajara oladigan
 * tur hech qachon ochilmaydi (yuklab olinadi).
 */
export function viewable(type: string): boolean {
  return /^(application\/pdf|image\/(png|jpe?g|gif|webp|avif|bmp|heic|heif))\s*(;|$)/i.test(type);
}

/** Bir faylga takror bosish — ikkinchi soʻrov yuborilmaydi (chegara bekorga sarflanmasin). */
const running = new Map<string, { win: Window | null; abort: AbortController }>();

/**
 * PDF yoki rasmni yangi oynada ochadi. Oyna bosish paytida ochiladi (popup bloklanmaydi), xatoda yopiladi.
 * `before` — fayldan oldingi ish (masalan, tuzatishni saqlash); u yiqilsa oyna yopiladi, xabarini chaqiruvchi koʻrsatadi.
 */
export async function openFile(url: string, before?: () => Promise<void>): Promise<void> {
  const active = running.get(url);
  if (active) {
    if (active.win && !active.win.closed) {
      active.win.focus();
      return;
    }
    if (!active.win) return;
    active.abort.abort();
  }
  const win = window.open("", "_blank");
  if (win) {
    win.opener = null;
    win.document.title = texts?.preparing ?? "100+";
    win.document.body.textContent = texts?.preparing ?? "";
  }
  const job = { win, abort: new AbortController() };
  running.set(url, job);
  if (before) {
    try {
      await before();
    } catch {
      running.delete(url);
      win?.close();
      return;
    }
  }
  try {
    const file = await load(url, nameFromUrl(url), job.abort.signal);
    if (win?.closed) return;
    if (!win || file.attachment || !viewable(file.blob.type)) {
      win?.close();
      save(file.blob, file.name);
      return;
    }
    const blobUrl = URL.createObjectURL(new File([file.blob], file.name, { type: file.blob.type }));
    win.location.replace(blobUrl);
    // Oyna ochiq ekan manzil kerak (yangilash, koʻruvchidan saqlash); yopilgach boʻshatiladi
    const timer = setInterval(() => {
      if (!win.closed) return;
      clearInterval(timer);
      URL.revokeObjectURL(blobUrl);
    }, CLOSED_CHECK);
  } catch (e) {
    // Foydalanuvchi oynani oʻzi yopgan — faylni kutmayapti
    if (win?.closed) return;
    win?.close();
    report(e, "open");
  } finally {
    if (running.get(url) === job) running.delete(url);
  }
}

/** Faylni (Excel, ZIP …) yuklab oladi. Tayyorlanishi choʻzilsa — «tayyorlanmoqda» xabari. */
export async function downloadFile(url: string, fallbackName?: string): Promise<void> {
  if (running.has(url)) return;
  const job = { win: null, abort: new AbortController() };
  running.set(url, job);
  let note: number | null = null;
  const timer = setTimeout(() => {
    if (texts) note = toast({ tone: "info", title: texts.preparing, duration: 600_000 });
  }, PREPARING_DELAY);
  const done = () => {
    clearTimeout(timer);
    if (note !== null) dismissToast(note);
  };
  try {
    const file = await load(url, fallbackName ?? nameFromUrl(url), job.abort.signal);
    done();
    save(file.blob, file.name);
  } catch (e) {
    done();
    report(e, "download");
  } finally {
    running.delete(url);
  }
}
