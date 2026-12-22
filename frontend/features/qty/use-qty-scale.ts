"use client";

import { useMemo } from "react";
import { useQuery } from "@tanstack/react-query";
import { api, unwrap } from "@/lib/api/client";
import { useModule } from "@/features/auth/use-feature";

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
export function useQtyScale(): { of: QtyScaleOf; ready: boolean } {
  const on = useModule("mod_fractional_qty");
  const q = useQuery({
    queryKey: ["product-qty-scales"],
    queryFn: async () => unwrap(api.GET("/api/products/qty-scales")),
    enabled: on,
    staleTime: 5 * 60_000,
  });
  const scales = on ? q.data?.scales : undefined;
  const of = useMemo(() => scaleOf(scales), [scales]);
  // Modul yoqiq boʻlsa — aniqliklar yuklangach (tahrir maydonlari birinchi koʻrinishda toʻgʻri matn bilan ochilsin)
  return { of, ready: !on || q.isSuccess || q.isError };
}
