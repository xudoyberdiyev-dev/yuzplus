"use client";

import { Bookmark, ChevronRight, FileSpreadsheet, ListFilter, Printer, Trash2, X } from "lucide-react";
import Link from "next/link";
import { useSearchParams } from "next/navigation";
import { useTranslations } from "next-intl";
import { useEffect, useRef, useState } from "react";
import { Button } from "@/components/ui/button";
import { Modal } from "@/components/ui/modal";
import { TextField } from "@/components/ui/text-field";
import { toast } from "@/components/ui/toast";
import { usePeriodState, type PeriodState } from "@/features/home/period-picker";
import {
  checkFilter,
  hrefFromFilter,
  MAX_FILTER_NAME,
  MAX_FILTERS_PER_REPORT,
  paramsFromHref,
  reportKeyFromHref,
} from "@/lib/report-prefs";
import { parseReports, customRangeFromParams, presetFromParam, SAVED_REPORTS_KEY, type SavedReport } from "@/lib/saved-reports";
import { useDeleteFilter, useReportPrefs, useSaveFilter } from "./prefs-api";

/** Eski (brauzer xotirasidagi) «Mening hisobotlarim» — bir marta serverga koʻchiriladi va oʻchiriladi. */
function takeLegacy(): SavedReport[] {
  try {
    const list = parseReports(localStorage.getItem(SAVED_REPORTS_KEY));
    localStorage.removeItem(SAVED_REPORTS_KEY);
    return list;
  } catch {
    return [];
  }
}

/** Hisobot davri: saqlangan hisobotdan ochilsa URL'dagi `period` qoʻllanadi; `from`/`to` (ISO, DH1 drill-down) — ixtiyoriy davr. */
export function useReportPeriod(): PeriodState {
  const params = useSearchParams();
  return usePeriodState(presetFromParam(params.get("period")), customRangeFromParams(params.get("from"), params.get("to")));
}

/** «Saqlash» (prototip Reports — askSave): joriy hisobot filtrlarini nom bilan serverga saqlaydi (V1Y-5 K6). */
export function SaveReportButton({ href, defaultName }: { href: string; defaultName: string }) {
  const t = useTranslations("reports.saved");
  const prefs = useReportPrefs();
  const save = useSaveFilter();
  const [open, setOpen] = useState(false);
  const [name, setName] = useState("");
  const [error, setError] = useState<string | undefined>();
  const reportKey = reportKeyFromHref(href);

  function submit() {
    if (!reportKey || save.isPending) return;
    const params = paramsFromHref(href);
    const r = checkFilter(prefs.data?.filters ?? [], reportKey, name.trim() || defaultName, params);
    if (!r.ok) {
      setError(
        r.error === "tooLong"
          ? t("tooLong", { max: MAX_FILTER_NAME })
          : r.error === "limit"
            ? t("limit", { max: MAX_FILTERS_PER_REPORT })
            : r.error === "tooLarge"
              ? t("tooLarge")
              : t("empty"),
      );
      return;
    }
    save.mutate(
      { reportKey, name: r.name, params },
      {
        onSuccess: () => {
          setOpen(false);
          toast({ tone: "success", title: t("done") });
        },
        onError: (e) => setError(e.message),
      },
    );
  }

  if (!reportKey) return null;
  return (
    <>
      <Button
        variant="secondary"
        icon={Bookmark}
        onClick={() => {
          setName("");
          setError(undefined);
          setOpen(true);
        }}
      >
        {t("save")}
      </Button>
      <Modal
        open={open}
        onClose={() => setOpen(false)}
        title={t("title")}
        size="sm"
        primaryAction={{ label: t("save"), onClick: submit, loading: save.isPending }}
      >
        <div className="flex flex-col gap-3">
          <p className="text-caption text-text-secondary">{t("hint")}</p>
          <TextField
            label={t("name")}
            value={name}
            onChange={(v) => {
              setName(v);
              setError(undefined);
            }}
            placeholder={defaultName}
            maxLength={MAX_FILTER_NAME + 10}
            error={error}
            autoFocus
            onKeyDown={(e) => {
              if (e.key === "Enter") submit();
            }}
          />
        </div>
      </Modal>
    </>
  );
}

/** Hisobot sarlavhasidagi «Filtrlar» menyusi: shu hisobotning saqlangan filtrlari — tanlab qoʻllash, oʻchirish (V1Y-5 K6). */
export function SavedFilters({ href }: { href: string }) {
  const t = useTranslations("reports.saved");
  const prefs = useReportPrefs();
  const remove = useDeleteFilter();
  const [open, setOpen] = useState(false);
  const reportKey = reportKeyFromHref(href);
  if (!reportKey) return null;
  const list = (prefs.data?.filters ?? []).filter((f) => f.reportKey === reportKey);
  return (
    <div className="relative">
      <Button variant="secondary" icon={ListFilter} aria-expanded={open} aria-haspopup="menu" onClick={() => setOpen((o) => !o)}>
        {t("filters")}
        {list.length > 0 ? <span className="ml-0.5 text-caption text-text-secondary">{list.length}</span> : null}
      </Button>
      {open ? (
        <>
          <div className="fixed inset-0 z-40" onClick={() => setOpen(false)} aria-hidden />
          <div
            role="menu"
            aria-label={t("filtersTitle")}
            className="absolute top-11 right-0 z-50 max-h-[420px] w-[280px] overflow-y-auto rounded-card border border-border bg-surface p-1 shadow-overlay"
          >
            <div className="px-2.5 pt-2 pb-1.5 text-caption text-text-disabled">{t("filtersTitle")}</div>
            {prefs.isPending ? (
              <div className="px-2.5 py-2 text-caption text-text-secondary">{t("loading")}</div>
            ) : prefs.isError ? (
              <div className="px-2.5 py-2 text-caption text-danger">{t("loadError")}</div>
            ) : list.length === 0 ? (
              <div className="px-2.5 py-2 text-caption text-text-secondary">{t("filtersEmpty")}</div>
            ) : (
              list.map((f) => {
                const target = hrefFromFilter(f);
                return (
                  <div key={f.id} className="flex items-center gap-1 rounded-md hover:bg-background">
                    <button
                      type="button"
                      role="menuitem"
                      className="flex min-h-9 min-w-0 flex-1 items-center px-2.5 text-left text-body"
                      onClick={() => {
                        setOpen(false);
                        // Toʻliq ochish: hisobot holati (davr, guruh) URL'dan faqat birinchi chizishda oʻqiladi.
                        window.location.assign(target);
                      }}
                    >
                      <span className="truncate">{f.name}</span>
                    </button>
                    <button
                      type="button"
                      aria-label={t("remove", { name: f.name })}
                      disabled={remove.isPending}
                      className="rounded-sm p-1.5 text-text-secondary hover:text-danger"
                      onClick={() =>
                        remove.mutate(f.id, {
                          onSuccess: () => toast({ tone: "success", title: t("removed") }),
                          onError: (e) => toast({ tone: "danger", title: e.message }),
                        })
                      }
                    >
                      <Trash2 size={16} strokeWidth={1.5} aria-hidden />
                    </button>
                  </div>
                );
              })
            )}
          </div>
        </>
      ) : null}
    </div>
  );
}

/** Katalogdagi «Mening hisobotlarim» (prototip — SavedViews yorliqlari): barcha hisobotlarning saqlangan filtrlari. Boʻsh boʻlsa koʻrsatilmaydi. */
export function MyReports({ allowed }: { allowed: (href: string) => boolean }) {
  const t = useTranslations("reports.saved");
  const prefs = useReportPrefs();
  const save = useSaveFilter();
  const remove = useDeleteFilter();
  const migrated = useRef(false);
  // Eski brauzer xotirasidagi yozuvlar — bir marta serverga (faqat mijozda).
  useEffect(() => {
    if (migrated.current || !prefs.data) return;
    migrated.current = true;
    for (const r of takeLegacy().reverse()) {
      const reportKey = reportKeyFromHref(r.href);
      if (reportKey) save.mutate({ reportKey, name: r.name, params: paramsFromHref(r.href) });
    }
  }, [prefs.data, save]);
  const visible = (prefs.data?.filters ?? []).filter((f) => allowed(hrefFromFilter(f)));
  if (visible.length === 0) return null;
  return (
    <section className="flex flex-col gap-2" aria-labelledby="reports-mine">
      <h2 id="reports-mine" className="text-body font-semibold">
        {t("mine")}
      </h2>
      <ul className="flex gap-6 overflow-x-auto border-b border-border">
        {visible.map((f) => (
          <li key={f.id} className="group -mb-px flex flex-none items-center gap-1 border-b-2 border-transparent hover:border-border">
            <Link
              href={hrefFromFilter(f)}
              className="flex h-[38px] items-center px-0.5 text-caption text-text-secondary hover:text-text-primary"
            >
              {f.name}
            </Link>
            <button
              type="button"
              aria-label={t("remove", { name: f.name })}
              disabled={remove.isPending}
              className="rounded-sm p-0.5 text-text-secondary opacity-60 hover:opacity-100 focus-visible:opacity-100"
              onClick={() => remove.mutate(f.id, { onError: (e) => toast({ tone: "danger", title: e.message }) })}
            >
              <X size={14} strokeWidth={1.5} aria-hidden />
            </button>
          </li>
        ))}
      </ul>
    </section>
  );
}

/** Hisobot sarlavhasi amallari (prototip Reports): «Saqlash», «Chop etish», asosiy — «Excelʼga yuklab olish». */
export function ReportActions({ href, defaultName, exportHref }: { href: string; defaultName: string; exportHref: string | null }) {
  const t = useTranslations("reports");
  return (
    <div className="flex flex-wrap items-center gap-2 print:hidden">
      <SavedFilters href={href} />
      <SaveReportButton href={href} defaultName={defaultName} />
      <Button variant="secondary" icon={Printer} onClick={() => window.print()}>
        {t("print")}
      </Button>
      <Button
        icon={FileSpreadsheet}
        disabled={!exportHref}
        onClick={() => {
          if (!exportHref) return;
          const a = document.createElement("a");
          a.href = exportHref;
          a.download = "";
          a.click();
        }}
      >
        {t("export")}
      </Button>
    </div>
  );
}

/** Non-krosh (prototip Reports): «Hisobotlar › <hisobot>». */
export function ReportCrumbs({ title }: { title: string }) {
  const t = useTranslations("reports");
  return (
    <nav aria-label={t("crumbs")} className="mb-2 flex items-center gap-1 text-caption text-text-secondary print:hidden">
      <Link href="/reports" className="hover:underline">
        {t("back")}
      </Link>
      <ChevronRight size={14} strokeWidth={1.5} aria-hidden />
      <span className="text-text-primary" aria-current="page">
        {title}
      </span>
    </nav>
  );
}
