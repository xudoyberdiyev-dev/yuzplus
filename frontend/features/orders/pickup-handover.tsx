"use client";

import { useQuery } from "@tanstack/react-query";
import { Camera, HandHelping, PenLine, X } from "lucide-react";
import { useTranslations } from "next-intl";
import { useEffect, useRef, useState } from "react";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Modal } from "@/components/ui/modal";
import { ErrorState, Skeleton } from "@/components/ui/system-states";
import { TextField } from "@/components/ui/text-field";
import { ensureCsrf } from "@/features/auth/session";
import { useFeature } from "@/features/auth/use-feature";
import { describeError } from "@/features/setup/form-error";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { formatDateTime, formatMoney } from "@/lib/format";
import { shrinkPhoto } from "@/lib/photo-shrink";
import { HANDOVER_MAX_PHOTOS, handoverMissing } from "./pickup-handover-model";
import { SignatureModal } from "./signature-modal";
import { FileLink } from "@/components/ui/file-link";

export type PickupProof = components["schemas"]["PickupProof"];

interface Shot {
  key: string;
  blob: Blob;
  url: string;
}

/**
 * OLIB-RASM: «Mijozga topshirish» oynasi (namuna `design/olib-ketish/2.png`, 360 px — `4.png`): topshirish rasmi (majburiy,
 * telefonda kamera), «Kim olib ketdi» (majburiy), telefon va imzo (ixtiyoriy) → «Topshirish» = sotuv + «Yetkazildi».
 */
export function PickupHandoverModal({
  order,
  onClose,
  onDone,
}: {
  order: { id: number; number: string; customer: string; total: string; meta?: string };
  onClose: () => void;
  onDone: (sale: string) => void;
}) {
  const t = useTranslations("orders");
  const [shots, setShots] = useState<Shot[]>([]);
  const [receiver, setReceiver] = useState("");
  const [phone, setPhone] = useState("");
  const [signature, setSignature] = useState<Blob | null>(null);
  const [signing, setSigning] = useState(false);
  const [tried, setTried] = useState(false);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const input = useRef<HTMLInputElement | null>(null);
  const urls = useRef<string[]>([]);

  useEffect(
    () => () => {
      for (const u of urls.current) URL.revokeObjectURL(u);
    },
    [],
  );

  async function add(files: FileList | null) {
    if (!files) return;
    const list = Array.from(files).slice(0, HANDOVER_MAX_PHOTOS - shots.length);
    const next: Shot[] = [];
    for (const f of list) {
      const blob = await shrinkPhoto(f);
      const url = URL.createObjectURL(blob);
      urls.current.push(url);
      next.push({ key: `${Date.now()}-${Math.random()}`, blob, url });
    }
    setShots((s) => [...s, ...next].slice(0, HANDOVER_MAX_PHOTOS));
  }

  function remove(key: string) {
    setShots((s) => {
      const gone = s.find((x) => x.key === key);
      if (gone) URL.revokeObjectURL(gone.url);
      return s.filter((x) => x.key !== key);
    });
  }

  const missing = handoverMissing({ photos: shots.length, receiver });
  const err = describeError(error);

  async function submit() {
    setTried(true);
    if (missing.length > 0 || saving) return;
    setSaving(true);
    setError(null);
    try {
      await ensureCsrf();
      const r = await unwrap(
        api.POST("/api/trips/pickup/{orderId}/handover-proof", {
          params: { path: { orderId: order.id } },
          body: {} as never,
          bodySerializer: () => {
            const fd = new FormData();
            shots.forEach((s, i) => fd.append("photos", s.blob, `topshirish-${i + 1}.jpg`));
            if (signature) fd.append("signature", signature, "imzo.png");
            fd.append("receiverName", receiver.trim());
            if (phone.trim()) fd.append("receiverPhone", phone.trim());
            return fd;
          },
        }),
      );
      onDone(r.sale);
    } catch (e) {
      setError(e);
    } finally {
      setSaving(false);
    }
  }

  if (signing) {
    return (
      <SignatureModal
        open
        customer={order.customer}
        saving={false}
        onClose={() => setSigning(false)}
        onSave={(png) => {
          setSignature(png);
          setSigning(false);
        }}
      />
    );
  }

  return (
    <Modal
      open
      onClose={onClose}
      title={t("handover.title")}
      size="lg"
      primaryAction={{ label: t("handover.submit"), onClick: () => void submit(), loading: saving }}
    >
      <div className="flex flex-col gap-4">
        <div className="flex items-center justify-between gap-3 rounded-card border border-border bg-background px-4 py-3">
          <div className="flex min-w-0 flex-col gap-0.5">
            <span className="truncate font-semibold">{order.customer}</span>
            <span className="truncate font-mono text-caption text-text-secondary">
              {order.meta ? `${order.number} · ${order.meta}` : order.number}
            </span>
          </div>
          <span className="shrink-0 font-semibold tabular-nums">{formatMoney(order.total)}</span>
        </div>

        <div className="flex flex-col gap-2">
          <span className="text-body">
            {t("handover.photos")} <span className="text-danger">*</span>
          </span>
          <div className="grid grid-cols-2 gap-3 sm:grid-cols-3">
            {shots.map((s, i) => (
              <div key={s.key} className="relative aspect-[4/3] overflow-hidden rounded-card border border-border bg-background">
                {/* eslint-disable-next-line @next/next/no-img-element -- mahalliy blob: URL, optimallashtirish shart emas */}
                <img src={s.url} alt={t("handover.photoAlt", { n: i + 1 })} className="size-full object-cover" />
                <button
                  type="button"
                  onClick={() => remove(s.key)}
                  aria-label={t("handover.removePhoto", { n: i + 1 })}
                  className="absolute right-1.5 top-1.5 flex size-7 items-center justify-center rounded-full bg-surface text-text-primary shadow-sm"
                >
                  <X size={14} strokeWidth={1.5} aria-hidden />
                </button>
              </div>
            ))}
            {shots.length < HANDOVER_MAX_PHOTOS ? (
              <button
                type="button"
                onClick={() => input.current?.click()}
                className="flex aspect-[4/3] flex-col items-center justify-center gap-2 rounded-card border border-dashed border-primary text-primary hover:bg-primary-soft"
              >
                <Camera size={20} strokeWidth={1.5} aria-hidden />
                <span className="text-caption">{shots.length === 0 ? t("handover.addPhoto") : t("handover.morePhoto")}</span>
              </button>
            ) : null}
          </div>
          <input
            ref={input}
            type="file"
            accept="image/*"
            capture="environment"
            multiple
            className="hidden"
            aria-label={t("handover.addPhoto")}
            onChange={(e) => {
              void add(e.currentTarget.files);
              e.currentTarget.value = "";
            }}
          />
          <span className={tried && missing.includes("photo") ? "text-caption text-danger" : "text-caption text-text-secondary"}>
            {tried && missing.includes("photo") ? t("handover.photoRequired") : t("handover.photosHint")}
          </span>
        </div>

        <div className="grid grid-cols-1 gap-4 sm:grid-cols-2">
          <TextField
            label={t("handover.receiver")}
            value={receiver}
            onChange={setReceiver}
            required
            maxLength={120}
            autoComplete="name"
            error={tried && missing.includes("receiver") ? t("handover.receiverRequired") : (err.fields.receiverName ?? undefined)}
          />
          <TextField
            label={t("handover.phone")}
            value={phone}
            onChange={setPhone}
            maxLength={32}
            inputMode="tel"
            autoComplete="tel"
            placeholder="+998 90 123 45 67"
          />
        </div>

        <div className="flex flex-wrap items-center gap-3">
          <Button variant="secondary" icon={PenLine} onClick={() => setSigning(true)}>
            {signature ? t("handover.signAgain") : t("handover.sign")}
          </Button>
          {signature ? <span className="text-caption text-success">{t("handover.signed")}</span> : null}
        </div>

        {err.message ? <Alert tone="danger" title={err.message} /> : null}
      </div>
    </Modal>
  );
}

/** Buyurtma kartasida «Topshirish isboti» (namuna `design/olib-ketish/3.png`): rasm(lar), kim topshirdi/olib ketdi, telefon, vaqt. */
export function PickupProofCard({ orderId, total }: { orderId: number; total: string }) {
  const t = useTranslations("orders");
  const proofOn = useFeature("new_features");
  const q = useQuery({
    queryKey: ["orders", "pickup-proof", orderId],
    queryFn: () => unwrap(api.GET("/api/trips/pickup/{orderId}/proof", { params: { path: { orderId } } })),
  });
  // kalit oʻchiq boʻlsa isbot odatda yoʻq — yuklanish/xato bloki eski kartada koʻrinmasin
  if ((q.isPending || q.isError) && !proofOn) return null;
  if (q.isPending) {
    return (
      <section className="rounded-card border border-border bg-surface p-5 shadow-sm">
        <Skeleton className="h-40 w-full" />
      </section>
    );
  }
  if (q.isError) {
    return (
      <section className="rounded-card border border-border bg-surface shadow-sm">
        <ErrorState title={t("handover.proofError")} onRetry={() => void q.refetch()} />
      </section>
    );
  }
  const p = q.data.proof;
  if (!p) return null;
  const photos = p.photos.filter((x) => x.kind === "PHOTO");
  const sign = p.photos.find((x) => x.kind === "SIGNATURE");
  const src = (id: number) => `/api/trips/pickup/${orderId}/proof/photos/${id}`;
  const rows: Array<{ label: string; value: string }> = [
    { label: t("handover.method"), value: t("handover.methodPickup") },
    { label: t("handover.handedBy"), value: p.handedBy },
    { label: t("handover.receiver"), value: p.receiverName },
    ...(p.receiverPhone ? [{ label: t("handover.phoneLabel"), value: p.receiverPhone }] : []),
    { label: t("handover.at"), value: formatDateTime(new Date(p.handedAt)) },
    { label: t("handover.sale"), value: p.sale },
    { label: t("handover.total"), value: formatMoney(total) },
  ];
  return (
    <section aria-label={t("handover.proofTitle")} className="rounded-card border border-border bg-surface shadow-sm">
      <h3 className="flex items-center gap-2 border-b border-border px-5 py-3.5 font-semibold">
        <HandHelping size={18} strokeWidth={1.5} className="text-primary" aria-hidden />
        {t("handover.proofTitle")}
      </h3>
      <div className="flex flex-col gap-4 px-5 py-4">
        {photos.length > 0 ? (
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-[repeat(auto-fit,minmax(200px,1fr))]">
            {photos.map((ph, i) => (
              <FileLink key={ph.id} href={src(ph.id)} className="block">
                {/* eslint-disable-next-line @next/next/no-img-element -- himoyalangan API rasmi (cookie bilan) */}
                <img
                  src={src(ph.id)}
                  alt={t("handover.photoAlt", { n: i + 1 })}
                  className="aspect-[4/3] w-full rounded-card border border-border object-cover"
                />
              </FileLink>
            ))}
          </div>
        ) : null}
        <dl className="flex flex-col">
          {rows.map((r) => (
            <div key={r.label} className="flex items-baseline justify-between gap-4 border-b border-border py-2.5 last:border-b-0">
              <dt className="text-text-secondary">{r.label}</dt>
              <dd className="text-right [overflow-wrap:anywhere]">{r.value}</dd>
            </div>
          ))}
        </dl>
        {sign ? (
          <div className="flex flex-col gap-1.5">
            <span className="text-caption text-text-secondary">{t("handover.signature")}</span>
            {/* eslint-disable-next-line @next/next/no-img-element -- himoyalangan API rasmi (cookie bilan) */}
            <img
              src={src(sign.id)}
              alt={t("handover.signature")}
              className="h-24 w-auto self-start rounded-card border border-border bg-surface"
            />
          </div>
        ) : null}
      </div>
    </section>
  );
}
