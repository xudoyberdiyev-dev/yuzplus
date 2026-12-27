import {
  AlarmClock,
  Archive,
  ChevronDown,
  ChevronUp,
  ChevronsUp,
  CircleCheck,
  CircleDot,
  CircleHelp,
  Hourglass,
  Loader,
  Mail,
  MessageSquare,
  Phone,
  Send,
  Timer,
  type LucideIcon,
} from "lucide-react";
import type { Tone } from "@/components/ui/badge";
import { formatDate, formatTime } from "@/lib/format";

/**
 * SA5-1: «Qoʻllab-quvvatlash» UI modeli (dizayn `design/superadmin/Qoʻllab-quvvatlash.dc.html`, Qoidalar «Murojaatlar va SLA»).
 * Holat / ustuvorlik / SLA — ikonka + soʻz + rang; soʻz — tarjima kaliti (`platform.sup_*`).
 */
export type SupportStatus = "NEW" | "IN_PROGRESS" | "WAITING" | "RESOLVED" | "CLOSED";
export type SupportPriority = "HIGH" | "MEDIUM" | "LOW";
export type SupportSla = "OK" | "SOON" | "OVERDUE" | "MET" | "LATE" | "NONE";
export type SupportChannel = "ERP" | "PHONE" | "EMAIL" | "TELEGRAM" | "OTHER";
export type SupportSegment = "MINE" | "UNASSIGNED" | "ALL";

export interface Look<K extends string = string> {
  tone: Tone;
  icon: LucideIcon;
  key: K;
}

export type SupportEvent =
  "CREATED" | "ASSIGNED" | "UNASSIGNED" | "STATUS" | "REOPENED" | "PRIORITY" | "SLA_BREACHED" | "WAITING_REMINDED" | "AUTO_RESOLVED";
export const SUPPORT_EVENTS: SupportEvent[] = [
  "CREATED",
  "ASSIGNED",
  "UNASSIGNED",
  "STATUS",
  "REOPENED",
  "PRIORITY",
  "SLA_BREACHED",
  "WAITING_REMINDED",
  "AUTO_RESOLVED",
];
/** Kompaniyaga koʻrinadigan tizim hodisalari (backend `PlatformSupport.PUBLIC_EVENTS`). */
export type PublicSupportEvent = "CREATED" | "STATUS" | "REOPENED" | "WAITING_REMINDED" | "AUTO_RESOLVED";

/** Nomaʼlum qiymat (server yangi hodisa qoʻshsa) — xavfsiz standart. */
export function asEvent(e: string | null | undefined): SupportEvent {
  return (SUPPORT_EVENTS as string[]).includes(e ?? "") ? (e as SupportEvent) : "CREATED";
}

export function asPublicEvent(e: string | null | undefined): PublicSupportEvent {
  const x = asEvent(e);
  return x === "STATUS" || x === "REOPENED" || x === "WAITING_REMINDED" || x === "AUTO_RESOLVED" ? x : "CREATED";
}

export function asStatus(s: string | null | undefined): SupportStatus | null {
  return (SUPPORT_STATUSES as string[]).includes(s ?? "") ? (s as SupportStatus) : null;
}

export function asPriority(p: string | null | undefined): SupportPriority | null {
  return (SUPPORT_PRIORITIES as string[]).includes(p ?? "") ? (p as SupportPriority) : null;
}

export function asChannel(c: string | null | undefined): SupportChannel | null {
  return (SUPPORT_CHANNELS as string[]).includes(c ?? "") ? (c as SupportChannel) : null;
}

export const SUPPORT_STATUSES: SupportStatus[] = ["NEW", "IN_PROGRESS", "WAITING", "RESOLVED", "CLOSED"];
export const SUPPORT_PRIORITIES: SupportPriority[] = ["HIGH", "MEDIUM", "LOW"];
export const SUPPORT_CHANNELS: SupportChannel[] = ["ERP", "PHONE", "EMAIL", "TELEGRAM", "OTHER"];
/** Xodim yaratadigan murojaat kanallari (ERP — faqat kompaniya ichidan). */
export const STAFF_CHANNELS: SupportChannel[] = ["PHONE", "EMAIL", "OTHER"];
export const SUPPORT_SEGMENTS: SupportSegment[] = ["MINE", "UNASSIGNED", "ALL"];

export const STATUS_LOOK: { [S in SupportStatus]: Look<`sup_st_${S}`> } = {
  NEW: { tone: "info", icon: CircleDot, key: "sup_st_NEW" },
  IN_PROGRESS: { tone: "primary", icon: Loader, key: "sup_st_IN_PROGRESS" },
  WAITING: { tone: "neutral", icon: Hourglass, key: "sup_st_WAITING" },
  RESOLVED: { tone: "success", icon: CircleCheck, key: "sup_st_RESOLVED" },
  CLOSED: { tone: "neutral", icon: Archive, key: "sup_st_CLOSED" },
};

export const PRIORITY_LOOK: { [P in SupportPriority]: Look<`sup_pri_${P}`> } = {
  HIGH: { tone: "danger", icon: ChevronsUp, key: "sup_pri_HIGH" },
  MEDIUM: { tone: "warning", icon: ChevronUp, key: "sup_pri_MEDIUM" },
  LOW: { tone: "neutral", icon: ChevronDown, key: "sup_pri_LOW" },
};

export const CHANNEL_ICON: Record<SupportChannel, LucideIcon> = {
  ERP: CircleHelp,
  PHONE: Phone,
  EMAIL: Mail,
  TELEGRAM: Send,
  OTHER: MessageSquare,
};

export function isOpen(status: SupportStatus): boolean {
  return status === "NEW" || status === "IN_PROGRESS" || status === "WAITING";
}

/** SLA belgisi: faqat ogohlantirish kerak boʻlganda (30 daqiqadan kam qoldi — warning, oʻtdi — danger); boshqa holatda null. */
export function slaLook(sla: SupportSla): Look<"sup_sla_OVERDUE" | "sup_sla_SOON"> | null {
  if (sla === "OVERDUE") return { tone: "danger", icon: AlarmClock, key: "sup_sla_OVERDUE" };
  if (sla === "SOON") return { tone: "warning", icon: Timer, key: "sup_sla_SOON" };
  return null;
}

/** «25 daq.» / «2 soat 05 daq.» / «3 kun» — daqiqalar moduli (ishora SLA kalitida). */
export function durationParts(minutes: number): { d: number; h: number; m: number } {
  const abs = Math.abs(Math.trunc(minutes));
  const d = Math.floor(abs / 1440);
  const h = Math.floor((abs % 1440) / 60);
  const m = abs % 60;
  return d > 0 ? { d, h: 0, m: 0 } : { d: 0, h, m };
}

/** Roʻyxat guruhlari: ochiq (server tartibida — muddat boʻyicha) va oxirgi 7 kunda hal qilingan/yopilgan. */
export function groupTickets<T extends { status: SupportStatus }>(rows: readonly T[]): { open: T[]; done: T[] } {
  const open: T[] = [];
  const done: T[] = [];
  for (const r of rows) (isOpen(r.status) ? open : done).push(r);
  return { open, done };
}

/**
 * Javobdan keyingi holat tanlovi (dizayn «Yuborgandan keyin»): Jarayonda, Mijoz javobi kutilmoqda; «Hal qilindi» — faqat support.assign.
 * Standart — yangi murojaat uchun «Jarayonda», boshqasida joriy holat (ochiq boʻlsa).
 */
export function replyNextOptions(canAssign: boolean): SupportStatus[] {
  return canAssign ? ["IN_PROGRESS", "WAITING", "RESOLVED"] : ["IN_PROGRESS", "WAITING"];
}

export function defaultReplyNext(status: SupportStatus): SupportStatus {
  return status === "WAITING" ? "WAITING" : status === "RESOLVED" ? "RESOLVED" : "IN_PROGRESS";
}

/** Holat tugmalari (backend `SupportRules.allowed` bilan bir xil); «Hal qilindi» va «Yopish» — support.assign. */
export function statusActions(status: SupportStatus, canAssign: boolean): SupportStatus[] {
  const all: SupportStatus[] =
    status === "CLOSED"
      ? []
      : status === "RESOLVED"
        ? ["IN_PROGRESS", "CLOSED"]
        : (["IN_PROGRESS", "WAITING", "RESOLVED"] as SupportStatus[]).filter((s) => s !== status);
  return all.filter((s) => canAssign || (s !== "RESOLVED" && s !== "CLOSED"));
}

/** Kompaniya tomoni — murojaatga yozib boʻladimi (yopilgan — yoʻq). */
export function canCustomerWrite(status: SupportStatus): boolean {
  return status !== "CLOSED";
}

/** Roʻyxatdagi qisqa vaqt (dizayn): bugun — «15:15», aks holda — «24.11» (Asia/Tashkent). `today` — `formatDate(new Date())`. */
export function shortStamp(iso: string, today: string): string {
  const d = new Date(iso);
  const day = formatDate(d);
  return day === today ? formatTime(d) : day.slice(0, 5);
}
