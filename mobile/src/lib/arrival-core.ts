// HV-9 (egasi 17.12.2026 00:58): «Oʻz vaqtida belgilash» — faqat eslatma. Haydovchi mijoz nuqtasidan 100 m ichida
// 5 daqiqadan koʻp tursa va bekat belgilanmagan boʻlsa — «<Mijoz> yonidasiz — yetkazdingizmi?». Bloklash yoʻq.
// Sof mantiq (React/Expo’siz) — testlanadi; joylashuv va bildirishnoma — arrival.ts.

export const RADIUS_M = 100;
export const DWELL_MS = 5 * 60_000;
/** Aniqligi bundan yomon nuqta hisobga olinmaydi (holat oʻzgarmaydi) */
export const MAX_ACCURACY_M = 100;

export type ArrivalTarget = { id: number; customer: string; lat: number; lng: number };
export type Position = { lat: number; lng: number; accuracy?: number | null };
/** Qaysi bekat yonida qachondan beri turibmiz; qaysilari uchun eslatma chiqdi (shu reysda bir marta) */
export type DwellState = { tripId: number | null; stopId: number | null; since: number; notified: readonly number[] };

export const INITIAL: DwellState = { tripId: null, stopId: null, since: 0, notified: [] };

type TripLike = {
  id: number;
  status: string;
  stops: readonly { id: number; customer: string; outcome?: string | null; lat?: string | null; lng?: string | null }[];
};

function coord(v: string | null | undefined, max: number): number | null {
  if (v == null || v.trim() === "") return null;
  const n = Number(v);
  return Number.isFinite(n) && Math.abs(n) <= max ? n : null;
}

/** Eslatma kerak boʻlishi mumkin boʻlgan bekatlar: reys yoʻlda, bekat belgilanmagan, mijoz nuqtasi maʼlum. */
export function arrivalTargets(trip: TripLike | null | undefined): ArrivalTarget[] {
  if (!trip || trip.status !== "IN_TRANSIT") return [];
  const out: ArrivalTarget[] = [];
  for (const s of trip.stops) {
    if (s.outcome) continue;
    const lat = coord(s.lat, 90);
    const lng = coord(s.lng, 180);
    if (lat == null || lng == null || (lat === 0 && lng === 0)) continue;
    out.push({ id: s.id, customer: s.customer, lat, lng });
  }
  return out;
}

/** Ikki nuqta orasidagi masofa, metr (haversine). */
export function distanceM(a: { lat: number; lng: number }, b: { lat: number; lng: number }): number {
  const R = 6_371_000;
  const rad = Math.PI / 180;
  const dLat = (b.lat - a.lat) * rad;
  const dLng = (b.lng - a.lng) * rad;
  const h = Math.sin(dLat / 2) ** 2 + Math.cos(a.lat * rad) * Math.cos(b.lat * rad) * Math.sin(dLng / 2) ** 2;
  return 2 * R * Math.asin(Math.min(1, Math.sqrt(h)));
}

/** 100 m ichidagi eng yaqin bekat (yoʻq boʻlsa — null). */
export function nearest(targets: readonly ArrivalTarget[], pos: Position): ArrivalTarget | null {
  let best: ArrivalTarget | null = null;
  let bestD = Infinity;
  for (const t of targets) {
    const d = distanceM(pos, t);
    if (d <= RADIUS_M && d < bestD) {
      best = t;
      bestD = d;
    }
  }
  return best;
}

/**
 * Yangi joylashuv: holatni yangilaydi va kerak boʻlsa eslatiladigan bekatni qaytaradi.
 * Bekatdan chiqib qaytsa — 5 daqiqa qaytadan sanaladi; bir bekat uchun shu reysda bitta eslatma.
 */
export function step(
  state: DwellState,
  tripId: number,
  targets: readonly ArrivalTarget[],
  pos: Position,
  now: number,
): { state: DwellState; remind: ArrivalTarget | null } {
  const base: DwellState = state.tripId === tripId ? state : { ...INITIAL, tripId };
  if (pos.accuracy != null && pos.accuracy > MAX_ACCURACY_M) return { state: base, remind: null };
  const near = nearest(targets, pos);
  if (!near) return { state: { ...base, stopId: null, since: 0 }, remind: null };
  if (base.stopId !== near.id) return { state: { ...base, stopId: near.id, since: now }, remind: null };
  if (now - base.since < DWELL_MS || base.notified.includes(near.id)) return { state: base, remind: null };
  return { state: { ...base, notified: [...base.notified, near.id] }, remind: near };
}
