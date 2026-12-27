import { test } from "node:test";
import assert from "node:assert/strict";
import { LOCK_AFTER_MS, normalizeRoute, onAppState, routeGuard, shouldRelock } from "./lock-core.ts";

const PROTECTED = ["/home", "/stop/12", "/stop/12?trip=3", "/expenses", "/expense-new", "/chat/5", "/chat/new", "/load", "/more", "/profile", "/map"];

test("ochiq marshrutlar — doim ochiladi", () => {
  for (const r of ["/", "", "/login", "/login/"]) {
    for (const s of [false, true]) for (const p of [false, true]) for (const u of [false, true]) assert.equal(routeGuard(r, s, p, u), null, `${r} ${s} ${p} ${u}`);
  }
});

test("seans yoʻq — har qanday himoyalangan marshrut login’ga", () => {
  for (const r of [...PROTECTED, "/pin", "/pin-set"]) {
    assert.equal(routeGuard(r, false, false, false), "/login", r);
    assert.equal(routeGuard(r, false, true, true), "/login", r);
  }
});

test("PIN bor, ochilmagan — PIN ekrani (pin-set ham)", () => {
  for (const r of [...PROTECTED, "/pin-set"]) assert.equal(routeGuard(r, true, true, false), "/pin", r);
  assert.equal(routeGuard("/pin", true, true, false), null);
});

test("PIN bor, ochilgan — hammasi ochiq", () => {
  for (const r of [...PROTECTED, "/pin", "/pin-set"]) assert.equal(routeGuard(r, true, true, true), null, r);
});

test("seans bor, PIN yoʻq: login endigina oʻtgan — faqat PIN oʻrnatish; aks holda login qayta", () => {
  assert.equal(routeGuard("/pin-set", true, false, true), null);
  for (const r of [...PROTECTED, "/pin"]) assert.equal(routeGuard(r, true, false, true), "/pin-set", r);
  for (const r of [...PROTECTED, "/pin", "/pin-set"]) assert.equal(routeGuard(r, true, false, false), "/login", r);
});

test("yoʻl normallashtiriladi", () => {
  assert.equal(normalizeRoute("/stop/1?trip=2"), "/stop/1");
  assert.equal(normalizeRoute("home/"), "/home");
  assert.equal(normalizeRoute("/#x"), "/");
  // oxirgi «/» bilan himoyani chetlab boʻlmaydi
  assert.equal(routeGuard("/home/", true, true, false), "/pin");
  assert.equal(routeGuard("/pin-set/", true, true, false), "/pin");
});

test("qulf vaqti: chegaragacha — ochiq, chegarada va undan keyin — qulf", () => {
  assert.equal(LOCK_AFTER_MS, 300_000);
  assert.equal(shouldRelock(null, 10_000), false);
  assert.equal(shouldRelock(1_000, 1_000 + LOCK_AFTER_MS - 1), false);
  assert.equal(shouldRelock(1_000, 1_000 + LOCK_AFTER_MS), true);
  assert.equal(shouldRelock(1_000, 1_000 + LOCK_AFTER_MS * 3), true);
  // soat orqaga surilgan — xavfsiz tomonga
  assert.equal(shouldRelock(10_000, 5_000), true);
});

test("AppState: fonga oʻtish vaqti yoziladi, qisqa tanaffusdan keyin ochiq qoladi", () => {
  let s = { unlocked: true, hiddenAt: null as number | null };
  s = onAppState(s, "inactive", 1_000);
  s = onAppState(s, "background", 2_000);
  assert.equal(s.hiddenAt, 1_000); // birinchi yashiringan vaqt
  s = onAppState(s, "active", 1_000 + 60_000);
  assert.deepEqual(s, { unlocked: true, hiddenAt: null });
});

test("AppState: 5 daqiqadan ortiq fonda — qayta qulf; qulflangan ochilib qolmaydi", () => {
  let s = { unlocked: true, hiddenAt: null as number | null };
  s = onAppState(s, "background", 0);
  s = onAppState(s, "active", LOCK_AFTER_MS + 1);
  assert.deepEqual(s, { unlocked: false, hiddenAt: null });
  // allaqachon qulf — faollashish ochmaydi
  s = onAppState(onAppState(s, "background", 0), "active", 1);
  assert.equal(s.unlocked, false);
  // faol → faol (yashirinmagan) — oʻzgarmaydi
  assert.deepEqual(onAppState({ unlocked: true, hiddenAt: null }, "active", 999_999_999), { unlocked: true, hiddenAt: null });
});
