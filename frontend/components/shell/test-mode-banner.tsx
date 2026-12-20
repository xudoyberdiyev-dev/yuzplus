"use client";

import { FlaskConical, X } from "lucide-react";
import { useTranslations } from "next-intl";
import { useEffect, useState, useSyncExternalStore } from "react";

const MESSAGES = ["m1", "m2", "m3"] as const;
const INTERVAL_MS = 6000;
const STORAGE_KEY = "yuzplus.testModeBanner.closedOn";

/** Bugungi sana (Asia/Tashkent) — «shu kunga yopish» uchun. */
export function tashkentDay(now: Date = new Date()): string {
  return new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Tashkent" }).format(now);
}

const noopSubscribe = () => () => {};

function closedToday(): boolean {
  try {
    return window.localStorage.getItem(STORAGE_KEY) === tashkentDay();
  } catch {
    return false;
  }
}

/** Egasi 21.12.2026: V1 production — «Sinov rejimi» ogohlantirishi, 3 xabar almashib turadi, ✕ — shu kunga yopiladi. */
export function TestModeBanner() {
  const t = useTranslations("shell.testMode");
  // Serverda — yashirin (gidratsiya mos boʻlsin), brauzerda — localStorage boʻyicha.
  const storedClosed = useSyncExternalStore(noopSubscribe, closedToday, () => true);
  const [closedNow, setClosedNow] = useState(false);
  const hidden = storedClosed || closedNow;
  const [index, setIndex] = useState(0);
  const [paused, setPaused] = useState(false);

  useEffect(() => {
    if (hidden || paused) return;
    const id = window.setInterval(() => setIndex((i) => (i + 1) % MESSAGES.length), INTERVAL_MS);
    return () => window.clearInterval(id);
  }, [hidden, paused]);

  if (hidden) return null;

  const close = () => {
    try {
      window.localStorage.setItem(STORAGE_KEY, tashkentDay());
    } catch {
      // saqlab boʻlmasa ham shu sahifada yopiladi
    }
    setClosedNow(true);
  };

  return (
    <div
      role="status"
      aria-live="polite"
      data-testid="test-mode-banner"
      className="flex shrink-0 items-start gap-3 border-b border-warning/25 bg-warning-bg py-2 pr-2 pl-4 text-table text-warning md:items-center md:pl-6 print:hidden"
      onMouseEnter={() => setPaused(true)}
      onMouseLeave={() => setPaused(false)}
      onFocus={() => setPaused(true)}
      onBlur={() => setPaused(false)}
    >
      <span className="inline-flex shrink-0 items-center gap-1.5 font-semibold">
        <FlaskConical size={16} strokeWidth={1.5} aria-hidden />
        {t("label")}
      </span>
      <p className="min-w-0 flex-1 md:truncate">{t(MESSAGES[index])}</p>
      <div className="flex shrink-0 items-center gap-1.5 self-center">
        {MESSAGES.map((key, i) => (
          <button
            key={key}
            type="button"
            aria-label={t("show", { n: i + 1 })}
            aria-current={i === index}
            onClick={() => setIndex(i)}
            className={`h-1.5 rounded-full transition-[width] motion-reduce:transition-none ${
              i === index ? "w-4 bg-warning" : "w-1.5 bg-warning/40"
            }`}
          />
        ))}
      </div>
      <button
        type="button"
        aria-label={t("close")}
        title={t("close")}
        onClick={close}
        className="grid size-7 shrink-0 place-items-center self-center rounded-md hover:bg-warning/10"
      >
        <X size={16} strokeWidth={1.5} aria-hidden />
      </button>
    </div>
  );
}
