import { api } from "./api";
import type { components } from "./api-schema";
import type { TripDetail, TripSummary } from "./trip-view";

// Haydovchi reysi (backend: /api/trips/mine…, ruxsat trip.driver). Faol reys yoʻq — 204 → null.
export async function myTrip(): Promise<TripDetail | null> {
  return (await api<TripDetail | undefined>("/api/trips/mine")) ?? null;
}

export function myHistory(): Promise<TripSummary[]> {
  return api<TripSummary[]>("/api/trips/mine/history");
}

/** HD1: ✓ — joylar soni hujjatdagidek (places null); farq boʻlsa — haqiqiy son va sabab. */
export function acceptLoad(tripId: number, stopId: number, places: number | null = null, reason: string | null = null): Promise<TripDetail> {
  return api<TripDetail>(`/api/trips/${tripId}/stops/${stopId}/load`, { method: "POST", body: { places, reason } });
}

/** HD1: «Hammasi toʻgʻri» — belgilanmaganlarning hammasi hujjatdagi son bilan. */
export function loadAll(tripId: number): Promise<{ loaded: number }> {
  return api<{ loaded: number }>(`/api/trips/${tripId}/load-all`, { method: "POST" });
}

/** HD4: naqd buyurtmani toʻliq qarzga — menejer ruxsatini soʻrash. */
export function requestDebt(tripId: number, stopId: number, note: string | null): Promise<{ id: number }> {
  return api<{ id: number }>(`/api/trips/${tripId}/stops/${stopId}/debt-request`, { method: "POST", body: { note } });
}

/** HD2: bekat toʻlovi (naqd / online / aralash; boʻsh — qarzga). */
export type PayBody = { cash: string | null; online?: string | null; onlineMethod?: string | null };

export function startTrip(tripId: number): Promise<{ sales: string[] }> {
  return api<{ sales: string[] }>(`/api/trips/${tripId}/start`, { method: "POST" });
}

export type SaleLine = components["schemas"]["SaleLine"];

/** Yetkazish rasmi (kamida 1 ta majburiy), mijoz imzosi (signature) yoki online toʻlov cheki (receipt, HD5). JPEG, ≤ 5 MB. */
export function uploadPhoto(tripId: number, stopId: number, uri: string, signature = false, receipt = false): Promise<{ id: number }> {
  const form = new FormData();
  // React Native FormData fayl: { uri, name, type }
  form.append("file", { uri, name: signature ? "imzo.png" : "rasm.jpg", type: signature ? "image/png" : "image/jpeg" } as unknown as Blob);
  const q = receipt ? "?receipt=true" : signature ? "?signature=true" : "";
  return api<{ id: number }>(`/api/trips/${tripId}/stops/${stopId}/photos${q}`, { method: "POST", body: form });
}

export function deliver(tripId: number, stopId: number, pay: PayBody): Promise<TripDetail> {
  return api<TripDetail>(`/api/trips/${tripId}/stops/${stopId}/deliver`, { method: "POST", body: pay });
}

export function undeliver(tripId: number, stopId: number, reason: string): Promise<TripDetail> {
  return api<TripDetail>(`/api/trips/${tripId}/stops/${stopId}/undeliver`, { method: "POST", body: { reason } });
}

export function stopLines(tripId: number, stopId: number): Promise<SaleLine[]> {
  return api<SaleLine[]>(`/api/trips/${tripId}/stops/${stopId}/lines`);
}

/** KS5-5: kasr birlikli mahsulotlar aniqligi va birlik nomi (odatda boʻsh). */
export function qtyScales(): Promise<components["schemas"]["QtyScalesResponse"]> {
  return api<components["schemas"]["QtyScalesResponse"]>("/api/products/qty-scales");
}

/** Bekat qatorlari + aniqlik (0 — butun) va kasr birlik nomi: miqdor koʻrsatish/kiritish shunga qarab. */
export type ScaledSaleLine = SaleLine & { scale: number; unit: string | null };

export async function stopLinesScaled(tripId: number, stopId: number): Promise<ScaledSaleLine[]> {
  const [lines, sc] = await Promise.all([stopLines(tripId, stopId), qtyScales()]);
  return lines.map((l) => ({ ...l, scale: sc.scales[String(l.productId)] ?? 0, unit: sc.units?.[String(l.productId)] ?? null }));
}

export function partial(tripId: number, stopId: number, reason: string, lines: { saleLineId: number; qty: number }[], pay: PayBody): Promise<TripDetail> {
  return api<TripDetail>(`/api/trips/${tripId}/stops/${stopId}/partial`, { method: "POST", body: { reason, lines, ...pay } });
}

/** «Reysni yakunlash»: qaytgan tovar yoki naqd boʻlsa — RETURN_WAIT, aks holda DONE. */
export function finishTrip(tripId: number): Promise<{ status: TripDetail["status"] }> {
  return api<{ status: TripDetail["status"] }>(`/api/trips/${tripId}/finish`, { method: "POST" });
}

/** HD1: bir martalik GPS nuqta (fon kuzatuvi yoʻq). */
export function postPoint(
  tripId: number,
  body: { stopId: number | null; kind: string; lat: number; lng: number; accuracy: number | null; recordedAt: string },
): Promise<void> {
  return api<void>(`/api/trips/${tripId}/points`, { method: "POST", body });
}

// ===== HD2: yoʻl xarajatlari =====

export type TripMoney = components["schemas"]["TripMoneyView"];
export type TripExpense = components["schemas"]["TripExpense"];

/** Reys avansi va xarajatlari (oʻz reysi). */
export function tripMoney(tripId: number): Promise<TripMoney> {
  return api<TripMoney>(`/api/trips/${tripId}/money`);
}

export type NewExpense = {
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

/** Xarajat yozish; takroriy clientUuid — oʻsha yozuv (oflayn navbat xavfsiz). */
export function addExpense(tripId: number, body: NewExpense): Promise<{ id: number }> {
  return api<{ id: number }>(`/api/trips/${tripId}/expenses`, { method: "POST", body: { ...body, liters: body.liters ? Number(body.liters) : null } });
}

/** Chek rasmi (JPEG, ≤ 5 MB). */
export function uploadReceipt(tripId: number, expenseId: number, uri: string): Promise<{ id: number }> {
  const form = new FormData();
  form.append("file", { uri, name: "chek.jpg", type: "image/jpeg" } as unknown as Blob);
  return api<{ id: number }>(`/api/trips/${tripId}/expenses/${expenseId}/photo`, { method: "POST", body: form });
}

/* ── T8-1: «Xarajatlar» boʻlimi ── */
export type MyExpenses = components["schemas"]["MyExpenses"];
export type MyExpense = MyExpenses["items"][number];

/** Oʻz xarajatlarim (reysli va reyssiz), oy boʻyicha («YYYY-MM»; boʻlmasa — joriy oy). */
export function myExpenses(month?: string): Promise<MyExpenses> {
  return api<MyExpenses>(`/api/driver/expenses${month ? `?month=${month}` : ""}`);
}

/** Xarajat yozish: reys ixtiyoriy (null — reyssiz, manba faqat OWN); takroriy clientUuid — oʻsha yozuv. */
export function addDriverExpense(tripId: number | null, body: NewExpense): Promise<{ id: number }> {
  return api<{ id: number }>("/api/driver/expenses", {
    method: "POST",
    body: { ...body, tripId, liters: body.liters ? Number(body.liters) : null },
  });
}

/** Chek rasmi (bir nechta, ≤ 10; JPEG, ≤ 5 MB). */
export function uploadDriverPhoto(expenseId: number, uri: string): Promise<{ id: number }> {
  const form = new FormData();
  form.append("file", { uri, name: "chek.jpg", type: "image/jpeg" } as unknown as Blob);
  return api<{ id: number }>(`/api/driver/expenses/${expenseId}/photos`, { method: "POST", body: form });
}
