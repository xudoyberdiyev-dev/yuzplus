"use client";

import { CircleAlert, Copy, Equal, Merge } from "lucide-react";
import Link from "next/link";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Button } from "@/components/ui/button";
import { can } from "@/features/auth/can";
import { Badge } from "@/components/ui/badge";
import { EmptyState, ErrorState, ForbiddenState } from "@/components/ui/system-states";
import { Table, type TableColumn } from "@/components/ui/table";
import { useMe } from "@/features/auth/session";
import { formatDateTime, formatQuantity } from "@/lib/format";
import type { components } from "@/lib/api/schema";
import { PRODUCTS_MERGE, usePossibleDuplicates } from "./api";
import { MergeDialog } from "./merge-dialog";

type Pair = components["schemas"]["PossibleDuplicate"];
type Side = components["schemas"]["DupSide"];

export const DUP_ROLES = ["DIRECTOR", "ADMIN"];

/** DP1.4 (egasi 01.12.2026): «Ehtimoliy dublikatlar» — faqat koʻrish; birlashtirish — DP2 (egasi tasdigʻi). */
export function DuplicatesPage() {
  const t = useTranslations("products.duplicates");
  const me = useMe();
  const allowed = !!me.data && DUP_ROLES.includes(me.data.role.code);
  const q = usePossibleDuplicates(allowed);
  const tm = useTranslations("products.merge");
  const canMerge = can(me.data, PRODUCTS_MERGE);
  const [merging, setMerging] = useState<Pair | null>(null);

  if (me.data && !allowed) return <ForbiddenState description={t("forbidden")} />;

  const side = (s: Side) => (
    <span className="flex min-w-0 flex-col">
      <Link href={`/products/${s.id}`} className="truncate font-medium text-link hover:underline">
        {s.name}
      </Link>
      <span className="text-caption text-text-secondary">
        <span className="font-mono">{s.code}</span>
        {" · "}
        {t("stock", { n: formatQuantity(s.stock) })}
        {" · "}
        {s.lastMove ? t("lastMove", { d: formatDateTime(new Date(s.lastMove)) }) : t("noMove")}
        {s.active ? null : ` · ${t("inactive")}`}
      </span>
    </span>
  );

  const columns: TableColumn<Pair>[] = [
    { key: "a", title: t("a"), render: (p) => side(p.a) },
    { key: "b", title: t("b"), render: (p) => side(p.b) },
    { key: "maker", title: t("maker"), width: 180, render: (p) => p.a.manufacturer ?? "—" },
    {
      key: "kind",
      title: t("kind"),
      width: 190,
      render: (p) =>
        p.exact ? (
          <Badge tone="danger" icon={Equal}>
            {t("exact")}
          </Badge>
        ) : (
          <Badge tone="warning" icon={Copy}>
            {t("similar", { p: Math.round(Number(p.similarity) * 100) })}
          </Badge>
        ),
    },
    ...(canMerge
      ? [
          {
            key: "merge",
            title: "",
            width: 150,
            render: (p: Pair) => (
              <Button size="sm" variant="secondary" icon={Merge} onClick={() => setMerging(p)}>
                {tm("open")}
              </Button>
            ),
          },
        ]
      : []),
  ];

  return (
    <div className="flex min-w-0 flex-col gap-4">
      <div>
        <h1 className="flex items-baseline gap-2 text-page-title">
          {t("title")}
          {q.data ? <span className="text-body font-normal text-text-secondary tabular-nums">{formatQuantity(q.data.length)}</span> : null}
        </h1>
        <p className="mt-1 text-body text-text-secondary">{t("sub")}</p>
      </div>
      {q.error ? (
        <ErrorState onRetry={() => q.refetch()} />
      ) : (
        <Table
          caption={t("title")}
          columns={columns}
          rows={q.data ?? []}
          rowKey={(p) => `${p.a.id}-${p.b.id}`}
          loading={q.isPending}
          emptyState={<EmptyState icon={CircleAlert} title={t("emptyT")} description={t("emptyD")} />}
        />
      )}
      {merging ? <MergeDialog a={merging.a} b={merging.b} onClose={() => setMerging(null)} /> : null}
    </div>
  );
}
