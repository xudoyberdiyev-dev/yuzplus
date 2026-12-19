/**
 * HT-1: «39.654200, 66.959700» (Google/Yandex xaritadan nusxa) → kenglik va uzunlik.
 * Kasr — nuqta bilan; ajratuvchi — vergul va/yoki boʻsh joy. Chegaradan tashqari yoki notoʻgʻri boʻlsa — null.
 */
export function parseCoords(text: string): { lat: string; lng: string } | null {
  const m = text.trim().match(/^(-?\d{1,3}(?:\.\d+)?)\s*[,;\s]\s*(-?\d{1,3}(?:\.\d+)?)$/);
  if (!m) return null;
  const lat = Number(m[1]);
  const lng = Number(m[2]);
  if (Math.abs(lat) > 90 || Math.abs(lng) > 180) return null;
  return { lat: m[1]!, lng: m[2]! };
}

/** Xaritada ochish havolasi (OpenStreetMap — kalitsiz). */
export function mapHref(lat: string, lng: string): string {
  return `https://www.openstreetmap.org/?mlat=${lat}&mlon=${lng}#map=17/${lat}/${lng}`;
}
