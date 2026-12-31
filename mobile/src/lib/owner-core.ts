// Mahalliy navbatlar (oflayn amallar, chat chiqish qutisi) — sof qism (testlanadi): har yozuv uni yaratgan xodimga bogʻlanadi.

/** Navbat yozuvi: uni yaratgan xodim. Eski formatdagi yozuvda yoʻq. */
export type Owned = { employeeId?: number };

/** Yozuv egasini oʻqish va yozish (masalan, xatolar roʻyxatida ega {@code action} ichida ham boʻlishi mumkin). */
export type OwnerAccess<T> = { ownerOf: (item: T) => number | undefined; assign: (item: T, employeeId: number) => T };

export const topLevelOwner: OwnerAccess<Owned> = {
  ownerOf: (it) => it.employeeId,
  assign: (it, employeeId) => ({ ...it, employeeId }),
};

/**
 * Joriy xodimniki va boshqalarniki. Xodimi nomaʼlum yozuv — xavfsiz tomon: boshqaniki (yuborilmaydi, lekin oʻchirilmaydi).
 * Joriy xodim nomaʼlum (sessiya yoʻq) — hech biri joriyniki emas.
 */
export function splitByOwner<T>(
  items: readonly T[],
  employeeId: number | null,
  access: OwnerAccess<T> = topLevelOwner as unknown as OwnerAccess<T>,
): { mine: T[]; foreign: T[] } {
  const mine: T[] = [];
  const foreign: T[] = [];
  for (const it of items) {
    if (employeeId !== null && access.ownerOf(it) === employeeId) mine.push(it);
    else foreign.push(it);
  }
  return { mine, foreign };
}

/** Yozuvni yuborish mumkinmi: faqat joriy xodim yaratgan boʻlsa. */
export function isMine(item: Owned, employeeId: number | null): boolean {
  return employeeId !== null && item.employeeId === employeeId;
}

/**
 * Bir martalik koʻchirish (eski format → xodimga bogʻlangan). Yangilanishdan oldin telefonda faqat bitta xodim ishlagan,
 * shuning uchun egasiz yozuv — hozir kirgan xodimniki. Sessiya yoʻq boʻlsa (kim ekani nomaʼlum) — egasizlar alohida
 * ({@code orphans}): oʻchirilmaydi va avtomatik yuborilmaydi. Egasi bor yozuvlarga tegilmaydi.
 */
export function migrateLegacy<T>(
  items: readonly T[],
  me: number | null,
  access: OwnerAccess<T> = topLevelOwner as unknown as OwnerAccess<T>,
): { items: T[]; orphans: T[] } {
  const out: T[] = [];
  const orphans: T[] = [];
  for (const it of items) {
    if (access.ownerOf(it) !== undefined) out.push(it);
    else if (me !== null) out.push(access.assign(it, me));
    else orphans.push(it);
  }
  return { items: out, orphans };
}

/** Bir martalik koʻchirish belgisi (qaysi fayllar yangi formatga oʻtgan). */
export const FORMAT_MARKER = "navbat-format.json";
/** Sessiyasiz koʻchirishda egasi aniqlanmagan yozuvlar (fayl nomi → yozuvlar). */
export const ORPHANS_FILE = "navbat-egasiz.json";
/** Egasizlar faylining yangi holati avval shu yerga yoziladi (asosiy fayl yozilayotganda ilova yopilsa — shundan tiklanadi). */
export const ORPHANS_TEMP = "navbat-egasiz-yangi.json";

/** Mahalliy navbat fayllari (aniq chiqishda tasdiq bilan oʻchiriladi). */
export const LOCAL_QUEUE_FILES = ["oflayn-navbat.json", "oflayn-xatolar.json", "chat-navbat.json", ORPHANS_FILE, ORPHANS_TEMP] as const;

/** Atomik yozishda yangi holat avval shu qoʻshimchali faylga yoziladi, keyin asosiy fayl oʻrniga koʻchiriladi. */
export const TMP_SUFFIX = ".yangi";

/** Hujjatlar papkasidagi fayl navbat fayllaridan birimi (JSON, uning oraliq nusxasi yoki navbatdagi rasm). */
export function isQueueFile(name: string): boolean {
  const base = name.endsWith(TMP_SUFFIX) ? name.slice(0, -TMP_SUFFIX.length) : name;
  return (LOCAL_QUEUE_FILES as readonly string[]).includes(base) || /^navbat-.*\.jpg$/.test(name);
}
