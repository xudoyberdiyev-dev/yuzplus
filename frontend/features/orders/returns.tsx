"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { PackageCheck, Undo2 } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { EmptyState, ErrorState, Skeleton } from "@/components/ui/system-states";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { ensureCsrf, useScopeBranchId } from "@/features/auth/session";
import { describeError } from "@/features/setup/form-error";
import { api, unwrap } from "@/lib/api/client";
import { formatDateTime, formatQuantity, parseQuantity } from "@/lib/format";
import { useQtyScale } from "@/features/qty/use-qty-scale";
import { useLivePoll } from "@/lib/live";

/** Ombor mudiri → Qaytgan tovar (SPEC 5.4): yetkazilmagan tovar sanab qabul qilinadi → Karantin; kam kelsa — muammo. */
export function ReturnsList() {
  const t = useTranslations("orders");
  const qc = useQueryClient();
  const branchId = useScopeBranchId();
  const poll = useLivePoll(30_000);
  const list = useQuery({
    queryKey: ["orders", "returns", branchId ?? "all"],
    queryFn: () => unwrap(api.GET("/api/orders/returns", { params: { query: { branchId: branchId ?? undefined } } })),
    refetchInterval: poll,
  });
  const [counts, setCounts] = useState<Record<number, string>>({});
  // KS5-4: kasr birlikda sanoq «1,25» kiritiladi (server — butun kichik birlik)
  const scales = useQtyScale();
  const [local, setLocal] = useState<string | null>(null);
  const [pending, setPending] = useState<number | null>(null);
  const [error, setError] = useState<unknown>(null);

  async function accept(id: number, expected: number, scale: number) {
    const received = parseQuantity(counts[id] ?? "", scale);
    if (received === null) return setLocal(t("returns.badQty"));
    setLocal(null);
    setPending(id);
    setError(null);
    try {
      await ensureCsrf();
      await unwrap(
        api.POST("/api/orders/returns/{returnId}/accept", { params: { path: { returnId: id } }, body: { receivedQty: received } }),
      );
      toast({
        tone: received < expected ? "warning" : "success",
        title: t("returns.accepted"),
        description:
          received < expected
            ? t("returns.short", { count: formatQuantity(expected - received, scale), frac: scale > 0 ? "yes" : "no" })
            : undefined,
      });
      await qc.invalidateQueries({ queryKey: ["orders"] });
    } catch (e) {
      setError(e);
    } finally {
      setPending(null);
    }
  }

  const err = describeError(error);
  if (list.error) return <ErrorState error={list.error} onRetry={() => list.refetch()} />;
  if (list.isPending) return <Skeleton className="h-24 w-full" />;
  if (list.data.length === 0)
    return (
      <Card>
        <EmptyState icon={Undo2} title={t("returns.emptyTitle")} description={t("returns.emptyHint")} />
      </Card>
    );
  return (
    <>
      {(local ?? err.message) ? <Alert tone="danger" title={local ?? err.message ?? ""} className="mb-3" /> : null}
      <ul className="flex flex-col gap-2">
        {list.data.map((r) => (
          <li key={r.id} className="flex flex-wrap items-end justify-between gap-3 rounded-card border border-border bg-surface p-3">
            <div className="min-w-0">
              <div>
                <span className="font-mono">{r.orderNumber}</span> · {r.customer}
              </div>
              <div className="text-caption text-text-secondary">
                {t("returns.meta", {
                  product: r.product,
                  batch: r.batch,
                  qty: formatQuantity(r.qty, scales.of(r.productId)),
                  frac: scales.of(r.productId) > 0 ? "yes" : "no",
                  date: formatDateTime(new Date(r.createdAt)),
                })}
              </div>
            </div>
            <div className="flex items-end gap-2">
              <div className="w-28">
                <TextField
                  label={t("returns.received")}
                  value={counts[r.id] ?? ""}
                  onChange={(v) =>
                    setCounts((m) => ({ ...m, [r.id]: scales.of(r.productId) > 0 ? v.replace(/[^\d,.]/g, "") : v.replace(/\D/g, "") }))
                  }
                  inputMode={scales.of(r.productId) > 0 ? "decimal" : "numeric"}
                />
              </div>
              <Button
                size="md"
                variant="secondary"
                icon={PackageCheck}
                loading={pending === r.id}
                disabled={(counts[r.id] ?? "") === "" || !scales.ready}
                onClick={() => void accept(r.id, r.qty, scales.of(r.productId))}
              >
                {t("returns.accept")}
              </Button>
            </div>
          </li>
        ))}
      </ul>
    </>
  );
}
