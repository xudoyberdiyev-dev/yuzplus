import { test } from "node:test";
import assert from "node:assert/strict";
import { CLOCK_SKEW_MS, LOCK_AFTER_MS, normalizeRoute, onAppState, routeGuard, shouldRelock, type LockState } from "./lock-core.ts";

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

// Ikki soat bir xil yurgan holat (oddiy hayot): c(t) = { wall: W0 + t, mono: M0 + t }
const W0 = 1_800_000_000_000;
const M0 = 50_000;
const c = (t: number, skew = 0) => ({ wall: W0 + t + skew, mono: M0 + t });

test("qulf vaqti: chegaragacha — ochiq, chegarada va undan keyin — qulf", () => {
  assert.equal(LOCK_AFTER_MS, 300_000);
  assert.equal(shouldRelock(null, c(10_000)), false);
  assert.equal(shouldRelock(c(1_000), c(1_000 + LOCK_AFTER_MS - 1)), false);
  assert.equal(shouldRelock(c(1_000), c(1_000 + LOCK_AFTER_MS)), true);
  assert.equal(shouldRelock(c(1_000), c(1_000 + LOCK_AFTER_MS * 3)), true);
});

test("soat orqaga surilgan — qulf (devor soatiga ishonilmaydi)", () => {
  // devor soati yashiringandan oldingi vaqtga qaytgan
  assert.equal(shouldRelock(c(10_000), c(5_000)), true);
  // 10 daqiqa oʻtdi, soat 9 daqiqa orqaga surildi: devor 1 daqiqa deydi, monoton 10 — qulf
  assert.equal(shouldRelock(c(0), c(10 * 60_000, -9 * 60_000)), true);
  // 4 daqiqa oʻtdi, soat 2 daqiqa orqaga: devor < monoton − 30 s — qulf
  assert.equal(shouldRelock(c(0), c(4 * 60_000, -2 * 60_000)), true);
  // kichik NTP tuzatishi (chegara ichida) — qulf emas
  assert.equal(shouldRelock(c(0), c(60_000, -(CLOCK_SKEW_MS - 1))), false);
});

test("monoton soat: oʻzi ham ≥5 daqiqa yoki orqaga ketsa — qulf; nomaʼlum boʻlsa — faqat devor", () => {
  // qurilma uxlagan: devor 6 daqiqa, monoton 10 s (devor > monoton — normal) — devor boʻyicha qulf
  assert.equal(shouldRelock({ wall: W0, mono: M0 }, { wall: W0 + 6 * 60_000, mono: M0 + 10_000 }), true);
  // uxlagan, devor 1 daqiqa, monoton 5 s — ochiq
  assert.equal(shouldRelock({ wall: W0, mono: M0 }, { wall: W0 + 60_000, mono: M0 + 5_000 }), false);
  // monoton orqaga (jarayon qayta ishga tushgan/noaniq) — qulf
  assert.equal(shouldRelock({ wall: W0, mono: M0 }, { wall: W0 + 1_000, mono: M0 - 1 }), true);
  // monoton yoʻq (NaN)
  assert.equal(shouldRelock({ wall: W0, mono: NaN }, { wall: W0 + 60_000, mono: NaN }), false);
  assert.equal(shouldRelock({ wall: W0, mono: NaN }, { wall: W0 + LOCK_AFTER_MS, mono: NaN }), true);
  assert.equal(shouldRelock({ wall: NaN, mono: M0 }, { wall: NaN, mono: M0 + 1 }), true);
});

test("AppState: fonga oʻtish vaqti yoziladi, qisqa tanaffusdan keyin ochiq qoladi", () => {
  let s: LockState = { unlocked: true, hidden: null };
  s = onAppState(s, "inactive", c(1_000));
  s = onAppState(s, "background", c(2_000));
  assert.deepEqual(s.hidden, c(1_000)); // birinchi yashiringan vaqt (ikkala soat)
  s = onAppState(s, "active", c(1_000 + 60_000));
  assert.deepEqual(s, { unlocked: true, hidden: null });
});

test("AppState: 5 daqiqadan ortiq fonda — qayta qulf; qulflangan ochilib qolmaydi", () => {
  let s: LockState = { unlocked: true, hidden: null };
  s = onAppState(s, "background", c(0));
  s = onAppState(s, "active", c(LOCK_AFTER_MS + 1));
  assert.deepEqual(s, { unlocked: false, hidden: null });
  // allaqachon qulf — faollashish ochmaydi
  s = onAppState(onAppState(s, "background", c(0)), "active", c(1));
  assert.equal(s.unlocked, false);
  // faol → faol (yashirinmagan) — oʻzgarmaydi
  assert.deepEqual(onAppState({ unlocked: true, hidden: null }, "active", c(999_999_999)), { unlocked: true, hidden: null });
});

test("AppState: fonda soatni orqaga surib qulfni aylanib oʻtib boʻlmaydi", () => {
  let s: LockState = { unlocked: true, hidden: null };
  s = onAppState(s, "background", c(0));
  // 6 daqiqa fonda, devor soati 6 daqiqa orqaga surilgan (devor boʻyicha 0 oʻtgan)
  s = onAppState(s, "active", c(6 * 60_000, -6 * 60_000));
  assert.equal(s.unlocked, false);
});
