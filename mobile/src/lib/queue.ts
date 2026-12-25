import { Directory, File, Paths } from "expo-file-system";
import { ApiError } from "./api";
import { drain, OwnedList, orphanCount, SessionGoneError, type LocalIo } from "./owned-list";
import { isQueueFile, type OwnerAccess } from "./owner-core";
import { hasPendingFor, type Queued, type QueuedAction } from "./queue-core";
import { getMe } from "./session";
import { addDriverExpense, addExpense, deliver, partial, postPoint, undeliver, uploadDriverPhoto, uploadPhoto, uploadReceipt } from "./trips";

export { SessionGoneError };

// Oflayn navbat (M5): internet yoʻqda amallar telefonda saqlanadi va tartib bilan yuboriladi.
// Fayl: hujjatlar papkasi (ilova oʻchirilmaguncha saqlanadi). Server rad etgan amal — «failed» roʻyxatiga.
// Har yozuv uni yaratgan xodimga bogʻlangan: boshqa xodimniki yashiriladi va hech qachon uning nomidan yuborilmaydi.
const QUEUE = "oflayn-navbat.json";
const FAILED = "oflayn-xatolar.json";

type Failed = { action: Queued; detail: string; employeeId?: number };

/** Joriy xodim (sessiya yoʻq — null). */
export async function currentEmployee(): Promise<number | null> {
  try {
    return (await getMe())?.id ?? null;
  } catch {
    return null;
  }
}

export async function readJson<T>(name: string, fallback: T): Promise<T> {
  try {
    const f = new File(Paths.document, name);
    return f.exists ? (JSON.parse(await f.text()) as T) : fallback;
  } catch {
    return fallback;
  }
}

export async function writeJson(name: string, value: unknown): Promise<void> {
  await new File(Paths.document, name).write(JSON.stringify(value));
}

export const localIo: LocalIo = { read: readJson, write: writeJson };

/** Xatolar roʻyxatida ega yozuvning oʻzida yoki (oldingi versiyada) amal ichida. */
const failedOwner: OwnerAccess<Failed> = {
  ownerOf: (f) => f.employeeId ?? f.action.employeeId,
  assign: (f, employeeId) => ({ ...f, employeeId, action: { ...f.action, employeeId } }),
};

const queue = new OwnedList<Queued>(localIo, QUEUE, currentEmployee);
const failed = new OwnedList<Failed>(localIo, FAILED, currentEmployee, failedOwner);
let flushing = false;
// HV-2: oxirgi urinishda internet yoʻq edi (yuborish chipi «Internet yoʻq» deydi)
let offline = false;
const listeners = new Set<() => void>();

function notify(): void {
  listeners.forEach((l) => l());
}

function setFlags(next: { flushing?: boolean; offline?: boolean }): void {
  const f = next.flushing ?? flushing;
  const o = next.offline ?? offline;
  if (f === flushing && o === offline) return;
  flushing = f;
  offline = o;
  notify();
}

/** HV-2: navbat yuborilyaptimi va oxirgi urinishda internet bormidi. */
export function syncFlags(): { flushing: boolean; offline: boolean } {
  return { flushing, offline };
}

async function load(): Promise<Queued[]> {
  const q = await queue.load();
  await failed.load();
  return q;
}

/** Kirgandan keyin: navbat fayldan qayta oʻqiladi (faqat yangi sessiya xodimiga tegishlisi koʻrinadi, boshqasi saqlanadi). */
export function reloadQueue(): void {
  queue.reset();
  failed.reset();
  notify();
}

/**
 * Aniq chiqishda (tasdiq bilan): oflayn navbat, xatolar, egasiz yozuvlar va navbatdagi rasmlar telefondan oʻchiriladi
 * (boshqa xodimlarniki ham). Hech qachon xato tashlamaydi.
 */
export async function wipeQueue(): Promise<void> {
  queue.reset();
  failed.reset();
  try {
    for (const entry of new Directory(Paths.document).list()) {
      if (entry instanceof File && isQueueFile(entry.name) && entry.name !== "chat-navbat.json") entry.delete();
    }
  } catch {
    // papka oʻqilmadi
  }
  notify();
}

async function save(): Promise<void> {
  await queue.save();
  await failed.save();
  notify();
}

export async function pending(): Promise<Queued[]> {
  return [...(await load())];
}

export function failures(): Failed[] {
  return [...failed.current()];
}

export async function clearFailures(): Promise<void> {
  failed.replace(() => []);
  await save();
}

/** Telefondagi yuborilmagan amallar: navbat (har qanday xodimniki), rad etilganlar va egasizlar (chat ham shu faylda). */
export async function unsentQueueCount(): Promise<number> {
  return (await queue.countAll()) + (await failed.countAll()) + (await orphanCount(localIo));
}

export function subscribe(fn: () => void): () => void {
  listeners.add(fn);
  return () => listeners.delete(fn);
}

export function isNetworkError(e: unknown): boolean {
  return e instanceof ApiError && (e.problem.status === 0 || e.problem.status >= 502);
}

/** Rasmni kesh papkasidan doimiy papkaga koʻchiradi (tizim keshni tozalasa ham yoʻqolmasin). */
async function keep(uri: string): Promise<string> {
  if (uri.startsWith(Paths.document.uri)) return uri;
  const target = new File(Paths.document, `navbat-${Date.now()}-${Math.round(Math.random() * 1e6)}.jpg`);
  await new File(uri).copy(target);
  return target.uri;
}

/** Navbatga qoʻyish. Sessiya yoʻq — {@link SessionGoneError} (rasm nusxalanmaydi). */
export async function enqueue(action: QueuedAction): Promise<void> {
  if ((await currentEmployee()) === null) throw new SessionGoneError();
  const a =
    action.kind === "photo"
      ? { ...action, uri: await keep(action.uri) }
      : action.kind === "expense" && action.uri
        ? { ...action, uri: await keep(action.uri) }
        : action.kind === "driverExpense"
          ? { ...action, uris: await Promise.all(action.uris.map(keep)) }
          : action;
  try {
    const n = (await load()).length;
    await queue.add({ ...a, id: `${Date.now()}-${n}`, at: new Date().toISOString() });
  } catch (e) {
    // Navbatga tushmadi (sessiya shu orada tugadi) — faqat yangi nusxalar oʻchiriladi
    const before = new Set(action.kind === "driverExpense" ? action.uris : "uri" in action && action.uri ? [action.uri] : []);
    const after = a.kind === "driverExpense" ? a.uris : "uri" in a && a.uri ? [a.uri] : [];
    after.filter((u) => !before.has(u)).forEach(remove);
    throw e;
  }
  notify();
}

/** Uzoq yuborish paytida navbat tozalangan/qayta oʻqilgan — toʻxtash (yozilmaydi). */
class Stale extends Error {}

async function send(a: Queued, alive: () => boolean): Promise<void> {
  if (a.kind === "photo") await uploadPhoto(a.tripId, a.stopId, a.uri, a.signature, a.receipt ?? false);
  if (a.kind === "deliver") await deliver(a.tripId, a.stopId, { cash: a.cash, online: a.online ?? null, onlineMethod: a.onlineMethod ?? null });
  if (a.kind === "undeliver") await undeliver(a.tripId, a.stopId, a.reason);
  if (a.kind === "partial") await partial(a.tripId, a.stopId, a.reason, a.lines, { cash: a.cash, online: a.online ?? null, onlineMethod: a.onlineMethod ?? null });
  if (a.kind === "expense") {
    const { id } = await addExpense(a.tripId, a.expense);
    if (a.uri) await uploadReceipt(a.tripId, id, a.uri);
  }
  if (a.kind === "driverExpense") {
    const id = a.expenseId ?? (await addDriverExpense(a.tripId, a.expense)).id;
    for (let i = a.sent ?? 0; i < a.uris.length; i++) {
      if (!alive()) throw new Stale();
      await uploadDriverPhoto(id, a.uris[i]);
      if (!alive()) throw new Stale();
      // Qisman yuborilgan boʻlsa, qayta urinishda yuklangan rasmlar takrorlanmasin
      queue.replace((xs) => xs.map((q) => (q.id === a.id && q.kind === "driverExpense" ? { ...q, expenseId: id, sent: i + 1 } : q)));
      await save();
    }
  }
  if (a.kind === "point")
    await postPoint(a.tripId, { stopId: a.stopId, kind: a.point, lat: a.lat, lng: a.lng, accuracy: a.accuracy, recordedAt: a.recordedAt });
}

function removeFiles(a: Queued): void {
  if (a.kind === "photo") remove(a.uri);
  if (a.kind === "expense" && a.uri) remove(a.uri);
  if (a.kind === "driverExpense") a.uris.forEach(remove);
}

function remove(uri: string) {
  try {
    const f = new File(uri);
    if (f.exists) f.delete();
  } catch {
    // fayl allaqachon yoʻq
  }
}

/** Navbatni tartib bilan yuboradi; internet yoʻq boʻlsa — toʻxtaydi va keyinroq qayta urinadi. */
export async function flush(): Promise<void> {
  if (flushing) return;
  flushing = true;
  // Navbat boʻsh boʻlsa (har 30 soniyada) — chip qayta chizilmaydi
  // Oxirgi urinishda internet yoʻq edi — «Yuborilmoqda» ga oʻtib miltillamasin (chip «Internet yoʻq» da qoladi)
  const busy = !offline && (await load().catch(() => [])).length > 0;
  if (busy) notify();
  let changed = false;
  try {
    await drain(queue, currentEmployee, (q) => q.id, async (next, alive) => {
      try {
        await send(next, alive);
        setFlags({ offline: false });
      } catch (e) {
        if (e instanceof Stale) return "stop";
        if (isNetworkError(e)) {
          setFlags({ offline: true });
          return "stop";
        }
        if (e instanceof ApiError && e.problem.status === 401) return "stop"; // sessiya tugagan — egasi qayta kirguncha qoladi
        if (!alive()) return "stop";
        failed.replace((xs) => [
          ...xs,
          { action: next, detail: e instanceof ApiError ? (e.problem.detail ?? e.problem.code ?? String(e.problem.status)) : String(e), employeeId: next.employeeId },
        ]);
      }
      if (alive()) removeFiles(next);
      changed = true;
      return "done";
    });
    await failed.save();
  } catch {
    // fayl yozilmadi — keyingi urinishda
  } finally {
    flushing = false;
    if (busy || changed) notify();
  }
}

/**
 * EQ3: bekat natijasi («Yetkazildi», «Qisman», «Yetkazilmadi»). Avval navbat yuboriladi; shu bekatning
 * rasmi hali navbatda qolgan boʻlsa — natija ham navbatga (tartib saqlanadi, server rasmni oldin oladi).
 * Internet yoʻq boʻlsa ham navbatga. Qaytaradi: true — serverga yetdi, false — navbatda.
 */
export async function sendOutcome(action: QueuedAction, direct: () => Promise<unknown>): Promise<boolean> {
  await flush();
  if (action.stopId !== null && hasPendingFor(await load(), action.tripId, action.stopId)) {
    await enqueue(action);
    return false;
  }
  try {
    await direct();
    setFlags({ offline: false });
    return true;
  } catch (e) {
    if (!isNetworkError(e)) throw e;
    setFlags({ offline: true });
    await enqueue(action);
    return false;
  }
}
