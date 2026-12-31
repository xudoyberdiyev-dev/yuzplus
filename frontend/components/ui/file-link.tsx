"use client";

import { useTranslations } from "next-intl";
import { useEffect, type AnchorHTMLAttributes, type MouseEvent } from "react";
import { downloadFile, openFile, setFileTexts } from "@/lib/files";

/** Ilova ildizida bir marta (`app/providers.tsx`): `lib/files` xabarlariga tanlangan til matnlarini beradi. */
export function FileMessages() {
  const t = useTranslations("ui.file");
  useEffect(() => {
    setFileTexts({
      preparing: t("preparing"),
      downloadFailed: t("downloadFailed"),
      tooMany: t("tooMany"),
      unavailable: t("unavailable"),
      unavailableText: t("unavailableText"),
      // Texnik ishlar soatlab choʻzilishi mumkin: daqiqadan uzoq boʻlsa — daqiqada (yuqoriga yaxlitlab)
      unavailableRetry: (n) => (n < 60 ? t("unavailableRetry", { n }) : t("unavailableRetryMinutes", { n: Math.ceil(n / 60) })),
      unauthorized: t("unauthorized"),
      forbidden: t("forbidden"),
      retryIn: (n) => t("retryIn", { n }),
    });
    return () => setFileTexts(null);
  }, [t]);
  return null;
}

export interface FileLinkProps extends Omit<AnchorHTMLAttributes<HTMLAnchorElement>, "href" | "target" | "rel" | "download"> {
  href: string;
  /** Berilsa — yuklab olish (Excel, ZIP), qiymati — server nom bermagandagi fayl nomi; berilmasa — yangi oynada ochish (PDF, rasm). */
  download?: boolean | string;
}

/**
 * Server fayliga havola. Oddiy bosishda `lib/files` orqali: yuklab olishda xato (429, 403 …) — bildirishnoma, yangi oynada — server xato sahifasi.
 * Ctrl/Shift/oʻrta tugma — brauzerning odatdagi xatti-harakati.
 */
export function FileLink({ href, download, onClick, children, ...rest }: FileLinkProps) {
  function handleClick(e: MouseEvent<HTMLAnchorElement>) {
    onClick?.(e);
    if (e.defaultPrevented || e.button !== 0 || e.ctrlKey || e.metaKey || e.shiftKey || e.altKey) return;
    e.preventDefault();
    if (download) void downloadFile(href, typeof download === "string" ? download : undefined);
    else void openFile(href);
  }
  return (
    <a href={href} {...(download ? { download } : { target: "_blank", rel: "noopener noreferrer" })} {...rest} onClick={handleClick}>
      {children}
    </a>
  );
}
