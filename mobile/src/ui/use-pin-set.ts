import { useEffect, useRef, useState } from "react";
import { router } from "expo-router";
import { useT } from "../i18n";
import { logout } from "../lib/auth";
import { isComplete, popDigit, pushDigit } from "../lib/pin";
import { checkPin, hasPin, savePin } from "../lib/pin-store";

export type PinSetStage = "current" | "new" | "confirm";

const TITLES = {
  current: { step: "pin.currentStep", title: "pin.currentTitle", intro: "pin.currentIntro" },
  new: { step: "pin.setStep", title: "pin.setTitle", intro: "pin.setIntro" },
  confirm: { step: "pin.confirmStep", title: "pin.confirmTitle", intro: "pin.confirmIntro" },
} as const;

/**
 * PIN oʻrnatish/almashtirish mantiqi (v1 va v2 ekranlari uchun bitta): PIN allaqachon boʻlsa — avval joriy PIN
 * (checkPin: xato urinishlar hisoblanadi, 5 ta xato — chiqish), keyin yangi PIN va tasdiqlash.
 * Darvoza bu ekranni faqat ochilgan holatda (yoki login endigina oʻtib, PIN yoʻq boʻlsa) ochadi.
 */
export function usePinSetFlow() {
  const { t } = useT();
  const [stage, setStage] = useState<PinSetStage | null>(null);
  const [first, setFirst] = useState<string | null>(null);
  const [pin, setPin] = useState("");
  const [error, setError] = useState<string | null>(null);
  const busy = useRef(false);

  useEffect(() => {
    let alive = true;
    void hasPin().then((p) => alive && setStage(p ? "current" : "new"));
    return () => {
      alive = false;
    };
  }, []);

  function digit(d: string) {
    if (busy.current || stage === null) return;
    const next = pushDigit(pin, d);
    setPin(next);
    setError(null);
    if (!isComplete(next)) return;
    if (stage === "current") {
      busy.current = true;
      void checkPin(next).then((r) => {
        busy.current = false;
        setPin("");
        if (r.ok) return setStage("new");
        if (r.locked) {
          setError(t("pin.locked"));
          void logout().then(() => router.replace("/login"));
          return;
        }
        setError(t("pin.wrong", { left: r.left }));
      });
    } else if (stage === "new") {
      setFirst(next);
      setPin("");
      setStage("confirm");
    } else if (next === first) {
      busy.current = true;
      void savePin(next).then(() => router.replace("/home"));
    } else {
      setFirst(null);
      setPin("");
      setStage("new");
      setError(t("pin.mismatch"));
    }
  }

  return { stage, pin, error, digit, remove: () => setPin(popDigit(pin)), titles: stage ? TITLES[stage] : null };
}
