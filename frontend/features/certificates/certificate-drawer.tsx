"use client";

import { useQuery } from "@tanstack/react-query";
import { Download, ExternalLink, FileBadge, FileText, Image as ImageIcon, Upload } from "lucide-react";
import { useTranslations } from "next-intl";
import type { ReactNode } from "react";
import { Button } from "@/components/ui/button";
import { Drawer } from "@/components/ui/drawer";
import { Icon } from "@/components/ui/icon";
import { EmptyState, ErrorState, Skeleton } from "@/components/ui/system-states";
import { api, unwrap } from "@/lib/api/client";
import { formatDateTime } from "@/lib/format";
import { dayText, fileHref, sizeText, type CertInfo, type CertRow } from "./model";
import { CertBadge } from "./status-badge";
import { FileLink } from "@/components/ui/file-link";

/** Telefonda bosish maydoni 44 px. */
const linkCls = "inline-flex min-h-[44px] items-center gap-1 text-link hover:underline sm:min-h-0";

function Fact({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div className="min-w-0">
      <dt className="text-caption text-text-secondary">{label}</dt>
      <dd className="mt-0.5 break-words">{children}</dd>
    </div>
  );
}

function FileLine({ cert }: { cert: CertInfo }) {
  const t = useTranslations("certificates.card");
  return (
    <div className="flex flex-wrap items-center gap-x-3 gap-y-2 rounded-card border border-border px-3 py-2">
      <Icon icon={cert.contentType === "application/pdf" ? FileText : ImageIcon} className="shrink-0 text-text-secondary" />
      <span className="min-w-0 flex-1 basis-40 truncate" title={cert.fileName}>
        {cert.fileName} <span className="text-caption text-text-secondary">{sizeText(cert.sizeBytes)}</span>
      </span>
      <FileLink href={fileHref(cert.id)} className={linkCls}>
        <ExternalLink size={14} strokeWidth={1.5} aria-hidden />
        {t("open")}
      </FileLink>
      <FileLink href={fileHref(cert.id, true)} download className={linkCls}>
        <Download size={14} strokeWidth={1.5} aria-hidden />
        {t("download")}
      </FileLink>
    </div>
  );
}

/** Partiyaning amaldagi sertifikati, fayli va oldingilari (tarix oʻchmaydi). */
export function CertificateDrawer({
  batchId,
  canManage,
  onClose,
  onUpload,
}: {
  batchId: number;
  canManage: boolean;
  onClose: () => void;
  onUpload: (row: CertRow) => void;
}) {
  const t = useTranslations("certificates");
  const card = useQuery({
    queryKey: ["certificates", "card", batchId],
    queryFn: () => unwrap(api.GET("/api/certificates/batches/{batchId}", { params: { path: { batchId } } })),
  });
  const row = card.data?.row;
  const cert = row?.certificate;

  return (
    <Drawer
      open
      size="lg"
      onClose={onClose}
      kind={t("card.kind")}
      title={row?.productName ?? t("title")}
      subtitle={row?.batchNumber}
      status={row ? <CertBadge row={row} /> : undefined}
      actions={
        canManage && row ? (
          <Button icon={Upload} onClick={() => onUpload(row)}>
            {cert ? t("card.replace") : t("upload")}
          </Button>
        ) : undefined
      }
    >
      {card.isError ? (
        <ErrorState error={card.error} onRetry={() => void card.refetch()} />
      ) : !card.data ? (
        <div className="flex flex-col gap-3" aria-busy>
          <Skeleton className="h-12" />
          <Skeleton className="h-12" />
          <Skeleton className="h-24" />
        </div>
      ) : !cert ? (
        <EmptyState icon={FileBadge} title={t("card.none")} description={t("card.noneText")} />
      ) : (
        <div className="flex flex-col gap-6">
          <dl className="grid gap-4 sm:grid-cols-2">
            <Fact label={t("card.number")}>{cert.number}</Fact>
            <Fact label={t("card.issuer")}>{cert.issuer}</Fact>
            <Fact label={t("card.issued")}>{dayText(cert.issuedOn)}</Fact>
            <Fact label={t("card.valid")}>{dayText(cert.validUntil)}</Fact>
            <Fact label={t("card.batches")}>{card.data.batches.join(", ")}</Fact>
            <Fact label={t("card.uploaded")}>
              {cert.uploadedBy}
              <span className="block text-caption text-text-secondary">{formatDateTime(new Date(cert.uploadedAt))}</span>
            </Fact>
          </dl>
          <section>
            <h3 className="mb-2 text-body font-semibold">{t("card.file")}</h3>
            <FileLine cert={cert} />
          </section>
          <section>
            <h3 className="mb-2 text-body font-semibold">{t("card.history")}</h3>
            {card.data.history.length === 0 ? (
              <p className="text-text-secondary">{t("card.historyEmpty")}</p>
            ) : (
              <ol className="flex flex-col gap-4">
                {card.data.history.map((h) => (
                  <li key={`${h.certificate.id}-${h.replacedAt}`} className="flex flex-col gap-1.5">
                    <div className="flex flex-wrap items-baseline justify-between gap-x-3">
                      <span className="font-medium">{t("number", { number: h.certificate.number })}</span>
                      <span className="text-caption text-text-secondary">
                        {t("card.period", { from: dayText(h.certificate.issuedOn), to: dayText(h.certificate.validUntil) })}
                      </span>
                    </div>
                    <p className="text-caption text-text-secondary">{h.certificate.issuer}</p>
                    <FileLine cert={h.certificate} />
                    <p className="text-caption text-text-secondary">
                      {t("card.replaced", { who: h.replacedBy, at: formatDateTime(new Date(h.replacedAt)) })}
                    </p>
                  </li>
                ))}
              </ol>
            )}
          </section>
        </div>
      )}
    </Drawer>
  );
}
