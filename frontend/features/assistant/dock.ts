import { create } from "zustand";

/**
 * «Yordam» tugmasi holati (kichik global holat): `open` — oyna ochiq; `docked` — pastki oʻngdagi tugma sahifa tugmasini
 * (jadval, sahifalash, «Saqlash», oyna tugmalari) toʻsadi, shuning uchun u yashirilib, topbarda kichik belgi chiqadi
 * (PLAN → TK-14: «Tugma … toʻssa — oʻsha sahifada kichik belgi»).
 */
export const useHelpDock = create<{ open: boolean; docked: boolean; setOpen: (v: boolean) => void; setDocked: (v: boolean) => void }>(
  (set) => ({
    open: false,
    docked: false,
    setOpen: (open) => set({ open }),
    setDocked: (docked) => set((s) => (s.docked === docked ? s : { docked })),
  }),
);

export const HELP_ATTR = "data-help-widget";

const INTERACTIVE =
  'button, a[href], input, select, textarea, label, [role="tab"], [role="button"], [role="link"], [role="checkbox"], [role="switch"], [tabindex]:not([tabindex="-1"])';

/** Tugma egallaydigan joy (fixed: oʻngdan va pastdan 24 px, ~140×44). */
export function buttonRect(w: number, h: number) {
  return { left: w - 24 - 140, top: h - 24 - 44, right: w - 24, bottom: h - 24 };
}

/** Pastki oʻngdagi tugma ostida bosiladigan element bormi yoki boshqa oyna (dialog) ochiqmi. */
export function shouldDock(doc: Document, w: number, h: number): boolean {
  if (doc.querySelector(`[role="dialog"]:not(#help-panel), [aria-modal="true"]`)) return true;
  if (typeof doc.elementsFromPoint !== "function") return false;
  const r = buttonRect(w, h);
  // 5×3 nuqta (tugmaning har joyi): sahifa tugmasining markazi qayerga tushsa ham ushlanadi
  const points: [number, number][] = [];
  for (const fx of [0.03, 0.25, 0.5, 0.75, 0.97]) {
    for (const fy of [0.1, 0.5, 0.9]) points.push([r.left + (r.right - r.left) * fx, r.top + (r.bottom - r.top) * fy]);
  }
  for (const [x, y] of points) {
    const under = doc.elementsFromPoint(x, y).find((n) => !n.closest(`[${HELP_ATTR}]`));
    if (under?.closest(INTERACTIVE)) return true;
  }
  return false;
}
