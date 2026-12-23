"use client";

import { Bug } from "lucide-react";
import { useTranslations } from "next-intl";
import { usePathname } from "next/navigation";
import { useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Field, hintId } from "@/components/ui/field";
import { Modal } from "@/components/ui/modal";
import { toast } from "@/components/ui/toast";
import { useFeature } from "@/features/auth/use-feature";
import { ApiError } from "@/lib/api/errors";
import { cn } from "@/lib/cn";
import { isLimitError, useSubmitProblem } from "./api";
import { captureScreen, EXCLUDE_ATTR, MAX_COMMENT, safePagePath, screenSize } from "./screenshot";

/** TK-14: topbar tugmasi — «Yangi imkoniyatlar» kaliti yoqilganda. Avval rasm olinadi, keyin oyna ochiladi (oyna rasmga tushmaydi). */
export function ProblemButton() {
  const v2 = useFeature("new_features");
  const t = useTranslations("shell.problem");
  const pathname = usePathname();
  const [shot, setShot] = useState<{ blob: Blob; url: string } | null>(null);
  const [capturing, setCapturing] = useState(false);
  if (!v2) return null;

  async function start() {
    if (capturing) return;
    setCapturing(true);
    try {
      const blob = await captureScreen();
      setShot({ blob, url: URL.createObjectURL(blob) });
    } catch {
      toast({ tone: "danger", title: t("captureFailed") });
    } finally {
      setCapturing(false);
    }
  }

  return (
    <>
      <button
        type="button"
        onClick={start}
        aria-label={capturing ? t("capturing") : t("button")}
        title={capturing ? t("capturing") : t("button")}
        aria-busy={capturing || undefined}
        disabled={capturing}
        className="flex size-control-md items-center justify-center rounded-control text-text-secondary hover:bg-background disabled:cursor-progress disabled:text-text-disabled"
      >
        <Bug size={20} strokeWidth={1.5} aria-hidden />
      </button>
      {shot ? (
        <ProblemDialog
          image={shot.blob}
          previewUrl={shot.url}
          page={safePagePath(pathname)}
          onClose={() => {
            URL.revokeObjectURL(shot.url);
            setShot(null);
          }}
        />
      ) : null}
    </>
  );
}

/** Oldindan koʻrish oynasi: rasm, sahifa, izoh; «Yuborish» / «Bekor qilish». */
export function ProblemDialog({
  image,
  previewUrl,
  page,
  onClose,
}: {
  image: Blob;
  previewUrl: string;
  page: string;
  onClose: () => void;
}) {
  const t = useTranslations("shell.problem");
  const submit = useSubmitProblem();
  const [comment, setComment] = useState("");
  const tooLong = comment.length > MAX_COMMENT;

  function send() {
    if (tooLong || submit.isPending) return;
    submit.mutate(
      { image, page, comment, screen: screenSize(window) },
      {
        onSuccess: (r) => {
          if (r.delivered) toast({ tone: "success", title: t("sent"), description: t("sentText") });
          else toast({ tone: "warning", title: t("notDelivered"), description: t("notDeliveredText") });
          onClose();
        },
      },
    );
  }

  const error = submit.error;
  return (
    <Modal
      open
      size="lg"
      onClose={onClose}
      title={t("title")}
      primaryAction={{ label: submit.isPending ? t("sending") : t("send"), onClick: send, loading: submit.isPending, disabled: tooLong }}
      secondaryAction={{ label: t("cancel"), onClick: onClose }}
    >
      <div className="flex flex-col gap-4" {...{ [EXCLUDE_ATTR]: "" }}>
        <p className="text-text-secondary">{t("intro")}</p>
        {error ? (
          <Alert tone="danger" title={isLimitError(error) ? t("limitTitle") : t("failed")}>
            {error instanceof ApiError ? error.message : t("captureFailed")}
          </Alert>
        ) : null}
        {/* eslint-disable-next-line @next/next/no-img-element -- blob: rasm, Next Image kerak emas */}
        <img src={previewUrl} alt={t("previewAlt")} className="max-h-[50vh] w-full rounded-card border border-border object-contain" />
        <p className="text-caption text-text-secondary">{t("page", { page })}</p>
        <Field
          id="problem-comment"
          label={t("commentLabel")}
          hint={t("commentHint", { max: MAX_COMMENT })}
          error={tooLong ? t("commentTooLong", { max: MAX_COMMENT }) : undefined}
        >
          <textarea
            id="problem-comment"
            value={comment}
            onChange={(e) => setComment(e.target.value)}
            rows={3}
            placeholder={t("commentPh")}
            aria-describedby={hintId("problem-comment")}
            aria-invalid={tooLong || undefined}
            className={cn(
              "resize-y rounded-control border bg-surface px-3 py-[7px] text-body outline-none focus:border-primary",
              tooLong ? "border-danger" : "border-border",
            )}
          />
        </Field>
      </div>
    </Modal>
  );
}
