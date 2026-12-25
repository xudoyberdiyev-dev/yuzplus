import { describe, it } from "node:test";
import assert from "node:assert/strict";
import { isMine, isQueueFile, splitByOwner } from "./owner-core.ts";

describe("mahalliy navbat xodimga bogʻlangan", () => {
  const a = { kind: "driverExpense", tripId: 1, employeeId: 7 };
  const old = { kind: "driverExpense", tripId: 1 };

  it("A navbatga qoʻydi → B kirdi: B uchun hech narsa yuborilmaydi", () => {
    const { mine, foreign } = splitByOwner([a, old], 8);
    assert.deepEqual(mine, []);
    assert.deepEqual(foreign, [a, old]);
    assert.equal(isMine(a, 8), false);
  });

  it("A ning oʻzi — yuboriladi; eski format va sessiyasiz — yoʻq", () => {
    assert.deepEqual(splitByOwner([a, old], 7).mine, [a]);
    assert.equal(isMine(a, 7), true);
    assert.equal(isMine(old, 7), false);
    assert.equal(isMine(a, null), false);
  });

  it("chiqishda oʻchiriladigan fayllar", () => {
    for (const n of ["oflayn-navbat.json", "oflayn-xatolar.json", "chat-navbat.json", "navbat-1700000000-12.jpg"]) assert.equal(isQueueFile(n), true, n);
    for (const n of ["push-token.json", "navbat.jpg.bak", "boshqa.json"]) assert.equal(isQueueFile(n), false, n);
  });
});
