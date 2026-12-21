package uz.yuzplus.shared.feature;

import java.time.LocalDate;

/**
 * KS4: «Partiya va muddat» moduli oʻchiq kompaniyada partiya muddatsiz kiritiladi. Bazada muddat majburiy qoladi (V10/V12 —
 * qoldiq, FEFO va hisobotlar oʻzgarmaydi): muddatsiz partiyaga {@link #NONE} yoziladi — u hech qachon «yaqin» yoki «oʻtgan»
 * boʻlmaydi, ekranda «—» koʻrinadi.
 */
public final class Expiry {

    /** Muddatsiz partiya belgisi. */
    public static final LocalDate NONE = LocalDate.of(9999, 12, 31);

    private Expiry() {}

    public static boolean isNone(LocalDate date) {
        return NONE.equals(date);
    }
}
