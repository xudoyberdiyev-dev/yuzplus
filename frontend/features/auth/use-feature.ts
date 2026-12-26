"use client";

import { useMe } from "./session";

/** SA0-1 kompaniya kalitlari (`/api/auth/me` → `features`). Masalan «new_features» — V2 ning katta oʻzgarishlari. */
export type FeatureKey = "new_features" | "ai_assistant";

export function hasFeature(me: { features?: string[] } | undefined, key: FeatureKey): boolean {
  return Boolean(me?.features?.includes(key));
}

/**
 * Kalit yoqilganmi. Oʻchiq boʻlsa (standart) eski koʻrinish toʻliq ishlaydi — yangi menyu/sahifa koʻrsatilmaydi.
 * Frontend faqat koʻrinishni boshqaradi: kalit ortidagi API oʻchiq boʻlsa server ruxsat xatosini qaytaradi.
 */
export function useFeature(key: FeatureKey): boolean {
  const me = useMe();
  return hasFeature(me.data, key);
}

/** KS1: kompaniya modullari (`/api/auth/me` → `modules`). Umumiy yadro — modul emas. Yoqish/oʻchirish — faqat super admin. */
export type ModuleKey = "mod_batch_expiry" | "mod_marking" | "mod_driver_app" | "mod_pharma" | "mod_fractional_qty" | "mod_tara";

export function hasModule(me: { modules?: string[] } | undefined, key: ModuleKey): boolean {
  return Boolean(me?.modules?.includes(key));
}

/** Modul yoqilganmi. Oʻchiq modulning menyu/sahifa/maydonlari koʻrsatilmaydi; server ham `module.off` qaytaradi. */
export function useModule(key: ModuleKey): boolean {
  const me = useMe();
  return hasModule(me.data, key);
}

/**
 * KS1-2: maydon/band koʻrinsinmi — modullar hali nomaʼlum (eski server yoki `me` yuklanmoqda) boʻlsa koʻrinadi,
 * aks holda faqat modul yoqilgan boʻlsa. Yashirish faqat koʻrinish: maʼlumot oʻchmaydi.
 */
export function moduleShown(me: { modules?: string[] } | undefined, key: ModuleKey): boolean {
  return me?.modules === undefined || me.modules.includes(key);
}

/** KS4: «Partiya va muddat» moduli — oʻchiq boʻlsa hujjat jadvallarida «Yaroqlilik» ustuni va muddat maydonlari koʻrsatilmaydi. */
export function useExpiryShown(): boolean {
  const me = useMe();
  return moduleShown(me.data, "mod_batch_expiry");
}
