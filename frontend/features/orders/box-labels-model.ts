// ET (egasi 01.12.2026): quti etiketkalari — sof qism (testlar bilan). ET2 (egasi 08.12.2026 13:45 tasdiqladi): yangi koʻrinish —
// design/etiketka-v2/etiketka-D.html (D variant, yakuniy): 57,5 × 60 mm (217 × 227 px @96 dpi), faqat qora, har qutiga bitta,
// raqam «JAMI/N». QR-kod, mijoz manzili va faktura raqami YOʻQ.

export type BoxKind = "ORIGINAL" | "SBOR" | "XALTA";
export type Split = { original: number; sbor: number; bag: number };

export type LabelData = {
  seller: string;
  printed: string;
  contract: string | null;
  customer: string;
  order: string;
  total: number;
  box: number;
  kind: BoxKind;
  split: Split;
};

/** Raqamlash: avval original, keyin sbor, oxirida xalta. */
export function kindOf(s: Split, box: number): BoxKind {
  if (box <= s.original) return "ORIGINAL";
  return box <= s.original + s.sbor ? "SBOR" : "XALTA";
}

export function splitSum(s: Split): number {
  return s.original + s.sbor + s.bag;
}

/** «3, 7, 9-11» → [3, 7, 9, 10, 11]; xato yoki chegaradan tashqari — null. */
export function parseBoxes(input: string, total: number): number[] | null {
  const out = new Set<number>();
  const parts = input
    .split(/[,\s;]+/)
    .map((p) => p.trim())
    .filter(Boolean);
  if (parts.length === 0) return null;
  for (const p of parts) {
    const m = /^(\d+)(?:\s*[-–]\s*(\d+))?$/.exec(p);
    if (!m) return null;
    const a = Number(m[1]);
    const b = m[2] ? Number(m[2]) : a;
    if (a < 1 || b < a || b > total) return null;
    for (let i = a; i <= b; i++) out.add(i);
  }
  return [...out].sort((x, y) => x - y);
}

export type Font = { size: number; line: number };

/** ET2: mijoz nomi yirik (20 px ≈ 5,3 mm), uzun boʻlsa shrift kichrayadi; 3 qatordan oshmaydi (qisqartirilmaydi — kichrayadi). */
export function customerFont(text: string): Font {
  const n = text.trim().length;
  if (n <= 40) return { size: 20, line: 21 };
  if (n <= 52) return { size: 16, line: 17 };
  if (n <= 66) return { size: 13, line: 14 };
  if (n <= 84) return { size: 11, line: 12 };
  return { size: 9, line: 10 };
}

/** ET2: shartnoma raqami bir qatorda (nowrap): ≤ 8 belgi — 30 px, ≤ 11 — 24 px, ≤ 16 — 19 px, uzunroq — sigʻguncha kichrayadi. */
export function contractFont(text: string): number {
  const n = text.trim().length;
  if (n <= 8) return 30;
  if (n <= 11) return 24;
  if (n <= 16) return 19;
  if (n <= 20) return 15;
  return 12;
}

/** ET2: quti raqami «JAMI/N» — eng yirik (54 px ≈ 14 mm); uzun boʻlsa kichrayadi (10/10 — 46 px). */
export function boxFont(text: string): number {
  const n = text.length;
  if (n <= 4) return 54;
  if (n <= 5) return 46;
  if (n <= 6) return 38;
  return 32;
}

function esc(v: string | number | null | undefined): string {
  return String(v ?? "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c] ?? c);
}

/** Bitta etiketka (dizayn design/etiketka-v2/etiketka-D.html bilan aynan bir xil oʻlcham va shriftlar). */
export function labelHtml(d: LabelData): string {
  const cf = customerFont(d.customer);
  const contract = d.contract?.trim() ? d.contract.trim() : "—";
  const num = `${d.total}/${d.box}`;
  return `<div class="label" style="width:217px;height:227px;box-sizing:border-box;background:#fff;color:#000;font-family:Inter,Arial,sans-serif;overflow:hidden;padding:5px 7px;display:flex;flex-direction:column;gap:3px">
  <div style="display:flex;justify-content:space-between;gap:4px;font-size:7px;font-weight:600;border-bottom:1.5px solid #000;padding-bottom:1px"><span style="min-width:0;overflow:hidden;white-space:nowrap">${esc(d.seller)}</span><span style="white-space:nowrap">${esc(d.printed)}</span></div>
  <div data-field="customer" style="font-size:${cf.size}px;line-height:${cf.line}px;max-height:${cf.line * 3}px;overflow:hidden;font-weight:800;overflow-wrap:anywhere">${esc(d.customer)}</div>
  <div style="border:2px solid #000;border-radius:4px;text-align:center;padding:1px 3px 2px">
    <div style="font-size:9px;font-weight:700;line-height:11px">SHARTNOMA №</div><div data-field="contract" style="font-size:${contractFont(contract)}px;line-height:30px;font-weight:800;white-space:nowrap;overflow:hidden">${esc(contract)}</div>
  </div>
  <div style="font-size:11px;text-align:center;margin-top:2px">Original: <b>${d.split.original}</b> · Sbor: <b>${d.split.sbor}</b> · Xalta: <b>${d.split.bag}</b></div>
  <div style="display:flex;align-items:center;justify-content:space-between;gap:4px;margin-top:auto;border-top:1.5px solid #000;padding-top:3px">
    <div data-field="kind" style="background:#000;color:#fff;font-size:17px;font-weight:800;padding:3px 7px;border-radius:3px;-webkit-print-color-adjust:exact;print-color-adjust:exact">${d.kind}</div>
    <div data-field="box" style="font-size:${boxFont(num)}px;line-height:52px;font-weight:800;letter-spacing:-2px;white-space:nowrap">${num}</div>
  </div>
  <div style="font-size:7px;font-family:monospace;text-align:right">${esc(d.order)}</div>
</div>`;
}

/** Chop etish hujjati: har etiketka alohida sahifa, @page 57.5mm 60mm (termoprinter). */
export function printDocument(labels: LabelData[], title: string): string {
  return `<!doctype html><html lang="uz"><head><meta charset="utf-8"><title>${esc(title)}</title>
<style>
@page { size: 57.5mm 60mm; margin: 0; }
html, body { margin: 0; padding: 0; background: #fff; }
.sheet { width: 57.5mm; height: 60mm; overflow: hidden; break-after: page; page-break-after: always; display: flex; align-items: flex-start; justify-content: flex-start; }
.sheet:last-child { break-after: auto; page-break-after: auto; }
@media screen { body { background: #e5e7eb; padding: 12px; } .sheet { margin: 0 auto 12px; background: #fff; } }
</style></head><body>${labels.map((l) => `<div class="sheet">${labelHtml(l)}</div>`).join("")}</body></html>`;
}
