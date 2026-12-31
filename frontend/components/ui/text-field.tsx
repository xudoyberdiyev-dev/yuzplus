"use client";

import { useTranslations } from "next-intl";
import { Eye, EyeOff, Search, X } from "lucide-react";
import { useEffect, useId, useState, type InputHTMLAttributes } from "react";
import { cn } from "@/lib/cn";
import { maskUzDate } from "@/lib/date-mask";
import { groupDigits, onGroupedChange } from "@/lib/digit-group";
import { formatMoney } from "@/lib/format";
import { Field, controlClass, hintId, type ControlSize } from "./field";
import { Icon } from "./icon";

export interface TextFieldProps extends Omit<InputHTMLAttributes<HTMLInputElement>, "size" | "value" | "onChange" | "type"> {
  label: string;
  value: string;
  onChange: (value: string) => void;
  /** `date` — KK.OO.YYYY maskasi: faqat raqam yoziladi, nuqtalar oʻzi qoʻyiladi (O1). */
  variant?: "text" | "search" | "password" | "amount" | "date";
  suffix?: string;
  hint?: string;
  error?: string;
  size?: ControlSize;
  /** `search` uchun: «/» tugmasi maydonga fokus beradi va boʻsh maydonda «/» belgisi koʻrinadi (prototip FilterBar). */
  slashFocus?: boolean;
  /** Raqam maydoni: minglar boʻsh joy bilan koʻrinadi («1 000 000»), `onChange` ga boʻsh joysiz qiymat keladi. */
  grouped?: boolean;
}

/** «/» tugmasi qidiruvga oʻtishi kerakmi: matn maydonida yozilayotgan boʻlsa yoki modifikator bosilgan boʻlsa — yoʻq. */
export function isSlashShortcut(e: Pick<KeyboardEvent, "key" | "ctrlKey" | "metaKey" | "altKey" | "target">): boolean {
  if (e.key !== "/" || e.ctrlKey || e.metaKey || e.altKey) return false;
  const el = e.target as HTMLElement | null;
  if (!el || typeof el.tagName !== "string") return true;
  const tag = el.tagName;
  return !(tag === "INPUT" || tag === "TEXTAREA" || tag === "SELECT" || el.isContentEditable);
}

/** Summaning butun qismi koʻpi bilan shuncha xona (NUMERIC(18,2)). */
export const MAX_AMOUNT_DIGITS = 16;

/**
 * Summa maydoniga kiritilgan matnni kanonik satrga aylantiradi: «1 250 000,5» / «1.250.000,5» / «1250000.50» → «1250000.50».
 * Vergul — kasr ajratgichi (undan oldingi nuqtalar — minglar). Vergul boʻlmasa: oxirdagi bitta nuqta va undan keyin 1–2 raqam — kasr,
 * aks holda nuqtalar minglar guruhi («1.250.000», «1.250»). Noaniq yoki aralash yozuv — null.
 * Butun qismi 16 xonadan uzun boʻlsa ham null: bazadagi pul ustuni NUMERIC(18,2) (|summa| < 10^16), server baribir rad etadi.
 */
export function parseAmount(input: string): string | null {
  const s = input.replace(/[\s\u00a0\u202f]/g, "");
  if (s === "") return "";
  const m = /^(-?)([\d.,]+)$/.exec(s);
  if (!m) return null;
  const body = m[2];
  let int: string;
  let frac = "";
  const commas = body.split(",").length - 1;
  if (commas > 1) return null;
  if (commas === 1) {
    const [head, tail] = body.split(",");
    if (!/^\d{0,2}$/.test(tail)) return null;
    if (/^\d+$/.test(head)) int = head;
    else if (/^\d{1,3}(\.\d{3})+$/.test(head)) int = head.replace(/\./g, "");
    else return null;
    frac = tail;
  } else if (/^\d+$/.test(body)) {
    int = body;
  } else if (/^\d+\.\d{0,2}$/.test(body)) {
    [int, frac] = body.split(".");
  } else if (/^\d{1,3}(\.\d{3})+$/.test(body)) {
    int = body.replace(/\./g, "");
  } else {
    return null;
  }
  if (int === "") return null;
  const whole = BigInt(int).toString();
  if (whole.length > MAX_AMOUNT_DIGITS) return null;
  const canonical = `${whole}.${frac.padEnd(2, "0")}`;
  return m[1] === "-" && /[1-9]/.test(canonical) ? `-${canonical}` : canonical;
}

/**
 * Matn maydoni (design/system: TextField). Xato = nima boʻldi + nima qilish kerak.
 * `amount` — qiymat kanonik satr («1250000.00»), fokusdan chiqqanda `1.250.000,00` koʻrinishida.
 */
export function TextField({
  label,
  value,
  onChange,
  variant = "text",
  suffix,
  hint,
  error,
  size = "md",
  slashFocus = true,
  grouped = false,
  required,
  disabled,
  id: idProp,
  className,
  onBlur,
  onFocus,
  ...rest
}: TextFieldProps) {
  const t = useTranslations("ui");
  const autoId = useId();
  const id = idProp ?? autoId;
  const [showPassword, setShowPassword] = useState(false);
  const [draft, setDraft] = useState<string | null>(null);
  // Summa notoʻgʻri yozilgan: matn saqlanadi va xato koʻrsatiladi (jimgina eski qiymatga qaytmaydi)
  const [badAmount, setBadAmount] = useState(false);
  // Qiymat tashqaridan oʻrnatilsa (masalan, shakl tozalansa) — eski notoʻgʻri matn eʼtiborga olinmaydi
  const stale = badAmount && value !== "";
  const bad = badAmount && !stale;
  const draftText = stale ? null : draft;
  const slash = variant === "search" && slashFocus && !disabled;

  useEffect(() => {
    if (!slash) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.defaultPrevented || !isSlashShortcut(e)) return;
      // Ochiq oyna boʻlsa — faqat oyna ichidagi qidiruv; bir nechta boʻlsa — birinchi koʻrinadigani
      const dialogs = document.querySelectorAll<HTMLElement>('[role="dialog"]');
      const scope: ParentNode = dialogs.length > 0 ? dialogs[dialogs.length - 1] : document;
      const target = Array.from(scope.querySelectorAll<HTMLInputElement>("input[data-slash-focus]")).find((el) => el.offsetParent !== null);
      if (!target) return;
      e.preventDefault();
      target.focus();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [slash]);

  const isAmount = variant === "amount";
  const shownError = isAmount && bad ? t("amountInvalid") : error;
  const shown = isAmount ? (draftText ?? (value === "" ? "" : formatMoney(value))) : grouped ? groupDigits(value) : value;

  return (
    <Field id={id} label={label} required={required} hint={hint} error={shownError} className={className}>
      <div className={controlClass({ size, error: Boolean(shownError), disabled })}>
        {variant === "search" ? <Icon icon={Search} className="text-text-secondary" /> : null}
        <input
          id={id}
          data-slash-focus={slash ? "" : undefined}
          type={variant === "password" && !showPassword ? "password" : variant === "search" ? "search" : "text"}
          data-sensitive={variant === "password" ? "" : undefined}
          inputMode={isAmount ? "decimal" : variant === "date" ? "numeric" : undefined}
          maxLength={variant === "date" ? 10 : undefined}
          autoComplete={variant === "date" ? "off" : undefined}
          value={shown}
          required={required}
          disabled={disabled}
          aria-invalid={shownError ? true : undefined}
          aria-describedby={shownError || hint ? hintId(id) : undefined}
          onChange={(e) => {
            if (isAmount) {
              setDraft(e.target.value);
              setBadAmount(false);
            } else if (grouped) onGroupedChange(e, onChange);
            else onChange(variant === "date" ? maskUzDate(e.target.value, value) : e.target.value);
          }}
          onFocus={(e) => {
            if (isAmount && draftText === null) {
              setDraft(value === "" ? "" : formatMoney(value));
              setBadAmount(false);
            }
            onFocus?.(e);
          }}
          onBlur={(e) => {
            if (isAmount && draftText !== null) {
              const parsed = parseAmount(draftText);
              if (parsed !== null) {
                onChange(parsed);
                setDraft(null);
                setBadAmount(false);
              } else {
                setBadAmount(true);
                onChange("");
              }
            }
            onBlur?.(e);
          }}
          className={cn(
            "h-full min-w-0 flex-1 bg-transparent outline-none placeholder:text-text-disabled disabled:cursor-not-allowed",
            isAmount && "tabular text-right",
            grouped && "tabular-nums",
            variant === "search" && "[&::-webkit-search-cancel-button]:hidden",
          )}
          {...rest}
        />
        {slash && !value ? (
          <kbd aria-hidden className="rounded-sm border border-border bg-surface px-1.5 text-caption text-text-secondary">
            /
          </kbd>
        ) : null}
        {suffix ? <span className="whitespace-nowrap text-text-secondary">{suffix}</span> : null}
        {variant === "search" && value && !disabled ? (
          <button
            type="button"
            aria-label={t("clear")}
            onClick={() => onChange("")}
            className="-mr-1 flex size-7 items-center justify-center rounded-control text-text-secondary hover:bg-background hover:text-text-primary"
          >
            <Icon icon={X} />
          </button>
        ) : null}
        {variant === "password" ? (
          <button
            type="button"
            disabled={disabled}
            aria-label={showPassword ? t("hidePassword") : t("showPassword")}
            onClick={() => setShowPassword((v) => !v)}
            className="-mr-1 flex size-7 items-center justify-center rounded-control text-text-secondary hover:bg-background hover:text-text-primary"
          >
            <Icon icon={showPassword ? EyeOff : Eye} />
          </button>
        ) : null}
      </div>
    </Field>
  );
}
