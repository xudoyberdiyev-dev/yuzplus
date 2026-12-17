"use client";

import { Building2, ChevronDown } from "lucide-react";
import Link from "next/link";
import { useTranslations } from "next-intl";
import { useMe } from "@/features/auth/session";

/** SA0-3: joriy kompaniya va almashtirish — faqat 2 va undan koʻp kompaniyadagi odamda (qolganlarga koʻrinmaydi). */
export function CompanyChip() {
  const t = useTranslations("shell");
  const me = useMe();
  if (!me.data?.company || (me.data.companies ?? 1) < 2) return null;
  return (
    <Link
      href="/select-company"
      title={t("company.switch")}
      aria-label={`${me.data.company.name} — ${t("company.switch")}`}
      className="flex h-8 max-w-[220px] shrink-0 items-center gap-1.5 rounded-lg border border-border px-2.5 text-[13px] font-medium hover:bg-background max-md:hidden"
    >
      <Building2 size={14} strokeWidth={1.5} aria-hidden className="flex-none text-text-secondary" />
      <span className="truncate">{me.data.company.name}</span>
      <ChevronDown size={14} strokeWidth={1.5} aria-hidden className="flex-none text-text-secondary" />
    </Link>
  );
}
