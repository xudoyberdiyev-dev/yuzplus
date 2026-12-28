"use client";

import { useMe } from "./session";

/** SA0-1 kompaniya kalitlari (`/api/auth/me` → `features`). Masalan «new_features» — V2 ning katta oʻzgarishlari. */
export type FeatureKey = "new_features";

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
