import * as Crypto from "expo-crypto";
import { Directory, File, Paths } from "expo-file-system";
import { ApiError } from "./api";
import { claimOrphans, discardOrphans, drain, OwnedList, orphanCount, orphanTarget, SessionGoneError, wipeLocal, type LocalIo, type OrphanTarget } from "./owned-list";
import { atomicIo, type RawFs } from "./local-io";
import { isQueueFile, TMP_SUFFIX, type OwnerAccess } from "./owner-core";
import { hasPendingFor, isDuplicateOutcome, isOutcomeAction, isStopDone, sendExpense, Stale, type Queued, type QueuedAction } from "./queue-core";
import { getMe } from "./session";
import { addDriverExpense, addExpense, deliver, myTrip, partial, postPoint, undeliver, uploadDriverPhoto, uploadPhoto, uploadReceipt } from "./trips";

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

const documentFs: RawFs = {
  async readText(name) {
    const f = new File(Paths.document, name);
    return f.exists ? await f.text() : null;
  },
  async writeText(name, text) {
    await new File(Paths.document, name).write(text);
  },
  async moveOver(from, to) {
    await new File(Paths.document, from).move(new File(Paths.document, to), { overwrite: true });
  },
};

/** Hujjatlar papkasidagi JSON fayllar: atomik yozish, oʻqishda «yoʻq / buzilgan / qiymat» ajratiladi. */
export const localIo: LocalIo = atomicIo(documentFs);

/** Yoʻq yoki buzilgan — {@code fallback}. */
export function readJson<T>(name: string, fallback: T): Promise<T> {
  return localIo.read(name, fallback).catch(() => fallback);
}

export function writeJson(name: string, value: unknown): Promise<void> {
  return localIo.write(name, value);
}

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
  // Yozish navbatida (serial): oldin boshlangan save/rewrite tugaydi va oʻchirilgan faylni qayta tiklamaydi
  await wipeLocal(localIo, [queue, failed], () => {
    const files = new Directory(Paths.document)
      .list()
      .filter((e): e is File => e instanceof File && isQueueFile(e.name) && !e.name.startsWith("chat-navbat.json"));
    // Avval oraliq nusxalar: oraliqda uzilsa ham asosiy fayl yoʻq boʻlganda eski holat ulardan tiklanmasin
    for (const f of [...files.filter((f) => f.name.endsWith(TMP_SUFFIX)), ...files.filter((f) => !f.name.endsWith(TMP_SUFFIX))]) f.delete();
  }).catch(() => undefined); // papka oʻqilmadi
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
    await queue.add({ ...a, id: Crypto.randomUUID(), at: new Date().toISOString() });
  } catch (e) {
    // Navbatga tushmadi (sessiya shu orada tugadi) — faqat yangi nusxalar oʻchiriladi
    const before = new Set(action.kind === "driverExpense" ? action.uris : "uri" in action && action.uri ? [action.uri] : []);
    const after = a.kind === "driverExpense" ? a.uris : "uri" in a && a.uri ? [a.uri] : [];
    after.filter((u) => !before.has(u)).forEach(remove);
    throw e;
  }
  notify();
}

/** Sessiyasiz koʻchirishda egasi aniqlanmagan yozuvlar soni (kirgandan keyin banner). */
export function orphansCount(): Promise<number> {
  return orphanCount(localIo).catch(() => 0);
}

/** Egasizlarni qabul qiladigan navbatlar (chat chiqish qutisi — chat.ts da). */
export const queueOrphanTargets: readonly OrphanTarget[] = [orphanTarget(queue, (q) => q.id), orphanTarget(failed, (f) => f.action.id)];

/** «Men yaratganman — yuborish»: egasiz yozuvlar joriy xodimga bogʻlanadi va yuboriladi. Sessiya yoʻq — {@link SessionGoneError}. */
export async function claimOrphanItems(targets: readonly OrphanTarget[]): Promise<number> {
  if ((await currentEmployee()) === null) throw new SessionGoneError();
  const n = await claimOrphans(localIo, targets);
  notify();
  void flush();
  return n;
}

/**
 * «Oʻchirish»: egasiz yozuvlar va ularning rasmlari telefondan oʻchiriladi. {@code targets} roʻyxatlarida bor
 * (allaqachon navbatga olingan) yozuvlarning rasmlariga tegilmaydi.
 */
export async function discardOrphanItems(targets: readonly OrphanTarget[]): Promise<void> {
  const removed = await discardOrphans(localIo, targets);
  for (const [file, items] of Object.entries(removed)) {
    if (!Array.isArray(items)) continue;
    for (const it of items) {
      if (file === QUEUE) removeFiles(it as Queued);
      if (file === FAILED) removeFiles((it as Failed).action);
    }
  }
  notify();
}

/**
 * Bekat natijasi «allaqachon belgilangan» (409) — birinchi soʻrov serverga yetgan, javobi uzilgan boʻlsa
 * muvaffaqiyat (true). Natija boshqa boʻlsa — false (asl xato koʻrsatiladi). Tekshirish soʻrovi uzilsa — tarmoq xatosi.
 */
async function acceptedBefore(a: QueuedAction, e: unknown): Promise<boolean> {
  if (!isOutcomeAction(a) || !(e instanceof ApiError) || !isStopDone(e.problem)) return false;
  return isDuplicateOutcome(a, await myTrip());
}

async function send(a: Queued, alive: () => boolean): Promise<void> {
  try {
    await sendOnce(a, alive);
  } catch (e) {
    if (await acceptedBefore(a, e)) return;
    throw e;
  }
}

async function sendOnce(a: Queued, alive: () => boolean): Promise<void> {
  if (a.kind === "photo") await uploadPhoto(a.tripId, a.stopId, a.uri, a.signature, a.receipt ?? false);
  if (a.kind === "deliver") await deliver(a.tripId, a.stopId, { cash: a.cash, online: a.online ?? null, onlineMethod: a.onlineMethod ?? null });
  if (a.kind === "undeliver") await undeliver(a.tripId, a.stopId, a.reason);
  if (a.kind === "partial") await partial(a.tripId, a.stopId, a.reason, a.lines, { cash: a.cash, online: a.online ?? null, onlineMethod: a.onlineMethod ?? null });
  if (a.kind === "expense" || a.kind === "driverExpense") {
    await sendExpense(a, {
      addExpense,
      uploadReceipt,
      addDriverExpense,
      uploadDriverPhoto,
      alive,
      progress: async (patch) => {
        Object.assign(a, patch); // rad etilsa xatolar roʻyxatiga ham id bilan tushsin
        await queue.rewrite((xs) => xs.map((q) => (q.id === a.id && (q.kind === "expense" || q.kind === "driverExpense") ? { ...q, ...patch } : q)));
        notify();
      },
    });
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
    await drain(queue, currentEmployee, (q) => q.id, async (item, alive) => {
      const next = { ...item }; // yuborish bosqichlari (chiqim id’si) shu nusxaga ham yoziladi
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
        // Rad etilgan yozuv avval xatolar fayliga yoziladi, keyin navbatdan chiqadi (oraliqda ilova yopilsa yoʻqolmaydi)
        const kept = await failed.append(
          { action: next, detail: e instanceof ApiError ? (e.problem.detail ?? e.problem.code ?? String(e.problem.status)) : String(e), employeeId: next.employeeId },
          (f) => f.action.id,
          alive, // shu orada chiqishda tozalangan boʻlsa — xatolar fayli qayta yaratilmaydi, yozuv navbatdan ham chiqmaydi
        );
        if (!kept) return "stop";
      }
      changed = true;
      return "done";
    }, {
      removed: removeFiles, // serverga yetgan yozuv navbatdan id boʻyicha chiqadi (qayta oʻqilgan boʻlsa ham), rasmlari — shundan KEYIN
      switched: reloadQueue, // boshqa xodim kirgan — xatolar roʻyxati ham qayta saralanadi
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
    try {
      await direct();
    } catch (e) {
      if (!(await acceptedBefore(action, e))) throw e;
    }
    setFlags({ offline: false });
    return true;
  } catch (e) {
    if (!isNetworkError(e)) throw e;
    setFlags({ offline: true });
    await enqueue(action);
    return false;
  }
}
