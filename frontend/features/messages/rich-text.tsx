"use client";

import { useTranslations } from "next-intl";
import { FileText } from "lucide-react";
import Link from "next/link";
import { Fragment, useState, type ReactNode } from "react";
import { Badge } from "@/components/ui/badge";
import { formatMoney } from "@/lib/format";
import { DOC_NUMBER_RE, docNumbers, useDocCards, type DocCard } from "./api";

type Mention = { id: number; fullName: string };

function escapeRe(s: string): string {
  return s.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
}

/** Matnni boʻlaklarga ajratish: @belgilash, hujjat raqami yoki oddiy matn. */
export function tokenize(text: string, mentions: readonly Mention[]): { kind: "text" | "mention" | "doc"; value: string; id?: number }[] {
  const names = [...mentions].sort((a, b) => b.fullName.length - a.fullName.length);
  const parts = [...names.map((m) => `@${escapeRe(m.fullName)}`), DOC_NUMBER_RE.source];
  const re = new RegExp(parts.join("|"), "g");
  const out: { kind: "text" | "mention" | "doc"; value: string; id?: number }[] = [];
  let last = 0;
  for (const m of text.matchAll(re)) {
    const i = m.index ?? 0;
    if (i > last) out.push({ kind: "text", value: text.slice(last, i) });
    const v = m[0];
    if (v.startsWith("@")) {
      out.push({ kind: "mention", value: v, id: names.find((n) => `@${n.fullName}` === v)?.id });
    } else {
      out.push({ kind: "doc", value: v });
    }
    last = i + v.length;
  }
  if (last < text.length) out.push({ kind: "text", value: text.slice(last) });
  return out;
}

/** CHT-2: xabar matni — @belgilash ajratib koʻrsatiladi, hujjat raqami (koʻrish huquqi boʻlsa) — havola va kartochka. */
export function RichText({ text, mentions, className }: { text: string; mentions: readonly Mention[]; className?: string }) {
  const numbers = docNumbers(text);
  const cards = useDocCards(numbers);
  const byNumber = new Map((cards.data ?? []).map((c) => [c.number, c]));
  return (
    <div className="flex flex-col gap-2">
      <p className={className}>
        {tokenize(text, mentions).map((tok, i) => {
          if (tok.kind === "mention") {
            return (
              <span key={i} className="rounded-control bg-info-bg px-1 font-medium text-link">
                {tok.value}
              </span>
            );
          }
          if (tok.kind === "doc") {
            const card = byNumber.get(tok.value);
            return card ? (
              <Link key={i} href={card.link} className="font-medium text-link underline underline-offset-2">
                {tok.value}
              </Link>
            ) : (
              <Fragment key={i}>{tok.value}</Fragment>
            );
          }
          return <Fragment key={i}>{tok.value}</Fragment>;
        })}
      </p>
      {numbers
        .map((n) => byNumber.get(n))
        .filter((c): c is DocCard => c != null)
        .map((c) => (
          <DocCardView key={c.number} card={c} />
        ))}
    </div>
  );
}

function daysSince(iso: string | null | undefined, now: number): number | null {
  if (!iso) return null;
  return Math.max(0, Math.floor((now - Date.parse(iso)) / 86_400_000));
}

/** Hujjat kartochkasi: raqam · mijoz · summa, holat · N kun. Bosilsa — hujjat ochiladi. */
export function DocCardView({ card }: { card: DocCard }) {
  const t = useTranslations("chat");
  const to = useTranslations("orders");
  const tr = useTranslations("receipts");
  const tk = useTranslations("expectedReceipts");
  const status = card.status
    ? card.type === "ORDER"
      ? to(`status.${card.status}` as never)
      : card.type === "RECEIPT"
        ? tr(`status.${card.status}` as never)
        : card.type === "EXPECTED_RECEIPT"
          ? tk(`status.${card.status}` as never)
          : card.status
    : null;
  const [now] = useState(() => Date.now());
  const days = daysSince(card.statusSince, now);
  const head: ReactNode[] = [
    <span key="n" className="font-medium">
      {card.number}
    </span>,
    card.title,
  ];
  if (card.amount) head.push(formatMoney(card.amount));
  return (
    <Link
      href={card.link}
      className="flex flex-col gap-1 rounded-control border border-border bg-surface px-3 py-2 text-table hover:border-text-disabled"
      data-testid="doc-card"
    >
      <span className="flex flex-wrap items-center gap-x-1">
        <FileText size={14} strokeWidth={1.5} aria-hidden className="text-text-secondary" />
        {head.map((h, i) => (
          <Fragment key={i}>
            {i > 0 ? <span className="text-text-secondary">·</span> : null}
            {h}
          </Fragment>
        ))}
      </span>
      {status ? (
        <span>
          <Badge tone="warning">{days != null ? t("statusDays", { status, n: days }) : status}</Badge>
        </span>
      ) : null}
    </Link>
  );
}
