"use client";

import { useSyncExternalStore } from "react";

/**
 * SA4-2 (dizayn «Qoidalar» → Xabarlar): shablon muharriridagi «Namuna» paneli ochiq/yopiqligi boshqa shablonga oʻtganda saqlanadi.
 * Brauzer xotirasida; standart — yopiq (planshet/telefon; keng ekranda panel doim koʻrinadi).
 */
export const TEMPLATE_PREVIEW_KEY = "yuzplus.platform.templatePreview";
const EVENT = "yuzplus:template-preview";

export function getTemplatePreviewOpen(): boolean {
  try {
    return window.localStorage.getItem(TEMPLATE_PREVIEW_KEY) === "open";
  } catch {
    return false;
  }
}

export function setTemplatePreviewOpen(open: boolean): void {
  try {
    if (open) window.localStorage.setItem(TEMPLATE_PREVIEW_KEY, "open");
    else window.localStorage.removeItem(TEMPLATE_PREVIEW_KEY);
  } catch {
    // xotira yoʻq — faqat shu sahifada
  }
  window.dispatchEvent(new Event(EVENT));
}

function subscribe(onChange: () => void): () => void {
  window.addEventListener(EVENT, onChange);
  window.addEventListener("storage", onChange);
  return () => {
    window.removeEventListener(EVENT, onChange);
    window.removeEventListener("storage", onChange);
  };
}

export function useTemplatePreviewOpen(): [boolean, (open: boolean) => void] {
  const open = useSyncExternalStore(subscribe, getTemplatePreviewOpen, () => false);
  return [open, setTemplatePreviewOpen];
}
