"use client";

import { useMemo } from "react";
import { useQuery } from "@tanstack/react-query";
import { api, unwrap } from "@/lib/api/client";
import { hasModule } from "@/features/auth/use-feature";
import { useMe } from "@/features/auth/session";
import { formatQuantity } from "@/lib/format";

/** KS5-4: mahsulot → birlik aniqligi. Yoʻq mahsulot — butun (0). */
export type QtyScaleOf = (productId: number) => number;

export function scaleOf(scales: Record<string, number> | undefined): QtyScaleOf {
  return (productId) => scales?.[String(productId)] ?? 0;
}

/** KS5-5: kasr birlikli mahsulot birligining qisqa nomi (butun birlikda — `undefined`). */
export type QtyUnitOf = (productId: number) => string | undefined;

export function unitOf(units: Record<string, string> | undefined): QtyUnitOf {
  return (productId) => units?.[String(productId)];
}

/**
 * KS5-5: hujjat jami miqdori birlik boʻyicha: butun birlikdagi qatorlar bitta son, kasr birliklar alohida —
 * «12 · 3,500 kg · 0,75 l». Turli birliklar qoʻshilmaydi. Qator yoʻq yoki hammasi butun — oddiy son.
 */
export function qtyTotals(lines: readonly { productId: number; qty: number }[], of: QtyScaleOf, unit: QtyUnitOf): string {
  let whole = 0;
  const groups = new Map<string, { unit: string; scale: number; qty: number }>();
  for (const l of lines) {
    const scale = of(l.productId);
    if (scale === 0) {
      whole += l.qty;
      continue;
    }
    const name = unit(l.productId) ?? "";
    const key = `${name}\u0000${scale}`;
    const g = groups.get(key) ?? { unit: name, scale, qty: 0 };
    g.qty += l.qty;
    groups.set(key, g);
  }
  const parts = [...groups.values()]
    .sort((a, b) => a.unit.localeCompare(b.unit) || a.scale - b.scale)
    .map((g) => (g.unit ? `${formatQuantity(g.qty, g.scale)}\u00a0${g.unit}` : formatQuantity(g.qty, g.scale)));
  return (whole !== 0 || parts.length === 0 ? [formatQuantity(whole), ...parts] : parts).join(" · ");
}

/** KS5-5: ICU `select` uchun — qatorlardan biri kasr birlikda boʻlsa «dona/шт.» soʻzi yozilmaydi. */
export function fracOf(lines: readonly { productId: number }[], of: QtyScaleOf): "yes" | "no" {
  return lines.some((l) => of(l.productId) > 0) ? "yes" : "no";
}

/**
 * KS5-4: «Kasr miqdor» moduli yoqiq kompaniyada kasr birlikli mahsulotlar aniqligi (`/api/products/qty-scales`).
 * API dagi miqdor butun «kichik birlik»da: koʻrsatish `formatQuantity(qty, scale)`, kiritish `parseQuantity(text, scale)`.
 * Modul oʻchiq boʻlsa soʻrov yuborilmaydi — hamma mahsulot butun. `ready` — tahrir shakllari shu paytgacha kutadi.
 */
export function useQtyScale(): {
  of: QtyScaleOf;
  unit: QtyUnitOf;
  ready: boolean;
  error: boolean;
  retry: () => void;
} {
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
  const units = on ? q.data?.units : undefined;
  const unit = useMemo(() => unitOf(units), [units]);
  // Tahrir maydonlari birinchi koʻrinishda toʻgʻri matn bilan ochilsin: «me» (modullar) va — modul yoqiq boʻlsa —
  // aniqliklar yuklanguncha kutiladi. Xatoda tahrir ochilmaydi (aks holda «1250» kg 1000 baravar boʻlib saqlanadi).
  const ready = me.data !== undefined && (!on || q.isSuccess);
  return { of, unit, ready, error: on && q.isError && !q.isSuccess, retry: () => void q.refetch() };
}
