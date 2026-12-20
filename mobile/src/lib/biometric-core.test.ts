import { test } from "node:test";
import assert from "node:assert/strict";
import { biometricOutcome, canOfferBiometric } from "./biometric-core.ts";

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
