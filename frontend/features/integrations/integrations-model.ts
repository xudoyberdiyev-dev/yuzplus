import { CalendarClock, CircleAlert, CircleCheck, CircleDashed, Clock } from "lucide-react";
import type { Tone } from "@/components/ui/badge";
import type { LucideIcon } from "@/components/ui/icon";
import type { components } from "@/lib/api/schema";

export type IntegrationsView = components["schemas"]["IntegrationsView"];
export type BranchIntegrations = components["schemas"]["BranchIntegrations"];
export type ConnectionView = components["schemas"]["ConnectionView"];
export type Provider = ConnectionView["provider"];
export type ConnectionStatus = ConnectionView["status"];

/** Kalit muddati shuncha kun qolganda ogohlantiriladi (INT-1: 14 kun). */
export const EXPIRY_WARN_DAYS = 14;

export type StatusKey = "notConnected" | "connected" | "error" | "comingSoon";

/** Holat = ikonka + soʻz + rang. Didox — «Tez kunda». */
export function statusOf(c: Pick<ConnectionView, "status" | "available">): { key: StatusKey; tone: Tone; icon: LucideIcon } {
  if (!c.available) return { key: "comingSoon", tone: "neutral", icon: Clock };
  switch (c.status) {
    case "CONNECTED":
      return { key: "connected", tone: "success", icon: CircleCheck };
    case "ERROR":
      return { key: "error", tone: "danger", icon: CircleAlert };
    default:
      return { key: "notConnected", tone: "neutral", icon: CircleDashed };
  }
}

/** «•••• 1234» — kalitning oʻzi hech qachon koʻrsatilmaydi (server ham yubormaydi). */
export function maskedKey(last4: string | null | undefined): string | null {
  return last4 ? `•••• ${last4}` : null;
}

const TASHKENT_DAY = new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Tashkent", year: "numeric", month: "2-digit", day: "2-digit" });

/** Toshkent kalendar kuni (YYYY-MM-DD) → UTC yarim tun (ms) — kunlar ayirmasi uchun. */
function tashkentDay(d: Date): number {
  return Date.parse(`${TASHKENT_DAY.format(d)}T00:00:00Z`);
}

/** Muddat tugashiga necha kalendar kun qoldi (Toshkent vaqti bilan: 01.01.2027 − 22.12.2026 = 10); muddat yoʻq — null. */
export function daysLeft(expiresAt: string | null | undefined, now: Date = new Date()): number | null {
  if (!expiresAt) return null;
  const end = new Date(expiresAt);
  if (Number.isNaN(end.getTime())) return null;
  return Math.round((tashkentDay(end) - tashkentDay(now)) / 86_400_000);
}

export function expiryTone(days: number | null): "warning" | "danger" | null {
  if (days === null) return null;
  if (days < 0) return "danger";
  return days <= EXPIRY_WARN_DAYS ? "warning" : null;
}

/** Muddat belgisi ikonkasi (holat = ikonka + soʻz + rang): tugagan — ogohlantirish doirasi, yaqin — kalendar-soat. */
export function expiryIcon(tone: "warning" | "danger"): LucideIcon {
  return tone === "danger" ? CircleAlert : CalendarClock;
}

/** Qolgan kunlar: server hisoblagani (Toshkent kuni), boʻlmasa — mahalliy hisob. */
export function keyDays(c: Pick<ConnectionView, "keyDaysLeft" | "keyExpiresAt">, now: Date = new Date()): number | null {
  return c.keyDaysLeft ?? daysLeft(c.keyExpiresAt, now);
}

/** Kiritilgan kalit: faqat koʻrinadigan ASCII (server bilan bir xil: `^[\x21-\x7E]{8,512}$`). */
export function keyProblem(raw: string): "empty" | "spaces" | "chars" | "length" | null {
  const v = raw.trim();
  if (!v) return "empty";
  if (/\s/.test(v)) return "spaces";
  if (!/^[\x21-\x7E]+$/.test(v)) return "chars";
  if (v.length < 8 || v.length > 512) return "length";
  return null;
}
