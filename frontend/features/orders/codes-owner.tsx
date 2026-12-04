"use client";

import { Archive, ArrowLeftRight, Layers, UserCheck } from "lucide-react";
import { useTranslations } from "next-intl";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { toast } from "@/components/ui/toast";
import { can } from "@/features/auth/can";
import { useMe } from "@/features/auth/session";
import { describeError } from "@/features/setup/form-error";
import { useSetCodesOwner, type OrderDetail } from "./api";
import { LineOwnerSwitch, modeTone, ownerCounts } from "./line-owner";

const CLOSED = new Set<OrderDetail["status"]>(["DELIVERED", "UNDELIVERED", "REJECTED", "CANCELLED"]);

/** O10b: «Kodlar: Mijoz nomiga / Zaxira kodlarga» — standart toʻlov turidan; Ombor mudiri, Filial rahbari, Direktor oʻzgartiradi. */
export function CodesOwnerValue({ doc }: { doc: OrderDetail }) {
  const t = useTranslations("orders.codesOwner");
  const me = useMe();
  const set = useSetCodesOwner();
  const editable = can(me.data, "marking.owner") && !CLOSED.has(doc.status) && doc.lines.some((l) => l.marked);
  const other = doc.codesOwner === "CUSTOMER" ? "RESERVE" : "CUSTOMER";
  const err = describeError(set.error).message;
  const counts = ownerCounts(doc.lineOwners);
  const ModeIcon = doc.codesMode === "FULL" ? Archive : doc.codesMode === "PARTIAL" ? Layers : UserCheck;
  return (
    <span className="flex flex-col items-start gap-1">
      <Badge tone={modeTone(doc.codesMode)} icon={ModeIcon}>
        {t(`mode.${doc.codesMode}`)}
      </Badge>
      {doc.lineOwners.length > 1 ? (
        <span className="text-caption text-text-secondary">{t("summary", { c: counts.customer, r: counts.reserve })}</span>
      ) : null}
      <span>
        {t(doc.codesOwner)}
        {doc.codesOwnerManual ? null : <span className="text-caption text-text-secondary"> · {t("byPayment")}</span>}
      </span>
      {editable ? (
        <Button
          size="sm"
          variant="tertiary"
          icon={ArrowLeftRight}
          loading={set.isPending}
          onClick={() =>
            set.mutate(
              { id: doc.id, owner: other },
              { onSuccess: () => toast({ tone: "success", title: t("changed"), description: t(other) }) },
            )
          }
        >
          {t(other === "RESERVE" ? "toReserve" : "toCustomer")}
        </Button>
      ) : null}
      {err ? <span className="text-caption text-danger">{err}</span> : null}
      {editable && doc.lineOwners.length > 0 ? (
        <span className="mt-1 flex w-full flex-col gap-1">
          <span className="text-caption text-text-secondary">{t("linesTitle")}</span>
          {doc.lineOwners.map((lo) => {
            const name = doc.lines.find((l) => l.id === lo.lineId)?.productName ?? String(lo.lineId);
            return (
              <span key={lo.lineId} className="flex items-center justify-between gap-2">
                <span className="truncate text-caption">{name}</span>
                <LineOwnerSwitch orderId={doc.id} lineId={lo.lineId} owner={lo.owner} product={name} />
              </span>
            );
          })}
        </span>
      ) : null}
    </span>
  );
}
