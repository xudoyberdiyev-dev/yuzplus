"use client";

import { useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { toast } from "@/components/ui/toast";
import { describeError } from "@/features/setup/form-error";
import { ensureCsrf } from "@/features/auth/session";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { cn } from "@/lib/cn";

export type CodesOwner = components["schemas"]["LineOwner"]["owner"];
export type CodesMode = components["schemas"]["MarkWork"]["codesMode"];
type MarkWork = components["schemas"]["MarkWork"];

/** O26: «Mijozga: N ta qator · Zaxiraga: M ta qator» uchun sonlar. */
export function ownerCounts(lines: readonly { owner: CodesOwner }[]): { customer: number; reserve: number } {
  const reserve = lines.filter((l) => l.owner === "RESERVE").length;
  return { customer: lines.length - reserve, reserve };
}

/** O26: holat yorlig'i rangi — zaxirasiz (neytral), qisman (ogohlantirish), to'liq (asosiy). */
export function modeTone(mode: CodesMode): "neutral" | "warning" | "info" {
  return mode === "PARTIAL" ? "warning" : mode === "FULL" ? "info" : "neutral";
}

/**
 * O26: dori qatori kodlari — «Mijozga / Zaxiraga» almashtirgichi (butun qator bir tomonga). Markirovkachi — «Markirovkada»,
 * rahbar — yetkazilguncha (server tekshiradi). Natija — yangilangan markirovka ishi.
 */
export function LineOwnerSwitch({
  orderId,
  lineId,
  owner,
  product,
  disabled,
  onChanged,
}: {
  orderId: number;
  lineId: number;
  owner: CodesOwner;
  product: string;
  disabled?: boolean;
  onChanged?: (w: MarkWork) => void;
}) {
  const t = useTranslations("orders.codesOwner");
  const qc = useQueryClient();
  const [pending, setPending] = useState<CodesOwner | null>(null);
  const [error, setError] = useState<unknown>(null);
  async function choose(next: CodesOwner) {
    if (next === owner || pending) return;
    setPending(next);
    setError(null);
    try {
      await ensureCsrf();
      const w = await unwrap(
        api.POST("/api/marking/orders/{id}/lines/{lineId}/owner", { params: { path: { id: orderId, lineId } }, body: { owner: next } }),
      );
      onChanged?.(w);
      await qc.invalidateQueries({ queryKey: ["orders"] });
      toast({
        tone: "success",
        title: t("lineChanged"),
        description: `${product} — ${t(next === "RESERVE" ? "lineReserve" : "lineCustomer")}`,
      });
    } catch (e) {
      setError(e);
    } finally {
      setPending(null);
    }
  }
  const err = describeError(error).message;
  return (
    <span className="inline-flex flex-col items-end gap-1">
      <span
        role="group"
        aria-label={t("lineAria", { product })}
        className="inline-flex overflow-hidden rounded-control border border-border"
      >
        {(["CUSTOMER", "RESERVE"] as const).map((o) => (
          <button
            key={o}
            type="button"
            aria-pressed={owner === o}
            disabled={disabled || pending !== null}
            onClick={() => void choose(o)}
            className={cn(
              "h-8 px-3 text-caption font-medium transition-colors disabled:cursor-not-allowed",
              owner === o ? "bg-primary-button text-on-solid" : "bg-surface text-text-secondary hover:bg-primary-soft",
              pending === o && "opacity-70",
            )}
          >
            {t(o === "RESERVE" ? "lineReserve" : "lineCustomer")}
          </button>
        ))}
      </span>
      {err ? <span className="text-caption text-danger">{err}</span> : null}
    </span>
  );
}
