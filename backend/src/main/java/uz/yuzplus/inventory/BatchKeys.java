package uz.yuzplus.inventory;

import java.text.Normalizer;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Partiya (seriya) raqamining <b>solishtirish kaliti</b> — butun dasturda bitta: boshlangʻich qoldiq takrori, chaqirib olish
 * (rekolkatsiya) seriyasi, kirim takrori, sertifikat. Koʻzga bir xil koʻrinadigan ikki yozuv bitta kalitga tushadi: NFKC, koʻrinmas
 * va boshqaruv belgilari olib tashlanadi, barcha boʻsh joylar olib tashlanadi, tire turlari «-», bosh harf, kirill / yunon oʻxshash
 * harflar → lotin («АВ 123» = «AB123»). Raqamning oʻzi (koʻrsatiladigani) oʻzgarmaydi — kalit faqat solishtirish uchun.
 *
 * <p>Bazada xuddi shu funksiya — {@code yuzplus_batch_key(text)} (V207), {@code batch.number_key} va {@code batch_recall.series_key}
 * ustunlari undan hisoblanadi. Ikkalasi bir xil natija berishi har bir belgida tekshiriladi ({@code BatchKeySqlParityIT}) — shu
 * sabab belgi sinflari Unicode xossasi bilan emas, aniq roʻyxat bilan, bosh harf esa {@code toUpperCase} / {@code upper()} bilan emas
 * (til, baza lokali va «ß → SS» kabi istisnolarga bogʻliq), aniq bloklar jadvali bilan ({@link #FOLD}).
 */
public final class BatchKeys {

    /** Bonus partiya qoʻshimchasi: ombor bonus partiyani «&lt;seriya&gt;-B» nomi bilan yaratadi. */
    public static final String BONUS_SUFFIX = "-B";

    /** Koʻrinmas (format) va boshqaruv belgilari — V207 dagi roʻyxat bilan bir xil. */
    static final String INVISIBLE = "[\\u0001-\\u001F\\u007F-\\u009F\\u00AD\\u0600-\\u0605\\u061C\\u06DD\\u070F\\u0890\\u0891\\u08E2"
            + "\\u180E\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u2064\\u2066-\\u206F\\uFE00-\\uFE0F\\uFEFF\\uFFF9-\\uFFFB]";
    /** Boʻsh joylar. */
    static final String SPACES = "[\\u0009-\\u000D\\u0020\\u0085\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000]";
    /** Tire turlari (\p{Pd} + minus, defis-nuqta). */
    static final String DASHES = "[\\u002D\\u058A\\u05BE\\u1400\\u1806\\u2010-\\u2015\\u2043\\u2212\\u2E17\\u2E1A\\u2E3A\\u2E3B\\u2E40"
            + "\\u2E5D\\u301C\\u3030\\u30A0\\uFE31\\uFE32\\uFE58\\uFE63\\uFF0D]";
    /** Kirill va yunon bosh harflari → koʻzga bir xil lotin harfi (manbada faqat escape). */
    static final String LOOKALIKE = "\u0410\u0412\u0421\u0415\u041D\u041A\u041C\u041E\u0420\u0422\u0425\u0423\u0406\u0408\u0405\u04AE"
            + "\u04C0\u051A\u051C" + "\u0391\u0392\u0395\u0396\u0397\u0399\u039A\u039C\u039D\u039F\u03A1\u03A4\u03A5\u03A7";
    static final String LATIN = "ABCEHKMOPTXYIJSY" + "IQW" + "ABEZHIKMNOPTYX";

    private static final Pattern INVISIBLE_RE = Pattern.compile(INVISIBLE);
    private static final Pattern SPACES_RE = Pattern.compile(SPACES);
    private static final Pattern DASHES_RE = Pattern.compile(DASHES);

    /** Bosh harf + oʻxshash harf jadvali (indeks — belgi): lotin U+0061–017F, yunon U+0370–03FF, kirill U+0400–052F. */
    private static final char[] FOLD = fold();

    /** Rad etiladigan: boshqaruv va yoʻnalish (bidi) belgilari (matnni koʻzga boshqacha koʻrsatishi mumkin), yarim surrogat. */
    private static final Pattern DANGEROUS = Pattern.compile("[\\p{Cc}\\p{Cs}\\u061C\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]");
    private static final Pattern FORMAT = Pattern.compile("\\p{Cf}");
    private static final Pattern ANY_SPACES = Pattern.compile("[\\p{Z}\\s]+");
    private static final Pattern ANY_DASH = Pattern.compile("[\\p{Pd}\\u2212\\u2043\\uFE63\\uFF0D]");

    private BatchKeys() {}

    private static char[] fold() {
        char[] m = new char[0x530];
        for (char c = 0; c < m.length; c++) {
            boolean cased = c >= 0x61 && c <= 0x7A || c >= 0xE0 && c <= 0x17F || c >= 0x370;
            char u = cased ? Character.toUpperCase(c) : c;
            int k = LOOKALIKE.indexOf(u);
            m[c] = k >= 0 ? LATIN.charAt(k) : u;
        }
        return m;
    }

    /** Solishtirish kaliti (xato bermaydi; {@code null} → boʻsh satr). */
    public static String key(String s) {
        if (s == null) {
            return "";
        }
        String t = Normalizer.normalize(s, Normalizer.Form.NFKC);
        t = INVISIBLE_RE.matcher(t).replaceAll("");
        t = SPACES_RE.matcher(t).replaceAll("");
        t = DASHES_RE.matcher(t).replaceAll("-");
        StringBuilder b = new StringBuilder(t.length());
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            b.append(c < FOLD.length ? FOLD[c] : c);
        }
        return b.toString();
    }

    /** Ikki raqam bitta partiyami (kalit boʻyicha). */
    public static boolean same(String a, String b) {
        return key(a).equals(key(b));
    }

    /**
     * Saqlanadigan shakl — foydalanuvchi yozgani: NFKC («№» saqlanadi), koʻrinmas belgilar olib tashlanadi, boʻsh joylar bittaga
     * qisqaradi, chetdagisi olib tashlanadi, tire turlari «-»; harflar oʻzgarmaydi. Boʻsh — raqam yoʻq (faqat koʻrinmas belgilar) yoki
     * boshqaruv / yoʻnalish belgisi bor.
     */
    public static Optional<String> written(String s) {
        if (s == null) {
            return Optional.empty();
        }
        String t = ANY_SPACES.matcher(nfkcKeepingNumero(s)).replaceAll(" ");
        if (DANGEROUS.matcher(t).find()) {
            return Optional.empty();
        }
        t = FORMAT.matcher(t).replaceAll("");
        t = ANY_SPACES.matcher(t).replaceAll(" ").strip();
        t = ANY_DASH.matcher(t).replaceAll("-");
        return key(t).isEmpty() ? Optional.empty() : Optional.of(t);
    }

    /** Omborda yaratiladigan bonus partiya nomining kaliti: «X» va «X-B» — ikkalasi «X-B» (SQL: {@code yuzplus_batch_effective_key}). */
    public static String bonusKey(String s) {
        String k = key(s);
        return k.endsWith(BONUS_SUFFIX) ? k : k + BONUS_SUFFIX;
    }

    /** Bonus partiya nomidan asl seriya — yozilganidek («х-в» ham, «X –B» ham); qoʻshimcha boʻlmasa — oʻzgarmaydi. */
    public static String withoutBonusSuffix(String number) {
        for (int i = number.length() - 1; i > 0; i--) {
            if (key(number.substring(i)).equals(BONUS_SUFFIX)) {
                return number.substring(0, i).strip();
            }
        }
        return number;
    }

    /** NFKC, lekin «№» saqlanadi (NFKC uni «No» ga aylantiradi — raqam jimgina oʻzgarmasin). */
    private static String nfkcKeepingNumero(String s) {
        StringBuilder b = new StringBuilder(s.length());
        int from = 0;
        for (int i = s.indexOf('\u2116'); i >= 0; i = s.indexOf('\u2116', from)) {
            b.append(Normalizer.normalize(s.substring(from, i), Normalizer.Form.NFKC)).append('\u2116');
            from = i + 1;
        }
        return b.append(Normalizer.normalize(s.substring(from), Normalizer.Form.NFKC)).toString();
    }
}
