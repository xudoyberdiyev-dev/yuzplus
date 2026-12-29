"use client";

import { useTranslations } from "next-intl";
import { useEffect, useRef, useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Modal } from "@/components/ui/modal";
import { toast } from "@/components/ui/toast";
import { describeError } from "@/features/setup/form-error";
import { type Employee, useResetPassword } from "./api";
import { displayName, generatePassword } from "./staff";

/**
 * Xodimga yangi vaqtinchalik parol (roʻyxat va xodim kartasidagi «Yangi parol yaratilsinmi?» oynasi).
 *
 * - Ikki marta bosish — bitta soʻrov: `isPending` keyingi chizishgacha yangilanmaydi, shuning uchun `useRef` bilan bloklanadi
 *   (aks holda ikki xil parol yuborilib, koʻrsatilgani serverdagisi boʻlmasligi mumkin edi).
 * - Natija mutatsiya darajasida: oyna yopilsa ham kirish maʼlumotlari oynasi chiqadi; sahifadan chiqib ketilgan boʻlsa — xabar.
 * - Koʻrsatiladigan parol — aynan yuborilgani (`variables`). Mutatsiya keshida qolmaydi (`gcTime: 0` + tugashi bilan `reset()`).
 * - Xato: oyna ochiq boʻlsa — oyna ichida (nima boʻldi + nima qilish kerak), yopilgan boʻlsa — xabar.
 */
export function usePasswordReset({
  open,
  onDone,
  onClose,
}: {
  open: boolean;
  onDone: (saved: Employee, pw: string) => void;
  onClose: () => void;
}) {
  const t = useTranslations("staff");
  const [error, setError] = useState<string | null>(null);
  const sending = useRef(false);
  const openRef = useRef(open);
  const mounted = useRef(true);
  const doneRef = useRef(onDone);
  useEffect(() => {
    openRef.current = open;
    doneRef.current = onDone;
  });
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);

  const mutation = useResetPassword({
    onSuccess: (saved, v) => {
      if (!mounted.current) {
        toast({ tone: "success", title: t("pwHidden", { n: displayName(saved) }), description: t("pwHiddenText") });
        return;
      }
      setError(null);
      doneRef.current(saved, v.temporaryPassword);
    },
    onError: (e) => {
      const d = describeError(e);
      const message = d.message ?? (Object.values(d.fields)[0] || t("pwFail"));
      if (!mounted.current || !openRef.current) {
        toast({ tone: "danger", title: t("pwFail"), description: `${message} ${t("pwFailHint")}` });
        return;
      }
      setError(message);
    },
    onSettled: () => {
      sending.current = false;
      // Natija oʻz holatimizda (parol oynasi / xato matni) — mutatsiya (variables ichidagi parol) darhol tozalanadi, `gcTime: 0` bilan keshdan ham chiqadi.
      setTimeout(() => {
        if (!sending.current) mutation.reset();
      }, 0);
    },
  });

  function submit(id: number) {
    if (sending.current) return;
    sending.current = true;
    setError(null);
    mutation.mutate({ id, temporaryPassword: generatePassword() });
  }

  function close() {
    setError(null);
    onClose();
  }

  return { submit, close, error, pending: mutation.isPending };
}

/** «Yangi parol yaratilsinmi?» oynasi: tugma soʻrov ketayotganda band, xato — oyna ichida. */
export function PasswordResetModal({
  open,
  employeeId,
  reset,
}: {
  open: boolean;
  employeeId: number | null;
  reset: ReturnType<typeof usePasswordReset>;
}) {
  const t = useTranslations("staff");
  return (
    <Modal
      open={open}
      onClose={reset.close}
      title={t("pwT")}
      size="sm"
      primaryAction={{
        label: t("pwOk"),
        loading: reset.pending,
        onClick: () => {
          if (employeeId !== null) reset.submit(employeeId);
        },
      }}
      secondaryAction={{ label: t("cancel"), onClick: reset.close }}
    >
      <p className="text-body">{t("pwText")}</p>
      {reset.error ? (
        <Alert tone="danger" title={t("pwFail")} className="mt-3">
          <p>{reset.error}</p>
          <p>{t("pwFailHint")}</p>
        </Alert>
      ) : null}
    </Modal>
  );
}
