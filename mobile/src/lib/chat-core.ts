// CHT-6: haydovchi chati — sof qism (testlanadi): oflayn chiquvchi navbat elementi va xabar koʻrinishi.

/** Navbatdagi (hali yuborilmagan) xabar: matn va/yoki fayl (rasm yoki ovoz). */
export type Outgoing = {
  id: string;
  threadId: number;
  body: string | null;
  file: { uri: string; name: string; type: string } | null;
  at: string;
  /** Fayl yuklangan, lekin xabar hali yuborilmagan boʻlsa — qayta yuklamaslik uchun. */
  fileId?: number;
  /** Xabarni yozgan xodim (eski formatda yoʻq — yuborilmaydi). */
  employeeId?: number;
};

export const MAX_VOICE_MS = 2 * 60_000;
export const MAX_AUDIO_BYTES = 5 * 1024 * 1024;

/** Fayl turi: ovoz (m4a/aac) yoki rasm. */
export function voiceFile(uri: string): { uri: string; name: string; type: string } {
  const ext = uri.split(".").pop()?.toLowerCase() ?? "m4a";
  const type = ext === "aac" ? "audio/aac" : ext === "webm" ? "audio/webm" : "audio/mp4";
  return { uri, name: `ovozli-xabar.${ext === "aac" || ext === "webm" ? ext : "m4a"}`, type };
}

export function formatDuration(ms: number): string {
  const s = Math.max(0, Math.floor(ms / 1000));
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, "0")}`;
}

/** Shu suhbatdagi navbatdagi xabarlar (eng eskisi birinchi). */
export function pendingFor(outbox: readonly Outgoing[], threadId: number): Outgoing[] {
  return outbox.filter((o) => o.threadId === threadId).sort((a, b) => a.at.localeCompare(b.at));
}

/** Internet yoʻq (status 0) — navbatda qoladi; boshqa xato (4xx) — navbatdan chiqariladi (server rad etdi). */
export function keepOnError(status: number): boolean {
  return status === 0 || status >= 500 || status === 408 || status === 429;
}
