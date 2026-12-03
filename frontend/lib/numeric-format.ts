/**
 * V1T-1: raqamli maydonlar standarti — telefon, STIR, JShShIR, MFO, bank hisob raqami.
 * Bazaga faqat raqamlar (telefon — E.164 «+998901234567»); koʻrinishda guruhlanadi.
 * Eski (notoʻgʻri) qiymat ham koʻrsatishda shu qoidalar bilan formatlanadi, foydalanuvchi oʻzgartirmaguncha qiymat oʻzgarmaydi.
 */

export function digitsOnly(s: string | null | undefined): string {
  return (s ?? "").replace(/\D/g, "");
}

/** Raqamlarni berilgan guruhlarga boʻlish; ortiqchasi oxirgi guruhdan keyin qoʻshiladi. */
export function formatGroups(digits: string, groups: readonly number[]): string {
  const out: string[] = [];
  let i = 0;
  for (const g of groups) {
    if (i >= digits.length) break;
    out.push(digits.slice(i, i + g));
    i += g;
  }
  if (i < digits.length) out.push(digits.slice(i));
  return out.join(" ");
}

export type IdKind = "tin" | "pinfl" | "tinOrPinfl" | "mfo" | "bankAccount" | "treasuryAccount";

const ID: Record<Exclude<IdKind, "tinOrPinfl">, { max: number; groups: readonly number[] }> = {
  /** STIR: «305 123 456» */
  tin: { max: 9, groups: [3, 3, 3] },
  /** JShShIR: «3120 5900 0012 34» */
  pinfl: { max: 14, groups: [4, 4, 4, 2] },
  /** MFO: «00873» */
  mfo: { max: 5, groups: [5] },
  /** Bank hisob raqami (tuzilishi boʻyicha): «20208 000 9 05123456 001» */
  bankAccount: { max: 20, groups: [5, 3, 1, 8, 3] },
  /** Gʻazna hisob raqami (20–27) */
  treasuryAccount: { max: 27, groups: [5, 5, 5, 5, 5, 2] },
};

export function idMax(kind: IdKind): number {
  return kind === "tinOrPinfl" ? 14 : ID[kind].max;
}

/** Saqlanadigan qiymat: faqat raqamlar, eng koʻpi `idMax`. */
export function idDigits(kind: IdKind, input: string): string {
  return digitsOnly(input).slice(0, idMax(kind));
}

export function formatId(kind: IdKind, value: string | null | undefined): string {
  const d = digitsOnly(value);
  if (!d) return "";
  const k = kind === "tinOrPinfl" ? (d.length <= 9 ? "tin" : "pinfl") : kind;
  return formatGroups(d, ID[k].groups);
}

/** Toʻliq kiritilganmi (boʻsh — tekshirilmaydi). */
export function idComplete(kind: IdKind, value: string): boolean {
  const d = digitsOnly(value);
  if (!d) return true;
  if (kind === "tinOrPinfl") return d.length === 9 || d.length === 14;
  if (kind === "treasuryAccount") return d.length >= 20 && d.length <= 27;
  return d.length === ID[kind].max;
}

// ===== Telefon =====

export const UZ_CODE = "998";
/** Tanlovdagi davlat kodlari (+998 standart; chet el taʼminotchilari uchun boshqalar). */
export const PHONE_CODES = ["998", "7", "992", "996", "993", "994", "90", "86", "91", "971", "49", "44", "1"] as const;

export function phoneMaxNational(code: string): number {
  return code === UZ_CODE ? 9 : Math.max(4, 15 - code.length);
}

function nationalGroups(code: string): readonly number[] {
  if (code === UZ_CODE) return [2, 3, 2, 2];
  if (code === "7") return [3, 3, 2, 2];
  return [3, 3, 3, 3, 3];
}

export interface ParsedPhone {
  code: string;
  national: string;
}

/** Saqlangan qiymatni (E.164 yoki eski erkin matn) kod + milliy raqamga ajratish. */
export function parsePhone(value: string | null | undefined): ParsedPhone {
  const raw = (value ?? "").trim();
  const d = digitsOnly(raw);
  if (!d) return { code: UZ_CODE, national: "" };
  if (raw.startsWith("+") || raw.startsWith("00")) {
    const intl = raw.startsWith("00") ? d.slice(2) : d;
    const code = [...PHONE_CODES].sort((a, b) => b.length - a.length).find((c) => intl.startsWith(c));
    if (code) return { code, national: intl.slice(code.length) };
    return { code: intl.slice(0, 3), national: intl.slice(3) };
  }
  if (d.length === 12 && d.startsWith(UZ_CODE)) return { code: UZ_CODE, national: d.slice(3) };
  return { code: UZ_CODE, national: d };
}

export function toE164(code: string, national: string): string {
  const n = digitsOnly(national);
  return n ? `+${code}${n}` : "";
}

export function formatNational(code: string, national: string): string {
  return formatGroups(digitsOnly(national), nationalGroups(code));
}

/** Koʻrinish: «+998 90 123 45 67» (eski qiymatlar ham). */
export function formatPhone(value: string | null | undefined): string {
  if (!value || !digitsOnly(value)) return value ?? "";
  const p = parsePhone(value);
  return `+${p.code} ${formatNational(p.code, p.national)}`.trim();
}

/** Toʻliq kiritilganmi: +998 — aynan 9 raqam; boshqa kod — kamida 6. Boʻsh — toʻgʻri. */
export function phoneComplete(value: string): boolean {
  if (!digitsOnly(value)) return true;
  const p = parsePhone(value);
  if (!p.national) return true; // faqat «+998» — boʻsh
  return p.code === UZ_CODE ? p.national.length === 9 : p.national.length >= 6 && p.national.length <= phoneMaxNational(p.code);
}

/** Taqqoslash kaliti: eski «+998 90 …» va yangi «+99890…» bir xil. */
export function phoneKey(value: string | null | undefined): string {
  const p = parsePhone(value);
  return p.national ? `${p.code}${p.national}` : "";
}
