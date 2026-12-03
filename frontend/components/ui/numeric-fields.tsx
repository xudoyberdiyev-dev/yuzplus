"use client";

import { useTranslations } from "next-intl";
import { useId, useState } from "react";
import { cn } from "@/lib/cn";
import {
  PHONE_CODES,
  digitsOnly,
  formatId,
  formatNational,
  idDigits,
  parsePhone,
  phoneMaxNational,
  toE164,
  type IdKind,
} from "@/lib/numeric-format";
import { Field, controlClass, hintId, type ControlSize } from "./field";

const PLACEHOLDER: Record<IdKind, string> = {
  tin: "305 123 456",
  pinfl: "3120 5900 0012 34",
  tinOrPinfl: "305 123 456",
  mfo: "00873",
  bankAccount: "20208 000 9 05123456 001",
  treasuryAccount: "23402 00030 01000 00000 00000 00",
};

interface BaseProps {
  label: string;
  value: string;
  onChange: (value: string) => void;
  hint?: string;
  error?: string;
  required?: boolean;
  disabled?: boolean;
  size?: ControlSize;
  className?: string;
  placeholder?: string;
}

/**
 * V1T-1: STIR / JShShIR / MFO / bank hisob raqami maydoni — faqat raqam yoziladi, kiritishda guruhlanadi,
 * `onChange` ga faqat raqamlar keladi. Eski qiymat (masalan, «305-123-456») koʻrsatishda formatlanadi, oʻzgartirilmaguncha qiymat oʻsha qoladi.
 */
export function IdField({
  kind,
  label,
  value,
  onChange,
  hint,
  error,
  required,
  disabled,
  size,
  className,
  placeholder,
}: BaseProps & { kind: IdKind }) {
  const id = useId();
  return (
    <Field id={id} label={label} required={required} hint={hint} error={error} className={className}>
      <div className={controlClass({ size, error: Boolean(error), disabled })}>
        <input
          id={id}
          type="text"
          inputMode="numeric"
          autoComplete="off"
          className="tabular h-full min-w-0 flex-1 bg-transparent font-mono outline-none placeholder:text-text-disabled"
          value={formatId(kind, value)}
          placeholder={placeholder ?? PLACEHOLDER[kind]}
          required={required}
          disabled={disabled}
          aria-invalid={error ? true : undefined}
          aria-describedby={error || hint ? hintId(id) : undefined}
          onChange={(e) => onChange(idDigits(kind, e.target.value))}
        />
      </div>
    </Field>
  );
}

/**
 * V1T-1: telefon maydoni — davlat kodi (+998 standart) + milliy raqam «90 000 00 00».
 * +998 da 9 raqamdan ortiq yozilmaydi; `onChange` ga E.164 («+998901234567») yoki boʻsh satr keladi.
 */
export function PhoneField({ label, value, onChange, hint, error, required, disabled, size, className, placeholder }: BaseProps) {
  const t = useTranslations("ui");
  const id = useId();
  const parsed = parsePhone(value);
  // Raqam boʻsh boʻlsa ham tanlangan kod saqlanadi (chet el raqamini kiritishdan oldin)
  const [emptyCode, setEmptyCode] = useState(parsed.code);
  const code = parsed.national ? parsed.code : emptyCode;
  const codes: readonly string[] = PHONE_CODES.includes(code as (typeof PHONE_CODES)[number]) ? PHONE_CODES : [code, ...PHONE_CODES];
  return (
    <Field id={id} label={label} required={required} hint={hint} error={error} className={className}>
      <div className={cn(controlClass({ size, error: Boolean(error), disabled }), "gap-0")}>
        <select
          aria-label={t("phoneCode")}
          value={code}
          disabled={disabled}
          onChange={(e) => {
            const c = e.target.value;
            setEmptyCode(c);
            if (parsed.national) onChange(toE164(c, parsed.national.slice(0, phoneMaxNational(c))));
          }}
          className="tabular h-full shrink-0 cursor-pointer border-r border-border bg-transparent pr-1 outline-none"
        >
          {codes.map((c) => (
            <option key={c} value={c}>
              +{c}
            </option>
          ))}
        </select>
        <input
          id={id}
          type="tel"
          inputMode="tel"
          autoComplete="off"
          className="tabular h-full min-w-0 flex-1 bg-transparent pl-2 outline-none placeholder:text-text-disabled"
          value={formatNational(code, parsed.national)}
          placeholder={placeholder ?? (code === "998" ? "90 000 00 00" : "")}
          required={required}
          disabled={disabled}
          aria-invalid={error ? true : undefined}
          aria-describedby={error || hint ? hintId(id) : undefined}
          onChange={(e) => {
            let d = digitsOnly(e.target.value);
            // «+998 90 …» toʻliq qoʻyilsa — kod takrorlanmaydi
            if (d.length > phoneMaxNational(code) && d.startsWith(code)) d = d.slice(code.length);
            onChange(toE164(code, d.slice(0, phoneMaxNational(code))));
          }}
        />
      </div>
    </Field>
  );
}
