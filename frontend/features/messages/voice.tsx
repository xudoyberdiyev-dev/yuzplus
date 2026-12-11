"use client";

import { useTranslations } from "next-intl";
import { Mic, Send, Square, X } from "lucide-react";
import { useEffect, useRef, useState } from "react";
import { Button } from "@/components/ui/button";
import { toast } from "@/components/ui/toast";
import { MAX_AUDIO_BYTES, MAX_VOICE_MS, uploadMessageFile, type MessageFile } from "./api";

/** Brauzer qoʻllaydigan ovoz formati: webm/opus (Chrome, Firefox) yoki mp4 (Safari). */
export function voiceMime(isSupported: (t: string) => boolean): string | null {
  for (const t of ["audio/webm;codecs=opus", "audio/webm", "audio/mp4", "audio/ogg;codecs=opus"]) {
    if (isSupported(t)) return t;
  }
  return null;
}

export function formatDuration(ms: number): string {
  const s = Math.floor(ms / 1000);
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, "0")}`;
}

/**
 * CHT-6: ovozli xabar (web). Bosiladi — yozish boshlanadi (≤ 2 daqiqa, keyin avtomatik toʻxtaydi), «Yuborish» — fayl yuklanadi
 * va xabar sifatida yuboriladi, «×» — bekor qilinadi. Mikrofon ruxsati boʻlmasa — tushunarli xabar.
 */
export function VoiceButton({ onRecorded, disabled }: { onRecorded: (file: MessageFile) => Promise<unknown>; disabled?: boolean }) {
  const t = useTranslations("chat");
  const recorder = useRef<MediaRecorder | null>(null);
  const chunks = useRef<Blob[]>([]);
  const cancelled = useRef(false);
  const started = useRef(0);
  const [elapsed, setElapsed] = useState(0);
  const [recording, setRecording] = useState(false);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    if (!recording) return;
    const timer = window.setInterval(() => {
      const ms = Date.now() - started.current;
      setElapsed(ms);
      if (ms >= MAX_VOICE_MS) recorder.current?.stop();
    }, 250);
    return () => window.clearInterval(timer);
  }, [recording]);

  useEffect(() => () => recorder.current?.stream.getTracks().forEach((tr) => tr.stop()), []);

  async function start() {
    const mime = typeof MediaRecorder === "undefined" ? null : voiceMime((x) => MediaRecorder.isTypeSupported(x));
    if (!mime || !navigator.mediaDevices?.getUserMedia) {
      toast({ tone: "warning", title: t("voiceUnsupported"), description: t("voiceUnsupportedHint") });
      return;
    }
    let stream: MediaStream;
    try {
      stream = await navigator.mediaDevices.getUserMedia({ audio: true });
    } catch {
      toast({ tone: "danger", title: t("voiceDenied"), description: t("voiceDeniedHint") });
      return;
    }
    const rec = new MediaRecorder(stream, { mimeType: mime, audioBitsPerSecond: 32_000 });
    chunks.current = [];
    cancelled.current = false;
    rec.ondataavailable = (e) => {
      if (e.data.size > 0) chunks.current.push(e.data);
    };
    rec.onstop = () => {
      stream.getTracks().forEach((tr) => tr.stop());
      setRecording(false);
      if (cancelled.current) return;
      const type = mime.split(";")[0];
      const blob = new Blob(chunks.current, { type });
      if (blob.size === 0) return;
      if (blob.size > MAX_AUDIO_BYTES) {
        toast({ tone: "danger", title: t("voiceTooBig"), description: t("voiceTooBigHint") });
        return;
      }
      const ext = type.includes("mp4") ? "m4a" : type.includes("ogg") ? "ogg" : "webm";
      const file = new File([blob], `ovozli-xabar.${ext}`, { type });
      setBusy(true);
      void uploadMessageFile(file)
        .then(onRecorded)
        .catch(() => toast({ tone: "danger", title: t("voiceFailed"), description: t("uploadRetry") }))
        .finally(() => setBusy(false));
    };
    recorder.current = rec;
    started.current = Date.now();
    setElapsed(0);
    rec.start(1000);
    setRecording(true);
  }

  function stop(cancel: boolean) {
    cancelled.current = cancel;
    recorder.current?.stop();
  }

  if (recording) {
    return (
      <div className="flex shrink-0 items-center gap-2 rounded-control bg-danger-bg px-2" role="status" aria-live="polite">
        <span className="size-2 animate-pulse rounded-full bg-danger" aria-hidden />
        <span className="text-table tabular-nums">
          {formatDuration(elapsed)} / {formatDuration(MAX_VOICE_MS)}
        </span>
        <Button variant="icon" size="sm" icon={X} aria-label={t("voiceCancel")} onClick={() => stop(true)} />
        <Button variant="icon" size="sm" icon={Send} aria-label={t("voiceSend")} onClick={() => stop(false)} />
      </div>
    );
  }
  return (
    <Button
      variant="icon"
      icon={busy ? Square : Mic}
      aria-label={t("voiceRecord")}
      title={t("voiceRecord")}
      disabled={disabled || busy}
      onClick={() => void start()}
      data-testid="voice-record"
    />
  );
}

/** Ovozli xabarni tinglash. */
export function VoicePlayer({ src, label }: { src: string; label: string }) {
  return (
    // eslint-disable-next-line jsx-a11y/media-has-caption -- ovozli xabar, matnli yozuv yoʻq
    <audio controls preload="metadata" src={src} aria-label={label} className="h-10 w-64 max-w-full" data-testid="voice-player" />
  );
}
