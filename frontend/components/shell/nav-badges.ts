"use client";

import { useQuery } from "@tanstack/react-query";
import { api, unwrap } from "@/lib/api/client";
import { fromShell } from "@/lib/api/shell";
import type { components } from "@/lib/api/schema";
import { useLivePoll } from "@/lib/live";

export type NavBadge = components["schemas"]["Badge"];

/** Sidebar nishonlari (prototip navBadges): son 0 boʻlsa koʻrsatilmaydi; har daqiqada va real vaqt hodisasida yangilanadi. */
export function useNavBadges(branchId: number | null | undefined): {
  badges: Partial<Record<string, NavBadge | null>>;
  company: string | null;
  /** Logotip URL (versiya bilan) yoki null. */
  logo: string | null;
} {
  const poll = useLivePoll(60_000);
  const q = useQuery({
    queryKey: ["nav-badges", branchId ?? null],
    queryFn: () => {
      const own = () => unwrap(api.GET("/api/nav/badges", { params: { query: { branchId: branchId ?? undefined } } }));
      return branchId == null ? fromShell("badges", own) : own();
    },
    enabled: branchId !== undefined,
    refetchInterval: poll,
  });
  return {
    badges: badgeMap(q.data),
    company: q.data?.company ?? null,
    logo: q.data?.logoVersion != null ? `/api/company/logo?v=${q.data.logoVersion}` : null,
  };
}

/** Menyu kaliti → nishon: buyurtmalar (tasdiq kutmoqda), joʻnatish (tayyor), muddat nazorati (yaqin / oʻtgan — qizil). */
export function badgeMap(d: components["schemas"]["NavBadgesView"] | undefined): Partial<Record<string, NavBadge | null>> {
  if (!d) return {};
  const keep = (b: NavBadge | undefined | null) => (b && b.count > 0 ? b : null);
  return { orders: keep(d.orders), shipments: keep(d.shipments), expiry: keep(d.expiry) };
}
