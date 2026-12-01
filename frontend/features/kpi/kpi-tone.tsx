"use client";

import { CircleCheck, CircleDashed, TrendingDown, TriangleAlert } from "lucide-react";
import { useTranslations } from "next-intl";
import { Badge, type Tone } from "@/components/ui/badge";
import type { LucideIcon } from "@/components/ui/icon";
import { cn } from "@/lib/cn";

export type KpiTone = "DONE" | "NEAR" | "BEHIND" | "NO_PLAN";

/** OK5: holat = ikonka + soʻz + rang (reja ≥ 100% — yashil, yaqin — sariq, ortda — qizil). */
export const KPI_TONE: Record<KpiTone, { tone: Tone; icon: LucideIcon; bar: string }> = {
  DONE: { tone: "success", icon: CircleCheck, bar: "bg-success" },
  NEAR: { tone: "warning", icon: TriangleAlert, bar: "bg-warning" },
  BEHIND: { tone: "danger", icon: TrendingDown, bar: "bg-danger" },
  NO_PLAN: { tone: "neutral", icon: CircleDashed, bar: "bg-text-disabled" },
};

export function KpiToneBadge({ tone }: { tone: KpiTone }) {
  const t = useTranslations("kpi.tone");
  const s = KPI_TONE[tone];
  return (
    <Badge tone={s.tone} icon={s.icon}>
      {t(tone)}
    </Badge>
  );
}

/** Progress chizigʻi (100% dan oshsa ham toʻla). */
export function KpiProgress({ percent, tone, label }: { percent: number; tone: KpiTone; label: string }) {
  const w = Math.max(0, Math.min(100, percent));
  return (
    <div
      role="progressbar"
      aria-label={label}
      aria-valuemin={0}
      aria-valuemax={100}
      aria-valuenow={w}
      className="h-2 w-full overflow-hidden rounded-full bg-background"
    >
      <div className={cn("h-full rounded-full", KPI_TONE[tone].bar)} style={{ width: `${w}%` }} />
    </div>
  );
}
