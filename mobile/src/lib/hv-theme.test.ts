import { test } from "node:test";
import assert from "node:assert/strict";
import { appearanceOverride, effectiveScheme, palettes, parseThemePref, resolveScheme, toneColors } from "../ui/palette.ts";
import { syncView } from "./queue-core.ts";
import { initials } from "./format.ts";
import { hasNewUi } from "./features.ts";

test("HV-1: mavzu tanlovi", () => {
  assert.equal(parseThemePref("dark"), "dark");
  assert.equal(parseThemePref("blue"), "system");
  assert.equal(parseThemePref(null), "system");
  assert.equal(resolveScheme("system", "dark"), "dark");
  assert.equal(resolveScheme("system", null), "light");
  assert.equal(resolveScheme("light", "dark"), "light");
  assert.equal(resolveScheme("dark", "light"), "dark");
});

test("HV-1: palitralar bir xil kalitlarga ega, rang formati toʻgʻri", () => {
  const l = Object.keys(palettes.light).sort();
  assert.deepEqual(Object.keys(palettes.dark).sort(), l);
  for (const p of [palettes.light, palettes.dark])
    for (const [k, v] of Object.entries(p)) assert.match(v, /^(#[0-9A-F]{6}|rgba\([\d.,]+\))$/, k);
  assert.deepEqual(toneColors(palettes.dark, "ok"), { bg: "#10291B", fg: "#4ADE80" });
  assert.deepEqual(toneColors(palettes.light, "neutral"), { bg: "#F5F7F8", fg: "#5B6B6A" });
});

test("HV-1: «Yangi imkoniyatlar» kaliti", () => {
  assert.equal(hasNewUi(null), false);
  assert.equal(hasNewUi({ features: [] }), false);
  assert.equal(hasNewUi({ features: ["new_features"] }), true);
  assert.equal(hasNewUi({ features: null }), false);
});

test("HV-1: kalit oʻchiq — tungi rejim qoʻllanmaydi", () => {
  assert.equal(effectiveScheme(false, "dark", "dark"), "light");
  assert.equal(effectiveScheme(false, "system", "dark"), "light");
  assert.equal(effectiveScheme(true, "system", "dark"), "dark");
  assert.equal(effectiveScheme(true, "light", "dark"), "light");
});

test("HV-2: Appearance override — kalit oʻchiq doim kunduzgi", () => {
  assert.equal(appearanceOverride(false, "dark"), "light");
  assert.equal(appearanceOverride(false, "system"), "light");
  assert.equal(appearanceOverride(true, "system"), "auto");
  assert.equal(appearanceOverride(true, "dark"), "dark");
  assert.equal(appearanceOverride(true, "light"), "light");
});

test("HV-2: yuborish chipi holati", () => {
  assert.equal(syncView(0, true, true), "ok");
  assert.equal(syncView(2, true, false), "sending");
  assert.equal(syncView(2, true, true), "sending");
  assert.equal(syncView(3, false, true), "offline");
  assert.equal(syncView(3, false, false), "pending");
});

test("HV-2: avatar bosh harflari", () => {
  assert.equal(initials("Rahimov Bekzod"), "RB");
  assert.equal(initials("  ali  "), "A");
  assert.equal(initials(null), "");
  assert.equal(initials("a b c"), "AB");
});
