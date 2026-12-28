package uz.yuzplus.inventory.opening;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Partiya raqamining yagona (kanonik) shakli — BQ takror himoyasi. <b>Oq roʻyxat:</b> NFKC, koʻrinmas belgilar (\p{Cf}) va barcha
 * boʻsh joylar olib tashlanadi, tirelar «-», bosh harf, kirill/yunon oʻxshash harflar → lotin; shundan keyin faqat
 * {@code A–Z 0–9 . / _ -} qolishi shart (boshi va oxiri — harf yoki raqam), aks holda raqam rad etiladi. Shu sabab koʻzga bir xil
 * koʻrinadigan ikki raqam doim bitta kanonik shaklga tushadi, kanonik shakli boshqacha boʻlgan ikki raqam esa koʻzga ham farq qiladi
 * (faqat ASCII). Oldidagi nollar saqlanadi («007» ≠ «7»).
 *
 * <p>Bonus partiya: ombor uni {@code <seriya>-B} nomi bilan yaratadi (StockLedger.createBatch). «-B» qoʻshimchasi faqat bonus uchun:
 * bonus emas qatorda «…-B» rad etiladi, bonus qatorda «X» va «X-B» — bir xil partiya ({@link #effectiveKey}).
 */
public final class BatchNumbers {

    /** Kanonik raqam maksimal uzunligi (opening_balance_line.batch_number VARCHAR(64), «-B» qoʻshimchasiga joy). */
    static final int MAX_LENGTH = 60;

    static final String BONUS_SUFFIX = "-B";

    private static final Pattern FORMAT = Pattern.compile("\\p{Cf}");
    private static final Pattern SPACES = Pattern.compile("[\\p{Z}\\s]");
    private static final Pattern DASHES = Pattern.compile("[\\p{Pd}\\u2212\\u2043\\uFE63\\uFF0D]");
    private static final Pattern ALLOWED = Pattern.compile("^[A-Z0-9](?:[A-Z0-9./_-]*[A-Z0-9])?$");
    /** Kirill va yunon bosh harflari → koʻzga bir xil lotin harfi (manba faylida ham faqat escape — koʻrinmas/oʻxshash belgi yoʻq). */
    private static final String LOOKALIKE = "\u0410\u0412\u0421\u0415\u041D\u041A\u041C\u041E\u0420\u0422\u0425\u0423\u0406\u0408\u0405\u04AE"
            + "\u04C0\u051A\u051C" + "\u0391\u0392\u0395\u0396\u0397\u0399\u039A\u039C\u039D\u039F\u03A1\u03A4\u03A5\u03A7";
    private static final String LATIN = "ABCEHKMOPTXYIJSY" + "IQW" + "ABEZHIKMNOPTYX";

    private BatchNumbers() {}

    /** Kanonik shakl yoki boʻsh — raqam oq roʻyxatdan tashqari belgi saqlasa, boʻsh boʻlsa yoki juda uzun boʻlsa. */
    public static Optional<String> canonical(String s) {
        String t = fold(s);
        return t.length() <= MAX_LENGTH && ALLOWED.matcher(t).matches() ? Optional.of(t) : Optional.empty();
    }

    /** Solishtirish kaliti (xato bermaydi — eski, kanonik boʻlmagan yozuvlar uchun ham); kanonik raqam uchun u bilan bir xil. */
    public static String batchKey(String s) {
        return fold(s);
    }

    /**
     * Omborda yaratiladigan partiya nomining kaliti: bonus qatorda «X» va «X-B» — ikkalasi «X-B» (asl seriya X ning bonus partiyasi),
     * bonus emas qatorda — raqamning oʻzi. Takror tekshiruvi shu kalit bilan.
     */
    public static String effectiveKey(String s, boolean bonus) {
        String k = fold(s);
        return bonus && !k.endsWith(BONUS_SUFFIX) ? k + BONUS_SUFFIX : k;
    }

    /** Bonus partiyaning asl seriyasi: «X-B» → «X», «X» → «X»; bonus emas — raqamning oʻzi. */
    public static String seriesKey(String s, boolean bonus) {
        String k = fold(s);
        return bonus && k.endsWith(BONUS_SUFFIX) ? k.substring(0, k.length() - BONUS_SUFFIX.length()) : k;
    }

    /**
     * Qator raqami qoidalari: null — toʻgʻri, aks holda sabab. «-B» faqat bonus qatorda va faqat bir marta (asl seriya oʻzi «-B» bilan
     * tugamaydi va oq roʻyxatga mos).
     */
    static String problem(String s, boolean bonus) {
        if (fold(s).isEmpty()) {
            return "partiya raqami kiritilmagan";
        }
        if (canonical(s).isEmpty()) {
            return "partiya raqamida faqat lotin harflari, raqamlar va . / _ - boʻlsin (boshi va oxiri — harf yoki raqam, " + MAX_LENGTH
                    + " belgigacha)";
        }
        String series = seriesKey(s, bonus);
        if (!bonus && series.endsWith(BONUS_SUFFIX)) {
            return "«-B» bilan tugaydigan partiya faqat bonus — «Bonus» belgisini qoʻying yoki raqamni oʻzgartiring";
        }
        if (bonus && (series.endsWith(BONUS_SUFFIX) || canonical(series).isEmpty())) {
            return "bonus partiya raqami — asl seriya, oxirida «-B» bir martadan ortiq boʻlmasin";
        }
        return null;
    }

    private static String fold(String s) {
        if (s == null) {
            return "";
        }
        String t = Normalizer.normalize(s, Normalizer.Form.NFKC);
        t = FORMAT.matcher(t).replaceAll("");
        t = SPACES.matcher(t).replaceAll("");
        t = DASHES.matcher(t).replaceAll("-");
        t = t.toUpperCase(Locale.ROOT);
        StringBuilder b = new StringBuilder(t.length());
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            int k = LOOKALIKE.indexOf(c);
            b.append(k >= 0 ? LATIN.charAt(k) : c);
        }
        return b.toString();
    }
}
