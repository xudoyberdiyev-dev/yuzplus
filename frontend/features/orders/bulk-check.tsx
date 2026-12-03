"use client";

import { useQueryClient } from "@tanstack/react-query";
import { CircleCheck, CircleX, ClipboardCheck } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState, type ReactNode } from "react";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Modal } from "@/components/ui/modal";
import { Checkbox } from "@/components/ui/selection-controls";
import { TextField } from "@/components/ui/text-field";
import { ensureCsrf } from "@/features/auth/session";
import { fromCents, toCents } from "@/features/cash/api";
import { describeError } from "@/features/setup/form-error";
import { api, unwrap } from "@/lib/api/client";
import type { components } from "@/lib/api/schema";
import { formatMoney } from "@/lib/format";

type MonitorCard = components["schemas"]["MonitorCard"];
type BulkResult = components["schemas"]["BulkCheckResult"];

/** Bir martada eng koʻpi (serverdagi cheklov bilan bir xil). */
export const BULK_CHECK_MAX = 50;

/** Tanlangan buyurtmalar jami summasi (tiyinlarda, float yoʻq). */
export function bulkTotal(cards: { total: string }[]): string {
  return fromCents(cards.reduce((s, c) => s + toCents(c.total), 0n));
}

/** Joylar soni toʻgʻrimi (1…10 000 butun son). */
export function validPlaces(v: string | undefined): boolean {
  return v != null && /^\d+$/.test(v.trim()) && Number(v) >= 1 && Number(v) <= 10_000;
}

/**
 * V1T-4: «Hisobdan oʻtkazish» roʻyxati — har kartada belgi, «Hammasini belgilash» va «Belgilanganlarni hisobdan oʻtkazish».
 * Tasdiq oynasi: N ta buyurtma, jami summa, har biri uchun joylar soni. Har buyurtma serverda alohida tranzaksiyada; natija — oʻtdi / oʻtmadi + sabab.
 */
export function BulkCheckList({
  cards,
  canCheck,
  renderCard,
}: {
  cards: MonitorCard[];
  canCheck: boolean;
  renderCard: (c: MonitorCard) => ReactNode;
}) {
  const t = useTranslations("orders.bulkCheck");
  const [selected, setSelected] = useState<Set<number>>(new Set());
  const [confirm, setConfirm] = useState(false);
  const [results, setResults] = useState<BulkResult[] | null>(null);
  const visible = new Set(cards.map((c) => c.id));
  const chosen = cards.filter((c) => selected.has(c.id));
  const allOn = cards.length > 0 && cards.every((c) => selected.has(c.id));
  const someOn = chosen.length > 0 && !allOn;

  function toggle(id: number, on: boolean) {
    setSelected((s) => {
      const n = new Set([...s].filter((x) => visible.has(x)));
      if (on) n.add(id);
      else n.delete(id);
      return n;
    });
  }

  return (
    <>
      {canCheck ? (
        <div className="mb-3 flex flex-wrap items-center gap-3">
          <Checkbox
            label={t("selectAll")}
            checked={allOn}
            indeterminate={someOn}
            onChange={(on) => setSelected(on ? new Set(cards.map((c) => c.id)) : new Set())}
          />
          <Button icon={ClipboardCheck} disabled={chosen.length === 0} onClick={() => setConfirm(true)}>
            {t("action", { n: chosen.length })}
          </Button>
          {chosen.length > BULK_CHECK_MAX ? (
            <span className="text-caption text-warning">{t("tooMany", { max: BULK_CHECK_MAX })}</span>
          ) : null}
        </div>
      ) : null}
      <ul className="grid grid-cols-1 gap-2 sm:grid-cols-2 lg:grid-cols-3">
        {cards.map((c) => (
          <li key={c.id} className="flex items-start gap-2">
            {canCheck ? (
              <span className="pt-3">
                <Checkbox
                  aria-label={t("selectOne", { number: c.number })}
                  checked={selected.has(c.id)}
                  onChange={(on) => toggle(c.id, on)}
                />
              </span>
            ) : null}
            <div className="min-w-0 flex-1">{renderCard(c)}</div>
          </li>
        ))}
      </ul>
      {confirm ? (
        <ConfirmDialog
          cards={chosen.slice(0, BULK_CHECK_MAX)}
          onClose={() => setConfirm(false)}
          onDone={(r) => {
            setConfirm(false);
            setResults(r);
            setSelected(new Set(r.filter((x) => !x.ok).map((x) => x.id)));
          }}
        />
      ) : null}
      {results ? <ResultDialog results={results} onClose={() => setResults(null)} /> : null}
    </>
  );
}

function ConfirmDialog({ cards, onClose, onDone }: { cards: MonitorCard[]; onClose: () => void; onDone: (r: BulkResult[]) => void }) {
  const t = useTranslations("orders.bulkCheck");
  const tc = useTranslations("common");
  const qc = useQueryClient();
  const [places, setPlaces] = useState<Record<number, string>>(() =>
    Object.fromEntries(cards.map((c) => [c.id, c.places != null ? String(c.places) : ""])),
  );
  const [tried, setTried] = useState(false);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const ok = cards.every((c) => validPlaces(places[c.id]));

  async function run() {
    setTried(true);
    if (!ok) return;
    setPending(true);
    setError(null);
    try {
      await ensureCsrf();
      const r = await unwrap(
        api.POST("/api/orders/check-bulk", { body: { items: cards.map((c) => ({ id: c.id, places: Number(places[c.id]) })) } }),
      );
      await qc.invalidateQueries({ queryKey: ["orders"] });
      onDone(r);
    } catch (e) {
      setError(e);
    } finally {
      setPending(false);
    }
  }

  const err = describeError(error);
  return (
    <Modal
      open
      size="lg"
      onClose={onClose}
      title={t("confirmTitle", { n: cards.length })}
      primaryAction={{ label: t("confirmAction"), onClick: () => void run(), loading: pending }}
      secondaryAction={{ label: tc("cancel"), onClick: onClose }}
    >
      <div className="flex flex-col gap-3">
        <p>
          {t("confirmSummary", { n: cards.length })} <span className="font-semibold tabular-nums">{formatMoney(bulkTotal(cards))}</span>
        </p>
        <p className="text-text-secondary">{t("confirmHint")}</p>
        {err.message ? <Alert tone="danger" title={err.message} /> : null}
        <ul className="flex flex-col divide-y divide-border rounded-card border border-border">
          {cards.map((c) => (
            <li key={c.id} className="flex flex-wrap items-center gap-3 px-3 py-2">
              <span className="flex min-w-0 flex-1 flex-col">
                <span className="font-mono text-table font-semibold">{c.number}</span>
                <span className="truncate text-caption text-text-secondary">{c.customer}</span>
              </span>
              <span className="tabular-nums">{formatMoney(c.total)}</span>
              <TextField
                label={t("places")}
                value={places[c.id] ?? ""}
                onChange={(v) => setPlaces((s) => ({ ...s, [c.id]: v }))}
                inputMode="numeric"
                className="w-28"
                error={tried && !validPlaces(places[c.id]) ? t("placesError") : undefined}
              />
            </li>
          ))}
        </ul>
      </div>
    </Modal>
  );
}

function ResultDialog({ results, onClose }: { results: BulkResult[]; onClose: () => void }) {
  const t = useTranslations("orders.bulkCheck");
  const tc = useTranslations("common");
  const done = results.filter((r) => r.ok).length;
  return (
    <Modal open onClose={onClose} title={t("resultTitle")} primaryAction={{ label: tc("close"), onClick: onClose }} hideSecondary>
      <div className="flex flex-col gap-3">
        <p>{t("resultSummary", { ok: done, fail: results.length - done })}</p>
        <ul className="flex flex-col gap-2">
          {results.map((r) => (
            <li key={r.id} className="flex items-start gap-2">
              {r.ok ? (
                <CircleCheck size={16} strokeWidth={1.5} className="mt-0.5 flex-none text-success" aria-hidden />
              ) : (
                <CircleX size={16} strokeWidth={1.5} className="mt-0.5 flex-none text-danger" aria-hidden />
              )}
              <span className="flex flex-col">
                <span>
                  <span className="font-mono">{r.number ?? `#${r.id}`}</span> — {r.ok ? t("ok") : t("fail")}
                </span>
                {!r.ok && r.message ? <span className="text-caption text-text-secondary">{r.message}</span> : null}
              </span>
            </li>
          ))}
        </ul>
      </div>
    </Modal>
  );
}
