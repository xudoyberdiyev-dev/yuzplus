// HV-8: barmoq izi bilan kirish — sof qoidalar (testlanadi). Native chaqiruv: src/lib/biometric.ts

/** Barmoq izi tugmasi koʻrsatiladimi: faqat v2, PIN oʻrnatilgan, modul bor va telefonda barmoq izi yozilgan. */
export function canOfferBiometric(s: { newUi: boolean; hasPin: boolean; available: boolean }): boolean {
  return s.newUi && s.hasPin && s.available;
}

export type BiometricOutcome = "ok" | "cancel" | "fail";

// Haydovchi oʻzi bekor qilgan / tizim toʻxtatgan — xato koʻrsatilmaydi (PIN bilan davom etadi)
const SILENT = new Set(["user_cancel", "system_cancel", "app_cancel", "user_fallback"]);

/** authenticateAsync natijasi → ok (PIN toʻgʻri kiritilgandagi yoʻl) / cancel (jim) / fail (xabar, PIN bilan davom). */
export function biometricOutcome(r: { success: boolean; error?: string }): BiometricOutcome {
  if (r.success) return "ok";
  return r.error && SILENT.has(r.error) ? "cancel" : "fail";
}
