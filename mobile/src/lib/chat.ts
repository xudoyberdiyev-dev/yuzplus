import * as Crypto from "expo-crypto";
import { ApiError, api } from "./api";
import type { components } from "./api-schema";
import { keepOnError, type Outgoing } from "./chat-core";
import { isMine, splitByOwner } from "./owner-core";
import { currentEmployee, readJson, writeJson } from "./queue";

// CHT-6 (egasi 11.12.2026): haydovchi chati — suhbatlar, xabar, rasm, ovozli xabar, oflayn navbat.
export type ThreadSummary = components["schemas"]["ThreadSummary"];
export type ThreadDetail = components["schemas"]["ThreadDetail"];
export type MessageItem = components["schemas"]["MessageItem"];
export type Person = components["schemas"]["Person"];
export type SendBody = components["schemas"]["SendRequest"];

export function threads(): Promise<components["schemas"]["ThreadList"]> {
  return api("/api/messages/threads");
}

export function thread(id: number): Promise<ThreadDetail> {
  return api(`/api/messages/threads/${id}`);
}

export function unread(): Promise<{ messages: number; openTasks: number }> {
  return api("/api/messages/unread");
}

/** Haydovchi faqat oʻz filialidagi Ombor mudiri, Operator va Filial rahbariga yozadi (server cheklaydi). */
export function recipients(): Promise<Person[]> {
  return api<components["schemas"]["Recipients"]>("/api/messages/recipients").then((r) => r.people);
}

export function start(employeeId: number, body: string): Promise<{ threadId: number; messageId: number }> {
  return api("/api/messages/threads", {
    method: "POST",
    body: { audience: "PERSON", employeeIds: [employeeId], message: { kind: "MESSAGE", body } },
  });
}

export function markRead(threadId: number, upToMessageId: number): Promise<void> {
  return api(`/api/messages/threads/${threadId}/read`, { method: "POST", body: { upToMessageId } });
}

function send(threadId: number, body: SendBody): Promise<{ threadId: number; messageId: number }> {
  return api(`/api/messages/threads/${threadId}/messages`, { method: "POST", body });
}

export function taskDone(messageId: number): Promise<void> {
  return api(`/api/messages/${messageId}/status`, { method: "POST", body: { status: "DONE" } });
}

function upload(file: { uri: string; name: string; type: string }): Promise<{ id: number }> {
  const form = new FormData();
  form.append("file", file as unknown as Blob);
  return api<{ id: number }>("/api/messages/files", { method: "POST", body: form });
}

export const fileUrl = (base: string, id: number) => `${base}/api/messages/files/${id}?inline=true`;

// ---------------------------------------------------------------- oflayn navbat

const OUTBOX = "chat-navbat.json";
let outbox: Outgoing[] | null = null;
let flushing = false;
const listeners = new Set<() => void>();

async function load(): Promise<Outgoing[]> {
  if (outbox === null) {
    // Faqat joriy xodim yozgan xabarlar; boshqasi va eski formatdagisi — tashlanadi
    const me = await currentEmployee();
    if (me === null) return []; // sessiya yoʻq — fayl saqlanadi, kirgan xodimga qarab keyin saralanadi
    const { mine, foreign } = splitByOwner(await readJson<Outgoing[]>(OUTBOX, []), me);
    outbox = mine;
    if (foreign.length > 0) await save();
  }
  return outbox;
}

/** Kirgandan keyin: chiquvchi navbat fayldan qayta oʻqiladi (faqat yangi sessiya xodimiga tegishlisi qoladi). */
export function reloadOutbox(): void {
  outbox = null;
  listeners.forEach((l) => l());
}

/** Chiqishda va boshqa xodim kirganda: chat chiqish qutisi telefondan oʻchiriladi. Hech qachon xato tashlamaydi. */
export async function wipeOutbox(): Promise<void> {
  outbox = [];
  try {
    await writeJson(OUTBOX, []);
  } catch {
    // fayl yozilmadi — keyingi yuklashda xodim boʻyicha baribir saralanadi
  }
  outbox = null;
  listeners.forEach((l) => l());
}

async function save(): Promise<void> {
  if (outbox !== null) await writeJson(OUTBOX, outbox); // yuklanmagan (sessiya yoʻq) navbat ustidan yozilmaydi
  listeners.forEach((l) => l());
}

export function subscribeOutbox(fn: () => void): () => void {
  listeners.add(fn);
  return () => void listeners.delete(fn);
}

export async function outboxItems(): Promise<Outgoing[]> {
  return [...(await load())];
}

/** Xabarni navbatga qoʻyib darhol yuborishga urinadi (internet yoʻq boʻlsa — keyinroq). Qaytaradi: rad etish xatosi yoki null. */
export async function enqueue(threadId: number, body: string | null, file: Outgoing["file"]): Promise<ApiError | null> {
  const list = await load();
  const employeeId = await currentEmployee();
  if (employeeId === null) return null; // sessiya yoʻq
  list.push({ id: Crypto.randomUUID(), threadId, body, file, at: new Date().toISOString(), employeeId });
  await save();
  return flushChat();
}

/** Navbatni tartib bilan yuborish. Server rad etgan xabar navbatdan chiqariladi va xatosi qaytariladi. */
export async function flushChat(): Promise<ApiError | null> {
  if (flushing) return null;
  flushing = true;
  let rejected: ApiError | null = null;
  try {
    const list = await load();
    while (list.length > 0) {
      const item = list[0];
      if (!isMine(item, await currentEmployee())) {
        // Boshqa xodim yozgan (sessiya almashgan) — yuborilmaydi
        list.shift();
        await save();
        continue;
      }
      try {
        if (item.file && item.fileId == null) {
          item.fileId = (await upload(item.file)).id;
          await save();
        }
        await send(item.threadId, { kind: "MESSAGE", body: item.body ?? undefined, fileIds: item.fileId != null ? [item.fileId] : [] });
        list.shift();
        await save();
      } catch (e) {
        const status = e instanceof ApiError ? e.problem.status : 0;
        if (keepOnError(status)) break;
        rejected = e instanceof ApiError ? e : null;
        list.shift();
        await save();
      }
    }
  } finally {
    flushing = false;
  }
  return rejected;
}
