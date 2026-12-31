"use client";

import { useQueryClient } from "@tanstack/react-query";
import { CircleAlert } from "lucide-react";
import { useTranslations } from "next-intl";
import Link from "next/link";
import { useEffect, useRef, useState } from "react";
import { Icon } from "@/components/ui/icon";
import { Spinner } from "@/components/ui/spinner";
import { ensureCsrf } from "@/features/auth/session";
import { ApiError, api, unwrap } from "@/lib/api/client";
import { resetShell } from "@/lib/api/shell";
import { tokenFromHash } from "./support-session";

/**
 * Token URL fragmentidan oʻqiladi va darhol manzildan oʻchiriladi (tarixda qolmasin), soʻng serverda seansga almashtiriladi.
 * Muvaffaqiyat — ERP bosh sahifasi (yuqorida doimiy chiziq bilan).
 */
export function SupportSessionRedeem() {
  const t = useTranslations("supportAccess");
  const qc = useQueryClient();
  const started = useRef(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    if (started.current) return;
    started.current = true;
    const token = tokenFromHash(window.location.hash);
    window.history.replaceState(null, "", window.location.pathname);
    if (!token) {
      // eslint-disable-next-line react-hooks/set-state-in-effect -- bir martalik oʻqish, tashqi manba (URL)
      setError(t("redeemNoToken"));
      return;
    }
    void (async () => {
      try {
        await ensureCsrf();
        await unwrap(api.POST("/api/auth/support-session", { body: { token } }));
        resetShell();
        qc.clear();
        window.location.replace("/");
      } catch (e) {
        setError(e instanceof ApiError ? e.message : t("redeemNoToken"));
      }
    })();
  }, [qc, t]);

  return (
    <div className="flex w-full max-w-[420px] flex-col gap-4" aria-live="polite">
      <h1 className="text-page-title">{t("redeemTitle")}</h1>
      {error ? (
        <div role="alert" className="flex flex-col gap-3 rounded-card border border-border bg-danger-bg p-4">
          <p className="flex items-center gap-2 text-body font-semibold text-danger">
            <Icon icon={CircleAlert} size={16} />
            {t("redeemFailedTitle")}
          </p>
          <p className="text-body">{error}</p>
          <Link href="/login" className="text-body font-medium text-link">
            {t("redeemToLogin")}
          </Link>
        </div>
      ) : (
        <p className="flex items-center gap-2 text-body text-text-secondary">
          <Spinner />
          {t("redeemProgress")}
        </p>
      )}
    </div>
  );
}
