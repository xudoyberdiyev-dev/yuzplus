/**
 * KOʻCH (koʻchish ustasi): faylning har varagʻi nima ekanini sarlavhalardan taxmin qilish — sof funksiyalar.
 * Taxmin foydalanuvchiga koʻrsatiladi va u oʻzgartira oladi (yakuniy tekshiruv — serverda, mavjud import qoidalari bilan).
 */
import { autoMap, normHeader, PRODUCT_FIELDS } from "@/features/products/import-model";

export type SheetKind = "PRODUCTS" | "CUSTOMERS" | "SUPPLIERS" | "GOODS" | "CUSTOMER_DEBT" | "SUPPLIER_DEBT" | "MONEY" | "UNKNOWN";

export const SHEET_KINDS: SheetKind[] = [
  "PRODUCTS",
  "CUSTOMERS",
  "SUPPLIERS",
  "GOODS",
  "CUSTOMER_DEBT",
  "SUPPLIER_DEBT",
  "MONEY",
  "UNKNOWN",
];

/** Boshlangʻich qoldiq importi (`/api/opening-import/*`) oʻzi oʻqiydigan varaqlar. */
export const OPENING_KINDS: SheetKind[] = ["GOODS", "CUSTOMER_DEBT", "SUPPLIER_DEBT", "MONEY"];

export interface SheetGuess {
  kind: SheetKind;
  /** Sarlavha qatori, 1 dan (import ustalaridagi `hdr` bilan bir xil). */
  header: number;
  /** «low» — mijoz/taʼminotchi farqi aniqlanmadi yoki belgilar kam: foydalanuvchi tekshirsin. */
  confidence: "high" | "low";
}

const has = (tokens: string[], words: string[]) => tokens.some((t) => words.some((w) => t === w || t.startsWith(w)));
const count = (tokens: string[], words: string[]) => words.filter((w) => tokens.some((t) => t === w || t.startsWith(w))).length;

const QTY = ["kolichestvo", "kolvo", "soni", "miqdor", "ostatok", "qoldiq", "ostatoknakonec"];
const BATCH = ["seriya", "partiya", "seriy"];
const EXPIRY = ["srokgodnosti", "godendo", "yaroqlilik", "yaroqlimuddati"];
const WAREHOUSE = ["sklad", "ombor"];
const PARTY = ["kontragent", "klient", "mijoz", "postavshik", "taminotchi", "yetkazibberuvchi", "pokupatel", "xaridor", "inn", "stir"];
const AMOUNT = ["summa", "debet", "kredit", "saldo", "qarz", "dolg", "zadoljennost", "zadolzhennost"];
const MONEY = ["kassa", "bank", "hisobraqami", "hisob", "schet"];
const CONTACT = ["adres", "manzil", "telefon", "tel", "limit", "region", "hudud", "otsrochka", "ocrochka", "tolovmuddati"];
/** Mahsulot kartasiga xos ustunlar (qoldiq hisobotida boʻlmaydi). */
const PRODUCT_STRONG = new Set(["ikpu", "farmId", "maker", "cat", "classifier", "form", "dose", "vat"]);

const SUPPLIER_HINT = ["postavshik", "taminotchi", "yetkazib", "kreditor", "60"];
const CUSTOMER_HINT = ["klient", "mijoz", "pokupatel", "xaridor", "debitor", "62"];

/** Varaq nomi va sarlavha oldidagi sarlavha matnlaridan (masalan «Счёт 62») mijoz/taʼminotchi belgisi. */
function sideOf(texts: string[]): "CUSTOMER" | "SUPPLIER" | null {
  const raw = texts.map((s) => String(s ?? "").toLowerCase());
  const tokens = texts.map(normHeader);
  const hit = (hints: string[]) =>
    hints.some((h) => (/^\d+$/.test(h) ? raw.some((r) => new RegExp(`(^|\\D)${h}(\\D|$)`).test(r)) : tokens.some((t) => t.includes(h))));
  const s = hit(SUPPLIER_HINT);
  const c = hit(CUSTOMER_HINT);
  if (s === c) return null;
  return s ? "SUPPLIER" : "CUSTOMER";
}

interface Scored {
  kind: SheetKind;
  score: number;
}

/** Bitta sarlavha (bir yoki ikki qator birlashgan) boʻyicha eng mos tur. */
function scoreHeader(cells: string[]): Scored {
  const tokens = cells.map((c) => normHeader(c).replace(/[^a-z]/g, "")).filter((t) => t !== "");
  if (tokens.length < 2) return { kind: "UNKNOWN", score: 0 };
  const qty = has(tokens, QTY);
  const party = has(tokens, PARTY);
  const amount = has(tokens, AMOUNT);
  const product = Object.keys(autoMap(PRODUCT_FIELDS, cells)).filter((k) => PRODUCT_STRONG.has(k)).length;

  const out: Scored[] = [];
  if (qty) out.push({ kind: "GOODS", score: 2 + 2 * count(tokens, BATCH) + 2 * count(tokens, EXPIRY) + count(tokens, WAREHOUSE) });
  if (party && amount && !qty) out.push({ kind: "CUSTOMER_DEBT", score: 4 });
  if (!party && amount && !qty && has(tokens, MONEY)) out.push({ kind: "MONEY", score: 4 });
  if (party && !amount && !qty) out.push({ kind: "CUSTOMERS", score: 2 + count(tokens, CONTACT) });
  if (!qty && product > 0) out.push({ kind: "PRODUCTS", score: 1 + 2 * product });
  return out.sort((a, b) => b.score - a.score)[0] ?? { kind: "UNKNOWN", score: 0 };
}

/**
 * Varaq turini taxmin qilish: birinchi 12 qatordan sarlavhani qidiradi (SmartUp ikki qatorli sarlavhasi — ikki qator birga),
 * soʻng mijoz/taʼminotchi tomonini varaq nomi va sarlavha ustidagi matndan aniqlaydi.
 */
export function guessSheet(name: string, rows: string[][]): SheetGuess {
  let best: Scored & { header: number } = { kind: "UNKNOWN", score: 0, header: 1 };
  const top = rows.slice(0, 12);
  top.forEach((row, i) => {
    const one = scoreHeader(row.map(String));
    const two = i + 1 < top.length ? scoreHeader([...row, ...(top[i + 1] ?? [])].map(String)) : one;
    // Ikki qatorli sarlavha faqat aniq yaxshiroq boʻlsa; sarlavha qatori — pastkisi (maʼlumot undan keyin boshlanadi).
    const pick = two.score > one.score + 1 ? { ...two, header: i + 2 } : { ...one, header: i + 1 };
    if (pick.score > best.score) best = pick;
  });
  if (best.score < 3) return { kind: "UNKNOWN", header: best.header, confidence: "low" };

  if (best.kind === "CUSTOMER_DEBT" || best.kind === "CUSTOMERS") {
    const above = rows.slice(0, best.header).flat().map(String);
    const side = sideOf([name, ...above]);
    const supplier = side === "SUPPLIER";
    const kind: SheetKind =
      best.kind === "CUSTOMERS" ? (supplier ? "SUPPLIERS" : "CUSTOMERS") : supplier ? "SUPPLIER_DEBT" : "CUSTOMER_DEBT";
    return { kind, header: best.header, confidence: side ? "high" : "low" };
  }
  return { kind: best.kind, header: best.header, confidence: best.score >= 4 ? "high" : "low" };
}
