"use client";

import { Copy, Download, KeyRound, Lock, Mail, User } from "lucide-react";
import { useTranslations } from "next-intl";
import { useRouter } from "next/navigation";
import QRCode from "qrcode";
import { useEffect, useState, type FormEvent, type ReactNode } from "react";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { AuthInput } from "@/features/auth/auth-input";
import {
  BACKUP_LEFT_STORAGE,
  credentialsOutcome,
  isBackupCode,
  normalizeBackupCode,
  normalizeCode,
  useConfirmTotp,
  useForgotPassword,
  usePlatformLogin,
  type PlatformLoginResult,
} from "@/features/platform/api";
import { ApiError } from "@/lib/api/client";

export type Step =
  | { kind: "credentials" }
  | { kind: "otp" }
  | { kind: "setup"; uri: string; secret: string }
  | { kind: "codes"; codes: string[] }
  | { kind: "forgot"; sent: boolean };

function errorText(e: unknown, fallback: string): string {
  return e instanceof ApiError ? e.message : fallback;
}

/** QR kod SVG’si: modullar matn rangida (token orqali, HEX yozilmaydi), fon shaffof. */
function useQrSvg(uri: string | null): string | null {
  const [svg, setSvg] = useState<string | null>(null);
  useEffect(() => {
    if (!uri) return;
    let alive = true;
    void QRCode.toString(uri, { type: "svg", margin: 1, errorCorrectionLevel: "M" }).then((s) => {
      if (alive) setSvg(s.replace(/#000000/g, "currentColor").replace(/#ffffff/g, "transparent"));
    });
    return () => {
      alive = false;
    };
  }, [uri]);
  return uri ? svg : null;
}

/**
 * Super admin kirishi (design/superadmin «Kirish va 2FA»): login + parol → telefon ilovasi kodi.
 * Birinchi marta (ilova ulanmagan) — QR va qoʻlda kalit, ilova kodi bilan tasdiqlash.
 * Backend bitta soʻrovda login+parol+kodni tekshiradi: kodsiz soʻrov `platform.codeWrong` qaytarsa — parol toʻgʻri, kod bosqichiga oʻtamiz.
 */
export function PlatformLogin({ initial }: { initial?: Step } = {}) {
  const t = useTranslations("platform");
  const router = useRouter();
  const login = usePlatformLogin();
  const confirm = useConfirmTotp();
  const forgot = useForgotPassword();
  const [step, setStep] = useState<Step>(initial ?? { kind: "credentials" });
  const [backup, setBackup] = useState(false);
  const [saved, setSaved] = useState(false);
  const [email, setEmail] = useState("");
  const [form, setForm] = useState({ login: "", password: "" });
  const [shown, setShown] = useState(false);
  const [code, setCode] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [copied, setCopied] = useState(false);
  const qr = useQrSvg(step.kind === "setup" ? step.uri : null);

  function done(r?: PlatformLoginResult) {
    // SA1-3: ilova endi ulangan — zaxira kodlar bir marta koʻrsatiladi (saqlash majburiy)
    if (r?.backupCodes && r.backupCodes.length > 0) {
      setCopied(false);
      setStep({ kind: "codes", codes: r.backupCodes });
      return;
    }
    if (r?.backupCodesLeft != null) {
      try {
        sessionStorage.setItem(BACKUP_LEFT_STORAGE, String(r.backupCodesLeft));
      } catch {
        // saqlab boʻlmasa — ogohlantirish faqat kam qolganda (me.backupCodesLeft) koʻrinadi
      }
    }
    router.replace("/admin");
  }

  function submitCredentials(e: FormEvent) {
    e.preventDefault();
    if (!form.login.trim() || !form.password) {
      setError(t("required"));
      return;
    }
    setError(null);
    login.mutate(
      { login: form.login.trim(), password: form.password },
      {
        onSuccess: (r) => {
          if (credentialsOutcome(r) === "setup" && r.otpauthUri && r.secret)
            setStep({ kind: "setup", uri: r.otpauthUri, secret: r.secret });
          else if (credentialsOutcome(r) === "done") done(r);
          else setError(t("required"));
        },
        onError: (err) => {
          if (credentialsOutcome(undefined, err) === "otp") {
            setStep({ kind: "otp" });
            return;
          }
          setForm((f) => ({ ...f, password: "" }));
          setError(errorText(err, t("required")));
        },
      },
    );
  }

  function submitCode(e: FormEvent) {
    e.preventDefault();
    if (backup && step.kind === "otp" ? !isBackupCode(code) : code.length !== 6) {
      setError(backup ? t("backupInvalid") : t("codeInvalid"));
      return;
    }
    setError(null);
    const onError = (err: unknown) => {
      setCode("");
      setError(errorText(err, t("codeInvalid")));
    };
    if (step.kind === "setup") confirm.mutate(code, { onSuccess: (r) => done(r), onError });
    else login.mutate({ login: form.login.trim(), password: form.password, code }, { onSuccess: (r) => done(r), onError });
  }

  function submitForgot(e: FormEvent) {
    e.preventDefault();
    if (!/^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(email.trim())) {
      setError(t("emailInvalid"));
      return;
    }
    setError(null);
    forgot.mutate(email.trim(), {
      onSuccess: () => setStep({ kind: "forgot", sent: true }),
      onError: (err) => setError(errorText(err, t("emailInvalid"))),
    });
  }

  function downloadCodes(codes: string[]) {
    const blob = new Blob([`100+ · ${t("backupCodesTitle")}\n\n${codes.join("\n")}\n`], { type: "text/plain;charset=utf-8" });
    const a = document.createElement("a");
    a.href = URL.createObjectURL(blob);
    a.download = "100plus-zaxira-kodlar.txt";
    a.click();
    URL.revokeObjectURL(a.href);
  }

  function restart() {
    setBackup(false);
    setStep({ kind: "credentials" });
    setForm({ login: "", password: "" });
    setCode("");
    setError(null);
  }

  const codeField =
    backup && step.kind === "otp" ? (
      <AuthInput
        id="platform-backup"
        label={t("backupCode")}
        icon={KeyRound}
        value={code}
        onChange={(v) => setCode(normalizeBackupCode(v))}
        autoComplete="one-time-code"
        autoFocus
        maxLength={9}
        placeholder="XXXX-XXXX"
        hint={t("backupHint")}
      />
    ) : (
      <AuthInput
        id="platform-code"
        label={t("code")}
        icon={KeyRound}
        value={code}
        onChange={(v) => setCode(normalizeCode(v))}
        inputMode="numeric"
        autoComplete="one-time-code"
        autoFocus
        maxLength={6}
        hint={t("otpHint")}
      />
    );

  return (
    <div className="w-full max-w-[440px] rounded-card border border-border bg-surface p-[32px] shadow-sm">
      {step.kind === "credentials" ? (
        <form onSubmit={submitCredentials} noValidate className="flex flex-col gap-[20px]">
          <h1 className="text-page-title">{t("loginTitle")}</h1>
          {error ? <Alert tone="danger" title={error} /> : null}
          <AuthInput
            id="platform-login"
            label={t("login")}
            icon={User}
            value={form.login}
            onChange={(v) => setForm((f) => ({ ...f, login: v }))}
            placeholder={t("loginPh")}
            autoComplete="username"
            autoFocus
          />
          <AuthInput
            id="platform-password"
            label={t("password")}
            icon={Lock}
            password
            shown={shown}
            onToggleShown={() => setShown((s) => !s)}
            large={{ show: t("show"), hide: t("hide") }}
            value={form.password}
            onChange={(v) => setForm((f) => ({ ...f, password: v }))}
            placeholder={t("passwordPh")}
            autoComplete="current-password"
          />
          <Button type="submit" size="lg" loading={login.isPending} className="w-full">
            {t("signIn")}
          </Button>
          <Button
            type="button"
            variant="tertiary"
            className="self-center"
            onClick={() => {
              setError(null);
              setEmail(form.login.includes("@") ? form.login.trim() : "");
              setStep({ kind: "forgot", sent: false });
            }}
          >
            {t("forgot")}
          </Button>
        </form>
      ) : step.kind === "otp" ? (
        <form onSubmit={submitCode} noValidate className="flex flex-col gap-[20px]">
          <div className="flex flex-col gap-[6px]">
            <h1 className="text-page-title">{t("otpTitle")}</h1>
            <p className="text-body text-text-secondary">{t("otpSub", { login: form.login.trim() })}</p>
          </div>
          {error ? <Alert tone="danger" title={error} /> : null}
          {codeField}
          <Button type="submit" size="lg" loading={login.isPending} className="w-full">
            {t("confirm")}
          </Button>
          <Button
            type="button"
            variant="tertiary"
            onClick={() => {
              setBackup((b) => !b);
              setCode("");
              setError(null);
            }}
            className="self-center"
          >
            {backup ? t("otpLogin") : t("backupLogin")}
          </Button>
          <Button type="button" variant="tertiary" onClick={restart} className="self-center">
            {t("otherAccount")}
          </Button>
        </form>
      ) : step.kind === "codes" ? (
        <div className="flex flex-col gap-[20px]">
          <div className="flex flex-col gap-[6px]">
            <h1 className="text-page-title">{t("backupCodesTitle")}</h1>
            <p className="text-body text-text-secondary">{t("backupCodesText")}</p>
          </div>
          <ul className="grid grid-cols-2 gap-[8px]" aria-label={t("backupCodesTitle")}>
            {step.codes.map((c) => (
              <li key={c} className="rounded-card bg-table-header px-[12px] py-[8px] text-center font-mono text-mono">
                {c}
              </li>
            ))}
          </ul>
          <div className="flex gap-[8px]">
            <Button
              type="button"
              variant="secondary"
              size="sm"
              icon={Copy}
              onClick={() => {
                void navigator.clipboard?.writeText(step.codes.join("\n")).then(() => setCopied(true));
              }}
            >
              {copied ? t("copied") : t("copy")}
            </Button>
            <Button type="button" variant="secondary" size="sm" icon={Download} onClick={() => downloadCodes(step.codes)}>
              {t("download")}
            </Button>
          </div>
          <label className="flex items-center gap-[8px] text-body">
            <input type="checkbox" checked={saved} onChange={(e) => setSaved(e.target.checked)} className="size-[18px] accent-primary" />
            {t("backupSaved")}
          </label>
          <Button type="button" size="lg" className="w-full" disabled={!saved} onClick={() => router.replace("/admin")}>
            {t("continue")}
          </Button>
        </div>
      ) : step.kind === "forgot" ? (
        <form onSubmit={submitForgot} noValidate className="flex flex-col gap-[20px]">
          <div className="flex flex-col gap-[6px]">
            <h1 className="text-page-title">{t("forgotTitle")}</h1>
            <p className="text-body text-text-secondary">{t("forgotText")}</p>
          </div>
          {error ? <Alert tone="danger" title={error} /> : null}
          {step.sent ? (
            <Alert tone="success" title={t("forgotDone")} />
          ) : (
            <>
              <AuthInput
                id="platform-forgot"
                label={t("email")}
                icon={Mail}
                value={email}
                onChange={setEmail}
                placeholder={t("emailPh")}
                autoComplete="email"
                inputMode="email"
                autoFocus
              />
              <Button type="submit" size="lg" loading={forgot.isPending} className="w-full">
                {t("forgotSend")}
              </Button>
            </>
          )}
          <Button type="button" variant="tertiary" onClick={restart} className="self-center">
            {t("toLogin")}
          </Button>
        </form>
      ) : (
        <form onSubmit={submitCode} noValidate className="flex flex-col gap-[20px]">
          <div className="flex flex-col gap-[6px]">
            <h1 className="text-page-title">{t("setupTitle")}</h1>
            <p className="text-body text-text-secondary">{t("setupSub")}</p>
          </div>
          {error ? <Alert tone="danger" title={error} /> : null}
          <ol className="flex flex-col gap-[16px] text-body">
            <SetupStep n={1}>{t("setupStep1")}</SetupStep>
            <SetupStep n={2}>
              <span>{t("setupStep2")}</span>
              <div
                role="img"
                aria-label={t("qrAlt")}
                className="mt-[10px] size-[168px] rounded-card border border-border bg-surface p-[8px] text-text-primary [&_svg]:size-full"
                // SVG — qrcode kutubxonasi yasagan (foydalanuvchi matni emas)
                dangerouslySetInnerHTML={qr ? { __html: qr } : undefined}
              />
              <p className="mt-[10px] text-table text-text-secondary">{t("manualKey")}</p>
              <div className="mt-[6px] flex items-center gap-[8px]">
                <code className="rounded-card bg-table-header px-[10px] py-[6px] font-mono text-mono break-all">{step.secret}</code>
                <Button
                  type="button"
                  variant="secondary"
                  size="sm"
                  icon={Copy}
                  onClick={() => {
                    void navigator.clipboard?.writeText(step.secret).then(() => setCopied(true));
                  }}
                >
                  {copied ? t("copied") : t("copy")}
                </Button>
              </div>
            </SetupStep>
            <SetupStep n={3}>
              <span className="mb-[10px] block">{t("setupStep3")}</span>
              {codeField}
            </SetupStep>
          </ol>
          <Button type="submit" size="lg" loading={confirm.isPending} className="w-full">
            {t("confirm")}
          </Button>
        </form>
      )}
    </div>
  );
}

function SetupStep({ n, children }: { n: number; children: ReactNode }) {
  return (
    <li className="flex gap-[12px]">
      <span className="flex size-[28px] shrink-0 items-center justify-center rounded-full bg-primary-soft text-table font-semibold text-link">
        {n}
      </span>
      <div className="min-w-0 flex-1 pt-[3px]">{children}</div>
    </li>
  );
}
