"use client";

import { KeyRound } from "lucide-react";
import { useTranslations } from "next-intl";
import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Modal } from "@/components/ui/modal";
import { TextField } from "@/components/ui/text-field";
import { ApiError } from "@/lib/api/client";
import { BACKUP_LEFT_STORAGE, BACKUP_LOW, normalizeCode, usePlatformLogout, usePlatformMe, useRegenerateBackupCodes } from "./api";
import { Secret } from "./new-company-modal";

/** Faollikda serverga «tirikman» belgisi koʻpi bilan shuncha vaqtda bir marta (server seansni 30 daqiqa harakatsizlikda yopadi). */
const PING_MS = 5 * 60_000;
const WARN_BEFORE_MS = 60_000;

/** Qolgan vaqt «0:58» koʻrinishida. */
export function formatCountdown(ms: number): string {
  const s = Math.max(0, Math.ceil(ms / 1000));
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, "0")}`;
}

function readUsedLeft(): number | null {
  try {
    const v = typeof window === "undefined" ? null : sessionStorage.getItem(BACKUP_LEFT_STORAGE);
    if (v === null) return null;
    sessionStorage.removeItem(BACKUP_LEFT_STORAGE);
    return Number(v);
  } catch {
    return null; // sessionStorage yoʻq — ogohlantirish faqat kodlar kam qolganda
  }
}

/**
 * SA1-3/4: super admin seansi — 30 daqiqa harakatsizlikdan 1 daqiqa oldin ogohlantirish (vaqt sanagich), soʻng chiqish;
 * zaxira kod bilan kirilgan boʻlsa yoki kodlar kam qolsa — ogohlantirish va yangi kodlar yaratish.
 * Taymer brauzerda (sichqoncha/klaviatura faolligi); server soʻrovi faqat faollikda va 5 daqiqada bir martadan koʻp emas.
 */
export function PlatformSessionGuard() {
  const t = useTranslations("platform");
  const router = useRouter();
  const me = usePlatformMe();
  const logout = usePlatformLogout();
  const idleMs = (me.data?.idleMinutes ?? 30) * 60_000;
  // vaqtlar holatda (ref emas): oxirgi faollik, oxirgi server soʻrovi, joriy vaqt (soniyada bir yangilanadi)
  const [lastActive, setLastActive] = useState(() => Date.now());
  const [lastPing, setLastPing] = useState(() => Date.now());
  const [now, setNow] = useState(() => Date.now());
  // zaxira kod bilan kirilgan boʻlsa — login sahifasi qoldirgan belgi (mijoz tomonida, router.replace dan keyin)
  const [usedLeft, setUsedLeft] = useState<number | null>(readUsedLeft);
  const [regenOpen, setRegenOpen] = useState(false);

  const remaining = idleMs - (now - lastActive);
  const warning = remaining <= WARN_BEFORE_MS;
  const expired = remaining <= 0;

  useEffect(() => {
    function active() {
      if (warning) return; // ogohlantirish ochiq — faqat tugma bilan davom etadi
      const n = Date.now();
      setLastActive(n);
      if (n - lastPing > PING_MS) {
        setLastPing(n);
        void me.refetch();
      }
    }
    const events = ["pointerdown", "keydown", "wheel", "touchstart"] as const;
    events.forEach((e) => window.addEventListener(e, active, { passive: true }));
    const timer = window.setInterval(() => setNow(Date.now()), 1000);
    return () => {
      events.forEach((e) => window.removeEventListener(e, active));
      window.clearInterval(timer);
    };
  }, [warning, lastPing, me]);

  useEffect(() => {
    if (expired) {
      logout.mutate(undefined, { onSettled: () => router.replace("/admin/login") });
    }
    // logout/router — barqaror; faqat vaqt tugaganda bir marta
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [expired]);

  function keepWorking() {
    const n = Date.now();
    setLastActive(n);
    setLastPing(n);
    setNow(n);
    void me.refetch();
  }

  const left = me.data?.backupCodesLeft;
  const low = left !== undefined && left <= BACKUP_LOW;

  return (
    <>
      {usedLeft !== null || low ? (
        <div className="mx-auto w-full max-w-[1280px] px-[24px] pt-[16px]">
          <Alert
            tone="warning"
            title={usedLeft !== null ? t("backupUsedTitle") : t("backupLowTitle")}
            action={
              <Button variant="secondary" size="sm" icon={KeyRound} onClick={() => setRegenOpen(true)}>
                {t("regenerate")}
              </Button>
            }
          >
            {usedLeft !== null ? t("backupUsedText", { count: usedLeft }) : t("backupLowText", { count: left ?? 0 })}
          </Alert>
        </div>
      ) : null}
      <Modal
        open={warning && !expired}
        onClose={keepWorking}
        title={`${t("idleTitle")} · ${formatCountdown(remaining)}`}
        size="sm"
        primaryAction={{ label: t("idleContinue"), onClick: keepWorking }}
        secondaryAction={{
          label: t("logout"),
          onClick: () => logout.mutate(undefined, { onSettled: () => router.replace("/admin/login") }),
        }}
      >
        <p className="text-body text-text-secondary">{t("idleText")}</p>
      </Modal>
      <RegenerateModal
        open={regenOpen}
        onClose={() => {
          setRegenOpen(false);
        }}
        onDone={() => setUsedLeft(null)}
      />
    </>
  );
}

function RegenerateModal({ open, onClose, onDone }: { open: boolean; onClose: () => void; onDone: () => void }) {
  const t = useTranslations("platform");
  const regen = useRegenerateBackupCodes();
  const [code, setCode] = useState("");
  const [codes, setCodes] = useState<string[] | null>(null);
  const [error, setError] = useState<string | null>(null);

  function close() {
    setCode("");
    setCodes(null);
    setError(null);
    regen.reset();
    onClose();
  }

  if (codes) {
    return (
      <Modal
        open={open}
        onClose={close}
        title={t("backupCodesTitle")}
        size="md"
        primaryAction={{ label: t("done"), onClick: close }}
        hideSecondary
      >
        <div className="flex flex-col gap-[16px]">
          <Alert tone="warning" title={t("backupCodesText")} />
          <Secret label={t("backupCodesTitle")} value={codes.join("  ")} copyLabel={t("copy")} copiedLabel={t("copied")} />
        </div>
      </Modal>
    );
  }

  return (
    <Modal
      open={open}
      onClose={close}
      title={t("regenerate")}
      size="sm"
      primaryAction={{
        label: t("regenerate"),
        loading: regen.isPending,
        onClick: () => {
          if (code.length !== 6) {
            setError(t("codeInvalid"));
            return;
          }
          setError(null);
          regen.mutate(code, {
            onSuccess: (r) => {
              setCodes(r.codes);
              onDone();
            },
            onError: (e) => {
              setCode("");
              setError(e instanceof ApiError ? e.message : t("codeInvalid"));
            },
          });
        },
      }}
      secondaryAction={{ label: t("back"), onClick: close }}
    >
      <div className="flex flex-col gap-[12px]">
        <p className="text-body text-text-secondary">{t("regenerateText")}</p>
        <TextField
          label={t("code")}
          value={code}
          onChange={(v) => setCode(normalizeCode(v))}
          inputMode="numeric"
          autoComplete="one-time-code"
          error={error ?? undefined}
          slashFocus={false}
          autoFocus
        />
      </div>
    </Modal>
  );
}
