"use client";

import { Lock, LockOpen } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Button } from "@/components/ui/button";
import { Consequences, Modal } from "@/components/ui/modal";
import { toast } from "@/components/ui/toast";
import { can } from "@/features/auth/can";
import { useMe } from "@/features/auth/session";
import { describeError } from "@/features/setup/form-error";
import { formatDate } from "@/lib/format";
import { OPENING_LOCK, useLockOpening, useOpeningLock } from "./api";

/** V5-3 (K2): «Yakunlash» — faqat Direktor; yakunlangach 🔒 holat (kim/qachon), tuzatish — inventarizatsiya hujjati. */
export function OpeningLockPanel({ branchId }: { branchId: number | null }) {
  const t = useTranslations("opening.lock");
  const me = useMe();
  const status = useOpeningLock(branchId);
  const lock = useLockOpening();
  const [confirm, setConfirm] = useState(false);
  if (branchId == null) return <p className="mb-4 text-sm text-text-secondary">{t("pickBranch")}</p>;
  const s = status.data;
  if (!s) return null;
  if (s.locked)
    return (
      <div
        className="mb-4 flex flex-wrap items-center gap-3 rounded-card border border-success bg-success-bg px-4 py-3"
        data-testid="opening-locked"
      >
        <span className="inline-flex items-center gap-1.5 font-semibold text-success">
          <Lock size={16} strokeWidth={1.5} aria-hidden />
          {t("locked", { date: s.lockedAt ? formatDate(new Date(s.lockedAt)) : "", who: s.lockedBy ?? "" })}
        </span>
        <span className="text-sm text-text-secondary">{t("lockedHint")}</span>
      </div>
    );
  return (
    <div className="mb-4 flex flex-wrap items-center justify-between gap-3 rounded-card border border-border bg-surface px-4 py-3">
      <span className="inline-flex items-center gap-1.5 text-text-secondary">
        <LockOpen size={16} strokeWidth={1.5} aria-hidden />
        {s.drafts > 0 ? t("openDrafts", { n: s.drafts }) : t("open")}
      </span>
      {can(me.data, OPENING_LOCK) ? (
        <Button variant="secondary" icon={Lock} onClick={() => setConfirm(true)} disabled={s.drafts > 0}>
          {t("action")}
        </Button>
      ) : null}
      <Modal
        open={confirm}
        onClose={() => setConfirm(false)}
        title={t("confirmTitle")}
        tone="danger"
        primaryAction={{
          label: t("action"),
          loading: lock.isPending,
          onClick: () =>
            lock.mutate(branchId, {
              onSuccess: () => {
                setConfirm(false);
                toast({ tone: "success", title: t("done") });
              },
              onError: (e) => toast({ tone: "danger", title: t("failed"), description: describeError(e).message ?? undefined }),
            }),
        }}
      >
        <Consequences items={[t("c1"), t("c2"), t("c3")]} />
      </Modal>
    </div>
  );
}
