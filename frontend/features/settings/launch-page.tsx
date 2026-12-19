"use client";

import { useQuery } from "@tanstack/react-query";
import { ArrowRight, CircleCheck, Circle, FileSpreadsheet, PartyPopper } from "lucide-react";
import Link from "next/link";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { ErrorState, Skeleton } from "@/components/ui/system-states";
import { can } from "@/features/auth/can";
import { useMe } from "@/features/auth/session";
import { useFeature } from "@/features/auth/use-feature";
import { api, unwrap } from "@/lib/api/client";
import { cn } from "@/lib/cn";
import { formatQuantity } from "@/lib/format";
import { type LaunchItem, MIGRATION_STEPS, nextStep } from "./launch-model";

/**
 * UI-2 (egasi 16.12.2026): Sozlamalar → «Ishga tushirish» — 8 qadam, holat serverda avtomatik hisoblanadi.
 * Boshlangʻich qoldiq va Zaxira kodlar kundalik menyudan shu yerga koʻchgan (sahifalar oʻsha manzilda).
 */
export function LaunchPage() {
  const t = useTranslations("settings.launch");
  const me = useMe();
  const v2 = useFeature("new_features");
  const migration = v2 && can(me.data, "migration.run");
  const [showAll, setShowAll] = useState(false);
  const q = useQuery({
    queryKey: ["setup-launch"],
    queryFn: () => unwrap(api.GET("/api/setup-checklist/launch")),
    staleTime: 30_000,
  });
  if (q.isError) return <ErrorState error={q.error} onRetry={() => void q.refetch()} />;
  const c = q.data;
  const next = nextStep(c);
  const collapsed = !!c?.complete && !showAll;
  return (
    <div className="mx-auto flex max-w-4xl flex-col gap-4">
      <div className="flex flex-wrap items-end justify-between gap-3">
        <div>
          <h1 className="text-page-title">{t("title")}</h1>
          <p className="text-body text-text-secondary">{t("sub")}</p>
        </div>
        {c ? (
          <div className="flex items-center gap-3">
            <span className="text-body font-medium">{t("percent", { p: c.donePercent })}</span>
            <div
              role="progressbar"
              aria-label={t("title")}
              aria-valuenow={c.donePercent}
              aria-valuemin={0}
              aria-valuemax={100}
              className="h-2 w-40 overflow-hidden rounded-full bg-background"
            >
              <div className="h-full rounded-full bg-primary-button" style={{ width: `${c.donePercent}%` }} />
            </div>
          </div>
        ) : null}
      </div>

      {c?.complete ? (
        <Alert
          tone="success"
          icon={PartyPopper}
          title={t("completeTitle")}
          action={
            <button type="button" className="text-link underline-offset-2 hover:underline" onClick={() => setShowAll((s) => !s)}>
              {showAll ? t("hideSteps") : t("showSteps")}
            </button>
          }
        >
          {t("completeHint")}
        </Alert>
      ) : null}

      {!c ? (
        <div className="flex flex-col gap-2" aria-busy>
          {Array.from({ length: 8 }, (_, i) => (
            <Skeleton key={i} className="h-16 w-full" />
          ))}
        </div>
      ) : collapsed ? null : (
        <ol className="flex flex-col gap-2" aria-label={t("title")}>
          {c.items.map((i, n) => (
            <Step
              key={i.step}
              item={i}
              index={n + 1}
              next={next?.step === i.step}
              migration={migration && MIGRATION_STEPS.includes(i.step)}
            />
          ))}
        </ol>
      )}
    </div>
  );
}

function Step({ item, index, next, migration }: { item: LaunchItem; index: number; next: boolean; migration: boolean }) {
  const t = useTranslations("settings.launch");
  return (
    <li
      data-step={item.step}
      className={cn(
        "flex flex-wrap items-center gap-3 rounded-card border bg-surface p-3 md:p-4",
        next ? "border-primary" : "border-border",
      )}
    >
      <span className="flex w-8 shrink-0 justify-center">
        {item.done ? (
          <CircleCheck size={22} strokeWidth={1.5} className="text-success" aria-label={t("done")} />
        ) : (
          <Circle size={22} strokeWidth={1.5} className="text-text-disabled" aria-label={t("notDone")} />
        )}
      </span>
      <div className="min-w-0 flex-1">
        <div className="flex flex-wrap items-center gap-2">
          <span className="text-body font-medium">
            {index}. {t(`step.${item.step}.name`)}
          </span>
          {item.optional ? <Badge tone="neutral">{t("optional")}</Badge> : null}
          {next ? <Badge tone="primary">{t("next")}</Badge> : null}
        </div>
        <p className="text-caption text-text-secondary">{t(`step.${item.step}.hint`)}</p>
        <p className="text-caption text-text-secondary">
          {item.step === "COMPANY"
            ? item.done
              ? t("companyDone")
              : t("companyTodo")
            : item.step === "CUSTOMERS"
              ? t("countCustomers", { n: formatQuantity(item.count), d: formatQuantity(item.extra) })
              : t("count", { n: formatQuantity(item.count) })}
        </p>
      </div>
      <div className="flex shrink-0 flex-wrap items-center gap-2">
        {migration && !item.done ? (
          <Link
            href="/settings/migration"
            className="inline-flex h-control-sm items-center gap-1.5 rounded-control border border-border bg-surface px-3 text-table hover:bg-background"
          >
            <FileSpreadsheet size={16} strokeWidth={1.5} aria-hidden />
            {t("migrate")}
          </Link>
        ) : null}
        <Link
          href={item.link}
          className="inline-flex h-control-sm items-center gap-1.5 rounded-control px-3 text-table text-link hover:bg-background"
        >
          {t("open")}
          <ArrowRight size={16} strokeWidth={1.5} aria-hidden />
        </Link>
      </div>
    </li>
  );
}
