"use client";

import { useMemo } from "react";
import { useQuery } from "@tanstack/react-query";
import { api, unwrap } from "@/lib/api/client";
import { hasModule } from "@/features/auth/use-feature";
import { useMe } from "@/features/auth/session";

/** KS5-4: mahsulot → birlik aniqligi. Yoʻq mahsulot — butun (0). */
export type QtyScaleOf = (productId: number) => number;

export function scaleOf(scales: Record<string, number> | undefined): QtyScaleOf {
  return (productId) => scales?.[String(productId)] ?? 0;
}

/**
 * KS5-4: «Kasr miqdor» moduli yoqiq kompaniyada kasr birlikli mahsulotlar aniqligi (`/api/products/qty-scales`).
 * API dagi miqdor butun «kichik birlik»da: koʻrsatish `formatQuantity(qty, scale)`, kiritish `parseQuantity(text, scale)`.
 * Modul oʻchiq boʻlsa soʻrov yuborilmaydi — hamma mahsulot butun. `ready` — tahrir shakllari shu paytgacha kutadi.
 */
export function useQtyScale(): { of: QtyScaleOf; ready: boolean; error: boolean; retry: () => void } {
  const me = useMe();
  const on = hasModule(me.data, "mod_fractional_qty");
  const q = useQuery({
    queryKey: ["product-qty-scales"],
    queryFn: async () => unwrap(api.GET("/api/products/qty-scales")),
    enabled: on,
    staleTime: 5 * 60_000,
  });
  const scales = on ? q.data?.scales : undefined;
  const of = useMemo(() => scaleOf(scales), [scales]);
  // Tahrir maydonlari birinchi koʻrinishda toʻgʻri matn bilan ochilsin: «me» (modullar) va — modul yoqiq boʻlsa —
  // aniqliklar yuklanguncha kutiladi. Xatoda tahrir ochilmaydi (aks holda «1250» kg 1000 baravar boʻlib saqlanadi).
  const ready = me.data !== undefined && (!on || q.isSuccess);
  return { of, ready, error: on && q.isError && !q.isSuccess, retry: () => void q.refetch() };
}
