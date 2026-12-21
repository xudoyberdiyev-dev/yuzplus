import { Platform } from "react-native";
import { requireOptionalNativeModule } from "expo";
import type * as LocalAuthentication from "expo-local-authentication";
import { biometricOutcome, enrolledEnough, type BiometricOutcome } from "./biometric-core";

// HV-8: barmoq izi (expo-local-authentication). Bu native modul faqat yangi APK’da bor — eski APK OTA orqali
// shu JS’ni oladi. Shuning uchun paket statik import qilinmaydi (uning JS’i yuklanishda requireNativeModule
// chaqiradi va modul yoʻq boʻlsa yiqiladi): avval native modul borligi tekshiriladi, keyin dinamik import.

function nativePresent(): boolean {
  try {
    return requireOptionalNativeModule("ExpoLocalAuthentication") !== null;
  } catch {
    return false;
  }
}

async function load(): Promise<typeof LocalAuthentication | null> {
  if (!nativePresent()) return null;
  try {
    return await import("expo-local-authentication");
  } catch {
    return null;
  }
}

/** Skaner bor va chaqiruvdagi darajaga mos biometriya yozilganmi (Android — strong; modul yoʻq — false). */
export async function biometricAvailable(): Promise<boolean> {
  const la = await load();
  if (!la) return false;
  try {
    const [hardware, enrolled, level] = await Promise.all([la.hasHardwareAsync(), la.isEnrolledAsync(), la.getEnrolledLevelAsync()]);
    return hardware && enrolled && enrolledEnough(level, Platform.OS);
  } catch {
    return false;
  }
}

/** Tizim oynasi orqali tekshirish. Telefon paroli bilan almashtirish oʻchirilgan — zaxira yoʻli ilovaning PIN kodi. */
export async function authenticateBiometric(texts: { prompt: string; cancel: string }): Promise<BiometricOutcome> {
  const la = await load();
  if (!la) return "fail";
  try {
    const r = await la.authenticateAsync({
      promptMessage: texts.prompt,
      cancelLabel: texts.cancel,
      disableDeviceFallback: true,
      fallbackLabel: "",
      biometricsSecurityLevel: "strong",
    });
    return biometricOutcome(r.success ? { success: true } : { success: false, error: r.error });
  } catch {
    return "fail";
  }
}
