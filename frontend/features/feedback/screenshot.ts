/**
 * TK-14 «Muammo yuborish»: ekran rasmi brauzerda (modern-screenshot — DOM → canvas, tashqi soʻrovsiz).
 * Maxfiy maydonlar rasmga tushmaydi: parol, bir martalik kod, karta raqami va `data-sensitive` belgili har qanday element
 * nusxada qiymatsiz va toʻq rangli toʻrtburchak bilan yopiladi (jonli sahifa oʻzgarmaydi).
 */

/** Serverdagi chegara bilan bir xil (ProblemReports.MAX_BYTES). */
export const MAX_SCREENSHOT_BYTES = 2 * 1024 * 1024;
export const MAX_COMMENT = 500;

/** Rasmda yashiriladigan element: parol/kod/karta maydoni yoki `data-sensitive` (ichidagilari bilan birga). */
export const SENSITIVE_SELECTOR = [
  'input[type="password"]',
  'input[autocomplete="one-time-code"]',
  'input[autocomplete^="cc-"]',
  "[data-sensitive]",
].join(", ");

/** Rasmga umuman kirmaydigan element (masalan, toast va «Muammo yuborish» oynasining oʻzi). */
export const EXCLUDE_ATTR = "data-screenshot-exclude";

export function isSensitive(node: Node): node is HTMLElement {
  return node instanceof Element && node.matches(SENSITIVE_SELECTOR);
}

/**
 * Nusxadagi maxfiy elementni yopadi: qiymat va matn olib tashlanadi, ustidan toʻq toʻrtburchak.
 * Rang — dizayn tokenidan (`--color-text-primary`), topilmasa — `currentColor`.
 */
export function maskClone(node: Node, maskColor: string) {
  if (!isSensitive(node)) return;
  if (node instanceof HTMLInputElement || node instanceof HTMLTextAreaElement) {
    node.value = "";
    node.setAttribute("value", "");
    node.removeAttribute("placeholder");
  } else {
    node.textContent = "";
  }
  node.style.setProperty("background", maskColor, "important");
  node.style.setProperty("color", "transparent", "important");
  node.style.setProperty("-webkit-text-fill-color", "transparent", "important");
}

/** `filter` uchun: `false` — element rasmga kirmaydi. */
export function includeInScreenshot(node: Node): boolean {
  return !(node instanceof Element) || !node.hasAttribute(EXCLUDE_ATTR);
}

/** Yuboriladigan sahifa yoʻli: faqat pathname — soʻrov satri va # (token, qidiruv matni) yuborilmaydi. */
export function safePagePath(pathname: string): string {
  const cut = pathname.split(/[?#]/)[0] ?? "/";
  return (cut.startsWith("/") ? cut : `/${cut}`).slice(0, 200);
}

export function screenSize(win: Pick<Window, "innerWidth" | "innerHeight" | "devicePixelRatio">): string {
  const ratio = win.devicePixelRatio && win.devicePixelRatio !== 1 ? ` @${Math.round(win.devicePixelRatio * 100) / 100}x` : "";
  return `${win.innerWidth}×${win.innerHeight}${ratio}`;
}

/** Shaffof rang: `transparent`, `rgba(…, 0)` yoki boʻsh. */
export function isTransparent(color: string | null | undefined): boolean {
  if (!color) return true;
  const c = color.replace(/\s+/g, "").toLowerCase();
  return c === "transparent" || /^rgba\(\d+,\d+,\d+,0(\.0+)?\)$/.test(c) || /^rgb\(.*\/0(\.0+)?%?\)$/.test(c);
}

/** Rasm foni: body → html → `--color-background` tokeni — shaffof boʻlmagan birinchisi (shaffof fon JPEG da qora chiqadi). */
export function pageBackground(): string {
  const candidates = [
    getComputedStyle(document.body).backgroundColor,
    getComputedStyle(document.documentElement).backgroundColor,
    getComputedStyle(document.documentElement).getPropertyValue("--color-background").trim(),
  ];
  return candidates.find((c) => !isTransparent(c)) ?? "white";
}

function maskColor(): string {
  const v = getComputedStyle(document.documentElement).getPropertyValue("--color-text-primary").trim();
  return v || "currentColor";
}

/** Koʻrinib turgan qism (viewport) rasmi — JPEG, ≤ 2 MB boʻlguncha sifat/oʻlcham kamaytiriladi. */
export async function captureScreen(): Promise<Blob> {
  const { domToCanvas } = await import("modern-screenshot");
  const color = maskColor();
  const canvas = await domToCanvas(document.body, {
    width: window.innerWidth,
    height: window.innerHeight,
    scale: Math.min(window.devicePixelRatio || 1, 1.5),
    backgroundColor: pageBackground(),
    filter: includeInScreenshot,
    onCloneEachNode: (cloned) => maskClone(cloned, color),
    features: { restoreScrollPosition: true },
    font: false,
    timeout: 5000,
  });
  return shrinkToLimit(canvas);
}

async function toBlob(canvas: HTMLCanvasElement, quality: number): Promise<Blob | null> {
  return new Promise((resolve) => canvas.toBlob(resolve, "image/jpeg", quality));
}

async function shrinkToLimit(source: HTMLCanvasElement): Promise<Blob> {
  let canvas = source;
  for (let attempt = 0; attempt < 6; attempt++) {
    for (const q of [0.85, 0.7, 0.55]) {
      const blob = await toBlob(canvas, q);
      if (blob && blob.size <= MAX_SCREENSHOT_BYTES) return blob;
    }
    const next = document.createElement("canvas");
    next.width = Math.max(1, Math.round(canvas.width * 0.75));
    next.height = Math.max(1, Math.round(canvas.height * 0.75));
    next.getContext("2d")?.drawImage(canvas, 0, 0, next.width, next.height);
    canvas = next;
  }
  throw new Error("screenshot-too-large");
}
