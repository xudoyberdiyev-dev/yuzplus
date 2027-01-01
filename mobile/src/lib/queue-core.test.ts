import { describe, it, test } from "node:test";
import assert from "node:assert/strict";
import { applyQueue, dropFirst, hasPendingFor, isDuplicateOutcome, isOutcomeAction, isStopDone, sendExpense, Stale, type Queued } from "./queue-core.ts";
import { drain, OwnedList, type LocalIo } from "./owned-list.ts";
import { FORMAT_MARKER } from "./owner-core.ts";
import type { TripDetail, TripStop } from "./trip-view.ts";

const stop = (id: number) => ({ id, seq: id, photos: 0, signed: false, paymentType: "CASH", total: "100.00" }) as TripStop;
const trip = { id: 7, stops: [stop(1), stop(2)] } as TripDetail;

test("navbat reysga ustiga qoʻyiladi", () => {
  const q: Queued[] = [
    { id: "a", at: "", kind: "photo", tripId: 7, stopId: 1, uri: "f", signature: false },
    { id: "b", at: "", kind: "photo", tripId: 7, stopId: 1, uri: "s", signature: true },
    { id: "c", at: "", kind: "deliver", tripId: 7, stopId: 1, cash: "100.00" },
    { id: "d", at: "", kind: "undeliver", tripId: 7, stopId: 2, reason: "Mijoz yopiq" },
    { id: "e", at: "", kind: "deliver", tripId: 8, stopId: 2, cash: null },
  ];
  const t = applyQueue(trip, q);
  assert.equal(t.stops[0].photos, 1);
  assert.equal(t.stops[0].signed, true);
  assert.equal(t.stops[0].outcome, "DELIVERED");
  assert.equal(t.stops[0].cashCollected, "100.00");
  assert.equal(t.stops[1].outcome, "UNDELIVERED");
  assert.equal(trip.stops[0].photos, 0, "asl reys oʻzgarmaydi");
  assert.equal(dropFirst(q, "a").length, 4);
});

test("EQ3: navbatda rasm boʻlsa — bekat natijasi navbatga (rasmdan keyin)", () => {
  const q: Queued[] = [
    { id: "a", at: "", kind: "photo", tripId: 7, stopId: 1, uri: "f", signature: false },
    { id: "p", at: "", kind: "point", tripId: 7, stopId: 2, point: "ARRIVED", lat: 1, lng: 1, accuracy: null, recordedAt: "" },
  ];
  assert.equal(hasPendingFor(q, 7, 1), true);
  assert.equal(hasPendingFor(q, 7, 2), false, "GPS nuqta natijani toʻxtatmaydi");
  assert.equal(hasPendingFor(q, 8, 1), false);
  assert.equal(hasPendingFor([], 7, 1), false);
});

describe("sendExpense: chiqim bir marta yaratiladi (chek/rasm yuklash yiqilsa ham)", () => {
  const body = {
    kind: "FUEL",
    amount: "50000.00",
    source: "CASH",
    note: null,
    liters: null,
    price: null,
    odometer: null,
    lat: null,
    lng: null,
    spentAt: "2026-12-26T06:00:00Z",
    clientUuid: "u-1",
  };

  /** Telefon navbati: progress faylga (bu yerda — saqlangan nusxaga) yoziladi. */
  function harness(failUploads: number) {
    const calls = { add: 0, receipt: 0, driverAdd: 0, photos: [] as string[] };
    let fails = failUploads;
    const saved: { expenseId?: number; sent?: number }[] = [];
    let alive = true;
    const steps = {
      addExpense: async () => ({ id: 100 + ++calls.add }),
      uploadReceipt: async () => {
        if (fails-- > 0) throw new Error("network");
        calls.receipt++;
      },
      addDriverExpense: async () => ({ id: 200 + ++calls.driverAdd }),
      uploadDriverPhoto: async (_id: number, uri: string) => {
        if (uri === "b" && fails-- > 0) throw new Error("network");
        calls.photos.push(uri);
      },
      progress: async (patch: { expenseId: number; sent?: number }) => {
        saved.push(patch);
      },
      alive: () => alive,
    };
    return { calls, saved, steps, kill: () => (alive = false) };
  }

  it("expense: chek yuklash yiqildi → expenseId saqlandi; qayta urinishda faqat chek yuklanadi", async () => {
    const h = harness(1);
    const item: Queued = { kind: "expense", tripId: 1, stopId: null, expense: body, uri: "r.jpg", id: "e1", at: "", employeeId: 7 };
    await assert.rejects(sendExpense(item, h.steps));
    assert.deepEqual(h.saved, [{ expenseId: 101 }]);
    await sendExpense({ ...item, ...h.saved[0] }, h.steps);
    assert.equal(h.calls.add, 1, "chiqim ikkinchi marta yaratilmadi");
    assert.equal(h.calls.receipt, 1);
  });

  it("expense: chek yoʻq — bitta chaqiruv, progress yozilmaydi", async () => {
    const h = harness(0);
    await sendExpense({ kind: "expense", tripId: 1, stopId: null, expense: body, uri: null, id: "e2", at: "" }, h.steps);
    assert.equal(h.calls.add, 1);
    assert.deepEqual(h.saved, []);
  });

  it("expense: chiqim yaratilgach navbat qayta oʻqilsa — id saqlangan holda toʻxtaydi (Stale)", async () => {
    const h = harness(0);
    const steps = { ...h.steps, addExpense: async () => (h.kill(), { id: 555 }) };
    await assert.rejects(
      sendExpense({ kind: "expense", tripId: 1, stopId: null, expense: body, uri: "r.jpg", id: "e3", at: "" }, steps),
      Stale,
    );
    assert.deepEqual(h.saved, [{ expenseId: 555 }]);
    assert.equal(h.calls.receipt, 0);
  });

  it("driverExpense: 2-rasm yiqildi → qayta urinishda chiqim yaratilmaydi, faqat qolgan rasmlar", async () => {
    const h = harness(1);
    const item: Queued = { kind: "driverExpense", tripId: null, stopId: null, expense: body, uris: ["a", "b", "c"], id: "d1", at: "" };
    await assert.rejects(sendExpense(item, h.steps));
    assert.deepEqual(h.saved, [{ expenseId: 201, sent: 0 }, { expenseId: 201, sent: 1 }]);
    await sendExpense({ ...item, ...h.saved[h.saved.length - 1] }, h.steps);
    assert.equal(h.calls.driverAdd, 1);
    assert.deepEqual(h.calls.photos, ["a", "b", "c"]);
  });

  it("eski formatdagi driverExpense (expenseId/sent yoʻq) — boshidan yuboriladi", async () => {
    const h = harness(0);
    await sendExpense({ kind: "driverExpense", tripId: 3, stopId: null, expense: body, uris: ["a"], id: "d2", at: "" }, h.steps);
    assert.equal(h.calls.driverAdd, 1);
    assert.deepEqual(h.calls.photos, ["a"]);
  });
});

describe("navbat + sendExpense: chek yiqildi → kirish (reload) → qayta yuborish", () => {
  it("chiqim bir marta yaratiladi, yozuv yuborilgach fayldan chiqadi", async () => {
    const files: Record<string, unknown> = { [FORMAT_MARKER]: { "oflayn-navbat.json": 1 } };
    const io: LocalIo = {
      read: async <T,>(n: string, f: T) => (n in files ? (structuredClone(files[n]) as T) : f),
      inspect: async <T,>(n: string) => (n in files ? { state: "ok" as const, value: structuredClone(files[n]) as T } : { state: "missing" as const }),
      write: async (n: string, v: unknown) => void (files[n] = structuredClone(v)),
    };
    const me = async () => 7;
    const q = new OwnedList<Queued>(io, "oflayn-navbat.json", me);
    const body = { kind: "FUEL", amount: "1.00", source: "CASH", note: null, liters: null, price: null, odometer: null, lat: null, lng: null, spentAt: "", clientUuid: "u" };
    await q.add({ kind: "expense", tripId: 1, stopId: null, expense: body, uri: "r.jpg", id: "e1", at: "" });
    let created = 0;
    let receiptFails = 1;
    const flush = () =>
      drain(q, me, (x) => x.id, async (item, alive) => {
        const a = { ...item };
        try {
          if (a.kind !== "expense") return "done";
          await sendExpense(a, {
            addExpense: async () => ({ id: 900 + ++created }),
            uploadReceipt: async () => {
              if (receiptFails-- > 0) {
                q.reset(); // shu orada kirish → reloadQueue
                throw new Error("network");
              }
            },
            addDriverExpense: async () => ({ id: 0 }),
            uploadDriverPhoto: async () => undefined,
            alive,
            progress: (patch) => q.rewrite((xs) => xs.map((x) => (x.id === a.id && x.kind === "expense" ? { ...x, ...patch } : x))),
          });
          return "done";
        } catch {
          return "stop";
        }
      });
    await flush();
    assert.deepEqual((files["oflayn-navbat.json"] as Queued[]).map((x) => (x.kind === "expense" ? x.expenseId : null)), [901]);
    await flush();
    assert.equal(created, 1, "chiqim ikkinchi marta yaratilmadi");
    assert.deepEqual(files["oflayn-navbat.json"], []);
  });
});

describe("takror yuborilgan bekat natijasi (409 trip.stopDone)", () => {
  const done = (outcome: TripStop["outcome"]) => ({ ...trip, stops: [{ ...stop(1), outcome }, stop(2)] }) as TripDetail;

  test("faqat 409 + trip.stopDone — takror", () => {
    assert.equal(isStopDone({ status: 409, code: "trip.stopDone" }), true);
    assert.equal(isStopDone({ status: 409, code: "trip.notInTransit" }), false);
    assert.equal(isStopDone({ status: 400, code: "trip.stopDone" }), false);
    assert.equal(isStopDone(null), false);
  });

  test("natija aynan shu amalniki — muvaffaqiyat", () => {
    assert.equal(isDuplicateOutcome({ kind: "deliver", tripId: 7, stopId: 1, cash: "100.00" }, done("DELIVERED")), true);
    assert.equal(isDuplicateOutcome({ kind: "partial", tripId: 7, stopId: 1, reason: "r", lines: [], cash: null }, done("PARTIAL")), true);
    assert.equal(isDuplicateOutcome({ kind: "undeliver", tripId: 7, stopId: 1, reason: "r" }, done("UNDELIVERED")), true);
  });

  test("natija boshqa, bekat/reys topilmadi — xato qoladi", () => {
    assert.equal(isDuplicateOutcome({ kind: "deliver", tripId: 7, stopId: 1, cash: null }, done("UNDELIVERED")), false);
    assert.equal(isDuplicateOutcome({ kind: "deliver", tripId: 7, stopId: 2, cash: null }, done("DELIVERED")), false);
    assert.equal(isDuplicateOutcome({ kind: "deliver", tripId: 8, stopId: 1, cash: null }, done("DELIVERED")), false);
    assert.equal(isDuplicateOutcome({ kind: "deliver", tripId: 7, stopId: 1, cash: null }, null), false);
  });

  test("faqat natija amallari tekshiriladi", () => {
    assert.equal(isOutcomeAction({ kind: "photo", tripId: 7, stopId: 1, uri: "f", signature: false }), false);
    assert.equal(isOutcomeAction({ kind: "undeliver", tripId: 7, stopId: 1, reason: "r" }), true);
  });
});
