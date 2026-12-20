import { test } from "node:test";
import assert from "node:assert/strict";
import { effectiveScheme, palettes, parseThemePref, resolveScheme, toneColors } from "../ui/palette.ts";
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
