"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { FileDown } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState, type ReactNode } from "react";
import { Icon } from "@/components/ui/icon";
import { Modal } from "@/components/ui/modal";
import { toast } from "@/components/ui/toast";
import { ensureCsrf } from "@/features/auth/session";
import {
  LEGAL_PENDING_KEY,
  isoDate,
  laterIds,
  legalPdfUrl,
  nextPending,
  rememberLater,
  type PendingLegal,
} from "@/features/platform/legal";
import { ApiError, api, unwrap } from "@/lib/api/client";
import { FileLink } from "@/components/ui/file-link";

/** Qabul oynasini koʻradigan administrator — Direktor va Bosh administrator (`settings.security`, server ham shuni tekshiradi). */
export const LEGAL_ADMIN_PERMISSION = "settings.security";

/**
 * SA6-6: yangi hujjat versiyasini qabul qilish oynasi (dizayn «Sozlamalar 12b» J, J2). Faqat administratorga; kuchga kirgunicha
 * «Keyinroq» (shu seansda), kuchga kirgach — qabul qilmaguncha ERP’da ishlay olmaydi. Versiya boʻlmasa (standart) — hech narsa chiqmaydi.
 */
export function LegalGate({ admin, fullName, children }: { admin: boolean; fullName: string; children: ReactNode }) {
  const pending = useQuery({
    queryKey: LEGAL_PENDING_KEY,
    queryFn: () => unwrap(api.GET("/api/legal/pending")),
    enabled: admin,
    staleTime: 10 * 60_000,
    retry: false,
  });
  // Ataylab «fail-open»: /api/legal/pending xato bersa oyna chiqmaydi va ERP ishlayveradi — bloklash hozircha faqat shu veb-oynada,
  // server tomonidagi soʻrov filtri yoʻq (egasi qarori, docs/v2/SA6-reja.md → SA6-6b). Xatoda bloklash kerak boʻlsa — shu yerda.
  const [later, setLater] = useState<number[]>(() => laterIds());
  const doc = admin ? nextPending(pending.data, later) : null;
  return (
    <>
      {/* Oʻram doim bir xil — blocking almashganda children qayta mount boʻlmasin (forma holati yoʻqolmasin) */}
      <div className="contents" aria-hidden={doc?.blocking || undefined}>
        {children}
      </div>
      {doc ? (
        <LegalModal
          key={doc.id}
          doc={doc}
          fullName={fullName}
          onLater={() => {
            rememberLater(doc.id);
            setLater((l) => [...l, doc.id]);
          }}
        />
      ) : null}
    </>
  );
}

function LegalModal({ doc, fullName, onLater }: { doc: PendingLegal; fullName: string; onLater: () => void }) {
  const t = useTranslations("legal");
  const qc = useQueryClient();
  const [full, setFull] = useState(false);
  const accept = useMutation({
    mutationFn: async () => {
      await ensureCsrf();
      await unwrap(api.POST("/api/legal/{id}/accept", { params: { path: { id: doc.id } } }));
    },
    onSuccess: () => {
      toast({ tone: "success", title: t("accepted") });
      void qc.invalidateQueries({ queryKey: LEGAL_PENDING_KEY });
    },
    onError: (e) => toast({ tone: "danger", title: e instanceof ApiError ? e.message : t("acceptError") }),
  });
  return (
    <Modal
      open
      onClose={doc.blocking ? () => {} : onLater}
      size="md"
      title={t("title", { doc: t(`kind_${doc.kind}`), v: doc.version })}
      primaryAction={{ label: t("accept"), onClick: () => accept.mutate(), loading: accept.isPending }}
      secondaryAction={doc.blocking ? undefined : { label: t("later"), onClick: onLater }}
      hideSecondary={doc.blocking}
      closable={!doc.blocking}
    >
      <div data-testid="legal-modal" className="flex flex-col gap-[12px]">
        <p className="text-table text-text-secondary">
          {t(doc.blocking ? "effectiveSince" : "effectiveFrom")}{" "}
          <span className="font-mono text-text-primary">{isoDate(doc.effectiveOn)}</span> · {t("admin", { name: fullName })}
        </p>
        {doc.changes.length > 0 ? (
          <div className="flex flex-col gap-[4px]">
            <p className="text-body font-semibold">{t("changes")}</p>
            <ul className="flex list-disc flex-col gap-[4px] pl-[20px] text-body">
              {doc.changes.map((c, i) => (
                <li key={i}>{c}</li>
              ))}
            </ul>
          </div>
        ) : null}
        <div className="flex flex-wrap items-center gap-x-[16px] gap-y-[4px]">
          <button
            type="button"
            className="w-fit text-body text-link underline-offset-2 hover:underline"
            onClick={() => setFull((f) => !f)}
            aria-expanded={full}
          >
            {t(full ? "hideText" : "openText")}
          </button>
          {/* SA6-6b: toʻliq matn PDF (foydalanuvchi tilida) */}
          <FileLink
            href={legalPdfUrl(doc.id)}
            className="inline-flex items-center gap-[4px] text-body text-link underline-offset-2 hover:underline"
          >
            <Icon icon={FileDown} size={16} />
            {t("pdf")}
          </FileLink>
        </div>
        {full ? (
          <div className="max-h-[320px] overflow-y-auto rounded-control border border-border bg-background p-[12px] text-table whitespace-pre-wrap">
            {doc.body}
          </div>
        ) : null}
        <p className="text-table text-text-secondary">{t(doc.blocking ? "blockingNote" : "note")}</p>
      </div>
    </Modal>
  );
}
