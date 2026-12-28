import { test } from "node:test";
import assert from "node:assert/strict";
import { afterFailure, isComplete, makeCheckPin, pinMaterial, popDigit, pushDigit, PIN_MAX_ATTEMPTS, serialized } from "./pin.ts";

test("faqat raqam va 4 tadan oshmaydi", () => {
  let p = "";
  for (const d of ["1", "a", "2", "3", "4", "5"]) p = pushDigit(p, d);
  assert.equal(p, "1234");
  assert.equal(isComplete(p), true);
  assert.equal(popDigit(p), "123");
  assert.equal(isComplete("123"), false);
});

test("5 marta xato — bloklanadi", () => {
  let s = { failed: 0 };
  let last = afterFailure(s);
  for (let i = 1; i < PIN_MAX_ATTEMPTS; i++) {
    assert.equal(last.locked, false);
    s = last.state;
    last = afterFailure(s);
  }
  assert.equal(last.left, 0);
  assert.equal(last.locked, true);
});

test("xesh materiali tuz va PIN ni oʻz ichiga oladi", () => {
  assert.notEqual(pinMaterial("1234", "a"), pinMaterial("1234", "b"));
});

function fakeStore(hash: string) {
  const mem: { hash: string | null; salt: string | null; failed: string | null } = { hash, salt: "s", failed: "0" };
  const tick = () => new Promise((r) => setTimeout(r, 1));
  const checkPin = makeCheckPin({
    read: async () => {
      await tick();
      return { ...mem };
    },
    setFailed: async (n) => {
      await tick();
      mem.failed = String(n);
    },
    digest: async (pin, salt) => `${salt}:${pin}`,
    clear: async () => {
      mem.hash = mem.salt = mem.failed = null;
    },
  });
  return { mem, checkPin };
}

test("ikki parallel notoʻgʻri checkPin — hisoblagich +2", async () => {
  const { mem, checkPin } = fakeStore("s:1234");
  const [a, b] = await Promise.all([checkPin("0000"), checkPin("1111")]);
  assert.equal(mem.failed, "2");
  assert.deepEqual(a, { ok: false, left: PIN_MAX_ATTEMPTS - 1, locked: false });
  assert.deepEqual(b, { ok: false, left: PIN_MAX_ATTEMPTS - 2, locked: false });
});

test("toʻgʻri PIN hisoblagichni nolga tushiradi, xato zanjirni toʻxtatmaydi", async () => {
  const { mem, checkPin } = fakeStore("s:1234");
  await checkPin("0000");
  assert.deepEqual(await checkPin("1234"), { ok: true });
  assert.equal(mem.failed, "0");
  let n = 0;
  const run = serialized(async () => {
    n++;
    if (n === 1) throw new Error("x");
    return n;
  });
  await assert.rejects(run());
  assert.equal(await run(), 2);
});
