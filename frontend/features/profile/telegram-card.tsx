"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { CircleCheck, Send, Unlink } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Button } from "@/components/ui/button";
import { toast } from "@/components/ui/toast";
import { canAny } from "@/features/auth/can";
import { ensureCsrf, useMe } from "@/features/auth/session";
import { describeError } from "@/features/setup/form-error";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { formatDateTime } from "@/lib/format";

type TelegramLink = components["schemas"]["TelegramLink"];

/** V5-5: Telegramni ulash — tasdiq kerak boʻlgan buyurtmalar Telegram’ga «✓ Tasdiqlash / ✕ Rad etish» tugmalari bilan keladi. */
export function TelegramCard() {
  const t = useTranslations("profile.telegram");
  const me = useMe();
  const qc = useQueryClient();
  const [link, setLink] = useState<TelegramLink | null>(null);
  const status = useQuery({
    queryKey: ["me", "telegram"],
    queryFn: () => unwrap(api.GET("/api/me/telegram")),
    refetchInterval: link ? 5000 : false,
  });
  const create = useMutation({
    mutationFn: async () => {
      await ensureCsrf();
      return unwrap(api.POST("/api/me/telegram/link"));
    },
    onSuccess: (r) => setLink(r),
    onError: (e) => toast({ tone: "danger", title: t("failed"), description: describeError(e).message ?? undefined }),
  });
  const unlink = useMutation({
    mutationFn: async () => {
      await ensureCsrf();
      return unwrap(api.DELETE("/api/me/telegram"));
    },
    onSuccess: () => void qc.invalidateQueries({ queryKey: ["me", "telegram"] }),
  });
  const approver = canAny(me.data, ["approvals.director", "approvals.branch"]);
  const s = status.data;
  if (!s || (!s.available && !s.linked)) return null;
  return (
    <section className="flex flex-col gap-3 rounded-card border border-border bg-surface px-6 py-5" data-testid="telegram-card">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="flex min-w-0 flex-col">
          <h2 className="text-subtitle">{t("title")}</h2>
          <span className="text-caption text-text-secondary">
            {s.linked
              ? t("linked", { user: s.username ? `@${s.username}` : "", date: s.linkedAt ? formatDateTime(new Date(s.linkedAt)) : "" })
              : approver
                ? t("hintApprover")
                : t("hint")}
          </span>
        </div>
        {s.linked ? (
          <Button variant="tertiary" icon={Unlink} loading={unlink.isPending} onClick={() => unlink.mutate()}>
            {t("unlink")}
          </Button>
        ) : (
          <Button variant="secondary" icon={Send} loading={create.isPending} onClick={() => create.mutate()}>
            {t("connect")}
          </Button>
        )}
      </div>
      {!s.linked && link ? (
        <div className="rounded-control bg-background px-4 py-3 text-sm">
          {link.url ? (
            <a href={link.url} target="_blank" rel="noreferrer" className="font-semibold text-link hover:underline">
              {t("open")}
            </a>
          ) : (
            <span data-sensitive="">{t("manual", { code: link.code ?? "" })}</span>
          )}
          <p className="mt-1 text-text-secondary">{t("expires")}</p>
        </div>
      ) : null}
      {s.linked ? (
        <span className="inline-flex items-center gap-1.5 text-sm text-success">
          <CircleCheck size={16} strokeWidth={1.5} aria-hidden />
          {t("ready")}
        </span>
      ) : null}
    </section>
  );
}
