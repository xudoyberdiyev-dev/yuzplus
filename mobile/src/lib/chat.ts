import * as Crypto from "expo-crypto";
import { ApiError, api } from "./api";
import type { components } from "./api-schema";
import { keepOnError, type Outgoing } from "./chat-core";
import { drain, OwnedList, orphanTarget, SessionGoneError } from "./owned-list";
import { currentEmployee, localIo } from "./queue";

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
// Har xabar uni yozgan xodimga bogʻlangan: boshqa xodimniki yashiriladi (faylda qoladi) va uning nomidan yuborilmaydi
const outbox = new OwnedList<Outgoing>(localIo, OUTBOX, currentEmployee);
/** Egasiz xabarlarni qabul qiladigan navbat («Men yaratganman — yuborish»). */
export const outboxOrphanTarget = orphanTarget(outbox, (m) => m.id);
let flushing = false;
const listeners = new Set<() => void>();

function notify(): void {
  listeners.forEach((l) => l());
}

/** Kirgandan keyin: chiquvchi navbat fayldan qayta oʻqiladi (faqat yangi sessiya xodimiga tegishlisi koʻrinadi). */
export function reloadOutbox(): void {
  outbox.reset();
  notify();
}

/** Aniq chiqishda (tasdiq bilan): chat chiqish qutisi telefondan oʻchiriladi (hammaniki). Hech qachon xato tashlamaydi. */
export async function wipeOutbox(): Promise<void> {
  try {
    await outbox.wipe();
  } catch {
    // fayl yozilmadi
  }
  notify();
}

async function save(): Promise<void> {
  await outbox.save();
  notify();
}

export function subscribeOutbox(fn: () => void): () => void {
  listeners.add(fn);
  return () => void listeners.delete(fn);
}

export async function outboxItems(): Promise<Outgoing[]> {
  return [...(await outbox.load())];
}

/** Telefondagi yuborilmagan xabarlar (har qanday xodimniki). */
export function unsentChatCount(): Promise<number> {
  return outbox.countAll();
}

/**
 * Xabarni navbatga qoʻyib darhol yuborishga urinadi (internet yoʻq boʻlsa — keyinroq). Qaytaradi: rad etish xatosi yoki null.
 * Sessiya yoʻq — {@link SessionGoneError}.
 */
export async function enqueue(threadId: number, body: string | null, file: Outgoing["file"]): Promise<ApiError | null> {
  if ((await currentEmployee()) === null) throw new SessionGoneError();
  await outbox.add({ id: Crypto.randomUUID(), threadId, body, file, at: new Date().toISOString() });
  notify();
  return flushChat();
}

/** Navbatni tartib bilan yuborish. Server rad etgan xabar navbatdan chiqariladi va xatosi qaytariladi. */
export async function flushChat(): Promise<ApiError | null> {
  if (flushing) return null;
  flushing = true;
  let rejected: ApiError | null = null;
  try {
    await drain(outbox, currentEmployee, (m) => m.id, async (item, alive) => {
      try {
        if (item.file && item.fileId == null) {
          const fileId = (await upload(item.file)).id;
          // Yuklangan fayl id’si darhol saqlanadi (navbat qayta oʻqilgan boʻlsa ham) — qayta yuklanmasin
          item.fileId = fileId;
          await outbox.rewrite((xs) => xs.map((x) => (x.id === item.id ? { ...x, fileId } : x)));
          notify();
          if (!alive()) return "stop";
        }
        await send(item.threadId, { kind: "MESSAGE", body: item.body ?? undefined, fileIds: item.fileId != null ? [item.fileId] : [] });
      } catch (e) {
        const status = e instanceof ApiError ? e.problem.status : 0;
        // 401 — sessiya tugagan: xabar egasi qayta kirguncha qoladi (boshqa xodim nomidan yuborilmaydi)
        if (keepOnError(status) || status === 401) return "stop";
        rejected = e instanceof ApiError ? e : null;
      }
      return "done";
    });
    notify();
  } catch {
    // fayl yozilmadi — keyingi urinishda
  } finally {
    flushing = false;
  }
  return rejected;
}
