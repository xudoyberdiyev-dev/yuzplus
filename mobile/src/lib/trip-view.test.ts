import { test } from "node:test";
import assert from "node:assert/strict";
import { formatDate, formatTiyinAuto, formatDayMonth, formatMoney, formatTime, toTiyin, weekStart } from "./format.ts";
import { allLoaded, cashInHand, cashToCollect, loadRowState, loadStates, mapUri, nextStop, routeOrder, stopState, telUri, weekStats, monthStats, historyCounts, dateWeekday, type TripDetail, type TripStop, type TripSummary } from "./trip-view.ts";

function stop(p: Partial<TripStop> & { id: number; seq: number }): TripStop {
  return {
    orderId: p.id, orderNumber: `BY-TSH-${p.id}`, customer: `Mijoz ${p.id}`, paymentType: "CASH", places: 4, total: "100000.00",
    photos: 0, signed: false, lines: 1, qty: 1, ...p,
  } as TripStop;
}

function trip(list: TripStop[]): TripDetail {
  return { id: 1, number: "RS-TSH-000014", stops: list } as TripDetail;
}

test("pul formati — float'siz", () => {
  assert.equal(toTiyin("820000.5"), 82000050n);
  assert.equal(formatMoney("1250000"), "1\u00a0250\u00a0000,00");
  assert.equal(formatMoney("820000.00", true), "820\u00a0000");
  assert.equal(formatMoney("0.10"), "0,10");
  assert.equal(formatMoney(null), "0,00");
  assert.equal(formatMoney("-1500.00"), "−1\u00a0500,00");
});

test("sana va vaqt — Toshkent", () => {
  assert.equal(formatDate("2026-11-20"), "20.11.2026");
  assert.equal(formatDate("2026-11-19T20:30:00Z"), "20.11.2026");
  assert.equal(formatDayMonth("2026-11-19"), "19.11");
  assert.equal(formatTime("2026-11-20T04:40:00Z"), "09:40");
});

test("yuklash holatlari: qabul qilingan, joriy, kutilmoqda", () => {
  const t = trip([stop({ id: 3, seq: 3 }), stop({ id: 1, seq: 1, loadedAt: "2026-11-20T04:00:00Z" }), stop({ id: 2, seq: 2 })]);
  assert.deepEqual(loadStates(t).map((x) => [x.stop.id, x.state]), [[1, "loaded"], [2, "current"], [3, "waiting"]]);
  assert.equal(allLoaded(t), false);
});

test("keyingi manzil va naqd", () => {
  const t = trip([
    stop({ id: 1, seq: 1, outcome: "DELIVERED", cashCollected: "1250000.00" }),
    stop({ id: 2, seq: 2, total: "820000.00" }),
    stop({ id: 3, seq: 3, paymentType: "TRANSFER", total: "500000.00" }),
  ]);
  assert.equal(nextStop(t)?.id, 2);
  assert.equal(cashInHand(t), 125000000n);
  assert.equal(cashToCollect(t), 82000000n);
});

test("telefon va xarita havolalari", () => {
  assert.equal(telUri("+998 (90) 123-45-67"), "tel:+998901234567");
  assert.equal(telUri("12"), null);
  assert.equal(mapUri(" Yunusobod 4-kv "), "geo:0,0?q=Yunusobod%204-kv");
  assert.equal(mapUri(null), null);
});

test("reys yakuni: olinishi kerak, natijalar soni", async () => {
  const { cashDue, outcomeCounts } = await import("./trip-view.ts");
  const t = trip([
    stop({ id: 1, seq: 1, outcome: "DELIVERED", total: "1000.00" }),
    stop({ id: 2, seq: 2, outcome: "PARTIAL", total: "820000.00", returnTotal: "189000.00" }),
    stop({ id: 3, seq: 3, outcome: "UNDELIVERED" }),
    stop({ id: 4, seq: 4, outcome: "DELIVERED", paymentType: "TRANSFER" }),
  ]);
  assert.equal(cashDue(t), 63200000n);
  assert.deepEqual(outcomeCounts(t), { delivered: 2, partial: 1, undelivered: 1 });
});

test("HD6: reys yakuni — naqd / online / qarzga", async () => {
  const { paymentTotals } = await import("./trip-view.ts");
  const base = { cashCollected: null, returnTotal: null, online: null, outcome: "DELIVERED" };
  const t = {
    stops: [
      { ...base, total: "1000.00", cashCollected: "600.00", online: { amount: "400.00", method: "CLICK", status: "PENDING" } },
      { ...base, total: "2000.00", online: { amount: "300.00", method: "BANK", status: "REJECTED" } },
      { ...base, total: "1000.00", outcome: "PARTIAL", returnTotal: "200.00", cashCollected: "300.00" },
      { ...base, total: "500.00", outcome: "UNDELIVERED" },
    ],
  } as unknown as TripDetail;
  assert.deepEqual(paymentTotals(t), { cash: 90_000n, onlinePending: 40_000n, onlineConfirmed: 0n, debt: 250_000n });
});

test("HV-3: bekat holati va «Bu hafta»", () => {
  assert.equal(stopState(stop({ id: 1, seq: 1, outcome: "DELIVERED" })), "ok");
  assert.equal(stopState(stop({ id: 1, seq: 1, outcome: "PARTIAL" })), "half");
  assert.equal(stopState(stop({ id: 1, seq: 1, outcome: "UNDELIVERED" })), "no");
  assert.equal(stopState(stop({ id: 1, seq: 1 })), "wait");
  const h = (tripDate: string, status: TripSummary["status"], orders: number, delivered: number) => ({ tripDate, status, orders, delivered }) as TripSummary;
  const s = weekStats([h("2026-12-21", "DONE", 12, 11), h("2026-12-22", "RETURN_WAIT", 3, 3), h("2026-12-22", "CANCELLED", 5, 0), h("2026-12-20", "DONE", 9, 9)], "2026-12-21");
  assert.deepEqual(s, { trips: 2, stops: 15, delivered: 14 });
  // 21.12.2026 — dushanba; yakshanba 27.12 23:30 Toshkent ham shu hafta; 28.12 00:10 Toshkent — keyingi
  assert.equal(weekStart(new Date("2026-12-21T10:00:00Z")), "2026-12-21");
  assert.equal(weekStart(new Date("2026-12-27T18:30:00Z")), "2026-12-21");
  assert.equal(weekStart(new Date("2026-12-27T19:10:00Z")), "2026-12-28");
  assert.equal(weekStart(new Date("2027-01-01T08:00:00Z")), "2026-12-28");
});

test("HV-4: yuklash qatori holati", () => {
  assert.equal(loadRowState(stop({ id: 1, seq: 1 })), "wait");
  assert.equal(loadRowState(stop({ id: 1, seq: 1, loadedAt: "2026-12-21T05:00:00Z" })), "ok");
  assert.equal(loadRowState(stop({ id: 1, seq: 1, loadedAt: "2026-12-21T05:00:00Z", loadedPlaces: 3, loadNote: "1 quti omborda qoldi" })), "diff");
  assert.equal(loadRowState(stop({ id: 1, seq: 1, loadedAt: "2026-12-21T05:00:00Z", loadedPlaces: 0, loadNote: "yoʻq" })), "diff");
});

test("HV-5: tiyin boʻlsa summa toʻliq koʻrsatiladi", () => {
  assert.equal(formatTiyinAuto(125000000n), "1\u00a0250\u00a0000");
  assert.equal(formatTiyinAuto(125000050n), "1\u00a0250\u00a0000,50");
});

test("HV-6: xarita navbati — belgilanmaganlar avval, belgilanganlar oxirida", () => {
  const t = trip([
    stop({ id: 3, seq: 3 }),
    stop({ id: 1, seq: 1, outcome: "DELIVERED" }),
    stop({ id: 4, seq: 4, outcome: "UNDELIVERED" }),
    stop({ id: 2, seq: 2 }),
    stop({ id: 5, seq: 5, outcome: "PARTIAL" }),
  ]);
  assert.deepEqual(routeOrder(t).map((s) => s.id), [2, 3, 1, 4, 5]);
  assert.equal(routeOrder(t)[0]?.id, nextStop(t)?.id);
  assert.deepEqual(routeOrder(trip([])), []);
});

test("HV-7: «Tarix» — oy koʻrsatkichlari, qator sonlari, hafta kuni", () => {
  const h = (tripDate: string, status: TripSummary["status"], orders: number, total: string) => ({ tripDate, status, orders, total }) as TripSummary;
  const s = monthStats(
    [h("2026-12-16", "DONE", 13, "11900000.00"), h("2026-12-15", "RETURN_WAIT", 12, "10250000.50"), h("2026-12-14", "CANCELLED", 5, "100.00"), h("2026-11-30", "DONE", 9, "7600000.00")],
    "2026-12",
  );
  assert.deepEqual(s, { trips: 2, stops: 25, total: 2_215_000_050n });
  assert.deepEqual(monthStats([], "2026-12"), { trips: 0, stops: 0, total: 0n });
  const row = { orders: 9, delivered: 8, marked: 9 } as TripSummary;
  assert.deepEqual(historyCounts(row), { stops: 9, delivered: 8, failed: 1 });
  assert.deepEqual(historyCounts({ orders: 3, delivered: 2, marked: 1 } as TripSummary), { stops: 3, delivered: 2, failed: 0 });
  assert.equal(dateWeekday("2026-12-16"), 3); // chorshanba
  assert.equal(dateWeekday("2026-12-20"), 0); // yakshanba
  assert.equal(dateWeekday("2027-01-01"), 5); // juma
});
