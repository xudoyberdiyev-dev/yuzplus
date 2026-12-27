"use client";

import { ArrowRight, ArrowUpRight, ShieldAlert, ShieldCheck } from "lucide-react";
import { useTranslations } from "next-intl";
import Link from "next/link";
import type { ReactNode } from "react";
import { Alert } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Drawer } from "@/components/ui/drawer";
import { ErrorState, Skeleton } from "@/components/ui/system-states";
import { formatDateTimeSeconds } from "@/lib/format";
import { auditActionKey, splitAuditFields, useAuditDetail } from "./api";
import { AuditResultBadge } from "./audit-table";

const ROLES = ["OWNER", "SUPPORT", "SALES", "ACCOUNTANT"] as const;
type Role = (typeof ROLES)[number];
const isRole = (r: string | null | undefined): r is Role => !!r && (ROLES as readonly string[]).includes(r);

function Row({ label, children, mono = false }: { label: string; children: ReactNode; mono?: boolean }) {
  return (
    <div className="grid grid-cols-[140px_1fr] gap-[12px] py-[8px]">
      <dt className="text-body text-text-secondary">{label}</dt>
      <dd className={mono ? "font-mono text-mono break-all" : "text-body break-words"}>{children}</dd>
    </div>
  );
}

/** SA6-2: audit yozuvi yon paneli (dizayn «Audit jurnali» → B): kim, IP, qurilma, obyekt, tafsilot, oldin → keyin, sabab, yaxlitlik. */
export function AuditDetailDrawer({ id, onClose }: { id: number | null; onClose: () => void }) {
  const t = useTranslations("platform");
  const detail = useAuditDetail(id);
  const d = detail.data;
  const row = d?.row;
  const key = row ? auditActionKey(row.action) : null;
  const title = row ? (key ? t(key) : row.action) : t("auditTitle");
  const split = d ? splitAuditFields(d.fields) : null;
  const objectHref = row?.companyId ? `/admin/companies/${row.companyId}` : null;

  return (
    <Drawer
      open={id !== null}
      onClose={onClose}
      title={title}
      status={
        row ? (
          <>
            <AuditResultBadge result={row.result} />
            <span className="text-caption text-text-secondary tabular-nums">{formatDateTimeSeconds(new Date(row.occurredAt))}</span>
          </>
        ) : undefined
      }
      actions={
        <>
          <Button variant="secondary" onClick={onClose}>
            {t("auditDetailBack")}
          </Button>
          {objectHref ? (
            <Link
              href={objectHref}
              className="inline-flex h-[36px] items-center gap-[8px] rounded-control border border-border bg-surface px-[16px] text-body font-semibold hover:bg-background"
            >
              <ArrowUpRight size={16} strokeWidth={1.5} aria-hidden />
              {t("auditDetailOpen")}
            </Link>
          ) : null}
        </>
      }
    >
      {detail.isError ? (
        <ErrorState
          error={detail.error}
          title={t("auditDetailError")}
          description={t("auditDetailErrorText")}
          onRetry={() => void detail.refetch()}
        />
      ) : !d || !row || !split ? (
        <div className="flex flex-col gap-[8px]" aria-busy>
          {[0, 1, 2, 3, 4].map((i) => (
            <Skeleton key={i} className="h-[28px] w-full" />
          ))}
        </div>
      ) : (
        <div className="flex flex-col gap-[20px]">
          {!row.intact ? (
            <Alert tone="danger" icon={ShieldAlert} title={t("auditDetailBad")}>
              {t("auditDetailBadText")}
            </Alert>
          ) : null}
          <dl className="divide-y divide-border">
            <Row label={t("auditDetailWho")}>
              {row.actor ? (isRole(d.actorRole) ? `${row.actor} · ${t(`role_${d.actorRole}`)}` : row.actor) : t("auditDetailSystem")}
            </Row>
            <Row label={t("auditDetailIp")} mono>
              {row.ip ?? "—"}
            </Row>
            <Row label={t("auditDetailDevice")}>{d.device ?? "—"}</Row>
            {objectHref ? (
              <Row label={t("auditDetailObject")}>
                <Link className="text-link hover:underline" href={objectHref}>
                  {row.companyName ?? `#${row.companyId}`}
                </Link>
              </Row>
            ) : null}
            <Row label={t("auditDetailDetails")}>
              {split.rest.length === 0
                ? "—"
                : split.rest.map((f) => (
                    <span key={f.key} className="block">
                      <span className="text-text-secondary">{f.key === "rows" ? t("auditFieldRows") : f.key}:</span> {f.value}
                    </span>
                  ))}
            </Row>
          </dl>
          {split.diffs.length > 0 ? (
            <section className="flex flex-col gap-[8px]">
              <h3 className="text-body font-semibold">{t("auditDetailDiff")}</h3>
              <div className="divide-y divide-border rounded-card border border-border">
                {split.diffs.map((x) => (
                  <div key={x.field} className="flex flex-wrap items-center gap-[8px] px-[12px] py-[8px] text-body">
                    <span className="w-[120px] shrink-0 text-text-secondary">{x.field || t("auditDetailDiffValue")}</span>
                    <span className="break-all">{x.before}</span>
                    <ArrowRight size={16} strokeWidth={1.5} aria-hidden className="text-text-secondary" />
                    <span className="font-semibold break-all">{x.after}</span>
                  </div>
                ))}
              </div>
            </section>
          ) : null}
          {split.reason ? (
            <section className="flex flex-col gap-[4px]">
              <h3 className="text-body font-semibold">{t("auditDetailReason")}</h3>
              <p className="text-body break-words">{split.reason}</p>
            </section>
          ) : null}
          <div className="flex flex-wrap items-center justify-between gap-[8px] border-t border-border pt-[12px] text-caption text-text-secondary">
            <span>
              {t("auditDetailId")} <span className="font-mono text-mono text-text-primary">#{row.id}</span>
            </span>
            {row.intact ? (
              <Badge tone="success" icon={ShieldCheck}>
                {t("auditIntact")}
              </Badge>
            ) : (
              <Badge tone="danger" icon={ShieldAlert}>
                {t("auditTampered")}
              </Badge>
            )}
          </div>
        </div>
      )}
    </Drawer>
  );
}
