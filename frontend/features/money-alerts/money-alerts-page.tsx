"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Check, CircleCheck, Eye } from "lucide-react";
import { useTranslations } from "next-intl";
import { usePathname, useRouter, useSearchParams } from "next/navigation";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { EmptyState, ErrorState, ForbiddenState } from "@/components/ui/system-states";
import { Table, type TableColumn } from "@/components/ui/table";
import { Tabs } from "@/components/ui/tabs";
import { toast } from "@/components/ui/toast";
import { can } from "@/features/auth/can";
import { useMe } from "@/features/auth/session";
import { useFeature } from "@/features/auth/use-feature";
import { api, ApiError, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { formatDateTime, formatMoney } from "@/lib/format";
import { useBranchStore } from "@/lib/stores/branch";
import { KIND_FILTERS, KIND_ICON, KIND_TONE, type KindFilter, MONEY_ALERTS_PERM, parseKindFilter, reasonParts } from "./money-alerts-model";

type Alert = components["schemas"]["AlertView"];
type Status = "NEW" | "ALL";

/** Roʻyxat soʻrovi kaliti (nishon bilan umumiy — «Koʻrildi» dan keyin ikkalasi yangilanadi). */
export const MONEY_ALERTS_KEY = ["money-alerts"] as const;

/**
 * AI2-2 «Pul nazorati»: qarz va pul ogohlantirishlari (toʻlamaslik xavfi, topshirilmagan naqd, katta chegirma, notoʻgʻri narx). Faqat
 * koʻrsatadi — hech narsani toʻxtatmaydi; «Koʻrildi» — faqat belgi. Faqat Direktor va Bosh administrator, «Yangi imkoniyatlar» kaliti ortida.
 */
export function MoneyAlertsPage() {
  const t = useTranslations("moneyAlerts");
  const me = useMe();
  const v2 = useFeature("new_features");
  const allowed = !!me.data && v2 && can(me.data, MONEY_ALERTS_PERM);
  const selected = useBranchStore((s) => s.branchId);
  const branchId = me.data?.allBranches ? (selected ?? null) : (me.data?.branchId ?? null);
  const params = useSearchParams();
  const router = useRouter();
  const pathname = usePathname();
  const kind = parseKindFilter(params.get("kind"));
  const status: Status = params.get("status") === "ALL" ? "ALL" : "NEW";
  const qc = useQueryClient();

  const setParam = (key: string, value: string | null) => {
    const next = new URLSearchParams(params.toString());
    if (value == null) next.delete(key);
    else next.set(key, value);
    const qs = next.toString();
    router.replace(qs ? `${pathname}?${qs}` : pathname, { scroll: false });
  };

  const q = useQuery({
    queryKey: [...MONEY_ALERTS_KEY, branchId, kind, status],
    queryFn: () =>
      unwrap(
        api.GET("/api/money-alerts", {
          params: { query: { kind: kind === "ALL" ? undefined : kind, status, branchId: branchId ?? undefined } },
        }),
      ),
    enabled: allowed,
    refetchInterval: 120_000,
  });

  const seen = useMutation({
    mutationFn: (id: number) => unwrap(api.POST("/api/money-alerts/{id}/seen", { params: { path: { id } } })),
    onSuccess: () => {
      toast({ tone: "success", title: t("seenDone") });
      void qc.invalidateQueries({ queryKey: MONEY_ALERTS_KEY });
    },
    onError: (e) => toast({ tone: "danger", title: e instanceof ApiError ? e.message : t("seenFailed") }),
  });

  if (me.data && !allowed) return <ForbiddenState description={t("forbidden")} />;

  const newByKind = q.data?.newByKind ?? {};
  const tabs = KIND_FILTERS.map((k) => ({
    key: k,
    label: t(`kind.${k}`),
    count: k === "ALL" ? (q.data?.newTotal ?? undefined) : (newByKind[k] ?? undefined),
  }));

  const cols: TableColumn<Alert>[] = [
    {
      key: "kind",
      title: t("cKind"),
      render: (r) => (
        <Badge tone={r.seenAt ? "neutral" : KIND_TONE[r.kind]} icon={r.seenAt ? Check : KIND_ICON[r.kind]}>
          {t(`kind.${r.kind}`)}
        </Badge>
      ),
    },
    {
      key: "subject",
      title: t("cSubject"),
      wrap: true,
      render: (r) => (
        <div className="flex flex-col">
          <span>{r.subjectName ?? "—"}</span>
          <span className="text-caption text-text-secondary">
            {[r.docNumber, r.productName, branchId == null ? r.branchName : null].filter(Boolean).join(" · ")}
          </span>
        </div>
      ),
    },
    {
      key: "amount",
      title: t("cAmount"),
      align: "right",
      render: (r) => (r.amount ? <span className="tabular-nums">{formatMoney(r.amount)}</span> : "—"),
    },
    {
      key: "reason",
      title: t("cReason"),
      wrap: true,
      render: (r) => (
        <span className="text-table">
          {reasonParts(r)
            .map((p) => t(`reason.${p.key}`, p.values))
            .join(" · ")}
        </span>
      ),
    },
    { key: "detectedAt", title: t("cDetected"), hideBelow: "xl", render: (r) => formatDateTime(new Date(r.detectedAt)) },
    {
      key: "seenAt",
      title: t("cStatus"),
      hideBelow: "xl",
      render: (r) =>
        r.seenAt ? (
          <Badge tone="neutral" icon={Eye}>
            {t("statusSeen")}
          </Badge>
        ) : (
          <Badge tone="info">{t("statusNew")}</Badge>
        ),
    },
  ];

  return (
    <div className="flex flex-col gap-4">
      <div className="flex flex-col gap-1">
        <h1 className="text-page-title">{t("title")}</h1>
        <p className="text-table text-text-secondary">{t("subtitle")}</p>
      </div>
      <Tabs aria-label={t("filter")} value={kind} onChange={(v) => setParam("kind", v === "ALL" ? null : v)} items={tabs} />
      <Tabs
        aria-label={t("statusFilter")}
        value={status}
        onChange={(v) => setParam("status", v === "ALL" ? "ALL" : null)}
        items={[
          { key: "NEW", label: t("statusOnlyNew") },
          { key: "ALL", label: t("statusAll") },
        ]}
      />
      {q.isError ? (
        <Card>
          <ErrorState error={q.error} onRetry={() => void q.refetch()} />
        </Card>
      ) : (
        <Table
          caption={t("title")}
          columns={cols}
          rows={q.data?.items ?? []}
          rowKey={(r) => String(r.id)}
          loading={q.isLoading || !me.data}
          rowActions={(r) =>
            r.seenAt ? null : (
              <Button
                size="sm"
                variant="secondary"
                icon={Eye}
                loading={seen.isPending && seen.variables === r.id}
                onClick={() => seen.mutate(r.id)}
              >
                {t("markSeen")}
              </Button>
            )
          }
          emptyState={
            <EmptyState
              icon={CircleCheck}
              title={status === "NEW" ? t("emptyNew") : t("empty")}
              description={status === "NEW" ? t("emptyNewHint") : t("emptyHint")}
            />
          }
        />
      )}
    </div>
  );
}

/** Kerak boʻlsa tashqarida: tur filtri (masalan, bosh sahifa nishonidan). */
export function moneyAlertsHref(kind?: KindFilter): string {
  return kind && kind !== "ALL" ? `/money-alerts?kind=${kind}` : "/money-alerts";
}
