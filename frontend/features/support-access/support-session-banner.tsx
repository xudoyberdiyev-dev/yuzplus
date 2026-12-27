"use client";

import { useQuery } from "@tanstack/react-query";
import { Eye } from "lucide-react";
import { useTranslations } from "next-intl";
import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { Button } from "@/components/ui/button";
import { Icon } from "@/components/ui/icon";
import { useLogout } from "@/features/auth/session";
import { api, unwrap } from "@/lib/api/client";
import { setLiveDisabled } from "@/lib/live";
import type { components } from "@/lib/api/schema";
import { cn } from "@/lib/cn";
import { formatQuantity } from "@/lib/format";
import { bannerTone, minutesLeft } from "./support-session";

export type SupportSessionInfo = components["schemas"]["SupportSessionInfo"];

export const SUPPORT_SESSION_KEY = ["auth", "support-session"] as const;

/** Joriy nomidan kirish seansi; oddiy seansda `{active:false}` (soʻrov bir marta), faol seansda — har daqiqa. */
export function useSupportSession() {
  return useQuery({
    queryKey: SUPPORT_SESSION_KEY,
    queryFn: () => unwrap(api.GET("/api/auth/support-session")),
    staleTime: 5 * 60_000,
    refetchInterval: (q) => (q.state.data?.active ? 60_000 : false),
    retry: false,
  });
}

/**
 * Nomidan kirish seansimi: `true` — seans, `false` — oddiy (yoki soʻrov yiqildi), `undefined` — hali nomaʼlum.
 * Seansda ruxsat bergan xodimning shaxsiy xabarlari koʻrsatilmaydi (server ham rad etadi).
 */
export function useSupportActive(): boolean | undefined {
  const q = useSupportSession();
  if (q.data) return q.data.active;
  return q.isError ? false : undefined;
}

/** Sof koʻrinish (sinov uchun): «Siz … kompaniyasini yordam xizmati sifatida koʻryapsiz · Faqat koʻrish · N daq qoldi · Chiqish». */
export function SupportSessionBar({
  info,
  now,
  onExit,
  exiting = false,
}: {
  info: SupportSessionInfo;
  now: number;
  onExit: () => void;
  exiting?: boolean;
}) {
  const t = useTranslations("supportAccess");
  const min = info.expiresAt ? minutesLeft(info.expiresAt, now) : 0;
  const tone = bannerTone(min);
  return (
    <div
      role="status"
      data-testid="support-session-bar"
      data-tone={tone}
      className={cn(
        "flex shrink-0 flex-wrap items-center gap-3 px-4 py-2 text-table print:hidden",
        tone === "danger" ? "bg-danger-bg" : "bg-warning-bg",
      )}
    >
      <span className={cn("flex", tone === "danger" ? "text-danger" : "text-warning")}>
        <Icon icon={Eye} size={16} />
      </span>
      <span className="min-w-0 flex-1">
        <span className={cn("font-semibold", tone === "danger" ? "text-danger" : "text-warning")}>
          {t("bannerText", { company: info.companyName ?? "" })} · {t("bannerMode")}
        </span>
        {" · "}
        <span className="font-mono tabular-nums">{t("bannerLeft", { min: formatQuantity(min) })}</span>
        {info.adminName ? <span className="text-text-secondary"> · {t("bannerBy", { name: info.adminName })}</span> : null}
      </span>
      <Button variant="secondary" size="sm" onClick={onExit} loading={exiting}>
        {t("bannerExit")}
      </Button>
    </div>
  );
}

/** SA5-2: ERP ustida doimiy chiziq — faqat nomidan kirish seansida. */
export function SupportSessionBanner() {
  const session = useSupportSession();
  const logout = useLogout();
  const router = useRouter();
  const [now, setNow] = useState(() => Date.now());
  const active = session.data?.active === true;
  const expiresAt = session.data?.expiresAt;
  const left = active && expiresAt ? minutesLeft(expiresAt, now) : null;
  const { refetch } = session;
  useEffect(() => {
    if (!active) return;
    // server oqimni (SSE) bu seansda rad etadi — qayta urinishlar boʻlmasin
    setLiveDisabled(true);
    const id = setInterval(() => setNow(Date.now()), 15_000);
    return () => {
      clearInterval(id);
      setLiveDisabled(false);
    };
  }, [active]);
  useEffect(() => {
    // muddat tugadi — server 401 qaytaradi va umumiy ishlovchi kirish sahifasiga oʻtkazadi
    if (left !== 0) return;
    void refetch().then((r) => {
      if (r.isError) router.replace("/login?reason=session");
    });
  }, [left, refetch, router]);
  if (!active || !session.data) return null;
  return (
    <SupportSessionBar
      info={session.data}
      now={now}
      exiting={logout.isPending}
      onExit={() => logout.mutate(undefined, { onSettled: () => router.replace("/login") })}
    />
  );
}
