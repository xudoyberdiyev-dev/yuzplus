"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { CircleCheck, CircleMinus } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Badge } from "@/components/ui/badge";
import { Consequences, Modal } from "@/components/ui/modal";
import { Switch } from "@/components/ui/selection-controls";
import { ErrorState, Skeleton } from "@/components/ui/system-states";
import { toast } from "@/components/ui/toast";
import { ensureCsrf, ME_QUERY_KEY } from "@/features/auth/session";
import { describeError } from "@/features/setup/form-error";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { resetShell } from "@/lib/api/shell";
import { formatDate } from "@/lib/format";

type FeatureRow = components["schemas"]["FeatureRow"];

const KEY = ["settings", "features"];

/**
 * SA0-1: Sozlamalar → «Yangi imkoniyatlar». Standart — oʻchiq; faqat Direktor yoqadi (tasdiq oynasi bilan, audit).
 * Egasi xodimlarni oʻqitgach yoqadi (CLAUDE.md 6a).
 */
export function FeaturesSection({ canEdit }: { canEdit: boolean }) {
  const t = useTranslations("settings");
  const qc = useQueryClient();
  const q = useQuery({ queryKey: KEY, queryFn: () => unwrap(api.GET("/api/settings/features")) });
  const [pending, setPending] = useState<{ key: string; enabled: boolean } | null>(null);
  // «AI yordamchi» — oʻz matni (umumiy matn «yangi boʻlimlar» haqida, bu kalitga mos emas)
  const copy = (v: { key: string; enabled: boolean }) =>
    v.key === "ai_assistant"
      ? v.enabled
        ? { title: t("feat.ai_assistant.onTitle"), text: t("feat.ai_assistant.onText"), done: t("feat.ai_assistant.onDone") }
        : { title: t("feat.ai_assistant.offTitle"), text: t("feat.ai_assistant.offText"), done: t("feat.ai_assistant.offDone") }
      : v.enabled
        ? { title: t("feat.onTitle"), text: t("feat.onText"), done: t("feat.onDone") }
        : { title: t("feat.offTitle"), text: t("feat.offText"), done: t("feat.offDone") };

  const save = useMutation({
    mutationFn: async (v: { key: string; enabled: boolean }) => {
      await ensureCsrf();
      return unwrap(api.PUT("/api/settings/features/{key}", { params: { path: { key: v.key } }, body: { enabled: v.enabled } }));
    },
    onSuccess: (rows, v) => {
      qc.setQueryData(KEY, rows);
      resetShell();
      void qc.invalidateQueries({ queryKey: ME_QUERY_KEY });
      setPending(null);
      toast({ tone: "success", title: copy(v).done });
    },
    onError: (e) => toast({ tone: "danger", title: t("saveFailed"), description: describeError(e).message ?? undefined }),
  });

  if (q.error) return <ErrorState onRetry={() => q.refetch()} />;
  if (!q.data)
    return (
      <div className="p-6">
        <Skeleton className="h-24 w-full" />
      </div>
    );

  const meta = (r: FeatureRow) =>
    r.updatedAt ? t("lastChange", { t: formatDate(new Date(r.updatedAt)), n: r.updatedBy ?? t("system") }) : t("defaultVal");

  return (
    <>
      <p className="border-b border-border px-6 py-4 text-[13px] leading-[18px] text-pretty text-text-secondary">{t("feat.intro")}</p>
      {q.data.map((r) => (
        <div key={r.key} className="flex flex-wrap items-start justify-between gap-6 border-b border-border px-6 py-4">
          <div className="flex min-w-0 flex-[1_1_320px] flex-col gap-0.5">
            <span className="text-body font-medium">{t(`feat.${r.key}.name` as "feat.new_features.name")}</span>
            <span className="text-[13px] leading-[18px] text-pretty text-text-secondary">
              {t(`feat.${r.key}.desc` as "feat.new_features.desc")}
            </span>
            <span className="mt-1 text-[12px] leading-4 text-text-secondary">{meta(r)}</span>
          </div>
          <div className="flex flex-none items-center gap-3">
            {r.enabled ? (
              <Badge tone="success" icon={CircleCheck}>
                {t("feat.on")}
              </Badge>
            ) : (
              <Badge tone="neutral" icon={CircleMinus}>
                {t("feat.off")}
              </Badge>
            )}
            <Switch
              label={t("feat.switch")}
              checked={r.enabled}
              disabled={!canEdit || save.isPending}
              onChange={(v) => setPending({ key: r.key, enabled: v })}
            />
          </div>
        </div>
      ))}
      <Modal
        open={pending !== null}
        onClose={() => setPending(null)}
        title={pending ? copy(pending).title : ""}
        primaryAction={{
          label: pending?.enabled ? t("feat.onAction") : t("feat.offAction"),
          loading: save.isPending,
          onClick: () => pending && save.mutate(pending),
        }}
        secondaryAction={{ label: t("cancel"), onClick: () => setPending(null) }}
      >
        <p className="text-body text-text-secondary">{pending ? copy(pending).text : null}</p>
        <Consequences items={[t("feat.audit")]} />
      </Modal>
    </>
  );
}
