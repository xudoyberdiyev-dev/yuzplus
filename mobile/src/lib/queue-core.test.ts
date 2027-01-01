import { describe, it, test } from "node:test";
import assert from "node:assert/strict";
import { acceptedBefore, applyQueue, dropFirst, hasPendingFor, isDuplicateOutcome, isOutcomeAction, isStopDone, moneyTiyin, onRejected, sendChecked, sendExpense, Stale, type Queued } from "./queue-core.ts";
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
  const done = (outcome: string, extra: Partial<TripStop> = {}) =>
    ({ ...trip, stops: [{ ...stop(1), outcome, ...extra }, stop(2)] }) as TripDetail;
  const stopDone = { problem: { status: 409, code: "trip.stopDone" } };
  const deps = (fetchTrip: () => Promise<TripDetail | null>) => ({
    problem: (e: unknown) => (e as { problem?: { status: number; code?: string } }).problem ?? null,
    fetchTrip,
    isNetwork: (e: unknown) => (e as { network?: boolean }).network === true,
  });

  test("faqat 409 + trip.stopDone — takror", () => {
    assert.equal(isStopDone({ status: 409, code: "trip.stopDone" }), true);
    assert.equal(isStopDone({ status: 409, code: "trip.notInTransit" }), false);
    assert.equal(isStopDone({ status: 400, code: "trip.stopDone" }), false);
    assert.equal(isStopDone(null), false);
  });

  test("pul tiyinda, float’siz: 100 = 100.00 = 100.0; notoʻgʻri yozuv — null", () => {
    assert.equal(moneyTiyin("100"), 10000n);
    assert.equal(moneyTiyin("100.0"), 10000n);
    assert.equal(moneyTiyin("100.00"), 10000n);
    assert.equal(moneyTiyin(null), 0n);
    assert.equal(moneyTiyin("1e5"), null);
    assert.equal(moneyTiyin(""), 0n);
    assert.equal(moneyTiyin("  "), 0n);
    assert.equal(moneyTiyin("100.555"), null, "3 xona kasr — notoʻgʻri yozuv");
    assert.equal(moneyTiyin("100.5"), moneyTiyin("100.50"));
    assert.equal(moneyTiyin("100.5"), 10050n);
  });

  test("amalda online yoʻq, serverda online bor — takror emas", () => {
    assert.equal(
      isDuplicateOutcome(
        { kind: "deliver", tripId: 7, stopId: 1, cash: "100", online: null },
        done("DELIVERED", { cashCollected: "100.00", online: { amount: "50.00", method: "CLICK", status: "PENDING" } }),
      ),
      false,
    );
  });

  test("natija va summa aynan shu amalniki (yozuvi farqli boʻlsa ham) — muvaffaqiyat", () => {
    assert.equal(isDuplicateOutcome({ kind: "deliver", tripId: 7, stopId: 1, cash: "100000" }, done("DELIVERED", { cashCollected: "100000.00" })), true);
    assert.equal(
      isDuplicateOutcome(
        { kind: "deliver", tripId: 7, stopId: 1, cash: null, online: "50.5", onlineMethod: "CLICK" },
        done("DELIVERED", { online: { amount: "50.50", method: "CLICK", status: "PENDING" } }),
      ),
      true,
    );
    assert.equal(isDuplicateOutcome({ kind: "undeliver", tripId: 7, stopId: 1, reason: "r" }, done("UNDELIVERED")), true);
  });

  test("summa, usul yoki natija farqli, «Qisman», bekat/reys topilmadi — xato qoladi", () => {
    assert.equal(isDuplicateOutcome({ kind: "deliver", tripId: 7, stopId: 1, cash: "150000" }, done("DELIVERED", { cashCollected: "100000.00" })), false);
    assert.equal(isDuplicateOutcome({ kind: "deliver", tripId: 7, stopId: 1, cash: "100" }, done("DELIVERED")), false);
    assert.equal(
      isDuplicateOutcome(
        { kind: "deliver", tripId: 7, stopId: 1, cash: null, online: "50", onlineMethod: "PAYME" },
        done("DELIVERED", { online: { amount: "50.00", method: "CLICK", status: "PENDING" } }),
      ),
      false,
    );
    assert.equal(isDuplicateOutcome({ kind: "partial", tripId: 7, stopId: 1, reason: "r", lines: [], cash: null }, done("PARTIAL")), false);
    assert.equal(
      isDuplicateOutcome({ kind: "partial", tripId: 7, stopId: 1, reason: "r", lines: [{ saleLineId: 5, qty: 2 }], cash: null }, done("PARTIAL")),
      false,
      "eski server (qaytgan qatorlar yoʻq) — solishtirib boʻlmaydi",
    );
    assert.equal(isDuplicateOutcome({ kind: "deliver", tripId: 7, stopId: 1, cash: null }, done("UNDELIVERED")), false);
    assert.equal(isDuplicateOutcome({ kind: "deliver", tripId: 7, stopId: 2, cash: null }, done("DELIVERED")), false);
    assert.equal(isDuplicateOutcome({ kind: "deliver", tripId: 8, stopId: 1, cash: null }, done("DELIVERED")), false);
    assert.equal(isDuplicateOutcome({ kind: "deliver", tripId: 7, stopId: 1, cash: null }, null), false);
  });

  test("«Qisman» takrori: qaytgan qatorlar va summa aynan shu amalniki — muvaffaqiyat", () => {
    const partial = (lines: { saleLineId: number; qty: number }[], cash: string | null, extra: { online?: string | null; onlineMethod?: string | null } = {}) =>
      ({ kind: "partial", tripId: 7, stopId: 1, reason: "r", lines, cash, ...extra }) as const;
    const server = done("PARTIAL", {
      cashCollected: "1000.00",
      returnTotal: "2000.00",
      returned: [
        { saleLineId: 5, qty: 2 },
        { saleLineId: 9, qty: 1 },
      ],
    });
    assert.equal(isDuplicateOutcome(partial([{ saleLineId: 9, qty: 1 }, { saleLineId: 5, qty: 2 }], "1000"), server), true, "tartib farqi — muhim emas");
    assert.equal(
      isDuplicateOutcome(partial([{ saleLineId: 5, qty: 1 }, { saleLineId: 9, qty: 1 }, { saleLineId: 5, qty: 1 }], "1000"), server),
      true,
      "bir qator ikki marta — server kabi yigʻiladi",
    );
    assert.equal(isDuplicateOutcome(partial([{ saleLineId: 5, qty: 2 }, { saleLineId: 9, qty: 1 }, { saleLineId: 11, qty: 0 }], "1000"), server), true);
  });

  test("«Qisman» takrori: miqdor, qator, naqd yoki online farqli — xato yashirilmaydi", () => {
    const partial = (lines: { saleLineId: number; qty: number }[], cash: string | null, extra: { online?: string | null; onlineMethod?: string | null } = {}) =>
      ({ kind: "partial", tripId: 7, stopId: 1, reason: "r", lines, cash, ...extra }) as const;
    const server = done("PARTIAL", { cashCollected: "1000.00", returned: [{ saleLineId: 5, qty: 2 }] });
    assert.equal(isDuplicateOutcome(partial([{ saleLineId: 5, qty: 3 }], "1000"), server), false, "boshqa miqdor");
    assert.equal(isDuplicateOutcome(partial([{ saleLineId: 6, qty: 2 }], "1000"), server), false, "boshqa qator");
    assert.equal(isDuplicateOutcome(partial([{ saleLineId: 5, qty: 2 }, { saleLineId: 9, qty: 1 }], "1000"), server), false, "ortiqcha qator");
    assert.equal(isDuplicateOutcome(partial([], "1000"), server), false, "qatorsiz");
    assert.equal(isDuplicateOutcome(partial([{ saleLineId: 5, qty: 2 }], "1500"), server), false, "boshqa naqd");
    assert.equal(isDuplicateOutcome(partial([{ saleLineId: 5, qty: 2 }], null), server), false, "naqd yoʻq, serverda bor");
    assert.equal(
      isDuplicateOutcome(partial([{ saleLineId: 5, qty: 2 }], "1000", { online: "500", onlineMethod: "CLICK" }), server),
      false,
      "amalda online bor, serverda yoʻq",
    );
    assert.equal(
      isDuplicateOutcome(
        partial([{ saleLineId: 5, qty: 2 }], "1000", { online: "500", onlineMethod: "PAYME" }),
        done("PARTIAL", { cashCollected: "1000.00", returned: [{ saleLineId: 5, qty: 2 }], online: { amount: "500.00", method: "CLICK", status: "PENDING" } }),
      ),
      false,
      "boshqa online usul",
    );
    assert.equal(
      isDuplicateOutcome(
        partial([{ saleLineId: 5, qty: 2 }], "1000", { online: "500", onlineMethod: "CLICK" }),
        done("PARTIAL", { cashCollected: "1000.00", returned: [{ saleLineId: 5, qty: 2 }], online: { amount: "500.00", method: "CLICK", status: "PENDING" } }),
      ),
      true,
      "aralash toʻlov — aynan shu",
    );
    assert.equal(isDuplicateOutcome(partial([{ saleLineId: 5, qty: 2 }], "1000"), done("DELIVERED", { cashCollected: "1000.00" })), false, "boshqa natija");
  });

  test("faqat natija amallari tekshiriladi", () => {
    assert.equal(isOutcomeAction({ kind: "photo", tripId: 7, stopId: 1, uri: "f", signature: false }), false);
    assert.equal(isOutcomeAction({ kind: "undeliver", tripId: 7, stopId: 1, reason: "r" }), true);
  });

  test("sendChecked: takror — jim muvaffaqiyat; summa farqi — asl 409", async () => {
    const a = { kind: "deliver" as const, tripId: 7, stopId: 1, cash: "100000" };
    await sendChecked(a, () => Promise.reject(stopDone), deps(async () => done("DELIVERED", { cashCollected: "100000.00" })));
    await assert.rejects(
      sendChecked({ ...a, cash: "150000" }, () => Promise.reject(stopDone), deps(async () => done("DELIVERED", { cashCollected: "100000.00" }))),
      (e) => e === stopDone,
    );
    // Boshqa xato — reys oʻqilmaydi, oʻzi otiladi
    let fetched = false;
    const other = { problem: { status: 400, code: "trip.photoRequired" } };
    await assert.rejects(sendChecked(a, () => Promise.reject(other), deps(async () => ((fetched = true), null))), (e) => e === other);
    assert.equal(fetched, false);
  });

  test("acceptedBefore: reysni oʻqish 500 — false (asl 409), tarmoq uzilsa — tarmoq xatosi", async () => {
    const a = { kind: "deliver" as const, tripId: 7, stopId: 1, cash: null };
    assert.equal(await acceptedBefore(a, stopDone, deps(() => Promise.reject({ problem: { status: 500 } }))), false);
    const net = { network: true };
    await assert.rejects(acceptedBefore(a, stopDone, deps(() => Promise.reject(net))), (e) => e === net);
    await assert.rejects(sendChecked(a, () => Promise.reject(stopDone), deps(() => Promise.reject({ problem: { status: 500 } }))), (e) => e === stopDone);
  });

  test("acceptedBefore: reysni oʻqish 401 — 401 otiladi (asl 409 xatolar roʻyxatiga tushmaydi), flush uni «stop» qiladi", async () => {
    const a = { kind: "deliver" as const, tripId: 7, stopId: 1, cash: null };
    const gone = { problem: { status: 401, code: "error.unauthorized" } };
    await assert.rejects(acceptedBefore(a, stopDone, deps(() => Promise.reject(gone))), (e) => e === gone);
    await assert.rejects(sendChecked(a, () => Promise.reject(stopDone), deps(() => Promise.reject(gone))), (e) => e === gone);
    assert.equal(onRejected(a, gone.problem), "stop");
  });
});

describe("onRejected: rad etilgan navbat amali", () => {
  const point = { kind: "point" as const, tripId: 7, stopId: 1, point: "DELIVERED" as const, lat: 1, lng: 1, accuracy: null, recordedAt: "" };
  const deliver = { kind: "deliver" as const, tripId: 7, stopId: 1, cash: null };
  const lock = { status: 409, code: "error.lockConflict" };

  test("qulf toʻqnashuvi (409 error.lockConflict) — navbatda qoladi, har qanday amal uchun", () => {
    assert.equal(onRejected(deliver, lock), "stop");
    assert.equal(onRejected(point, lock), "stop");
    assert.equal(onRejected({ kind: "photo", tripId: 7, stopId: 1, uri: "f", signature: false }, lock), "stop");
  });

  test("yoʻldan chiqqan reysning GPS nuqtasi — jim tashlanadi; boshqa amal uchun — xatolar roʻyxatiga", () => {
    assert.equal(onRejected(point, { status: 409, code: "trip.notInTransit" }), "drop");
    assert.equal(onRejected(deliver, { status: 409, code: "trip.notInTransit" }), "reject");
    assert.equal(onRejected(point, { status: 400, code: "trip.notInTransit" }), "reject");
  });

  test("boshqa 409 va xatolar — xatolar roʻyxatiga", () => {
    assert.equal(onRejected(deliver, { status: 409, code: "trip.stopDone" }), "reject");
    assert.equal(onRejected(point, { status: 403, code: "trip.notDriver" }), "reject");
    assert.equal(onRejected(deliver, null), "reject");
  });
});

describe("navbat aylanishi: qulf toʻqnashuvi keyingi yuborishda qayta urinadi, tez aylanmaydi", () => {
  it("birinchi flush — 1 urinish, element qoladi; ikkinchi flush — yuboriladi", async () => {
    const files: Record<string, unknown> = { [FORMAT_MARKER]: { "oflayn-navbat.json": 1 } };
    const io: LocalIo = {
      read: async <T,>(n: string, f: T) => (n in files ? (structuredClone(files[n]) as T) : f),
      inspect: async <T,>(n: string) => (n in files ? { state: "ok" as const, value: structuredClone(files[n]) as T } : { state: "missing" as const }),
      write: async (n: string, v: unknown) => void (files[n] = structuredClone(v)),
    };
    const who = async () => 1;
    const q = new OwnedList<Queued>(io, "oflayn-navbat.json", who);
    await q.add({ id: "x", at: "", kind: "deliver", tripId: 7, stopId: 1, cash: null });
    let attempts = 0;
    let locked = true;
    const flush = () =>
      drain(q, who, (x) => x.id, async (item) => {
        attempts++;
        const problem = locked ? { status: 409, code: "error.lockConflict" } : null;
        if (problem) return onRejected(item, problem) === "stop" ? "stop" : "done";
        return "done";
      });
    await flush();
    assert.equal(attempts, 1, "bitta flush ichida qayta-qayta urinilmaydi");
    assert.equal((files["oflayn-navbat.json"] as Queued[]).length, 1);
    locked = false;
    await flush();
    assert.equal(attempts, 2);
    assert.deepEqual(files["oflayn-navbat.json"], []);
  });
});
