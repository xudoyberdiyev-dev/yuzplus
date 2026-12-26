"use client";

import { useQuery } from "@tanstack/react-query";
import { CircleCheck, CircleHelp, MessageCircleQuestion, ShieldCheck, ThumbsDown } from "lucide-react";
import { useTranslations } from "next-intl";
import { usePathname, useRouter, useSearchParams } from "next/navigation";
import { useState } from "react";
import { Badge } from "@/components/ui/badge";
import { Card } from "@/components/ui/card";
import { EmptyState, ErrorState, ForbiddenState } from "@/components/ui/system-states";
import { Table, type TableColumn } from "@/components/ui/table";
import { Tabs } from "@/components/ui/tabs";
import { TextField } from "@/components/ui/text-field";
import { can } from "@/features/auth/can";
import { useMe } from "@/features/auth/session";
import { useFeature } from "@/features/auth/use-feature";
import { api, unwrap } from "@/lib/api/client";
import { formatDateTime, formatQuantity } from "@/lib/format";
import {
  filterQuestions,
  parsePeriod,
  parseView,
  PERIODS,
  type QuestionStat,
  QUESTIONS_KEY,
  QUESTIONS_PERM,
  type View,
  viewCounts,
  VIEWS,
} from "./questions-model";

/**
 * YAI 2-qism: «Xodimlar savollari» — egasi/Direktor uchun koʻp soʻralgan, javobsiz va «Yordam bermadi» belgilangan savollar.
 * Savol matni serverda yashirilgan (STIR, telefon, karta, summa …); xodim ismi koʻrsatilmaydi. Kalitlar: «Yangi imkoniyatlar» +
 * «AI yordamchi»; ruxsat — `settings.edit` (server ham tekshiradi).
 */
export function AssistantQuestionsPage() {
  const t = useTranslations("settings.aiq");
  const me = useMe();
  const v2 = useFeature("new_features");
  const ai = useFeature("ai_assistant");
  const allowed = !!me.data && v2 && ai && can(me.data, QUESTIONS_PERM);
  const params = useSearchParams();
  const router = useRouter();
  const pathname = usePathname();
  const period = parsePeriod(params.get("days"));
  const view = parseView(params.get("view"));
  const [search, setSearch] = useState("");

  const setParam = (key: string, value: string | null) => {
    const next = new URLSearchParams(params.toString());
    if (value == null) next.delete(key);
    else next.set(key, value);
    const qs = next.toString();
    router.replace(qs ? `${pathname}?${qs}` : pathname, { scroll: false });
  };

  const q = useQuery({
    queryKey: [...QUESTIONS_KEY, period],
    queryFn: () => unwrap(api.GET("/api/assistant/questions", { params: { query: { days: Number(period) } } })),
    enabled: allowed,
  });

  if (me.data && !allowed) return <ForbiddenState description={t("forbidden")} />;

  const all = q.data ?? [];
  const counts = viewCounts(all);
  const rows = filterQuestions(all, view, search);

  const cols: TableColumn<QuestionStat>[] = [
    {
      key: "question",
      title: t("cQuestion"),
      wrap: true,
      render: (r) => (
        <div className="flex flex-col gap-1">
          <span className="break-words">{r.question}</span>
          <span className="flex flex-wrap gap-1 xl:hidden">
            {r.unanswered > 0 ? (
              <Badge tone="warning" icon={CircleHelp}>
                {t("unansweredN", { n: r.unanswered })}
              </Badge>
            ) : null}
            {r.notHelpful > 0 ? (
              <Badge tone="danger" icon={ThumbsDown}>
                {t("notHelpfulN", { n: r.notHelpful })}
              </Badge>
            ) : null}
          </span>
        </div>
      ),
    },
    { key: "count", title: t("cCount"), align: "right", render: (r) => <span className="tabular-nums">{formatQuantity(r.count)}</span> },
    {
      key: "unanswered",
      title: t("cUnanswered"),
      align: "right",
      hideBelow: "xl",
      render: (r) =>
        r.unanswered > 0 ? (
          <Badge tone="warning" icon={CircleHelp}>
            {formatQuantity(r.unanswered)}
          </Badge>
        ) : (
          <span className="text-text-secondary">—</span>
        ),
    },
    {
      key: "notHelpful",
      title: t("cNotHelpful"),
      align: "right",
      hideBelow: "xl",
      render: (r) =>
        r.notHelpful > 0 ? (
          <Badge tone="danger" icon={ThumbsDown}>
            {formatQuantity(r.notHelpful)}
          </Badge>
        ) : (
          <span className="text-text-secondary">—</span>
        ),
    },
    { key: "lastAsked", title: t("cLast"), hideBelow: "xl", render: (r) => formatDateTime(new Date(r.lastAsked)) },
  ];

  const empty =
    all.length === 0
      ? { icon: MessageCircleQuestion, title: t("empty"), description: t("emptyHint") }
      : view === "UNANSWERED" && search.trim() === ""
        ? { icon: CircleCheck, title: t("emptyUnanswered"), description: t("emptyFilteredHint") }
        : { icon: CircleCheck, title: t("emptyFiltered"), description: t("emptyFilteredHint") };

  return (
    <div className="flex flex-col gap-4">
      <div className="flex flex-col gap-1">
        <h1 className="text-page-title">{t("title")}</h1>
        <p className="text-table text-text-secondary">{t("subtitle")}</p>
      </div>
      <p className="flex items-start gap-2 text-caption text-text-secondary">
        <ShieldCheck aria-hidden className="mt-0.5 size-4 shrink-0" strokeWidth={1.5} />
        <span>{t("privacy")}</span>
      </p>
      <Tabs
        aria-label={t("period")}
        value={period}
        onChange={(v) => setParam("days", v === "30" ? null : v)}
        items={PERIODS.map((p) => ({ key: p, label: t("days", { n: Number(p) }) }))}
      />
      <Tabs
        aria-label={t("view")}
        value={view}
        onChange={(v) => setParam("view", v === "ALL" ? null : v)}
        items={VIEWS.map((k: View) => ({ key: k, label: t(`v.${k}`), count: q.data ? counts[k] : undefined }))}
      />
      {q.isError ? (
        <Card>
          <ErrorState error={q.error} onRetry={() => void q.refetch()} />
        </Card>
      ) : (
        <Table
          caption={t("title")}
          columns={cols}
          rows={rows}
          rowKey={(r) => r.question}
          loading={q.isLoading || !me.data}
          toolbar={
            <div className="w-full sm:w-80">
              <TextField
                label={t("search")}
                variant="search"
                size="sm"
                value={search}
                onChange={setSearch}
                placeholder={t("searchPlaceholder")}
                className="[&>label]:sr-only"
              />
            </div>
          }
          emptyState={<EmptyState icon={empty.icon} title={empty.title} description={empty.description} />}
        />
      )}
    </div>
  );
}
