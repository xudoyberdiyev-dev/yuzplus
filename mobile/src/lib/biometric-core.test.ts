import { test } from "node:test";
import assert from "node:assert/strict";
import { biometricOutcome, canOfferBiometric, enrolledEnough } from "./biometric-core.ts";

test("barmoq izi faqat v2 + PIN + mavjud boʻlsa", () => {
  assert.equal(canOfferBiometric({ newUi: true, hasPin: true, available: true }), true);
  assert.equal(canOfferBiometric({ newUi: false, hasPin: true, available: true }), false);
  assert.equal(canOfferBiometric({ newUi: true, hasPin: false, available: true }), false);
  // eski APK (modul yoʻq) yoki barmoq izi yozilmagan
  assert.equal(canOfferBiometric({ newUi: true, hasPin: true, available: false }), false);
});

test("natija: muvaffaqiyat / bekor / xato", () => {
  assert.equal(biometricOutcome({ success: true }), "ok");
  for (const e of ["user_cancel", "system_cancel", "app_cancel", "user_fallback"]) assert.equal(biometricOutcome({ success: false, error: e }), "cancel");
  for (const e of ["authentication_failed", "lockout", "not_enrolled", "unknown"]) assert.equal(biometricOutcome({ success: false, error: e }), "fail");
  assert.equal(biometricOutcome({ success: false }), "fail");
});

test("yozilgan daraja: Android — faqat strong, iOS — biometriya", () => {
  assert.equal(enrolledEnough(3, "android"), true);
  assert.equal(enrolledEnough(2, "android"), false); // faqat weak (2D yuz) — tugma yoʻq
  assert.equal(enrolledEnough(1, "android"), false);
  assert.equal(enrolledEnough(2, "ios"), true);
  assert.equal(enrolledEnough(1, "ios"), false);
  assert.equal(enrolledEnough(0, "ios"), false);
});
