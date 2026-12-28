/**
 * Partiya (seriya) raqamining solishtirish kaliti — serverdagi `uz.yuzplus.inventory.BatchKeys.key` ning aynan nusxasi (bazada
 * `yuzplus_batch_key`, V207). Koʻzga bir xil koʻrinadigan ikki yozuv bitta kalitga tushadi: NFKC, koʻrinmas va boshqaruv belgilari
 * olib tashlanadi, barcha boʻsh joylar olib tashlanadi, tire turlari «-», bosh harf, kirill / yunon oʻxshash harflar → lotin
 * («АВ 123» = «AB123»). Raqamning oʻzi (koʻrsatiladigani) oʻzgarmaydi — kalit faqat takrorni topish uchun.
 *
 * Belgi roʻyxatlari serverdagi bilan bir xil boʻlishi shart (Java `BatchKeys` oʻzgarsa — shu fayl ham, `batch-key.test.ts` ham).
 */

/** Koʻrinmas (format) va boshqaruv belgilari — `BatchKeys.INVISIBLE`. */
const INVISIBLE =
  /[\u0001-\u001F\u007F-\u009F\u00AD\u0600-\u0605\u061C\u06DD\u070F\u0890\u0891\u08E2\u180E\u200B-\u200F\u202A-\u202E\u2060-\u2064\u2066-\u206F\uFE00-\uFE0F\uFEFF\uFFF9-\uFFFB]/g;
/** Boʻsh joylar — `BatchKeys.SPACES`. */
const SPACES = /[\u0009-\u000D\u0020\u0085\u00A0\u1680\u2000-\u200A\u2028\u2029\u202F\u205F\u3000]/g;
/** Tire turlari — `BatchKeys.DASHES`. */
const DASHES =
  /[\u002D\u058A\u05BE\u1400\u1806\u2010-\u2015\u2043\u2212\u2E17\u2E1A\u2E3A\u2E3B\u2E40\u2E5D\u301C\u3030\u30A0\uFE31\uFE32\uFE58\uFE63\uFF0D]/g;
/** Kirill va yunon bosh harflari → koʻzga bir xil lotin harfi — `BatchKeys.LOOKALIKE` / `LATIN`. */
const LOOKALIKE =
  "\u0410\u0412\u0421\u0415\u041D\u041A\u041C\u041E\u0420\u0422\u0425\u0423\u0406\u0408\u0405\u04AE" +
  "\u04C0\u051A\u051C" +
  "\u0391\u0392\u0395\u0396\u0397\u0399\u039A\u039C\u039D\u039F\u03A1\u03A4\u03A5\u03A7";
const LATIN = "ABCEHKMOPTXYIJSY" + "IQW" + "ABEZHIKMNOPTYX";

/** Bonus partiya qoʻshimchasi — `BatchKeys.BONUS_SUFFIX`. */
export const BONUS_SUFFIX = "-B";

/**
 * Bosh harf + oʻxshash harf jadvali (indeks — UTF-16 belgi): lotin U+0061–017F, yunon U+0370–03FF, kirill U+0400–052F — `BatchKeys.FOLD`.
 * Java `Character.toUpperCase(char)` — oddiy (bitta belgi → bitta belgi) moslik: JS `toUpperCase` bir nechta belgi bersa («ŉ» → «ʼN»,
 * «ΐ»), belgi oʻzgarmaydi.
 */
const FOLD: string[] = (() => {
  const m: string[] = [];
  for (let c = 0; c < 0x530; c++) {
    const ch = String.fromCharCode(c);
    const cased = (c >= 0x61 && c <= 0x7a) || (c >= 0xe0 && c <= 0x17f) || c >= 0x370;
    let u = ch;
    if (cased) {
      const up = ch.toUpperCase();
      u = up.length === 1 ? up : ch;
    }
    const k = LOOKALIKE.indexOf(u);
    m.push(k >= 0 ? LATIN.charAt(k) : u);
  }
  return m;
})();

/** Solishtirish kaliti (xato bermaydi; `null` / `undefined` → boʻsh satr). */
export function batchKey(s: string | null | undefined): string {
  if (s == null) return "";
  const t = s.normalize("NFKC").replace(INVISIBLE, "").replace(SPACES, "").replace(DASHES, "-");
  let out = "";
  for (let i = 0; i < t.length; i++) {
    const c = t.charCodeAt(i);
    out += c < FOLD.length ? FOLD[c] : t.charAt(i);
  }
  return out;
}

/** Ikki raqam bitta partiyami (kalit boʻyicha). */
export function sameBatch(a: string | null | undefined, b: string | null | undefined): boolean {
  return batchKey(a) === batchKey(b);
}

/** Bonus partiya nomining kaliti: «X» va «X-B» — ikkalasi «X-B» (`BatchKeys.bonusKey`). */
export function bonusKey(s: string | null | undefined): string {
  const k = batchKey(s);
  return k.endsWith(BONUS_SUFFIX) ? k : k + BONUS_SUFFIX;
}

/** Omborda yaratiladigan partiya nomining kaliti: bonus — `bonusKey`, aks holda `batchKey` (`BatchNumbers.effectiveKey`). */
export function effectiveBatchKey(s: string | null | undefined, bonus: boolean): string {
  return bonus ? bonusKey(s) : batchKey(s);
}

/**
 * Kirim qatori band qiladigan partiya kalitlari — server `Receipts.checkBatchOnce`: asosiy «X» (bonus balansdan kirimda emas) va
 * bonus soni boʻlsa yoki bonus balansdan kirim boʻlsa «X-B». Ikki qatorning kalitlari kesishsa — takror.
 */
export function receiptBatchKeys(productId: number | string, batch: string, hasBonus: boolean, fromBonus: boolean): string[] {
  const keys: string[] = [];
  if (!fromBonus) keys.push(`${productId}|${batchKey(batch)}`);
  if (fromBonus || hasBonus) keys.push(`${productId}|${bonusKey(batch)}`);
  return keys;
}
