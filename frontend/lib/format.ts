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

/**
 * 1240 → "1 240" (U+00A0). KS5: `scale` — birlik aniqligi; serverdagi miqdor butun «kichik birlik»da
 * (haqiqiy × 10^scale): `formatQuantity(1250, 3)` → "1,250", `formatQuantity(1234500, 3)` → "1 234,500".
 */
export function formatQuantity(qty: number, scale = 0): string {
  if (!Number.isInteger(qty)) {
    throw new Error(`Miqdor butun son boʻlishi kerak: ${qty}`);
  }
  if (!Number.isInteger(scale) || scale < 0 || scale > 3) {
    throw new Error(`Aniqlik 0..3 boʻlishi kerak: ${scale}`);
  }
  const sign = qty < 0 ? "-" : "";
  const digits = Math.abs(qty).toString();
  if (scale === 0) return sign + groupThousands(digits);
  const padded = digits.padStart(scale + 1, "0");
  const int = padded.slice(0, padded.length - scale);
  return `${sign}${groupThousands(int)},${padded.slice(padded.length - scale)}`;
}

/**
 * KS5: foydalanuvchi kiritgan miqdor → serverga yuboriladigan butun «kichik birlik» (haqiqiy × 10^scale).
 * Vergul yoki nuqta qabul qilinadi, minglar boʻsh joyi eʼtiborsiz. Xato, manfiy yoki kasr xonasi `scale` dan
 * koʻp boʻlsa — `null` (yaxlitlanmaydi: «1,2505 kg» notoʻgʻri kiritish).
 */
export function parseQuantity(text: string, scale = 0): number | null {
  const raw = text.replace(/[\s\u00a0]/g, "").replace(",", ".");
  const m = /^(\d+)(?:\.(\d*))?$/.exec(raw);
  if (!m) return null;
  const frac = m[2] ?? "";
  if (frac.length > scale) return null;
  const value = Number(m[1] + frac.padEnd(scale, "0"));
  return Number.isSafeInteger(value) ? value : null;
}

/** KS5: tahrir maydoni uchun miqdor matni — minglar boʻsh joyisiz («1250», kasrda «1,250»). */
export function qtyText(qty: number, scale = 0): string {
  return scale === 0 ? String(qty) : formatQuantity(qty, scale).replace(/\u00a0/g, "");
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
    second: "2-digit",
    hourCycle: "h23",
  });
  return Object.fromEntries(fmt.formatToParts(date).map((p) => [p.type, p.value]));
}

/** Sana Toshkent kuni boʻyicha, ISO `YYYY-MM-DD` (UTC emas: 00:00–05:00 da UTC hali kechagi kun). */
export function tashkentIsoDate(date: Date): string {
  const p = parts(date);
  return `${p.year}-${p.month}-${p.day}`;
}

/** Bugungi sana Toshkent vaqtida (`YYYY-MM-DD`) — «bugun» uchun yagona manba. */
export function todayTashkentIso(): string {
  return tashkentIsoDate(new Date());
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

/** → "04.10.2026, 16:40:05" (Asia/Tashkent) — audit jurnali (dizayn: sekund bilan) */
export function formatDateTimeSeconds(date: Date): string {
  const p = parts(date);
  return `${p.day}.${p.month}.${p.year}, ${p.hour}:${p.minute}:${p.second}`;
}

/** → "16:40" (Asia/Tashkent) */
export function formatTime(date: Date): string {
  const p = parts(date);
  return `${p.hour}:${p.minute}`;
}
