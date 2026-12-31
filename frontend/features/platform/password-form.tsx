"use client";

import { Lock } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState, type FormEvent, type ReactNode } from "react";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { AuthInput } from "@/features/auth/auth-input";

/** Platforma paroli — kamida 12 belgi (backend `PlatformAccessController.PASSWORD_MIN`). */
export const PLATFORM_PASSWORD_MIN = 12;

/** Ikki marta kiritiladigan yangi parol (taklif va tiklash sahifalari). Server xatosi — `serverError`. */
export function NewPasswordForm({
  title,
  sub,
  button,
  loading,
  serverError,
  onSubmit,
  children,
}: {
  title: string;
  sub: ReactNode;
  button: string;
  loading: boolean;
  serverError: string | null;
  onSubmit: (password: string) => void;
  children?: ReactNode;
}) {
  const t = useTranslations("platform");
  const [pw, setPw] = useState("");
  const [pw2, setPw2] = useState("");
  const [shown, setShown] = useState(false);
  const [error, setError] = useState<string | null>(null);

  function submit(e: FormEvent) {
    e.preventDefault();
    if (pw.length < PLATFORM_PASSWORD_MIN) {
      setError(t("pwShort"));
      return;
    }
    if (pw !== pw2) {
      setError(t("pwMismatch"));
      return;
    }
    setError(null);
    onSubmit(pw);
  }

  const shownError = error ?? serverError;
  return (
    <form onSubmit={submit} noValidate className="flex flex-col gap-[20px]">
      <div className="flex flex-col gap-[6px]">
        <h1 className="text-page-title">{title}</h1>
        <p className="text-body text-text-secondary">{sub}</p>
      </div>
      {children}
      {shownError ? <Alert tone="danger" title={shownError} /> : null}
      <AuthInput
        id="platform-new-password"
        label={t("newPassword")}
        icon={Lock}
        password
        shown={shown}
        onToggleShown={() => setShown((s) => !s)}
        large={{ show: t("show"), hide: t("hide") }}
        value={pw}
        onChange={setPw}
        autoComplete="new-password"
        hint={t("pwRule")}
        autoFocus
      />
      <AuthInput
        id="platform-new-password-2"
        label={t("repeatPassword")}
        icon={Lock}
        password
        shown={shown}
        onToggleShown={() => setShown((s) => !s)}
        large={{ show: t("show"), hide: t("hide") }}
        value={pw2}
        onChange={setPw2}
        autoComplete="new-password"
      />
      <Button type="submit" size="lg" loading={loading} className="w-full">
        {button}
      </Button>
    </form>
  );
}
