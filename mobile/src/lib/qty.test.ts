import { test } from "node:test";
import assert from "node:assert/strict";
import { formatQty, parseQty, qtyInputText, stepQty } from "./qty.ts";

test("KS5-5: miqdor koʻrinishi aniqlik bilan", () => {
  assert.equal(formatQty(1240), "1\u00a0240");
  assert.equal(formatQty(1500, 3), "1,500");
  assert.equal(formatQty(5, 3), "0,005");
  assert.equal(formatQty(1234500, 3), "1\u00a0234,500");
  assert.equal(formatQty(75, 2), "0,75");
});

test("KS5-5: kiritish — vergul/nuqta, ortiqcha xonalar tashlanadi, max dan oshmaydi", () => {
  assert.equal(parseQty("12", 0, 100), 12);
  assert.equal(parseQty("1,5", 3, 5000), 1500);
  assert.equal(parseQty("1.25", 3, 5000), 1250);
  assert.equal(parseQty("0,1239", 3, 5000), 123);
  assert.equal(parseQty("1,", 3, 5000), 1000);
  assert.equal(parseQty("", 3, 5000), 0);
  assert.equal(parseQty("9", 3, 5000), 5000);
  assert.equal(parseQty("3", 0, -1), 0);
});

test("KS5-5: − / + kasr birlikda bitta butun birlikka", () => {
  assert.equal(stepQty(0, 1, 2500, 3), 1000);
  assert.equal(stepQty(2000, 1, 2500, 3), 2500);
  assert.equal(stepQty(500, -1, 2500, 3), 0);
  assert.equal(stepQty(3, 1, 5, 0), 4);
});

test("KS5-5: kiritish matni — yozilayotgan vergul saqlanadi", () => {
  assert.equal(qtyInputText(1000, 3, "1,"), "1,");
  assert.equal(qtyInputText(1000, 3, undefined), "1,000");
  assert.equal(qtyInputText(1500, 3, "1,"), "1,500");
  assert.equal(qtyInputText(7, 0, "7"), "7");
  assert.equal(qtyInputText(1234500, 3, undefined), "1234,500");
});
