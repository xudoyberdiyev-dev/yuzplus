"use client";

import type { ReactNode } from "react";
import { ErrorState, Skeleton } from "@/components/ui/system-states";
import { useQtyScale } from "./use-qty-scale";

/**
 * KS5-4: miqdor kiritiladigan shakllar kasr birlik aniqliklari yuklanguncha ochilmaydi — aks holda «125» kg
 * butun son deb (125 g) oʻqilishi mumkin. Modul oʻchiq boʻlsa darhol ochiladi.
 */
export function QtyScaleGate({ children, className = "h-40 w-full" }: { children: ReactNode; className?: string }) {
  const scales = useQtyScale();
  if (scales.error) return <ErrorState onRetry={scales.retry} />;
  if (!scales.ready) return <Skeleton className={className} />;
  return <>{children}</>;
}
