/**
 * 100+ raqam, pul va sana koʻrinishi (design/system/README.md → «Raqamlar, pul, sana»).
 * Pul serverdan satr sifatida keladi ("1250000.50") — float ishlatilmaydi.
 */

/**
 * T8-2 (egasi 08.12.2026): minglar ajratuvchisi — uzilmaydigan boʻsh joy U+00A0 («1 250 000,00», «12 480»), nuqta emas.
 * Bitta belgi butun dasturda (kiritish maydonlari ham — `lib/digit-group.ts`).
 */
export const THOUSANDS_SEP = "\u00a0";

export function groupThousands(digits: string): string {
  return digits.replace(/\B(?=(\d{3})+(?!\d))/g, THOUSANDS_SEP);
}

/** "1250000.5" → "1 250 000,50" (boʻsh joy — U+00A0). Kirish — oʻnli nuqtali satr yoki butun son. */
export function formatMoney(amount: string | bigint): string {
  const raw = typeof amount === "bigint" ? amount.toString() : amount.trim();
  if (!/^-?\d+(\.\d+)?$/.test(raw)) {
    throw new Error(`Pul qiymati notoʻgʻri: ${raw}`);
  }
  const negative = raw.startsWith("-");
  const unsigned = negative ? raw.slice(1) : raw;
  const [intPart, fracPart = ""] = unsigned.split(".");
  let integer = BigInt(intPart);
  let cents = 0n;
  if (fracPart.length > 0) {
    const padded = (fracPart + "000").slice(0, 3);
    cents = BigInt(padded.slice(0, 2));
    if (Number(padded[2]) >= 5) cents += 1n; // HALF_UP
    if (cents === 100n) {
      cents = 0n;
      integer += 1n;
    }
  }
  const isZero = integer === 0n && cents === 0n;
  const sign = negative && !isZero ? "-" : "";
  return `${sign}${groupThousands(integer.toString())},${cents.toString().padStart(2, "0")}`;
}

/** U8: boʻlinma va jadval kataklarida nol summa — «—» (asosiy kartadagi summa uchun ishlatilmaydi). */
export function formatMoneyOrDash(amount: string | bigint): string {
  const v = formatMoney(amount);
  return /[1-9]/.test(v) ? v : "—";
}

/** 1240 → "1 240" (U+00A0) */
export function formatQuantity(qty: number): string {
  if (!Number.isInteger(qty)) {
    throw new Error(`Miqdor butun son boʻlishi kerak: ${qty}`);
  }
  const sign = qty < 0 ? "-" : "";
  return sign + groupThousands(Math.abs(qty).toString());
}

const TZ = "Asia/Tashkent";

function parts(date: Date): Record<string, string> {
  const fmt = new Intl.DateTimeFormat("en-GB", {
    timeZone: TZ,
    day: "2-digit",
    month: "2-digit",
    year: "numeric",
    hour: "2-digit",
    minute: "2-digit",
    hourCycle: "h23",
  });
  return Object.fromEntries(fmt.formatToParts(date).map((p) => [p.type, p.value]));
}

/** → "04.10.2026" (Asia/Tashkent) */
/** KS4: muddatsiz partiya («Partiya va muddat» moduli oʻchiq kompaniya) — bazada 9999-12-31, ekranda «—». */
export const NO_EXPIRY = "9999-12-31";

/** KS4: partiyada haqiqiy muddat bormi (muddatsiz partiyada qatorlarda «· —» oʻrniga muddat qismi tushib qoladi). */
export function hasExpiry(iso: string | null | undefined): iso is string {
  return Boolean(iso) && iso !== NO_EXPIRY;
}

export function formatDate(date: Date): string {
  const p = parts(date);
  if (p.year === "9999") return "—";
  return `${p.day}.${p.month}.${p.year}`;
}

/** → "04.10.2026, 16:40" (Asia/Tashkent) */
export function formatDateTime(date: Date): string {
  const p = parts(date);
  return `${p.day}.${p.month}.${p.year}, ${p.hour}:${p.minute}`;
}

/** → "16:40" (Asia/Tashkent) */
export function formatTime(date: Date): string {
  const p = parts(date);
  return `${p.hour}:${p.minute}`;
}
