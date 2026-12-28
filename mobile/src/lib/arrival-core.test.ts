import { test } from "node:test";
import assert from "node:assert/strict";
import { DWELL_MS, INITIAL, arrivalTargets, distanceM, nearest, step } from "./arrival-core.ts";

const trip = {
  id: 7,
  status: "IN_TRANSIT",
  stops: [
    { id: 1, customer: "Med Line", outcome: null, lat: "41.311081", lng: "69.240562" },
    { id: 2, customer: "Shifo", outcome: "DELIVERED", lat: "41.312", lng: "69.241" },
    { id: 3, customer: "Nuqtasiz", outcome: null, lat: null, lng: null },
    { id: 4, customer: "Yaqin", outcome: null, lat: "41.3115", lng: "69.2405" },
    { id: 5, customer: "Notoʻgʻri", outcome: null, lat: "abc", lng: "200" },
  ],
};

test("HV-9: faqat yoʻldagi reysning belgilanmagan, nuqtasi bor bekatlari", () => {
  assert.deepEqual(
    arrivalTargets(trip).map((t) => t.id),
    [1, 4],
  );
  assert.deepEqual(arrivalTargets({ ...trip, status: "PLANNED" }), []);
  assert.deepEqual(arrivalTargets({ ...trip, status: "RETURN_WAIT" }), []);
  assert.deepEqual(arrivalTargets(null), []);
});

test("HV-9: masofa va eng yaqin bekat (100 m)", () => {
  const a = { lat: 41.311081, lng: 69.240562 };
  assert.ok(distanceM(a, a) < 0.001);
  // ~0.0009° kenglik ≈ 100 m
  const d = distanceM(a, { lat: 41.311981, lng: 69.240562 });
  assert.ok(d > 99 && d < 101, String(d));
  const targets = arrivalTargets(trip);
  assert.equal(nearest(targets, { lat: 41.31149, lng: 69.2405 })?.id, 4);
  assert.equal(nearest(targets, { lat: 41.3111, lng: 69.24056 })?.id, 1);
  assert.equal(nearest(targets, { lat: 41.32, lng: 69.25 }), null);
});

test("HV-9: 5 daqiqa turgach bitta eslatma; chiqib ketsa qayta sanaladi", () => {
  const targets = arrivalTargets({ ...trip, stops: [trip.stops[0]] });
  const at = { lat: 41.3111, lng: 69.24056, accuracy: 15 };
  const far = { lat: 41.33, lng: 69.26, accuracy: 15 };
  let r = step(INITIAL, 7, targets, at, 0);
  assert.equal(r.remind, null);
  r = step(r.state, 7, targets, at, DWELL_MS - 1);
  assert.equal(r.remind, null);
  // chiqib ketdi — hisob nolga
  r = step(r.state, 7, targets, far, DWELL_MS);
  assert.equal(r.state.stopId, null);
  r = step(r.state, 7, targets, at, DWELL_MS + 1000);
  r = step(r.state, 7, targets, at, 2 * DWELL_MS);
  assert.equal(r.remind, null);
  r = step(r.state, 7, targets, at, 2 * DWELL_MS + 1000);
  assert.equal(r.remind?.customer, "Med Line");
  // takror chiqmaydi
  r = step(r.state, 7, targets, at, 4 * DWELL_MS);
  assert.equal(r.remind, null);
  // yangi reys — holat tozalanadi
  r = step(r.state, 8, targets, at, 5 * DWELL_MS);
  assert.deepEqual(r.state.notified, []);
  assert.equal(r.state.tripId, 8);
});

test("HV-9: aniqligi past nuqta holatni oʻzgartirmaydi", () => {
  const targets = arrivalTargets(trip);
  let r = step(INITIAL, 7, targets, { lat: 41.3111, lng: 69.24056, accuracy: 10 }, 0);
  r = step(r.state, 7, targets, { lat: 41.4, lng: 69.4, accuracy: 900 }, 60_000);
  assert.equal(r.state.stopId, 1);
  r = step(r.state, 7, targets, { lat: 41.3111, lng: 69.24056, accuracy: null }, DWELL_MS);
  assert.equal(r.remind?.id, 1);
});
