"use client";

import { Gift } from "lucide-react";
import { useTranslations } from "next-intl";
import { formatIsoDate } from "@/features/counterparties/api";
import type { components } from "@/lib/api/schema";
import { formatMoney } from "@/lib/format";
import { cn } from "@/lib/cn";

type ActBonus = components["schemas"]["ActBonus"];
type ActBonusLine = components["schemas"]["ActBonusLine"];

const KNOWN = ["BNS", "KR", "QY"] as const;
type Known = (typeof KNOWN)[number];
const isKnown = (v: string): v is Known => (KNOWN as readonly string[]).includes(v);

/** «Olingan tovar» roʻyxatida summa musbat koʻrsatiladi (balansdan ayrilgan); bekor qilish/qaytarish — manfiy. */
export function bonusUseAmount(amount: string): string {
  if (amount.startsWith("-")) return amount.slice(1);
  return amount === "0.00" ? amount : `-${amount}`;
}

/**
 * CH1 (egasi 04.12.2026): taʼminotchi aktida «Chegirma (bonus) hisobi» — qarz jadvali ostida, maʼlumot uchun (chegirma qarzdan
 * ayrilmaydi, SPEC 5.1). Davr boshi + tasdiqlangan chegirmalar − bonus hisobidan olingan tovar = davr oxiri.
 */
export function ActBonusSection(props: { bonus: ActBonus }) {
  const t = useTranslations("debts.act.bonus");
  const b = props.bonus;
  const grid = "grid grid-cols-[84px_minmax(0,1fr)_116px] md:grid-cols-[110px_190px_minmax(0,1fr)_150px]";
  const what = (l: ActBonusLine) => {
    const kind = t(`docType.${isKnown(l.docType) ? l.docType : "other"}`);
    const receipt =
      l.docType === "BNS" && l.receiptNumber
        ? t("forReceipt", { number: l.receiptNumber, date: formatIsoDate(l.receiptDate ?? l.date) })
        : null;
    return [kind, receipt].filter(Boolean).join(" · ");
  };

  const sum = (label: string, value: string) => (
    <div className={cn(grid, "border-b border-border bg-table-header font-semibold")}>
      <div className="col-span-2 px-2 py-1.5 md:col-span-3">{label}</div>
      <div className="whitespace-nowrap px-2 py-1.5 text-right tabular-nums">{formatMoney(value)}</div>
    </div>
  );
  const section = (label: string) => (
    <div className="border-b border-border bg-surface px-2 py-1.5 text-caption font-medium text-text-secondary">{label}</div>
  );
  const line = (l: ActBonusLine, amount: string) => (
    <div key={`${l.docType}:${l.docId}:${l.amount}`} className={cn(grid, "border-b border-border bg-surface")}>
      <div className="whitespace-nowrap px-2 py-1.5 text-text-secondary">{formatIsoDate(l.date)}</div>
      <div className="hidden min-w-0 whitespace-nowrap px-2 py-1.5 font-mono text-caption md:block">{l.docNumber}</div>
      <div className="min-w-0 px-2 py-1.5">
        <span className="font-mono text-caption md:hidden">{l.docNumber} · </span>
        {what(l)}
      </div>
      <div className="whitespace-nowrap px-2 py-1.5 text-right tabular-nums">{formatMoney(amount)}</div>
    </div>
  );
  const none = <div className="border-b border-border bg-surface px-2 py-1.5 text-text-secondary">{t("none")}</div>;

  return (
    <section className="flex flex-col gap-2" aria-label={t("title")} data-testid="act-bonus">
      <div className="flex items-center gap-2">
        <Gift className="size-4 text-text-secondary" strokeWidth={1.5} aria-hidden />
        <h3 className="text-body font-semibold">{t("title")}</h3>
      </div>
      <p className="text-caption text-text-secondary">{t("hint")}</p>
      <div className="overflow-hidden rounded-[2px] border border-b-0 border-border text-table">
        <div className={cn(grid, "border-b border-border bg-table-header text-caption font-medium text-text-secondary")}>
          <div className="px-2 py-1.5">{t("col.date")}</div>
          <div className="hidden px-2 py-1.5 md:block">{t("col.doc")}</div>
          <div className="px-2 py-1.5">{t("col.what")}</div>
          <div className="px-2 py-1.5 text-right">{t("col.amount")}</div>
        </div>
        {sum(t("opening"), b.opening)}
        {section(t("accruals"))}
        {b.accruals.length ? b.accruals.map((l) => line(l, l.amount)) : none}
        {sum(t("accrued"), b.accrued)}
        {section(t("uses"))}
        {b.uses.length ? b.uses.map((l) => line(l, bonusUseAmount(l.amount))) : none}
        {sum(t("used"), b.used)}
        {sum(t("closing"), b.closing)}
      </div>
      <p className="text-caption text-text-secondary">
        {t("formula", {
          o: formatMoney(b.opening),
          a: formatMoney(b.accrued),
          u: formatMoney(b.used),
          z: formatMoney(b.closing),
        })}
      </p>
    </section>
  );
}
