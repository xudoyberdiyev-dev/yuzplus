"use client";

import { useTranslations } from "next-intl";
import { useRouter, useSearchParams } from "next/navigation";
import { ForbiddenState } from "@/components/ui/system-states";
import { can } from "@/features/auth/can";
import { useMe } from "@/features/auth/session";
import { parseQyPreset } from "@/features/stock/expiry-actions";
import { QY_CREATE, QY_REASONS } from "./api";
import { CreateForm, type ReturnPreset } from "./supplier-return-drawer";

/** QY — yangi YB ga qaytarish toʻliq sahifa (prototip `StockDocs`, kind = qy). Kirimdan: ?receipt=&supplier=&supplierName=&receiptNo=;
 * Muddat nazoratidan (K4): + &zone=&batch=&qty=&reason= (taʼminotchi id siz). */
export function NewSupplierReturnPage() {
  const t = useTranslations("supplierReturns");
  const me = useMe();
  const router = useRouter();
  const params = useSearchParams();
  if (me.data && !can(me.data, QY_CREATE)) return <ForbiddenState description={t("forbidden")} />;
  const p = parseQyPreset(new URLSearchParams(params.toString()));
  const preset: ReturnPreset | undefined = p ? { ...p, reason: QY_REASONS.find((r) => r === p.reason) ?? null } : undefined;
  return (
    <CreateForm
      page
      preset={preset}
      onClose={() => router.push("/supplier-returns")}
      onCreated={(id) => router.replace(`/supplier-returns/${id}`)}
    />
  );
}
