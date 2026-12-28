import { test } from "node:test";
import assert from "node:assert/strict";
import { addPhotos, advanceLeft, advancePercent, checkDraft, defaultSource, litersText, monthLabel, shiftMonth, sourceFor, thisMonth, type ExpenseDraft } from "./expense-core.ts";

const base: ExpenseDraft = { kind: "MEAL", amount: 3000000n, source: "OWN", note: "", photo: null, liters: "", price: 0n, odometer: "" };

test("HD2: yoqilgʻida chek rasmi, «Boshqa» da izoh majburiy", () => {
  assert.equal(checkDraft(base), null);
  assert.equal(checkDraft({ ...base, amount: 0n }), "amount");
  assert.equal(checkDraft({ ...base, kind: "FUEL" }), "photo");
  assert.equal(checkDraft({ ...base, kind: "FUEL", photo: "file:///chek.jpg", liters: "12,5" }), null);
  assert.equal(checkDraft({ ...base, kind: "OTHER" }), "note");
  assert.equal(checkDraft({ ...base, liters: "abc" }), "liters");
  assert.equal(checkDraft({ ...base, odometer: "12.5" }), "odometer");
});

test("HD2: avans qoldigʻi va boshlangʻich manba", () => {
  const left = advanceLeft(30000000n, [
    { amount: 12000000n, source: "ADVANCE", rejected: false },
    { amount: 5000000n, source: "OWN", rejected: false },
    { amount: 4000000n, source: "ADVANCE", rejected: true },
  ]);
  assert.equal(left, 18000000n);
  assert.equal(defaultSource(left, 10000000n), "ADVANCE");
  assert.equal(defaultSource(left, 20000000n), "COLLECTED");
  assert.equal(defaultSource(0n, 1n), "COLLECTED");
});

test("T8-1: oy (Toshkent vaqti), oyni surish va sarlavha", () => {
  assert.equal(thisMonth(new Date("2026-11-30T20:30:00Z")), "2026-12"); // Toshkentda 01.12 01:30
  assert.equal(shiftMonth("2026-01", -1), "2025-12");
  assert.equal(shiftMonth("2026-12", 1), "2027-01");
  assert.equal(monthLabel("2026-12", "uz-Latn", new Date("2026-12-08T08:00:00Z")), "Dekabr");
  assert.equal(monthLabel("2025-12", "ru", new Date("2026-12-08T08:00:00Z")), "Декабрь 2025");
});

test("T8-1: reyssiz — faqat oʻz pulidan; rasmlar takrorsiz, koʻpi bilan 10", () => {
  assert.equal(sourceFor(null, "ADVANCE"), "OWN");
  assert.equal(sourceFor(7, "ADVANCE"), "ADVANCE");
  assert.deepEqual(addPhotos(["a"], ["a", "b"]), ["a", "b"]);
  assert.equal(addPhotos([], Array.from({ length: 12 }, (_, i) => `f${i}`)).length, 10);
});

test("HV-7: avans qoldigʻi foizi va litr koʻrinishi", () => {
  assert.equal(advancePercent(31500000n, 50000000n), 63);
  assert.equal(advancePercent(0n, 50000000n), 0);
  assert.equal(advancePercent(-100n, 50000000n), 0);
  assert.equal(advancePercent(100n, 0n), 0);
  assert.equal(advancePercent(50000000n, 50000000n), 100);
  assert.equal(advancePercent(1n, 3n), 33);
  assert.equal(litersText("30.000"), "30");
  assert.equal(litersText("12.50"), "12,5");
  assert.equal(litersText("40"), "40");
  assert.equal(litersText("100.0"), "100");
});
