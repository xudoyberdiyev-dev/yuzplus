package uz.yuzplus.inventory.opening;

import java.text.Normalizer;
import java.util.Optional;
import java.util.regex.Pattern;
import uz.yuzplus.inventory.BatchKeys;

/**
 * BQ partiya raqami: <b>saqlanadigan / koʻrsatiladigan shakl</b> ({@link #display}) va <b>solishtirish kaliti</b> ({@link BatchKeys#key}).
 *
 * <p>Saqlanadigan shakl — foydalanuvchi yozgani: NFKC («№» saqlanadi), koʻrinmas belgilar (nol kenglik, BOM, yumshoq defis…)
 * olib tashlanadi, boʻsh joylar bittaga qisqaradi, chetdagisi olib tashlanadi, tire turlari «-»; harf katta-kichikligi va kirill
 * harflar oʻzgarmaydi (kirill kichik harfli raqam shundayligicha qoladi). Ruxsat: lotin va kirill harflari, raqamlar, boʻsh joy va {@code . / _ - ( ) , # : + №};
 * yoʻnalish (bidi) va boshqaruv belgilari, birlashtiruvchi belgilar, boshqa yozuvlar — rad.
 *
 * <p>Xavfsizlik: takror tekshiruvi saqlangan shakl bilan emas, {@link BatchKeys#key} bilan — koʻzga bir xil koʻringan ikki raqam
 * («АВ 123» kirill va «AB123») bitta partiya deb ushlanadi.
 *
 * <p>Bonus partiya: ombor uni {@code <seriya>-B} nomi bilan yaratadi (StockLedger.createBatch). «-B» qoʻshimchasi faqat bonus uchun:
 * bonus emas qatorda «…-B» rad etiladi, bonus qatorda «X» va «X-B» — bir xil partiya ({@link #effectiveKey}).
 */
public final class BatchNumbers {

    /** Raqam maksimal uzunligi (opening_balance_line.batch_number VARCHAR(64), «-B» qoʻshimchasiga joy). */
    static final int MAX_LENGTH = 60;

    static final String BONUS_SUFFIX = BatchKeys.BONUS_SUFFIX;

    /** Rad etiladigan: boshqaruv belgilari va yoʻnalish (bidi) belgilari — matnni koʻzga boshqacha koʻrsatishi mumkin. */
    private static final Pattern DANGEROUS = Pattern.compile("[\\p{Cc}\\u061C\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]");
    private static final Pattern FORMAT = Pattern.compile("\\p{Cf}");
    private static final Pattern SPACES = Pattern.compile("[\\p{Z}\\s]+");
    private static final Pattern DASHES = Pattern.compile("[\\p{Pd}\\u2212\\u2043\\uFE63\\uFF0D]");
    private static final String LETTER = "A-Za-z0-9\\p{IsCyrillic}&&[\\p{L}\\p{Nd}]";
    private static final Pattern ALLOWED = Pattern.compile(
            "^[[" + LETTER + "]\\u2116(#](?:[[" + LETTER + "] ./_\\-(),#:+\\u2116]*[[" + LETTER + "])])?$");

    private BatchNumbers() {}

    /** Problemaning sababi (i18n kalit + oʻrinbosarlar). */
    record Problem(String key, Object... args) {}

    /**
     * Saqlanadigan shakl yoki boʻsh — raqam boʻsh, ruxsatsiz belgi saqlasa yoki juda uzun boʻlsa. Boshqaruv / yoʻnalish belgilari
     * rad etiladi (olib tashlanmaydi).
     */
    public static Optional<String> display(String s) {
        if (s == null) {
            return Optional.empty();
        }
        String t = SPACES.matcher(nfkcKeepingNumero(s)).replaceAll(" ");
        if (DANGEROUS.matcher(t).find()) {
            return Optional.empty();
        }
        t = FORMAT.matcher(t).replaceAll("");
        t = SPACES.matcher(t).replaceAll(" ").strip();
        t = DASHES.matcher(t).replaceAll("-");
        return t.length() <= MAX_LENGTH && ALLOWED.matcher(t).matches() ? Optional.of(t) : Optional.empty();
    }

    /** Solishtirish kaliti ({@link BatchKeys#key}). */
    public static String batchKey(String s) {
        return BatchKeys.key(s);
    }

    /**
     * Omborda yaratiladigan partiya nomining kaliti: bonus qatorda «X» va «X-B» — ikkalasi «X-B» (asl seriya X ning bonus partiyasi),
     * bonus emas qatorda — raqamning oʻzi. Takror tekshiruvi shu kalit bilan.
     */
    public static String effectiveKey(String s, boolean bonus) {
        String k = BatchKeys.key(s);
        return bonus && !k.endsWith(BONUS_SUFFIX) ? k + BONUS_SUFFIX : k;
    }

    /** Bonus partiyaning asl seriyasi kaliti: «X-B» → «X», «X» → «X»; bonus emas — kalitning oʻzi. */
    public static String seriesKey(String s, boolean bonus) {
        String k = BatchKeys.key(s);
        return bonus && k.endsWith(BONUS_SUFFIX) ? k.substring(0, k.length() - BONUS_SUFFIX.length()) : k;
    }

    /**
     * Omborda partiya nomi uchun asl seriya — saqlangan shaklda (yozilganidek): bonus qatordagi «x-b» → «x», «X» → «X». Kaliti
     * {@link #seriesKey} bilan bir xil.
     */
    static String seriesDisplay(String display, boolean bonus) {
        if (bonus && BatchKeys.key(display).endsWith(BONUS_SUFFIX)) {
            int i = display.lastIndexOf('-');
            if (i > 0 && BatchKeys.key(display.substring(i)).equals(BONUS_SUFFIX)) {
                return display.substring(0, i).strip();
            }
        }
        return display;
    }

    /**
     * Qator raqami qoidalari: null — toʻgʻri, aks holda sabab (i18n kalit). «-B» faqat bonus qatorda va faqat bir marta (asl seriya
     * oʻzi «-B» bilan tugamaydi).
     */
    static Problem problem(String s, boolean bonus) {
        if (BatchKeys.key(s).isEmpty()) {
            return new Problem("opening.batch.empty");
        }
        Optional<String> d = display(s);
        if (d.isEmpty()) {
            return new Problem("opening.batch.format", MAX_LENGTH);
        }
        String series = seriesKey(d.get(), bonus);
        if (!bonus && series.endsWith(BONUS_SUFFIX)) {
            return new Problem("opening.batch.bonusOnly", BONUS_SUFFIX);
        }
        if (bonus && (series.endsWith(BONUS_SUFFIX) || display(seriesDisplay(d.get(), true)).isEmpty())) {
            return new Problem("opening.batch.bonusSuffix", BONUS_SUFFIX);
        }
        return null;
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
