"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { CircleCheck, CircleHelp, CircleX, ShieldCheck, TriangleAlert } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Icon } from "@/components/ui/icon";
import { ErrorState, ForbiddenState, Skeleton } from "@/components/ui/system-states";
import { canAny } from "@/features/auth/can";
import { ensureCsrf, useMe } from "@/features/auth/session";
import { useFeature } from "@/features/auth/use-feature";
import { describeError } from "@/features/setup/form-error";
import { api, unwrap } from "@/lib/api/client";
import { formatDateTime, formatQuantity } from "@/lib/format";
import { blocksFinish, checkTone, issueTone, needsCheck, type CodeCheckView, type CodeProblem } from "./code-check-model";

/** Natijani koʻrish. */
const VIEW = ["marking.scan", "marking.view", "integrations.manage"];
/** Tekshirish — tashqi soʻrov (Asl Belgisi limitini sarflaydi): faqat skanerlovchi yoki integratsiyani boshqaruvchi. */
const RUN = ["marking.scan", "integrations.manage"];
const TONE_ICON = { success: CircleCheck, warning: TriangleAlert, danger: CircleX } as const;

export const codeCheckKey = (orderId: number) => ["asl-code-check", orderId] as const;

/**
 * INT-1: markirovka ekranida «Asl Belgisida tekshirish» bloki — «Yangi imkoniyatlar» kaliti ortida. Standart — faqat
 * ogohlantirish (buyurtma toʻxtamaydi); «tekshirib boʻlmadi» — xato emas.
 */
export function AslCodeCheck({ orderId }: { orderId: number }) {
  const v2 = useFeature("new_features");
  if (!v2) return null;
  return <CodeCheckBlock orderId={orderId} />;
}

function CodeCheckBlock({ orderId }: { orderId: number }) {
  const t = useTranslations("integrations.codeCheck");
  const me = useMe();
  const qc = useQueryClient();
  const allowed = canAny(me.data, VIEW);
  const canRun = canAny(me.data, RUN);
  const [running, setRunning] = useState(false);
  const [runError, setRunError] = useState<unknown>(null);
  const latest = useQuery({
    queryKey: codeCheckKey(orderId),
    enabled: allowed,
    queryFn: () => unwrap(api.GET("/api/integrations/asl-belgisi/orders/{orderId}/codes-check", { params: { path: { orderId } } })),
  });

  async function run() {
    setRunning(true);
    setRunError(null);
    try {
      await ensureCsrf();
      const r = await unwrap(api.POST("/api/integrations/asl-belgisi/orders/{orderId}/codes-check", { params: { path: { orderId } } }));
      qc.setQueryData(codeCheckKey(orderId), { last: r, strict: r.strict });
    } catch (e) {
      setRunError(e);
    } finally {
      setRunning(false);
    }
  }

  const last = latest.data?.last ?? null;
  const runErr = describeError(runError).message;

  return (
    <section className="mt-4 rounded-card border border-border p-3" aria-label={t("title")}>
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h3 className="flex items-center gap-1.5 font-semibold">
          <Icon icon={ShieldCheck} size="sm" /> {t("title")}
        </h3>
        {canRun && !latest.isPending && !latest.isError ? (
          <Button variant="secondary" icon={ShieldCheck} loading={running} onClick={() => void run()}>
            {last ? t("recheck") : t("check")}
          </Button>
        ) : null}
      </div>
      <p className="mt-1 text-caption text-text-secondary">{t("hint")}</p>
      {!allowed ? (
        <ForbiddenState />
      ) : latest.isPending ? (
        <div className="mt-3 flex flex-col gap-2" aria-busy>
          <Skeleton className="w-1/2" />
          <Skeleton className="w-3/4" />
        </div>
      ) : latest.isError ? (
        <ErrorState error={latest.error} onRetry={() => void latest.refetch()} />
      ) : last ? (
        <Result v={last} />
      ) : (
        <>
          <p className="mt-3 inline-flex items-center gap-1 text-caption text-text-secondary">
            <Icon icon={CircleHelp} size="sm" /> {t("never")}
          </p>
          {needsCheck(latest.data) ? <Alert tone="danger" title={t("strictNeedCheck")} className="mt-2" /> : null}
        </>
      )}
      {runErr ? <Alert tone="danger" title={runErr} className="mt-2" /> : null}
    </section>
  );
}

/** Dastlab koʻrsatiladigan muammoli kodlar soni; qolgani «Yana koʻrsatish» bilan. */
const PAGE = 50;

function Result({ v }: { v: CodeCheckView }) {
  const t = useTranslations("integrations.codeCheck");
  const tone = checkTone(v);
  const blocked = blocksFinish(v);
  const [shown, setShown] = useState(PAGE);
  return (
    <div className="mt-3 flex flex-col gap-2">
      <div className="flex flex-wrap items-center gap-2">
        <Badge tone={tone} icon={TONE_ICON[tone]}>
          {v.summary}
        </Badge>
        <span className="text-caption text-text-secondary tabular-nums">
          {v.checkedBy
            ? t("checkedBy", { time: formatDateTime(new Date(v.checkedAt)), name: v.checkedBy })
            : t("checkedAt", { time: formatDateTime(new Date(v.checkedAt)) })}
        </span>
      </div>
      {v.stale && !blocked ? <Alert tone="warning" title={t("stale")} /> : null}
      {v.serviceError ? (
        <Alert tone="warning" title={t("serviceErrorTitle")}>
          {v.serviceError} {t("notBlocking")}
        </Alert>
      ) : null}
      {blocked ? <Alert tone="danger" title={v.stale ? t("strictStale") : t("strictBlocked")} /> : null}
      {!v.strict && v.problems > 0 ? <p className="text-caption text-text-secondary">{t("warningMode")}</p> : null}
      {v.items.length > 0 ? (
        <ul className="flex flex-col gap-2" aria-label={t("listTitle")}>
          {v.items.slice(0, shown).map((p) => (
            <ProblemRow key={`${p.markId}-${p.issue}`} p={p} />
          ))}
        </ul>
      ) : null}
      {v.items.length > shown ? (
        <div>
          <Button variant="secondary" onClick={() => setShown((n) => n + PAGE)}>
            {t("showMore")}
          </Button>
        </div>
      ) : null}
      {v.truncated ? <p className="text-caption text-text-secondary">{t("truncated", { count: formatQuantity(v.items.length) })}</p> : null}
    </div>
  );
}

function ProblemRow({ p }: { p: CodeProblem }) {
  const t = useTranslations("integrations.codeCheck");
  const tone = issueTone(p.issue);
  return (
    <li className="flex flex-col gap-1 rounded-card border border-border bg-surface p-2">
      <div className="flex flex-wrap items-center gap-2">
        <Badge tone={tone} icon={TONE_ICON[tone]}>
          {t(`issue.${p.issue}`)}
        </Badge>
        <span className="min-w-0 break-words">{p.productName}</span>
      </div>
      <div className="break-all font-mono text-caption text-text-secondary">{p.code}</div>
      <div className="text-caption">{p.reason}</div>
      <div className="text-caption text-text-secondary">{t("action", { action: p.action })}</div>
    </li>
  );
}
