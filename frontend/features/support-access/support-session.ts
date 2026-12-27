/**
 * SA5-2: «Kompaniya nomidan kirish» — sof yordamchilar (banner va token sahifasi). Seans yaroqliligi serverda har soʻrovda tekshiriladi;
 * bu yerdagi hisob faqat koʻrsatish uchun.
 */

/** Ruxsat tugashigacha qolgan daqiqalar (yuqoriga yaxlitlanadi, manfiy emas). */
export function minutesLeft(expiresAt: string, now: number): number {
  const ms = new Date(expiresAt).getTime() - now;
  if (!Number.isFinite(ms) || ms <= 0) return 0;
  return Math.ceil(ms / 60_000);
}

/** 5 daqiqa va kam qolsa — danger, aks holda warning (dizayn: «nomidan kirish chizigʻi — warning/danger»). */
export function bannerTone(min: number): "warning" | "danger" {
  return min <= 5 ? "danger" : "warning";
}

/** `#t=<token>` → token (faqat URL-xavfsiz base64 belgilar; boshqasi — null). */
export function tokenFromHash(hash: string): string | null {
  const raw = hash.startsWith("#") ? hash.slice(1) : hash;
  const t = new URLSearchParams(raw).get("t");
  return t && /^[A-Za-z0-9_-]{20,128}$/.test(t) ? t : null;
}

/** ERP’dagi token sahifasi havolasi (token URL fragmentida — server logiga va Referer’ga tushmaydi). */
export function supportSessionUrl(origin: string, token: string): string {
  return `${origin}/support-session#t=${token}`;
}

/** Ruxsat bera oladigan rollar (server ham tekshiradi). */
export const GRANT_ROLES: readonly string[] = ["DIRECTOR", "ADMIN"];

/** Ichki xabarlar ruxsati — nomidan kirish seansida menyudan olib tashlanadi (hujjat izohlari ruxsati alohida tekshiriladi). */
export const CHAT_PERMISSION = "messages.use";

/** Menyu uchun ruxsatlar: seansda «Xabarlar» koʻrinmaydi (ruxsat beruvchining shaxsiy suhbatlari). */
export function navPermissions(permissions: string[] | undefined, supportActive: boolean): string[] | undefined {
  if (!permissions || !supportActive) return permissions;
  return permissions.filter((p) => p !== CHAT_PERMISSION);
}
