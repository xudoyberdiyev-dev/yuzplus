// Oflayn navbat (M5) — sof qism: amal turlari va navbatni reysga «ustiga qoʻyish» (internet yoʻqda ekran darhol yangilansin).
import type { TripDetail } from "./trip-view.ts";

export type QueuedAction =
  | { kind: "photo"; tripId: number; stopId: number; uri: string; signature: boolean; receipt?: boolean }
  // HD2: online / onlineMethod — yangi maydonlar (eski navbatda boʻlmasligi mumkin)
  | { kind: "deliver"; tripId: number; stopId: number; cash: string | null; online?: string | null; onlineMethod?: string | null }
  | { kind: "undeliver"; tripId: number; stopId: number; reason: string }
  | {
      kind: "partial";
      tripId: number;
      stopId: number;
      reason: string;
      lines: { saleLineId: number; qty: number }[];
      cash: string | null;
      online?: string | null;
      onlineMethod?: string | null;
    }
  | { kind: "point"; tripId: number; stopId: number | null; point: PointKind; lat: number; lng: number; accuracy: number | null; recordedAt: string }
  // HD2: yoʻl xarajati (+ chek rasmi); stopId yoʻq — reys darajasida
  | { kind: "expense"; tripId: number; stopId: null; expense: ExpenseBody; uri: string | null }
  // T8-1: «Xarajatlar» boʻlimi — reys ixtiyoriy (null — reyssiz), bir nechta rasm; expenseId/sent — qisman yuborilganini eslab qoladi
  | { kind: "driverExpense"; tripId: number | null; stopId: null; expense: ExpenseBody; uris: string[]; expenseId?: number; sent?: number };

/** HD2: navbatdagi xarajat tanasi (server bilan bir xil; clientUuid — takroriy yuborishdan himoya). */
export type ExpenseBody = {
  kind: string;
  amount: string;
  source: string;
  note: string | null;
  liters: string | null;
  price: string | null;
  odometer: number | null;
  lat: number | null;
  lng: number | null;
  spentAt: string;
  clientUuid: string;
};

/** HD1: bir martalik GPS nuqta turi («Yetib keldim» yoki bekat natijasi). */
export type PointKind = "ARRIVED" | "DELIVERED" | "PARTIAL" | "UNDELIVERED";

/** {@code employeeId} — yozuvni yaratgan xodim (eski formatda yoʻq — yuborilmaydi). */
export type Queued = QueuedAction & { id: string; at: string; employeeId?: number };

/** Navbatdagi amallar serverga yetib bormagan boʻlsa ham reys ekranida koʻrinsin. */
export function applyQueue(trip: TripDetail, queue: Queued[]): TripDetail {
  const mine = queue.filter((q) => q.tripId === trip.id);
  if (mine.length === 0) return trip;
  const stops = trip.stops.map((s) => {
    let stop = { ...s };
    for (const q of mine) {
      if (q.stopId !== s.id) continue;
      if (q.kind === "photo") stop = q.receipt ? stop : q.signature ? { ...stop, signed: true } : { ...stop, photos: stop.photos + 1 };
      if (q.kind === "deliver") stop = { ...stop, outcome: "DELIVERED", cashCollected: q.cash ?? undefined };
      if (q.kind === "undeliver") stop = { ...stop, outcome: "UNDELIVERED", outcomeReason: q.reason };
      if (q.kind === "partial") stop = { ...stop, outcome: "PARTIAL", outcomeReason: q.reason, cashCollected: q.cash ?? undefined };
    }
    return stop;
  });
  return { ...trip, stops };
}

/**
 * EQ3: shu bekat uchun hali yuborilmagan amal bormi (masalan, navbatdagi rasm)?
 * Bor boʻlsa «Yetkazildi»/«Qisman»/«Yetkazilmadi» toʻgʻridan-toʻgʻri yuborilmaydi — navbatga, rasmdan KEYIN
 * (aks holda server rasmni hali olmagan boʻladi va «Kamida bitta rasm yuklang» deb rad etadi).
 */
export function hasPendingFor(queue: Queued[], tripId: number, stopId: number): boolean {
  return queue.some((q) => q.tripId === tripId && q.stopId === stopId && q.kind !== "point");
}

/** Bajarilgan amallarni navbatdan olib tashlash (birinchi kelgan — birinchi ketadi). */
export function dropFirst(queue: Queued[], id: string): Queued[] {
  return queue.filter((q) => q.id !== id);
}

/** HV-2: yuborish chipi holati — «Yuborildi» / «Yuborilmoqda · N» / «Internet yoʻq · N navbatda» / «Navbatda · N». */
export type SyncView = "ok" | "sending" | "offline" | "pending";

export function syncView(count: number, flushing: boolean, offline: boolean): SyncView {
  if (count <= 0) return "ok";
  if (flushing) return "sending";
  return offline ? "offline" : "pending";
}
