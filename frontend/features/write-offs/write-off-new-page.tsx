"use client";

import { useTranslations } from "next-intl";
import { useRouter, useSearchParams } from "next/navigation";
import { ForbiddenState } from "@/components/ui/system-states";
import { can } from "@/features/auth/can";
import { useMe } from "@/features/auth/session";
import { parseHcPreset } from "@/features/stock/expiry-actions";
import { HC_CREATE, HC_REASONS } from "./api";
import { CreateForm, type WriteOffPreset } from "./write-off-drawer";

/** HC — yangi hisobdan chiqarish toʻliq sahifa (prototip `StockDocs`, kind = hc). Muddat nazoratidan (K4): ?wh=&zone=&batch=&qty=&reason=. */
export function NewWriteOffPage() {
  const t = useTranslations("writeOffs");
  const me = useMe();
  const router = useRouter();
  const params = useSearchParams();
  if (me.data && !can(me.data, HC_CREATE)) return <ForbiddenState description={t("forbidden")} />;
  const p = parseHcPreset(new URLSearchParams(params.toString()));
  const preset: WriteOffPreset | undefined = p ? { ...p, reason: HC_REASONS.find((r) => r === p.reason) ?? null } : undefined;
  return (
    <CreateForm page preset={preset} onClose={() => router.push("/write-offs")} onCreated={(id) => router.replace(`/write-offs/${id}`)} />
  );
}
