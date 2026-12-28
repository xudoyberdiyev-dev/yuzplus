// Reys ekranlari uchun sof hisob-kitob (birlik testlari bilan). Tiplar — OpenAPI'dan.
import type { components } from "./api-schema";
import { toTiyin } from "./format.ts";

export type TripDetail = components["schemas"]["TripDetail"];
export type TripStop = components["schemas"]["TripStop"];
export type TripSummary = components["schemas"]["TripSummary"];

/** Faol (olib tashlanmagan) bekatlar tartib boʻyicha. */
export function stops(trip: TripDetail): TripStop[] {
  return [...trip.stops].sort((a, b) => a.seq - b.seq);
}

export type LoadState = "loaded" | "current" | "waiting";

/** Yuklash: qabul qilinganlar, joriy (birinchi qabul qilinmagan), qolganlari kutilmoqda. */
export function loadStates(trip: TripDetail): { stop: TripStop; state: LoadState }[] {
  let currentTaken = false;
  return stops(trip).map((stop) => {
    if (stop.loadedAt) return { stop, state: "loaded" as const };
    if (!currentTaken) {
      currentTaken = true;
      return { stop, state: "current" as const };
    }
    return { stop, state: "waiting" as const };
  });
}

export function loadedCount(trip: TripDetail): number {
  return trip.stops.filter((s) => s.loadedAt).length;
}

export function allLoaded(trip: TripDetail): boolean {
  return trip.stops.length > 0 && trip.stops.every((s) => s.loadedAt);
}

/** Natijasi belgilangan bekatlar (yetkazildi / qisman / yetkazilmadi). */
export function markedCount(trip: TripDetail): number {
  return trip.stops.filter((s) => s.outcome).length;
}

/** Keyingi manzil — natijasi belgilanmagan birinchi bekat. */
export function nextStop(trip: TripDetail): TripStop | null {
  return stops(trip).find((s) => !s.outcome) ?? null;
}

/** Haydovchi qoʻlidagi naqd (olingan summalar), tiyinda. */
export function cashInHand(trip: TripDetail): bigint {
  return trip.stops.reduce((sum, s) => sum + toTiyin(s.cashCollected), 0n);
}

/** Hali olinadigan naqd: natijasi yoʻq naqd toʻlovli bekatlar summasi, tiyinda. */
export function cashToCollect(trip: TripDetail): bigint {
  return trip.stops.filter((s) => !s.outcome && s.paymentType === "CASH").reduce((sum, s) => sum + toTiyin(s.total), 0n);
}

/** Bekatda olinadigan summa: naqd boʻlsa — buyurtma summasi, aks holda — 0. */
export function stopToCollect(stop: TripStop): bigint {
  return stop.paymentType === "CASH" ? toTiyin(stop.total) : 0n;
}

/** Qoʻngʻiroq uchun telefon: faqat raqamlar va boshidagi «+». */
export function telUri(phone: string | null | undefined): string | null {
  if (!phone) return null;
  const digits = phone.replace(/[^\d+]/g, "").replace(/(?!^)\+/g, "");
  return digits.length >= 7 ? `tel:${digits}` : null;
}

/** Xarita: manzil boʻyicha navigatsiya (Google/Yandex — telefon tanlaydi). */
export function mapUri(address: string | null | undefined): string | null {
  if (!address?.trim()) return null;
  return `geo:0,0?q=${encodeURIComponent(address.trim())}`;
}

/** Reys yakuni: naqd toʻlovli yetkazilgan/qisman bekatlardan olinishi kerak (qisman — qaytgan qism ayirilgan). */
export function cashDue(trip: TripDetail): bigint {
  return trip.stops
    .filter((s) => s.paymentType === "CASH" && (s.outcome === "DELIVERED" || s.outcome === "PARTIAL"))
    .reduce((sum, s) => sum + toTiyin(s.total) - (s.outcome === "PARTIAL" ? toTiyin(s.returnTotal) : 0n), 0n);
}

export function outcomeCounts(trip: TripDetail): { delivered: number; partial: number; undelivered: number } {
  const c = { delivered: 0, partial: 0, undelivered: 0 };
  for (const s of trip.stops) {
    if (s.outcome === "DELIVERED") c.delivered++;
    if (s.outcome === "PARTIAL") c.partial++;
    if (s.outcome === "UNDELIVERED") c.undelivered++;
  }
  return c;
}

/** HD6: reys yakuni — naqd (Kassirga), online (tasdiq kutmoqda / tasdiqlangan), mijozlar qarziga (tiyinda). Rad etilgan online — qarzga. */
export function paymentTotals(trip: TripDetail): { cash: bigint; onlinePending: bigint; onlineConfirmed: bigint; debt: bigint } {
  const r = { cash: 0n, onlinePending: 0n, onlineConfirmed: 0n, debt: 0n };
  for (const s of trip.stops) {
    if (s.outcome !== "DELIVERED" && s.outcome !== "PARTIAL") continue;
    const payable = toTiyin(s.total) - (s.outcome === "PARTIAL" ? toTiyin(s.returnTotal) : 0n);
    const cash = toTiyin(s.cashCollected);
    const online = s.online && s.online.status !== "REJECTED" ? toTiyin(s.online.amount) : 0n;
    r.cash += cash;
    if (s.online?.status === "PENDING") r.onlinePending += online;
    if (s.online?.status === "CONFIRMED") r.onlineConfirmed += online;
    const left = payable - cash - online;
    if (left > 0n) r.debt += left;
  }
  return r;
}

/** HV-3: bekat holati (v2 chiplari): yetkazildi / qisman / yetkazilmadi / navbatda. */
export type StopState = "ok" | "half" | "no" | "wait";

export function stopState(stop: TripStop): StopState {
  if (stop.outcome === "DELIVERED") return "ok";
  if (stop.outcome === "PARTIAL") return "half";
  if (stop.outcome === "UNDELIVERED") return "no";
  return "wait";
}

/** HV-4: yuklash qatori holati — qabul qilindi / farq bilan qabul qilindi / kutilmoqda. */
export type LoadRowState = "ok" | "diff" | "wait";

export function loadRowState(stop: TripStop): LoadRowState {
  if (!stop.loadedAt) return "wait";
  return stop.loadedPlaces != null ? "diff" : "ok";
}

/** HV-3: «Bu hafta» — dushanbadan beri yakunlangan reyslar, manzillar va yetkazilganlar (bekor qilinganlar hisobga olinmaydi). */
export function weekStats(history: readonly TripSummary[], monday: string): { trips: number; stops: number; delivered: number } {
  const r = { trips: 0, stops: 0, delivered: 0 };
  for (const h of history) {
    if (h.status === "CANCELLED" || h.tripDate < monday) continue;
    r.trips++;
    r.stops += h.orders;
    r.delivered += h.delivered;
  }
  return r;
}

/** HV-7: «Tarix» — tanlangan oy («YYYY-MM») reyslari, manzillari va reyslar summasi (bekor qilinganlar hisobga olinmaydi). */
export function monthStats(history: readonly TripSummary[], month: string): { trips: number; stops: number; total: bigint } {
  const r = { trips: 0, stops: 0, total: 0n };
  for (const h of history) {
    if (h.status === "CANCELLED" || h.tripDate.slice(0, 7) !== month) continue;
    r.trips++;
    r.stops += h.orders;
    r.total += toTiyin(h.total);
  }
  return r;
}

/** HV-7: tarix qatori — manzillar, yetkazilgan (toʻliq yoki qisman — API ularni ajratmaydi), yetkazilmagan (belgilangan − yetkazilgan). */
export function historyCounts(h: TripSummary): { stops: number; delivered: number; failed: number } {
  return { stops: h.orders, delivered: h.delivered, failed: Math.max(0, h.marked - h.delivered) };
}

/** HV-7: «YYYY-MM-DD» sana → hafta kuni indeksi (0 — yakshanba), vaqt mintaqasidan qatʼi nazar. */
export function dateWeekday(date: string): number {
  const [y, m, d] = date.split("-").map(Number);
  return new Date(Date.UTC(y, m - 1, d)).getUTCDay();
}

/** HV-6: «Xarita» — manzillar navbati: avval belgilanmaganlar (tartib boʻyicha, birinchisi — keyingi), keyin belgilanganlar (tartib boʻyicha). */
export function routeOrder(trip: TripDetail): TripStop[] {
  const all = stops(trip);
  return [...all.filter((s) => !s.outcome), ...all.filter((s) => !!s.outcome)];
}
