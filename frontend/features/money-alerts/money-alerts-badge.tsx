"use client";

import { useQuery } from "@tanstack/react-query";
import { ChevronRight, ShieldAlert } from "lucide-react";
import Link from "next/link";
import { useTranslations } from "next-intl";
import { Icon } from "@/components/ui/icon";
import { can } from "@/features/auth/can";
import { useMe } from "@/features/auth/session";
import { useFeature } from "@/features/auth/use-feature";
import { api, unwrap } from "@/lib/api/client";
import { MONEY_ALERTS_PERM, showBadge } from "./money-alerts-model";
import { MONEY_ALERTS_KEY } from "./money-alerts-page";

/** AI2-2: Direktor bosh sahifasida «Pul nazorati» nishoni — yangi (koʻrilmagan) ogohlantirishlar soni; boʻlmasa — chiqmaydi. */
export function MoneyAlertsBadge({ branchId }: { branchId: number | null }) {
  const t = useTranslations("moneyAlerts");
  const me = useMe();
  const v2 = useFeature("new_features");
  const allowed = !!me.data && v2 && can(me.data, MONEY_ALERTS_PERM);
  const q = useQuery({
    queryKey: [...MONEY_ALERTS_KEY, branchId, "ALL", "NEW"],
    queryFn: () => unwrap(api.GET("/api/money-alerts", { params: { query: { status: "NEW", branchId: branchId ?? undefined } } })),
    enabled: allowed,
    refetchInterval: 120_000,
  });
  const n = q.data?.newTotal ?? 0;
  if (!showBadge(allowed, n)) return null;
  return (
    <Link
      href="/money-alerts"
      className="flex min-h-11 items-center gap-3 rounded-card border border-danger bg-danger-bg px-4 py-2.5 text-body text-danger hover:underline"
    >
      <Icon icon={ShieldAlert} size="md" className="shrink-0" />
      <span className="min-w-0 flex-1 font-medium">{t("badge", { n })}</span>
      <Icon icon={ChevronRight} className="shrink-0" />
    </Link>
  );
}
