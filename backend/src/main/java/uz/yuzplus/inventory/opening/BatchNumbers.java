package uz.yuzplus.inventory.opening;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Partiya raqamini solishtirish kaliti va saqlash shakli (BQ takror himoyasi). Koʻzga bir xil koʻrinadigan raqamlar
 * («AB-123», oxirida U+00A0, ichida U+200B, kirill «АВ-123», en-dash, «ab-123») bitta kalitga tushadi — aks holda ular
 * himoyani chetlab oʻtib, shu partiya ikkinchi marta oʻtkazilardi. Oldidagi nollar saqlanadi («007» ≠ «7»).
 */
public final class BatchNumbers {

    private static final Pattern FORMAT = Pattern.compile("\\p{Cf}");
    private static final Pattern SPACES = Pattern.compile("[\\p{Z}\\s]");
    private static final Pattern EDGE_SPACES = Pattern.compile("^[\\p{Z}\\s]+|[\\p{Z}\\s]+$");
    private static final Pattern DASHES = Pattern.compile("[\\p{Pd}\\u2212\\u2012\\u2043\\uFE63\\uFF0D]");
    /** Kirill → lotin (bosh harf, koʻzga bir xil). */
    private static final String CYRILLIC = "АВСЕНКМОРТХІЈЅ";
    private static final String LATIN = "ABCEHKMOPTXIJS";

    private BatchNumbers() {}

    /** Solishtirish kaliti: NFKC, koʻrinmas (\p{Cf}) va barcha boʻsh joylar olib tashlanadi, tirelar «-», bosh harf, kirill → lotin. */
    public static String batchKey(String s) {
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
            int k = CYRILLIC.indexOf(c);
            b.append(k >= 0 ? LATIN.charAt(k) : c);
        }
        return b.toString();
    }

    /** Saqlash shakli: koʻrinmas belgilar (\p{Cf}) va chetdagi Unicode boʻsh joylar olib tashlanadi; qolgani — kiritilganicha. */
    public static String clean(String s) {
        if (s == null) {
            return "";
        }
        return EDGE_SPACES.matcher(FORMAT.matcher(s).replaceAll("")).replaceAll("");
    }
}
