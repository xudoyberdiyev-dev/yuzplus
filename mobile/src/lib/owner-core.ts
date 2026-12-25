// Mahalliy navbatlar (oflayn amallar, chat chiqish qutisi) — sof qism (testlanadi): har yozuv uni yaratgan xodimga bogʻlanadi.

/** Navbat yozuvi: uni yaratgan xodim. Eski formatdagi yozuvda yoʻq. */
export type Owned = { employeeId?: number };

/**
 * Joriy xodimniki va boshqalarniki. Xodimi nomaʼlum (eski format) yozuv — xavfsiz tomon: boshqaniki (yuborilmaydi, tozalanadi).
 * Joriy xodim nomaʼlum (sessiya yoʻq) — hech biri joriyniki emas.
 */
export function splitByOwner<T extends Owned>(items: readonly T[], employeeId: number | null): { mine: T[]; foreign: T[] } {
  const mine: T[] = [];
  const foreign: T[] = [];
  for (const it of items) {
    if (employeeId !== null && it.employeeId === employeeId) mine.push(it);
    else foreign.push(it);
  }
  return { mine, foreign };
}

/** Yozuvni yuborish mumkinmi: faqat joriy xodim yaratgan boʻlsa. */
export function isMine(item: Owned, employeeId: number | null): boolean {
  return employeeId !== null && item.employeeId === employeeId;
}

/** Mahalliy navbat fayllari (chiqishda va boshqa xodim kirganda oʻchiriladi). */
export const LOCAL_QUEUE_FILES = ["oflayn-navbat.json", "oflayn-xatolar.json", "chat-navbat.json"] as const;

/** Hujjatlar papkasidagi fayl navbat fayllaridan birimi (JSON yoki navbatdagi rasm). */
export function isQueueFile(name: string): boolean {
  return (LOCAL_QUEUE_FILES as readonly string[]).includes(name) || /^navbat-.*\.jpg$/.test(name);
}
