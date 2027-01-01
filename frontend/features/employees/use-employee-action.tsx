"use client";

import { useTranslations } from "next-intl";
import { useEffect, useRef, useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Modal } from "@/components/ui/modal";
import { toast } from "@/components/ui/toast";
import { describeError } from "@/features/setup/form-error";
import { useEndSessions, useResetPin } from "./api";

type Kind = "pin" | "sess";

const KEYS = {
  pin: { done: "pinDone", fail: "pinFail", hint: "pinFailHint" },
  sess: { done: "sessDone", fail: "sessFail", hint: "sessFailHint" },
} as const;

/**
 * Xodim kartasidagi tasdiq oynalari («PIN ni tiklash», «Sessiyalarni yakunlash») — `usePasswordReset` naqshida:
 *
 * - Ikki marta bosish — bitta soʻrov (`isPending` keyingi chizishgacha yangilanmaydi, shuning uchun `useRef`).
 * - Natija mutatsiya darajasida: oyna yopilsa yoki sahifadan chiqilsa ham «bajarildi» xabari chiqadi.
 * - Xato: oyna ochiq boʻlsa — oyna ichida (nima boʻldi + nima qilish kerak), yopilgan boʻlsa — xabar.
 * - Mutatsiya keshda qolmaydi (`gcTime: 0` + tugashi bilan `reset()`).
 */
function useActionFlow(kind: Kind, open: boolean, onDone: () => void, onClose: () => void) {
  const t = useTranslations("staff.card");
  const k = KEYS[kind];
  const [error, setError] = useState<string | null>(null);
  const sending = useRef(false);
  const openRef = useRef(open);
  const mounted = useRef(true);
  const doneRef = useRef(onDone);
  const resetRef = useRef<() => void>(() => {});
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

  const handlers = {
    onSuccess: () => {
      toast({ tone: "success", title: t(k.done) });
      if (!mounted.current) return;
      setError(null);
      doneRef.current();
    },
    onError: (e: Error) => {
      const d = describeError(e);
      const message = d.message ?? (Object.values(d.fields)[0] || t(k.fail));
      if (!mounted.current || !openRef.current) {
        toast({ tone: "danger", title: t(k.fail), description: `${message} ${t(k.hint)}` });
        return;
      }
      setError(message);
    },
    onSettled: () => {
      sending.current = false;
      setTimeout(() => {
        if (!sending.current) resetRef.current();
      }, 0);
    },
  };

  function bind(mutation: { mutate: (id: number) => void; reset: () => void; isPending: boolean }) {
    return {
      submit(id: number) {
        if (sending.current) return;
        sending.current = true;
        setError(null);
        mutation.mutate(id);
      },
      close() {
        setError(null);
        onClose();
      },
      error,
      pending: mutation.isPending,
      kind,
    };
  }

  return { handlers, bind, resetRef };
}

type Opts = { open: boolean; onDone: () => void; onClose: () => void };

export type EmployeeAction = ReturnType<ReturnType<typeof useActionFlow>["bind"]>;

export function useResetPinAction({ open, onDone, onClose }: Opts): EmployeeAction {
  const flow = useActionFlow("pin", open, onDone, onClose);
  const m = useResetPin(flow.handlers);
  const { resetRef } = flow;
  useEffect(() => {
    resetRef.current = m.reset;
  });
  return flow.bind(m);
}

export function useEndSessionsAction({ open, onDone, onClose }: Opts): EmployeeAction {
  const flow = useActionFlow("sess", open, onDone, onClose);
  const m = useEndSessions(flow.handlers);
  const { resetRef } = flow;
  useEffect(() => {
    resetRef.current = m.reset;
  });
  return flow.bind(m);
}

/** Tasdiq oynasi: tugma soʻrov ketayotganda band, xato — oyna ichida. */
export function EmployeeActionModal({
  open,
  employeeId,
  action,
  sessions,
}: {
  open: boolean;
  employeeId: number;
  action: EmployeeAction;
  sessions?: number;
}) {
  const t = useTranslations("staff.card");
  const pin = action.kind === "pin";
  const k = KEYS[action.kind];
  return (
    <Modal
      open={open}
      onClose={action.close}
      title={t(pin ? "pinT" : "sessT")}
      size="sm"
      tone={pin ? "default" : "danger"}
      primaryAction={{
        label: t(pin ? "pinOk" : "sessOk"),
        loading: action.pending,
        onClick: () => action.submit(employeeId),
      }}
      secondaryAction={{ label: t("cancel"), onClick: action.close }}
    >
      <p className="text-body">{pin ? t("pinText") : t("sessText", { n: sessions ?? 0 })}</p>
      {action.error ? (
        <Alert tone="danger" title={t(k.fail)} className="mt-3">
          <p>{action.error}</p>
          <p>{t(k.hint)}</p>
        </Alert>
      ) : null}
    </Modal>
  );
}
