// CHT-6 / HV-7: chat ekranlari uchun sof koʻrinish funksiyalari (birlik testlari bilan). Tiplar — OpenAPI'dan.
import type { components } from "./api-schema";
import { formatDate, formatTime } from "./format.ts";

type ThreadSummary = components["schemas"]["ThreadSummary"];

/** Suhbat nomi: shaxs — ismi; hujjat — raqami; rol/filial — nomi; aks holda qatnashchilar. */
export function threadName(th: ThreadSummary, t: (k: "chat.group") => string): string {
  if (th.audience === "PERSON") return th.others[0]?.fullName ?? "—";
  if (th.doc) return th.doc.number;
  if (th.audience === "ROLE") return th.audienceRoleName ?? t("chat.group");
  if (th.audience === "BRANCH") return th.audienceBranchName ?? t("chat.group");
  return th.others.map((p) => p.fullName).slice(0, 3).join(", ") || t("chat.group");
}

/** Avatar harflari: «Karimov Aziz» → «KA», «BY-TSH-000355» → «B». */
export function initials(name: string): string {
  const words = name
    .trim()
    .split(/\s+/)
    .filter((w) => /^\p{L}/u.test(w));
  if (words.length === 0) return name.trim().slice(0, 1).toUpperCase() || "—";
  return words
    .slice(0, 2)
    .map((w) => w.slice(0, 1).toUpperCase())
    .join("");
}

/** Roʻyxatdagi vaqt: bugun — «10:42», boshqa kun — «04.10». */
export function listTime(iso: string, now: Date = new Date()): string {
  const d = new Date(iso);
  return formatDate(d) === formatDate(now) ? formatTime(d) : formatDate(d).slice(0, 5);
}

/** Oʻqilmaganlar belgisi: 0 — yoʻq, 100 dan koʻp — «99+». */
export function unreadBadge(n: number): string | null {
  if (n <= 0) return null;
  return n > 99 ? "99+" : String(n);
}

/** Oʻz xabarimning holati: barcha qabul qiluvchilar oʻqigan — «read» (✓✓), aks holda «sent» (✓). */
export function readMark(m: { readCount: number; recipientCount: number }): "read" | "sent" {
  return m.recipientCount > 0 && m.readCount >= m.recipientCount ? "read" : "sent";
}
