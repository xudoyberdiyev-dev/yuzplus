// TVM: televizor ekranlari uchun sof hisob (testlanadi). Pul API'dan satr boʻlib keladi — float ishlatilmaydi (BigInt, HALF_UP).

const NBSP = "\u00a0";

/** "186512345.67" → tiyin (BigInt). Notoʻgʻri satr — 0. */
function tiyin(amount: string): bigint {
  const m = /^(-)?(\d+)(?:\.(\d{1,2}))?$/.exec(amount.trim());
  if (!m) return 0n;
  const v = BigInt(m[2]) * 100n + BigInt((m[3] ?? "0").padEnd(2, "0"));
  return m[1] ? -v : v;
}

function groups(n: bigint): string {
  return n.toString().replace(/\B(?=(\d{3})+(?!\d))/g, NBSP);
}

/** Bir kasr bilan (HALF_UP), boʻlinuvchi — tiyinda. */
function oneDecimal(v: bigint, unitTiyin: bigint): string {
  const neg = v < 0n;
  const abs = neg ? -v : v;
  const tenth = unitTiyin / 10n;
  const q = (abs + tenth / 2n) / tenth;
  return `${neg && q > 0n ? "−" : ""}${groups(q / 10n)},${(q % 10n).toString()}`;
}

const MLN = 100_000_000n; // 1 mln soʻm tiyinda
const MLRD = 1000n * MLN;

/** Pul → «mln soʻm» yoki (1 000 mln dan) «mlrd soʻm», bir kasr: {value: "186,5", unit: "mln"}. */
export function shortMoney(amount: string): { value: string; unit: "mln" | "mlrd" } {
  const v = tiyin(amount);
  const abs = v < 0n ? -v : v;
  return abs >= MLRD ? { value: oneDecimal(v, MLRD), unit: "mlrd" } : { value: oneDecimal(v, MLN), unit: "mln" };
}

/** Pul berilgan birlikda (bir kasr): boʻlinmalar jami bilan bir birlikda koʻrsatiladi — «Naqd 38,5 · Bank 96,8». */
export function moneyIn(amount: string, unit: "mln" | "mlrd"): string {
  return oneDecimal(tiyin(amount), unit === "mlrd" ? MLRD : MLN);
}

/** part ÷ whole × 100, butun foiz (HALF_UP); whole ≤ 0 — null. */
export function percent(part: string, whole: string): number | null {
  const p = tiyin(part);
  const w = tiyin(whole);
  if (w <= 0n) return null;
  const neg = p < 0n;
  const abs = neg ? -p : p;
  const q = (abs * 200n + w) / (2n * w);
  return Number(neg ? -q : q);
}

/** Butun sonlar uchun foiz (HALF_UP); whole ≤ 0 — null. */
export function percentOf(part: number, whole: number): number | null {
  if (whole <= 0) return null;
  return Math.floor((part * 200 + whole) / (2 * whole));
}

/** Kutish davomiyligi: kun, soat, daqiqa (manfiy — 0). */
export function waited(sinceIso: string, nowMs: number): { days: number; hours: number; minutes: number } {
  const ms = Math.max(0, nowMs - Date.parse(sinceIso));
  const minutes = Math.floor(ms / 60_000);
  return { days: Math.floor(minutes / 1440), hours: Math.floor((minutes % 1440) / 60), minutes: minutes % 60 };
}

/** Oylik reja: bugun qayerda boʻlishi kerak edi (oʻtgan kunlar ulushi, %). */
export function expectedPercent(elapsedDays: number, monthDays: number): number {
  return monthDays <= 0 ? 0 : Math.floor((elapsedDays * 200 + monthDays) / (2 * monthDays));
}

/** Kalit havolaning # qismida (serverga va loglarga bormaydi): /tv#k=tv1.1.xxx */
export function keyFromHash(hash: string): string | null {
  const k = new URLSearchParams(hash.replace(/^#/, "")).get("k");
  return k && k.trim() ? k.trim() : null;
}

/** Pul satri noldan katta-mi (xom qiymat boʻyicha, yaxlitlashsiz va float'siz): «0.01» → true, «0.00»/«-5» → false. */
export function isPositiveAmount(amount: string | null | undefined): boolean {
  const s = (amount ?? "").trim();
  return !s.startsWith("-") && /[1-9]/.test(s);
}

/** Televizor havolasi: kalit # qismida (serverga va loglarga bormaydi). */
export function screenLink(origin: string, token: string): string {
  return `${origin}/tv#k=${encodeURIComponent(token)}`;
}
