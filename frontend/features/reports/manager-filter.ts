// V2-M2 «Masʼul menejer» 2-qism: savdo va qarz hisobotlaridagi «Menejer» filtrining sof mantiqi (testlar uchun mustaqil).
// Filtr serverda qoʻllanadi; bu yerda faqat tanlov qiymati ↔ soʻrov parametrlari va tanlov roʻyxati.

/** «Masʼuli yoʻq» tanlovi qiymati (xodim id lari faqat raqam). */
export const NO_MANAGER = "none";

export interface ManagerQuery {
  managerId?: number;
  noManager?: boolean;
}

/** Tanlov → soʻrov parametrlari. Kalit oʻchiq yoki tanlov yoʻq — boʻsh (server filtrsiz qaytaradi). */
export function managerQuery(value: string | null, enabled: boolean): ManagerQuery {
  if (!enabled || !value) return {};
  if (value === NO_MANAGER) return { noManager: true };
  return /^[1-9][0-9]*$/.test(value) ? { managerId: Number(value) } : {};
}

/** Eksport havolasi uchun: URLSearchParams ga menejer filtrini qoʻshadi. */
export function setManagerParams(p: URLSearchParams, q: ManagerQuery): void {
  if (q.noManager) p.set("noManager", "true");
  else if (q.managerId != null) p.set("managerId", String(q.managerId));
}

/**
 * Tanlov roʻyxati: avval «Masʼuli yoʻq», keyin server bergan menejerlar (hisobot doirasidagilar; server roʻyxatni menejer filtrisiz
 * hisoblaydi — tanlangan xodim roʻyxatdan yoʻqolmaydi).
 */
export function managerOptions(
  managers: readonly { id: number; name: string }[] | null | undefined,
  noneLabel: string,
): { value: string; label: string }[] {
  return [{ value: NO_MANAGER, label: noneLabel }, ...(managers ?? []).map((m) => ({ value: String(m.id), label: m.name }))];
}

/**
 * Doira (filial, davr) almashganda tanlovni tekshirish: server yangi doira uchun bergan roʻyxatda (u menejer filtrisiz hisoblanadi) shu
 * xodim boʻlsa — tanlov qoladi, boʻlmasa — tozalanadi (null). «Masʼuli yoʻq» har doiraga mos; roʻyxat hali kelmagan (null) — oʻzgarmaydi.
 */
export function keepManager(value: string | null, managers: readonly { id: number }[] | null | undefined): string | null {
  if (value == null || value === NO_MANAGER || managers == null) return value;
  return managers.some((m) => String(m.id) === value) ? value : null;
}
