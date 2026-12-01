// ET (egasi 01.12.2026): quti etiketkalari — sof qism (testlar bilan). Dizayn: design/etiketka/Etiketka.dc.html (egasi tasdiqlagan,
// egasining shrift tuzatishlari bilan): 57,5 × 60 mm (217 × 227 px @96 dpi), faqat qora, har qutiga bitta, raqam «JAMI/N».

export type BoxKind = "ORIGINAL" | "SBOR" | "XALTA";
export type Split = { original: number; sbor: number; bag: number };

export type LabelData = {
  seller: string;
  printed: string;
  contract: string | null;
  invoice: string | null;
  customer: string;
  address: string | null;
  order: string;
  total: number;
  box: number;
  kind: BoxKind;
  split: Split;
  /** QR SVG (buyurtma kartasi havolasi) yoki null. */
  qrSvg: string | null;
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

/** Uzun nom/manzil qisqartirilmaydi — shrift kichrayadi (egasi talabi). Dizayn: mijoz 12 px, manzil 9 px. */
export function customerFont(text: string): { size: number; line: number } {
  const n = text.length;
  if (n <= 48) return { size: 12, line: 13 };
  if (n <= 72) return { size: 10.5, line: 12 };
  if (n <= 100) return { size: 9, line: 10 };
  return { size: 8, line: 9 };
}

export function addressFont(text: string): { size: number; line: number } {
  const n = text.length;
  if (n <= 110) return { size: 9, line: 10 };
  if (n <= 150) return { size: 8, line: 9 };
  return { size: 7, line: 8 };
}

function esc(v: string | number | null | undefined): string {
  return String(v ?? "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c] ?? c);
}

/** Bitta etiketka (dizayn bilan aynan bir xil oʻlcham va shriftlar). */
export function labelHtml(d: LabelData): string {
  const cf = customerFont(d.customer);
  const af = addressFont(d.address ?? "");
  return `<div class="label" style="width:217px;height:227px;box-sizing:border-box;padding:6px 7px;background:#fff;color:#000;font-family:Inter,Arial,sans-serif;display:flex;flex-direction:column;gap:3px;overflow:hidden">
  <div style="display:flex;justify-content:space-between;align-items:baseline;gap:4px;font-size:8px;font-weight:600;border-bottom:1px solid #000;padding-bottom:2px">
    <span style="min-width:0;overflow:hidden;white-space:nowrap;text-overflow:clip">${esc(d.seller)}</span><span style="font-family:'JetBrains Mono',monospace;font-weight:500;white-space:nowrap">${esc(d.printed)}</span>
  </div>
  <div style="font-size:9px;line-height:11px"><b>Shartnoma:</b> № ${esc(d.contract ?? "—")} <b style="margin-left:3px">Faktura:</b> № ${esc(d.invoice ?? "—")}</div>
  <div style="font-size:${cf.size}px;line-height:${cf.line}px;font-weight:700;overflow-wrap:anywhere">${esc(d.customer)}</div>
  <div style="font-size:${af.size}px;line-height:${af.line}px;overflow-wrap:anywhere">${esc(d.address ?? "")}</div>
  <div style="font-size:8px;line-height:10px;border-top:1px solid #000;padding-top:2px">Original: <b>${d.split.original}</b> · Sbor: <b>${d.split.sbor}</b> · Xalta: <b>${d.split.bag}</b></div>
  <div style="display:flex;align-items:flex-end;justify-content:space-between;margin-top:auto;gap:4px;width:203px;height:66px">
    <div style="min-width:0">
      <div style="display:inline-block;font-size:9px;font-weight:700;border:1px solid #000;padding:0 4px;line-height:13px">${d.kind}</div>
      <div style="font-size:36px;line-height:38px;font-weight:700;letter-spacing:-1px;white-space:nowrap">${d.total}/${d.box}</div>
      <div style="font-family:'JetBrains Mono',monospace;font-size:8px">${esc(d.order)}</div>
    </div>
    ${d.qrSvg ? `<div style="width:60px;height:60px;flex:none">${d.qrSvg}</div>` : ""}
  </div>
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
.label svg { width: 60px; height: 60px; display: block; }
@media screen { body { background: #e5e7eb; padding: 12px; } .sheet { margin: 0 auto 12px; background: #fff; } }
</style></head><body>${labels.map((l) => `<div class="sheet">${labelHtml(l)}</div>`).join("")}</body></html>`;
}
