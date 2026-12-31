"use client";

import { Building2, Check, ChevronRight } from "lucide-react";
import { useTranslations } from "next-intl";
import { Badge } from "@/components/ui/badge";
import { ErrorState, Skeleton } from "@/components/ui/system-states";
import { describeError } from "@/features/setup/form-error";
import { useCompanies, useSwitchCompany } from "./companies";

/** SA0-3 (rasm 3): bitta «100+ ID» — bir nechta kompaniya → tanlash. Joriy kompaniyani tanlasa — shunchaki davom etadi. */
export function CompanySelect({ next }: { next: string }) {
  const t = useTranslations("login.company");
  const q = useCompanies();
  const sw = useSwitchCompany();
  return (
    <div className="flex flex-col gap-4">
      <div>
        <h1 className="text-[28px] leading-9 font-semibold tracking-[-0.3px]">{t("title")}</h1>
        <p className="text-[15px] leading-[22px] text-text-secondary">{t("subtitle")}</p>
      </div>
      {q.error ? (
        <ErrorState onRetry={() => q.refetch()} />
      ) : !q.data ? (
        <Skeleton className="h-32 w-full" />
      ) : (
        <ul className="flex flex-col gap-2">
          {q.data.map((c) => (
            <li key={c.id}>
              <button
                type="button"
                disabled={sw.isPending}
                aria-busy={(sw.isPending && sw.variables === c.id) || undefined}
                onClick={() => (c.current ? window.location.assign(next) : sw.mutate(c.id))}
                className="flex w-full items-center gap-3 rounded-card border border-border bg-surface px-4 py-3 text-left transition-colors duration-150 hover:bg-background disabled:cursor-progress"
              >
                <Building2 size={20} strokeWidth={1.5} aria-hidden className="flex-none text-text-secondary" />
                <span className="min-w-0 flex-1 truncate text-body font-medium">{c.name}</span>
                {c.current ? (
                  <Badge tone="info" icon={Check}>
                    {t("current")}
                  </Badge>
                ) : null}
                <ChevronRight size={16} strokeWidth={1.5} aria-hidden className="flex-none text-text-secondary" />
              </button>
            </li>
          ))}
        </ul>
      )}
      {sw.error ? (
        <p role="alert" className="text-[13px] text-danger">
          {describeError(sw.error).message ?? t("failed")}
        </p>
      ) : null}
    </div>
  );
}
