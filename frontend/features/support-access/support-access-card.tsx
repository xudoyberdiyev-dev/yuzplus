"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { CircleCheck, CircleDot, History, ShieldCheck, ShieldOff } from "lucide-react";
import { useTranslations } from "next-intl";
import { useEffect, useState } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { Table, type TableColumn } from "@/components/ui/table";
import { EmptyState, ErrorState, Skeleton } from "@/components/ui/system-states";
import { toast } from "@/components/ui/toast";
import { ensureCsrf, useMe } from "@/features/auth/session";
import { useFeature } from "@/features/auth/use-feature";
import { ApiError, api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { formatDateTime, formatQuantity, formatTime } from "@/lib/format";
import { GRANT_ROLES, minutesLeft } from "./support-session";

export type SupportAccessState = components["schemas"]["SupportAccessState"];
export type SupportSessionRow = components["schemas"]["SupportSessionRow"];

const KEY = ["support-access"] as const;

const END_REASONS = ["LOGOUT", "EXPIRED", "REVOKED", "STAFF", "UNUSED", "COMPANY", "REPLACED", "FEATURE_OFF", "GRANTER", "IDLE"] as const;
type EndReason = (typeof END_REASONS)[number];
function asEndReason(v: string | null | undefined): EndReason | null {
  return END_REASONS.find((r) => r === v) ?? null;
}

/** Sof koʻrinish (sinov uchun). */
export function SupportAccessView({
  state,
  now,
  busy,
  onGrant,
  onRevoke,
}: {
  state: SupportAccessState;
  now: number;
  busy: boolean;
  onGrant: () => void;
  onRevoke: () => void;
}) {
  const t = useTranslations("supportAccess");
  const g = state.active;
  const columns: TableColumn<SupportSessionRow>[] = [
    { key: "adminName", title: t("colWho"), wrap: true },
    { key: "reason", title: t("colReason"), wrap: true },
    {
      key: "startedAt",
      title: t("colStarted"),
      mono: true,
      render: (r) => (r.startedAt ? formatDateTime(new Date(r.startedAt)) : "—"),
    },
    {
      key: "endedAt",
      title: t("colEnded"),
      render: (r) => {
        if (!r.endedAt) {
          return (
            <Badge tone="warning" icon={CircleDot}>
              {t("liveNow")}
            </Badge>
          );
        }
        const why = asEndReason(r.endReason);
        return (
          <span>
            <span className="font-mono">{formatDateTime(new Date(r.endedAt))}</span>
            {why ? <span className="text-text-secondary"> · {t(`end_${why}`)}</span> : null}
          </span>
        );
      },
    },
    { key: "requestCount", title: t("colRequests"), align: "right", render: (r) => formatQuantity(r.requestCount) },
    { key: "deniedCount", title: t("colDenied"), align: "right", render: (r) => formatQuantity(r.deniedCount) },
  ];
  return (
    <div className="flex flex-col gap-4" data-testid="support-access">
      <Card
        title={t("cardTitle")}
        actions={
          g ? (
            <Button variant="secondary" icon={ShieldOff} onClick={onRevoke} loading={busy}>
              {t("revoke")}
            </Button>
          ) : (
            <Button variant="secondary" icon={ShieldCheck} onClick={onGrant} loading={busy}>
              {t("grant")}
            </Button>
          )
        }
      >
        <p className="mb-3 text-body text-text-secondary">{t("cardBody")}</p>
        {g ? (
          <p className="flex flex-wrap items-center gap-2 text-body" data-testid="support-access-active">
            <Badge tone="success" icon={CircleCheck}>
              {t("activeUntil", {
                time: formatTime(new Date(g.expiresAt)),
                min: formatQuantity(minutesLeft(g.expiresAt, now)),
              })}
            </Badge>
            <span className="text-text-secondary">{t("activeBy", { name: g.grantedByName })}</span>
          </p>
        ) : (
          <Badge tone="neutral" icon={ShieldOff}>
            {t("inactive")}
          </Badge>
        )}
      </Card>
      <Card title={t("historyTitle")} flush>
        <Table
          caption={t("historyTitle")}
          density="compact"
          columns={columns}
          rows={state.sessions}
          rowKey={(r) => String(r.id)}
          emptyState={<EmptyState icon={History} title={t("historyEmpty")} description={t("historyEmptyText")} />}
        />
      </Card>
    </div>
  );
}

/** SA5-2: «Yordam» sahifasida — faqat Direktor va Bosh administrator, «Yangi imkoniyatlar» yoqilgan boʻlsa. */
export function SupportAccessCard() {
  const t = useTranslations("supportAccess");
  const me = useMe();
  const on = useFeature("new_features");
  const allowed = on && GRANT_ROLES.includes(me.data?.role.code ?? "");
  const qc = useQueryClient();
  const state = useQuery({ queryKey: KEY, queryFn: () => unwrap(api.GET("/api/support/access")), enabled: allowed });
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    if (!state.data?.active) return;
    const id = setInterval(() => setNow(Date.now()), 30_000);
    return () => clearInterval(id);
  }, [state.data?.active]);
  const onError = (e: unknown) => toast({ tone: "danger", title: t("failed"), description: e instanceof ApiError ? e.message : undefined });
  const grant = useMutation({
    mutationFn: async () => {
      await ensureCsrf();
      return unwrap(api.POST("/api/support/access"));
    },
    onSuccess: () => {
      toast({ tone: "success", title: t("granted") });
      setNow(Date.now());
      void qc.invalidateQueries({ queryKey: KEY });
    },
    onError,
  });
  const revoke = useMutation({
    mutationFn: async () => {
      await ensureCsrf();
      await unwrap(api.POST("/api/support/access/revoke"));
    },
    onSuccess: () => {
      toast({ tone: "success", title: t("revoked") });
      void qc.invalidateQueries({ queryKey: KEY });
    },
    onError,
  });

  if (!allowed) return null;
  if (state.isPending) return <Skeleton className="h-40 w-full" />;
  if (state.isError) {
    if (state.error instanceof ApiError && state.error.isForbidden) return null;
    return <ErrorState error={state.error} onRetry={() => void state.refetch()} />;
  }
  return (
    <SupportAccessView
      state={state.data}
      now={now}
      busy={grant.isPending || revoke.isPending}
      onGrant={() => grant.mutate()}
      onRevoke={() => revoke.mutate()}
    />
  );
}
