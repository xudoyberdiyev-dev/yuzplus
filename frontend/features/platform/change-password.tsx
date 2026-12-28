"use client";

import { useTranslations } from "next-intl";
import { useEffect, useRef, useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Modal } from "@/components/ui/modal";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { ApiError } from "@/lib/api/client";
import { normalizeCode, useChangeOwnPassword } from "./api";
import { PLATFORM_PASSWORD_MIN } from "./password-form";

type Form = { current: string; next: string; repeat: string; code: string };
const EMPTY: Form = { current: "", next: "", repeat: "", code: "" };

/** Formadagi xato kaliti (serverga yubormasdan oldin); null — yuborsa boʻladi. */
export function changePasswordError(f: Form): "pwShort" | "pwMismatch" | "codeInvalid" | null {
  if (f.next.length < PLATFORM_PASSWORD_MIN) return "pwShort";
  if (f.next !== f.repeat) return "pwMismatch";
  if (f.code.length !== 6) return "codeInvalid";
  return null;
}

/** Super admin oʻz parolini almashtiradi: joriy parol, yangi parol (2 marta) va telefon ilovasidagi kod. */
export function ChangePasswordModal({ open, onClose }: { open: boolean; onClose: () => void }) {
  const t = useTranslations("platform");
  const [form, setForm] = useState<Form>(EMPTY);
  const [error, setError] = useState<string | null>(null);
  // Soʻrov ketayotganda takror yuborilmaydi: `isPending` keyingi chizishgacha yangilanmaydi — ikki marta bosish ikkala
  // bosishda ham shu yerga yetadi (sinovchi, 29.12). Natija mutatsiya darajasida: oyna yopilsa ham xabar chiqadi.
  const sending = useRef(false);
  const openRef = useRef(open);
  useEffect(() => {
    openRef.current = open;
  }, [open]);
  const change = useChangeOwnPassword({
    onSuccess: () => {
      toast({ tone: "success", title: t("passwordChanged") });
      close();
    },
    onError: (e) => {
      const message = e instanceof ApiError ? e.message : t("passwordChangeFailed");
      // Javob kelguncha oyna yopilgan boʻlsa — yashirin oynaga matn yozilmaydi (keyingi ochilishda eski xato chiqmasin), xabar beriladi.
      if (!openRef.current) {
        toast({ tone: "danger", title: t("passwordChangeFailed"), description: e instanceof ApiError ? e.message : undefined });
        return;
      }
      setForm((f) => ({ ...f, code: "" }));
      setError(message);
    },
    onSettled: () => {
      sending.current = false;
    },
  });

  function close() {
    setForm(EMPTY);
    setError(null);
    if (!sending.current) change.reset();
    onClose();
  }

  function submit() {
    if (sending.current) return;
    if (!form.current) {
      setError(t("currentPasswordRequired"));
      return;
    }
    const key = changePasswordError(form);
    if (key) {
      setError(t(key));
      return;
    }
    setError(null);
    sending.current = true;
    change.mutate({ currentPassword: form.current, newPassword: form.next, code: form.code });
  }

  const set = (k: keyof Form) => (v: string) => setForm((f) => ({ ...f, [k]: k === "code" ? normalizeCode(v) : v }));
  return (
    <Modal
      open={open}
      onClose={close}
      title={t("changePassword")}
      size="sm"
      primaryAction={{ label: t("changePassword"), loading: change.isPending, onClick: submit }}
      secondaryAction={{ label: t("back"), onClick: close }}
    >
      <div className="flex flex-col gap-[12px]">
        <p className="text-body text-text-secondary">{t("changePasswordText")}</p>
        {error ? <Alert tone="danger" title={error} /> : null}
        <TextField
          label={t("currentPassword")}
          variant="password"
          value={form.current}
          onChange={set("current")}
          autoComplete="current-password"
          slashFocus={false}
          autoFocus
        />
        <TextField
          label={t("newPassword")}
          variant="password"
          value={form.next}
          onChange={set("next")}
          autoComplete="new-password"
          slashFocus={false}
        />
        <TextField
          label={t("repeatPassword")}
          variant="password"
          value={form.repeat}
          onChange={set("repeat")}
          autoComplete="new-password"
          slashFocus={false}
        />
        <TextField
          label={t("code")}
          value={form.code}
          onChange={set("code")}
          inputMode="numeric"
          autoComplete="one-time-code"
          slashFocus={false}
        />
      </div>
    </Modal>
  );
}
