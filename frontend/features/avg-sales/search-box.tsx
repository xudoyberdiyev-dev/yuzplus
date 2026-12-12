"use client";

import { Search } from "lucide-react";
import { useTranslations } from "next-intl";
import { useEffect, useId, useRef, useState } from "react";
import { cn } from "@/lib/cn";
import { formatQuantity } from "@/lib/format";
import { useAvgSearch, type AvgSearchHit } from "./api";
import { stockChipTone } from "./logic";

const CHIP = {
  danger: "bg-danger-bg text-danger",
  warning: "bg-warning-bg text-warning",
  success: "bg-success-bg text-success",
} as const;

/** T9-1: sahifa tepasidagi katta qidiruv — faqat dorilar, 1-harfdan, ~200 ms kechikish bilan server qidiruvi. */
export function AvgSearchBox(props: {
  branchId: number | null;
  enabled: boolean;
  picked: number[];
  onOpen: (hit: AvgSearchHit) => void;
  onToggle: (hit: AvgSearchHit) => void;
}) {
  const t = useTranslations("avgSales.v2.search");
  const tf = useTranslations("products.dosageForm");
  const [text, setText] = useState("");
  const [debounced, setDebounced] = useState("");
  const [open, setOpen] = useState(false);
  const [active, setActive] = useState(0);
  const listId = useId();
  const box = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const h = window.setTimeout(() => setDebounced(text), 200);
    return () => window.clearTimeout(h);
  }, [text]);

  useEffect(() => {
    const close = (e: MouseEvent) => {
      if (box.current && !box.current.contains(e.target as Node)) setOpen(false);
    };
    document.addEventListener("mousedown", close);
    return () => document.removeEventListener("mousedown", close);
  }, []);

  const q = useAvgSearch(debounced, props.branchId, props.enabled);
  const hits = debounced.trim() ? (q.data ?? []) : [];
  const show = open && text.trim().length > 0;

  const describe = (h: AvgSearchHit) =>
    [
      [h.dosageForm ? tf(h.dosageForm as Parameters<typeof tf>[0]) : null, h.dose].filter(Boolean).join(" "),
      h.manufacturer ? `${h.manufacturer}${h.country ? ` (${h.country})` : ""}` : null,
    ]
      .filter(Boolean)
      .join(" · ");

  function openHit(h: AvgSearchHit) {
    props.onOpen(h);
    setOpen(false);
    setText("");
  }

  return (
    <div ref={box} className="relative">
      <label htmlFor={`${listId}-input`} className="sr-only">
        {t("label")}
      </label>
      <div className="flex h-14 items-center gap-3 rounded-card border-2 border-primary bg-surface px-4 focus-within:ring-2 focus-within:ring-primary-soft">
        <Search size={22} strokeWidth={1.5} aria-hidden className="shrink-0 text-text-secondary" />
        <input
          id={`${listId}-input`}
          role="combobox"
          aria-expanded={show}
          aria-controls={listId}
          aria-autocomplete="list"
          autoComplete="off"
          disabled={!props.enabled}
          value={text}
          placeholder={t("placeholder")}
          onChange={(e) => {
            setText(e.target.value);
            setActive(0);
            setOpen(true);
          }}
          onFocus={() => setOpen(true)}
          onKeyDown={(e) => {
            if (e.key === "ArrowDown") {
              e.preventDefault();
              setActive((a) => Math.min(a + 1, Math.max(0, hits.length - 1)));
            } else if (e.key === "ArrowUp") {
              e.preventDefault();
              setActive((a) => Math.max(a - 1, 0));
            } else if (e.key === "Enter") {
              const h = hits[active];
              if (h) {
                e.preventDefault();
                openHit(h);
              }
            } else if (e.key === "Escape") {
              setOpen(false);
            }
          }}
          className="h-full min-w-0 flex-1 bg-transparent text-subtitle outline-none placeholder:font-normal placeholder:text-text-disabled"
        />
      </div>
      {show ? (
        <div className="absolute inset-x-0 top-full z-30 mt-1 overflow-hidden rounded-card border border-border bg-surface shadow-lg sm:right-auto sm:w-[min(100%,720px)]">
          <ul id={listId} role="listbox" aria-label={t("label")} className="max-h-[420px] overflow-y-auto">
            {q.isError ? (
              <li className="px-4 py-3 text-body text-danger">{t("error")}</li>
            ) : hits.length === 0 ? (
              <li className="px-4 py-3 text-body text-text-secondary">
                {q.isFetching || debounced !== text ? t("loading") : t("empty", { q: text.trim() })}
              </li>
            ) : (
              hits.map((h, i) => {
                const tone = stockChipTone(h.usable, h.level);
                const checked = props.picked.includes(h.productId);
                return (
                  <li
                    key={h.productId}
                    role="option"
                    aria-selected={i === active}
                    className={cn(
                      "flex items-center gap-3 border-b border-border px-3 py-2.5 last:border-b-0",
                      i === active ? "border-l-4 border-l-primary bg-primary-soft" : "",
                    )}
                    onMouseEnter={() => setActive(i)}
                  >
                    <input
                      type="checkbox"
                      className="size-5 shrink-0 accent-[var(--color-primary)]"
                      checked={checked}
                      aria-label={t("select", { name: h.name })}
                      onChange={() => props.onToggle(h)}
                    />
                    <button type="button" className="flex min-w-0 flex-1 items-center gap-3 text-left" onClick={() => openHit(h)}>
                      <span className="min-w-0 flex-1 truncate">
                        <b className="text-text-primary">{h.name}</b>
                        {describe(h) ? <span className="text-text-secondary"> · {describe(h)}</span> : null}
                      </span>
                      <span className={cn("shrink-0 rounded-control px-2.5 py-0.5 text-body font-semibold whitespace-nowrap", CHIP[tone])}>
                        {h.usable > 0 ? t("stock", { n: formatQuantity(h.usable) }) : t("out")}
                      </span>
                    </button>
                  </li>
                );
              })
            )}
          </ul>
          <div className="border-t border-border bg-background px-4 py-2 text-caption text-text-secondary">{t("hint")}</div>
        </div>
      ) : null}
    </div>
  );
}
