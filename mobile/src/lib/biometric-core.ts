// HV-8: barmoq izi bilan kirish — sof qoidalar (testlanadi). Native chaqiruv: src/lib/biometric.ts

/** Barmoq izi tugmasi koʻrsatiladimi: faqat v2, PIN oʻrnatilgan, modul bor va telefonda barmoq izi yozilgan. */
export function canOfferBiometric(s: { newUi: boolean; hasPin: boolean; available: boolean }): boolean {
  return s.newUi && s.hasPin && s.available;
}

// expo-local-authentication SecurityLevel qiymatlari (paket bu yerda import qilinmaydi — sof modul)
const LEVEL_BIOMETRIC = 2; // iOS: Touch ID / Face ID (iOS’da «weak» daraja yoʻq — doim shu qiymat)
const LEVEL_BIOMETRIC_STRONG = 3; // Android: Class 3 (barmoq izi, 3D yuz)

/**
 * Yozilgan daraja yetarlimi. Android’da authenticateAsync «strong» bilan chaqiriladi — faqat Class 3 yozilgan boʻlsa
 * (isEnrolledAsync weak’ni ham true deydi); iOS’da biometriya yozilgan boʻlsa yetarli.
 */
export function enrolledEnough(level: number, os: string): boolean {
  return os === "android" ? level >= LEVEL_BIOMETRIC_STRONG : level >= LEVEL_BIOMETRIC;
}

export type BiometricOutcome = "ok" | "cancel" | "fail";

// Haydovchi oʻzi bekor qilgan / tizim toʻxtatgan — xato koʻrsatilmaydi (PIN bilan davom etadi)
const SILENT = new Set(["user_cancel", "system_cancel", "app_cancel", "user_fallback"]);

/** authenticateAsync natijasi → ok (PIN toʻgʻri kiritilgandagi yoʻl) / cancel (jim) / fail (xabar, PIN bilan davom). */
export function biometricOutcome(r: { success: boolean; error?: string }): BiometricOutcome {
  if (r.success) return "ok";
  return r.error && SILENT.has(r.error) ? "cancel" : "fail";
}
