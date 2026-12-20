import { File, Paths } from "expo-file-system";
import { ApiError } from "./api";
import { dropFirst, hasPendingFor, type Queued, type QueuedAction } from "./queue-core";
import { addDriverExpense, addExpense, deliver, partial, postPoint, undeliver, uploadDriverPhoto, uploadPhoto, uploadReceipt } from "./trips";

// Oflayn navbat (M5): internet yoʻqda amallar telefonda saqlanadi va tartib bilan yuboriladi.
// Fayl: hujjatlar papkasi (ilova oʻchirilmaguncha saqlanadi). Server rad etgan amal — «failed» roʻyxatiga.
const QUEUE = "oflayn-navbat.json";
const FAILED = "oflayn-xatolar.json";

type Failed = { action: Queued; detail: string };

let queue: Queued[] | null = null;
let failed: Failed[] = [];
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

async function load(): Promise<Queued[]> {
  if (queue === null) {
    queue = await readJson<Queued[]>(QUEUE, []);
    failed = await readJson<Failed[]>(FAILED, []);
  }
  return queue;
}

async function save(): Promise<void> {
  await writeJson(QUEUE, queue ?? []);
  await writeJson(FAILED, failed);
  notify();
}

export async function pending(): Promise<Queued[]> {
  return [...(await load())];
}

export function failures(): Failed[] {
  return failed;
}

export async function clearFailures(): Promise<void> {
  failed = [];
  await save();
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

export async function enqueue(action: QueuedAction): Promise<void> {
  const q = await load();
  const a =
    action.kind === "photo"
      ? { ...action, uri: await keep(action.uri) }
      : action.kind === "expense" && action.uri
        ? { ...action, uri: await keep(action.uri) }
        : action.kind === "driverExpense"
          ? { ...action, uris: await Promise.all(action.uris.map(keep)) }
          : action;
  q.push({ ...a, id: `${Date.now()}-${q.length}`, at: new Date().toISOString() });
  await save();
}

async function send(a: Queued): Promise<void> {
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
      await uploadDriverPhoto(id, a.uris[i]);
      // Qisman yuborilgan boʻlsa, qayta urinishda yuklangan rasmlar takrorlanmasin
      queue = (queue ?? []).map((q) => (q.id === a.id && q.kind === "driverExpense" ? { ...q, expenseId: id, sent: i + 1 } : q));
      await save();
    }
  }
  if (a.kind === "point")
    await postPoint(a.tripId, { stopId: a.stopId, kind: a.point, lat: a.lat, lng: a.lng, accuracy: a.accuracy, recordedAt: a.recordedAt });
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
  try {
    for (;;) {
      const q = await load();
      const next = q[0];
      if (!next) break;
      try {
        await send(next);
        setFlags({ offline: false });
      } catch (e) {
        if (isNetworkError(e)) {
          setFlags({ offline: true });
          break;
        }
        if (e instanceof ApiError && e.problem.status === 401) break; // sessiya tugagan — login ekrani
        failed.push({ action: next, detail: e instanceof ApiError ? (e.problem.detail ?? e.problem.code ?? String(e.problem.status)) : String(e) });
      }
      if (next.kind === "photo") remove(next.uri);
      if (next.kind === "expense" && next.uri) remove(next.uri);
      if (next.kind === "driverExpense") next.uris.forEach(remove);
      queue = dropFirst(q, next.id);
      await save();
    }
  } finally {
    flushing = false;
    if (busy) notify();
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
