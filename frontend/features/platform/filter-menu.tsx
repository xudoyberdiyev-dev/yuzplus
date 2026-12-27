"use client";

import { Check, ChevronDown, ChevronLeft, ChevronRight, ListFilter, Search, X } from "lucide-react";
import { useTranslations } from "next-intl";
import { useEffect, useRef, useState, type KeyboardEvent as ReactKeyboardEvent, type ReactNode, type RefObject } from "react";
import { Icon, type LucideIcon } from "@/components/ui/icon";
import { isSlashShortcut } from "@/components/ui/text-field";
import { cn } from "@/lib/cn";

/**
 * Super admin filtrlari (dizayn `design/superadmin/`: Audit jurnali, Toʻlovlar, Kompaniyalar, Qoʻllab-quvvatlash):
 * 36 px chip «Nomi ⌄» → ochiladigan oyna; tanlangan filtrlar pastda «Nomi: qiymat ×» koʻrinishida.
 */
export interface FilterOption {
  value: string;
  label: string;
}

const PANEL_WIDTH = 300;
const EDGE = 12;

/** Oyna ekrandan chiqib ketmasin: tugmaga nisbatan chapga surish (px, ≤ 0). */
export function panelShift(left: number, viewport: number, width = PANEL_WIDTH): number {
  return Math.max(EDGE - left, Math.min(0, viewport - EDGE - width - left));
}

/** Ochiladigan oyna tugmasi: Esc (fokus tugmaga qaytadi) va tashqariga bosish yopadi. */
export function FilterPopover({
  label,
  text,
  icon,
  active = false,
  chevron = true,
  disabled,
  onOpen,
  children,
}: {
  /** Tugma va oyna nomi. */
  label: string;
  /** Tugmadagi matn `label` dan farq qilsa (masalan, tanlangan oy). */
  text?: string;
  icon?: LucideIcon;
  active?: boolean;
  chevron?: boolean;
  disabled?: boolean;
  onOpen?: () => void;
  children: (close: () => void) => ReactNode;
}) {
  const [shift, setShift] = useState<number | null>(null);
  const open = shift !== null;
  const box = useRef<HTMLDivElement>(null);
  const button = useRef<HTMLButtonElement>(null);
  const panel = useRef<HTMLDivElement>(null);
  const close = () => setShift(null);

  useEffect(() => {
    if (!open) return;
    const trigger = button.current;
    // Klaviatura: fokus oyna ichiga (tanlangan variant yoki birinchi element); Tab bilan chiqib ketilsa — yopiladi
    if (panel.current && !panel.current.contains(document.activeElement))
      (
        panel.current.querySelector<HTMLElement>('[data-option][aria-checked="true"]') ??
        panel.current.querySelector<HTMLElement>("button, input")
      )?.focus();
    const onFocus = (e: FocusEvent) => {
      if (!box.current?.contains(e.target as Node)) setShift(null);
    };
    const onDown = (e: MouseEvent) => {
      if (!box.current?.contains(e.target as Node)) setShift(null);
    };
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") setShift(null);
    };
    document.addEventListener("mousedown", onDown);
    document.addEventListener("keydown", onKey);
    document.addEventListener("focusin", onFocus);
    return () => {
      document.removeEventListener("focusin", onFocus);
      document.removeEventListener("mousedown", onDown);
      document.removeEventListener("keydown", onKey);
      // Oyna ichidagi fokus oyna bilan birga yoʻqolgan boʻlsa — chipga qaytadi
      if (document.activeElement === null || document.activeElement === document.body) trigger?.focus();
    };
  }, [open]);

  return (
    <div ref={box} className="relative">
      <button
        ref={button}
        type="button"
        aria-haspopup="dialog"
        aria-expanded={open}
        aria-label={text ? `${label}: ${text}` : undefined}
        disabled={disabled}
        onClick={(e) => {
          if (open) return setShift(null);
          onOpen?.();
          setShift(panelShift(e.currentTarget.getBoundingClientRect().left, window.innerWidth));
        }}
        className={cn(
          "flex h-control-md items-center gap-[8px] rounded-control border px-[12px] text-body font-semibold whitespace-nowrap text-text-primary transition-colors duration-150 ease-out disabled:cursor-not-allowed disabled:text-text-disabled",
          active || open ? "border-primary bg-primary-soft" : "border-border bg-surface hover:bg-background",
        )}
      >
        {icon ? <Icon icon={icon} size={16} className="text-text-secondary" /> : null}
        {text ?? label}
        {chevron ? <Icon icon={ChevronDown} size={16} className="-mr-[4px] text-text-secondary" /> : null}
      </button>
      {open ? (
        <div
          ref={panel}
          role="dialog"
          aria-label={label}
          style={{ left: shift, width: PANEL_WIDTH }}
          className="absolute top-[40px] z-30 flex flex-col rounded-card border border-border bg-surface shadow-overlay"
        >
          {children(close)}
        </div>
      ) : null}
    </div>
  );
}

/** ↑/↓, Home/End — variantlar orasida fokus. */
function moveFocus(e: ReactKeyboardEvent<HTMLElement>, list: RefObject<HTMLDivElement | null>) {
  if (!["ArrowDown", "ArrowUp", "Home", "End"].includes(e.key)) return;
  const items = [...(list.current?.querySelectorAll<HTMLButtonElement>("[data-option]") ?? [])];
  if (items.length === 0) return;
  e.preventDefault();
  const i = items.indexOf(document.activeElement as HTMLButtonElement);
  const next =
    e.key === "Home"
      ? 0
      : e.key === "End"
        ? items.length - 1
        : e.key === "ArrowDown"
          ? (i + 1) % items.length
          : (i <= 0 ? items.length : i) - 1;
  items[next]?.focus();
}

const SEARCH_FROM = 8;

function OptionList({
  label,
  options,
  selected,
  multiple = false,
  loading = false,
  onPick,
}: {
  label: string;
  options: FilterOption[];
  selected: string[];
  multiple?: boolean;
  loading?: boolean;
  onPick: (value: string) => void;
}) {
  const t = useTranslations("ui");
  const [q, setQ] = useState("");
  const list = useRef<HTMLDivElement>(null);
  const needle = q.trim().toLocaleLowerCase("uz");
  const shown = needle ? options.filter((o) => o.label.toLocaleLowerCase("uz").includes(needle)) : options;
  return (
    <div onKeyDown={(e) => moveFocus(e, list)}>
      {options.length >= SEARCH_FROM ? (
        <label className="mx-[8px] mb-[8px] flex h-control-sm items-center gap-[8px] rounded-control border border-border px-[8px] text-text-secondary focus-within:border-primary">
          <Icon icon={Search} size={16} />
          <input
            autoFocus
            value={q}
            onChange={(e) => setQ(e.target.value)}
            aria-label={t("search")}
            placeholder={t("search")}
            className="min-w-0 flex-1 bg-transparent text-table text-text-primary outline-none"
          />
        </label>
      ) : null}
      <div
        ref={list}
        role={multiple ? "group" : "radiogroup"}
        aria-label={label}
        aria-busy={loading || undefined}
        className="flex max-h-[288px] flex-col overflow-y-auto px-[4px] pb-[4px]"
      >
        {shown.map((o) => {
          const on = selected.includes(o.value);
          return (
            <button
              key={o.value}
              type="button"
              data-option
              role={multiple ? "checkbox" : "radio"}
              aria-checked={on}
              onClick={() => onPick(o.value)}
              className="flex min-h-control-md shrink-0 items-center gap-[8px] rounded-control px-[8px] text-left text-body hover:bg-background"
            >
              {multiple ? (
                <span
                  aria-hidden
                  className={cn(
                    "flex size-[16px] shrink-0 items-center justify-center rounded-sm border",
                    on ? "border-primary-button bg-primary-button text-on-solid" : "border-text-disabled bg-surface",
                  )}
                >
                  {on ? <Icon icon={Check} size={14} /> : null}
                </span>
              ) : null}
              <span className={cn("min-w-0 flex-1 truncate", on && "font-semibold")} title={o.label}>
                {o.label}
              </span>
              {!multiple && on ? <Icon icon={Check} size={16} className="text-link" /> : null}
            </button>
          );
        })}
        {shown.length === 0 ? (
          <p className="px-[8px] py-[8px] text-table text-text-secondary">{t(loading ? "selectLoading" : "selectEmpty")}</p>
        ) : null}
      </div>
    </div>
  );
}

/** Bitta filtr chipi. `multiple` boʻlmasa — tanlash bilan oyna yopiladi (tanlangan variant qayta bosilsa — filtr olinadi). */
export function FilterMenu({
  label,
  options,
  value,
  onChange,
  multiple = false,
  loading,
}: {
  label: string;
  options: FilterOption[];
  value: string[];
  onChange: (value: string[]) => void;
  multiple?: boolean;
  loading?: boolean;
}) {
  return (
    <FilterPopover label={label} active={value.length > 0}>
      {(close) => (
        <>
          <p className="px-[12px] pt-[12px] pb-[8px] text-table font-semibold">{label}</p>
          <OptionList
            label={label}
            options={options}
            selected={value}
            multiple={multiple}
            loading={loading}
            onPick={(v) => {
              const on = value.includes(v);
              onChange(on ? value.filter((x) => x !== v) : multiple ? [...value, v] : [v]);
              if (!multiple) close();
            }}
          />
        </>
      )}
    </FilterPopover>
  );
}

export interface FilterGroup {
  key: string;
  label: string;
  options: FilterOption[];
  value: string | null;
  onChange: (value: string | null) => void;
}

/** «Filtr qoʻshish» (dizayn «Kompaniyalar»): avval filtr tanlanadi, keyin qiymati. */
export function AddFilterMenu({ label, groups }: { label: string; groups: FilterGroup[] }) {
  const t = useTranslations("platform");
  const [key, setKey] = useState<string | null>(null);
  const group = groups.find((g) => g.key === key);
  return (
    <FilterPopover label={label} icon={ListFilter} chevron={false} onOpen={() => setKey(null)}>
      {(close) =>
        group ? (
          <>
            <div className="flex items-center gap-[4px] p-[8px]">
              <button
                type="button"
                autoFocus
                aria-label={t("filterBack")}
                title={t("filterBack")}
                onClick={() => setKey(null)}
                className="flex size-[32px] items-center justify-center rounded-control text-text-secondary hover:bg-background"
              >
                <Icon icon={ChevronLeft} size={16} />
              </button>
              <span className="text-table font-semibold">{group.label}</span>
            </div>
            <OptionList
              key={group.key}
              label={group.label}
              options={group.options}
              selected={group.value === null ? [] : [group.value]}
              onPick={(v) => {
                group.onChange(v === group.value ? null : v);
                close();
              }}
            />
          </>
        ) : (
          <div className="flex flex-col p-[4px]">
            {groups.map((g, i) => (
              <button
                key={g.key}
                type="button"
                autoFocus={i === 0}
                onClick={() => setKey(g.key)}
                className="flex min-h-control-md items-center gap-[8px] rounded-control px-[8px] text-left text-body hover:bg-background"
              >
                <span className="flex-1">{g.label}</span>
                <Icon icon={ChevronRight} size={16} className="text-text-secondary" />
              </button>
            ))}
          </div>
        )
      }
    </FilterPopover>
  );
}

export interface AppliedFilter {
  key: string;
  label: string;
  value: string;
  onClear: () => void;
}

/** Tanlangan filtrlar qatori: «Nomi: qiymat ×»; bittadan koʻp boʻlsa (yoki `showClear`) — «Filtrlarni tozalash». */
export function AppliedFilters({
  items,
  onClearAll,
  showClear = items.length > 1,
}: {
  items: AppliedFilter[];
  onClearAll: () => void;
  showClear?: boolean;
}) {
  const t = useTranslations("platform");
  const tu = useTranslations("ui");
  if (items.length === 0 && !showClear) return null;
  return (
    <div className="flex flex-wrap items-center gap-[8px]" data-testid="applied-filters">
      {items.map((f) => (
        <span
          key={f.key}
          className="inline-flex h-[28px] max-w-full items-center gap-[4px] rounded-control border border-border bg-surface pl-[8px] text-table"
        >
          <span className="shrink-0 text-text-secondary">{f.label}:</span>
          <span className="truncate font-semibold" title={f.value}>
            {f.value}
          </span>
          <button
            type="button"
            aria-label={tu("removeFilter", { what: f.label })}
            onClick={f.onClear}
            className="flex size-[26px] shrink-0 items-center justify-center rounded-control text-text-secondary hover:bg-background hover:text-text-primary"
          >
            <Icon icon={X} size={14} />
          </button>
        </span>
      ))}
      {showClear ? (
        <button
          type="button"
          onClick={onClearAll}
          className="h-[28px] rounded-control px-[8px] text-table font-semibold text-link hover:underline"
        >
          {t("filterReset")}
        </button>
      ) : null}
    </div>
  );
}

/** Dizayndagi qidiruv maydoni: yozuvsiz (nomi ekran oʻquvchi uchun), «/» — fokus. */
export function FilterSearch({
  label,
  placeholder,
  value,
  onChange,
  className,
}: {
  label: string;
  placeholder: string;
  value: string;
  onChange: (v: string) => void;
  className?: string;
}) {
  const t = useTranslations("ui");
  const input = useRef<HTMLInputElement>(null);
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      // Ochiq oyna (modal, yon panel, filtr) ustida «/» fokusni orqadagi qidiruvga olib ketmasin
      if (!isSlashShortcut(e) || document.querySelector('dialog[open], [role="dialog"]:not(dialog)')) return;
      e.preventDefault();
      input.current?.focus();
    };
    document.addEventListener("keydown", onKey);
    return () => document.removeEventListener("keydown", onKey);
  }, []);
  return (
    <div
      className={cn(
        "flex h-control-md w-full items-center gap-[8px] rounded-control border border-border bg-surface px-[12px] focus-within:border-primary",
        className,
      )}
    >
      <Icon icon={Search} size={16} className="shrink-0 text-text-secondary" />
      <input
        ref={input}
        type="text"
        role="searchbox"
        aria-label={label}
        placeholder={placeholder}
        value={value}
        onChange={(e) => onChange(e.target.value)}
        className="min-w-0 flex-1 bg-transparent text-body outline-none placeholder:text-text-secondary"
      />
      {value ? (
        <button
          type="button"
          aria-label={t("clear")}
          onClick={() => {
            onChange("");
            input.current?.focus();
          }}
          className="flex size-[24px] shrink-0 items-center justify-center rounded-control text-text-secondary hover:bg-background"
        >
          <Icon icon={X} size={14} />
        </button>
      ) : null}
    </div>
  );
}
