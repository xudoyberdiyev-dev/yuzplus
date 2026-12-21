"use client";

import { NextIntlClientProvider, useLocale, useMessages, useTimeZone } from "next-intl";
import { useMemo, type ReactNode } from "react";
import { useMe } from "@/features/auth/session";
import type { Locale } from "@/i18n/config";
import { applyTerm, termFor } from "./term";

/** KS3: ilova ichidagi matnlarda kompaniya atamasi («Dori» → «Tovar»). Farmatsevtika kompaniyasida lugʻat oʻzgarmaydi. */
export function TermIntl({ children }: { children: ReactNode }) {
  const me = useMe();
  const locale = useLocale() as Locale;
  const messages = useMessages();
  const timeZone = useTimeZone();
  const term = termFor(me.data?.modules);
  const out = useMemo(() => applyTerm(messages, locale, term), [messages, locale, term]);
  if (term === "dori") return <>{children}</>;
  return (
    <NextIntlClientProvider locale={locale} messages={out} timeZone={timeZone}>
      {children}
    </NextIntlClientProvider>
  );
}
