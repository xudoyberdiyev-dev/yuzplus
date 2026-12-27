"use client";

import { CalendarDays, ChevronLeft, ChevronRight } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Icon } from "@/components/ui/icon";
import { formatIsoDate } from "@/features/counterparties/api";
import { monthRange, wholeMonth } from "@/features/platform/billing";
import { FilterPopover } from "@/features/platform/filter-menu";
import { cn } from "@/lib/cn";

const MONTHS = [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12] as const;
const ARROW =
  "flex size-[32px] items-center justify-center rounded-control text-text-secondary hover:bg-background hover:text-text-primary";

export interface DateRange {
  from: string;
  to: string;
}

/** Dizayn «Toʻlovlar» sarlavhasi: «Noyabr 2026 ⌄» — oy tanlovi. Ixtiyoriy davr tanlangan boʻlsa — sanalari koʻrinadi. */
export function MonthPicker({ range, onChange }: { range: DateRange | null; onChange: (range: DateRange) => void }) {
  const t = useTranslations("platform");
  const [year, setYear] = useState(0);
  const month = range ? wholeMonth(range) : null;
  const text = !range
    ? "—"
    : month
      ? `${t(`month_${month.month}` as "month_1")} ${month.year}`
      : `${formatIsoDate(range.from)} – ${formatIsoDate(range.to)}`;
  return (
    <FilterPopover
      label={t("blPickMonth")}
      text={text}
      icon={CalendarDays}
      disabled={!range}
      onOpen={() => range && setYear(Number(range.from.slice(0, 4)))}
    >
      {(close) => (
        <div className="flex flex-col gap-[8px] p-[12px]">
          <div className="flex items-center justify-between">
            <button type="button" className={ARROW} aria-label={t("blPrevYear")} onClick={() => setYear((y) => y - 1)}>
              <Icon icon={ChevronLeft} size={16} />
            </button>
            <span className="text-body font-semibold tabular-nums" aria-live="polite">
              {year}
            </span>
            <button type="button" className={ARROW} aria-label={t("blNextYear")} onClick={() => setYear((y) => y + 1)}>
              <Icon icon={ChevronRight} size={16} />
            </button>
          </div>
          <div className="grid grid-cols-3 gap-[4px]">
            {MONTHS.map((m) => {
              const on = month?.year === year && month.month === m;
              return (
                <button
                  key={m}
                  type="button"
                  aria-pressed={on}
                  onClick={() => {
                    onChange(monthRange(`${year}-${String(m).padStart(2, "0")}-01`));
                    close();
                  }}
                  className={cn(
                    "h-control-md rounded-control text-table",
                    on ? "bg-primary-soft font-semibold text-link" : "text-text-primary hover:bg-background",
                  )}
                >
                  {t(`month_${m}`)}
                </button>
              );
            })}
          </div>
        </div>
      )}
    </FilterPopover>
  );
}
