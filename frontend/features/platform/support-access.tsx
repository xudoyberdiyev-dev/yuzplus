"use client";

import { useMutation, useQuery } from "@tanstack/react-query";
import { LogIn } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Modal } from "@/components/ui/modal";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { ensureCsrf } from "@/features/auth/session";
import { supportSessionUrl } from "@/features/support-access/support-session";
import { ApiError, api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { formatDateTime, formatQuantity, formatTime } from "@/lib/format";

export type PlatformSupportAccess = components["schemas"]["PlatformSupportAccess"];

/** Token muddati (daqiqa) — server bilan bir xil (P27: 2 daqiqa). */
const TOKEN_MINUTES = 2;

export function usePlatformSupportAccess(companyId: number, enabled: boolean) {
  return useQuery({
    queryKey: ["platform", "support-access", companyId],
    queryFn: () => unwrap(api.GET("/api/platform/companies/{id}/support-access", { params: { path: { id: companyId } } })),
    enabled,
    refetchInterval: 60_000,
  });
}

/**
 * SA5-2: kompaniya kartasi sarlavhasida «Kompaniya nomidan kirish» — faqat kompaniya bergan faol ruxsat davomida (`impersonate.view`).
 * Sabab majburiy, murojaat raqami ixtiyoriy; javob — bir martalik havola (yashirin oynada ochish tavsiya etiladi: bitta brauzer sessiyasida
 * platforma va kompaniya kirishi birga boʻlmaydi).
 */
export function SupportAccessButton({ companyId }: { companyId: number }) {
  const t = useTranslations("supportAccess");
  const state = usePlatformSupportAccess(companyId, true);
  const [open, setOpen] = useState(false);
  const g = state.data?.grant;
  if (!g) return null;
  return (
    <>
      <Button variant="secondary" icon={LogIn} onClick={() => setOpen(true)} data-testid="support-access-start">
        {t("platformStart")}
      </Button>
      {open && state.data ? <SupportAccessDialog companyId={companyId} access={state.data} onClose={() => setOpen(false)} /> : null}
    </>
  );
}

export function SupportAccessDialog({
  companyId,
  access,
  onClose,
}: {
  companyId: number;
  access: PlatformSupportAccess;
  onClose: () => void;
}) {
  const t = useTranslations("supportAccess");
  const [reason, setReason] = useState("");
  const [ticket, setTicket] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [link, setLink] = useState<string | null>(null);
  const g = access.grant;
  const start = useMutation({
    mutationFn: async (body: { reason: string; ticketId?: number }) => {
      await ensureCsrf();
      return unwrap(api.POST("/api/platform/companies/{id}/support-access/session", { params: { path: { id: companyId } }, body }));
    },
    onSuccess: (r) => setLink(supportSessionUrl(window.location.origin, r.token)),
    onError: (e) => setError(e instanceof ApiError ? e.message : t("failed")),
  });

  function submit() {
    const why = reason.trim();
    const tk = ticket.trim();
    if (!why) {
      setError(t("platformReasonRequired"));
      return;
    }
    if (tk && !/^\d{1,12}$/.test(tk)) {
      setError(t("platformTicketInvalid"));
      return;
    }
    setError(null);
    start.mutate(tk ? { reason: why, ticketId: Number(tk) } : { reason: why });
  }

  if (link) {
    return (
      <Modal
        open
        onClose={onClose}
        title={t("platformLinkTitle")}
        size="sm"
        primaryAction={{
          label: t("platformCopy"),
          onClick: () => {
            void navigator.clipboard?.writeText(link).then(() => toast({ tone: "success", title: t("platformCopied") }));
          },
        }}
        secondaryAction={{ label: t("close"), onClick: onClose }}
      >
        <div className="flex flex-col gap-3">
          <p className="text-body text-text-secondary">{t("platformLinkText", { min: formatQuantity(TOKEN_MINUTES) })}</p>
          <code className="block break-all rounded-control border border-border bg-background px-3 py-2 font-mono text-caption">
            {link}
          </code>
          <a href={link} className="w-fit text-body font-medium text-link">
            {t("platformOpenHere")}
          </a>
        </div>
      </Modal>
    );
  }

  return (
    <Modal
      open
      onClose={onClose}
      title={t("platformDialogTitle")}
      size="sm"
      primaryAction={{ label: t("platformCreate"), onClick: submit, loading: start.isPending }}
      secondaryAction={{ label: t("close"), onClick: onClose }}
    >
      <div className="flex flex-col gap-4">
        {g ? (
          <p className="text-body text-text-secondary" data-testid="support-access-grant">
            {t("platformGrantInfo", { name: g.grantedByName, time: formatTime(new Date(g.expiresAt)) })}
          </p>
        ) : null}
        <p className="text-body">{t("platformDialogText", { time: g ? formatDateTime(new Date(g.expiresAt)) : "—" })}</p>
        {error ? <Alert tone="danger" title={error} /> : null}
        <TextField
          label={t("platformReason")}
          value={reason}
          onChange={setReason}
          placeholder={t("platformReasonPh")}
          required
          maxLength={500}
          slashFocus={false}
        />
        <TextField label={t("platformTicket")} value={ticket} onChange={setTicket} maxLength={12} slashFocus={false} />
      </div>
    </Modal>
  );
}
