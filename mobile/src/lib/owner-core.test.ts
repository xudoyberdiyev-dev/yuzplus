import { describe, it } from "node:test";
import assert from "node:assert/strict";
import { isMine, isQueueFile, migrateLegacy, splitByOwner, type OwnerAccess } from "./owner-core.ts";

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
    for (const n of ["oflayn-navbat.json", "oflayn-xatolar.json", "chat-navbat.json", "navbat-egasiz.json", "navbat-egasiz-yangi.json", "oflayn-navbat.json.yangi", "navbat-egasiz.json.yangi", "navbat-1700000000-12.jpg"])
      assert.equal(isQueueFile(n), true, n);
    for (const n of ["push-token.json", "navbat.jpg.bak", "boshqa.json", "navbat-format.json", "reys.json.yangi", "navbat-format.json.yangi"]) assert.equal(isQueueFile(n), false, n);
  });
});

describe("eski formatdan bir martalik koʻchirish", () => {
  const old1 = { kind: "deliver", id: "1" };
  const old2 = { kind: "expense", id: "2" };
  const owned = { kind: "point", id: "3", employeeId: 9 };

  it("sessiya bor — egasiz yozuvlar joriy xodimga bogʻlanadi, hech narsa yoʻqolmaydi", () => {
    const r = migrateLegacy<{ kind: string; id: string; employeeId?: number }>([old1, owned, old2], 7);
    assert.deepEqual(r.items, [{ ...old1, employeeId: 7 }, owned, { ...old2, employeeId: 7 }]);
    assert.deepEqual(r.orphans, []);
  });

  it("sessiya yoʻq — egasizlar oʻchirilmaydi, alohida (egasiz) qoladi", () => {
    const r = migrateLegacy<{ kind: string; id: string; employeeId?: number }>([old1, owned, old2], null);
    assert.deepEqual(r.items, [owned]);
    assert.deepEqual(r.orphans, [old1, old2]);
  });

  it("xatolar roʻyxati (server rad etgan amallar) saqlanadi va xodimga bogʻlanadi", () => {
    type F = { action: { id: string; employeeId?: number }; detail: string; employeeId?: number };
    const access: OwnerAccess<F> = {
      ownerOf: (f) => f.employeeId ?? f.action.employeeId,
      assign: (f, employeeId) => ({ ...f, employeeId, action: { ...f.action, employeeId } }),
    };
    const legacy: F = { action: { id: "1" }, detail: "Qarz limiti" };
    const r = migrateLegacy([legacy], 7, access);
    assert.equal(r.items.length, 1);
    assert.equal(r.items[0].detail, "Qarz limiti");
    assert.equal(access.ownerOf(r.items[0]), 7);
    assert.deepEqual(migrateLegacy([legacy], null, access), { items: [], orphans: [legacy] });
  });
});
