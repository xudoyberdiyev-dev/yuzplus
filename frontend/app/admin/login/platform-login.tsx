"use client";

import { Copy, KeyRound, Lock, User } from "lucide-react";
import { useTranslations } from "next-intl";
import { useRouter } from "next/navigation";
import QRCode from "qrcode";
import { useEffect, useState, type FormEvent, type ReactNode } from "react";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { AuthInput } from "@/features/auth/auth-input";
import { credentialsOutcome, normalizeCode, useConfirmTotp, usePlatformLogin } from "@/features/platform/api";
import { ApiError } from "@/lib/api/client";

type Step = { kind: "credentials" } | { kind: "otp" } | { kind: "setup"; uri: string; secret: string };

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
export function PlatformLogin() {
  const t = useTranslations("platform");
  const router = useRouter();
  const login = usePlatformLogin();
  const confirm = useConfirmTotp();
  const [step, setStep] = useState<Step>({ kind: "credentials" });
  const [form, setForm] = useState({ login: "", password: "" });
  const [shown, setShown] = useState(false);
  const [code, setCode] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [copied, setCopied] = useState(false);
  const qr = useQrSvg(step.kind === "setup" ? step.uri : null);

  function done() {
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
          else if (credentialsOutcome(r) === "done") done();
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
    if (code.length !== 6) {
      setError(t("codeInvalid"));
      return;
    }
    setError(null);
    const onError = (err: unknown) => {
      setCode("");
      setError(errorText(err, t("codeInvalid")));
    };
    if (step.kind === "setup") confirm.mutate(code, { onSuccess: done, onError });
    else login.mutate({ login: form.login.trim(), password: form.password, code }, { onSuccess: done, onError });
  }

  function restart() {
    setStep({ kind: "credentials" });
    setForm({ login: "", password: "" });
    setCode("");
    setError(null);
  }

  const codeField = (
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
          <Button type="button" variant="tertiary" onClick={restart} className="self-center">
            {t("otherAccount")}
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
