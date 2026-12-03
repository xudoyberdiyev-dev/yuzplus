package uz.yuzplus.shared.text;

import java.util.Objects;
import uz.yuzplus.shared.error.YuzplusException;

/**
 * V1T-1: telefon raqami standarti — bazaga E.164 («+998901234567»). Oʻzbekiston (+998) — aynan 9 ta milliy raqam;
 * boshqa davlat kodi bilan ham kiritish mumkin (chet el taʼminotchilari): «+» va 7–15 raqam.
 * Eski (standartgacha yozilgan) qiymat oʻzgartirilmasa — tekshirilmaydi va oʻzgarishsiz saqlanadi.
 */
public final class Phones {

    public static final String ERROR = "validation.phone";

    private Phones() {}

    /** Boʻsh → null; aks holda E.164 yoki {@code validation.phone} xatosi. */
    public static String normalize(String input) {
        if (input == null || input.isBlank()) {
            return null;
        }
        String s = input.strip();
        if (!s.matches("[+0-9 ()\\-.\\u00a0]+")) {
            throw YuzplusException.badRequest(ERROR);
        }
        boolean plus = s.startsWith("+");
        String d = s.replaceAll("\\D", "");
        if (!plus && d.startsWith("00")) {
            d = d.substring(2);
            plus = true;
        }
        if (!plus) {
            if (d.length() == 9) {
                d = "998" + d;
            } else if (!(d.length() == 12 && d.startsWith("998"))) {
                throw YuzplusException.badRequest(ERROR);
            }
        }
        if (d.startsWith("998") ? d.length() != 12 : d.length() < 7 || d.length() > 15 || d.startsWith("0")) {
            throw YuzplusException.badRequest(ERROR);
        }
        return "+" + d;
    }

    /** Tahrirda: qiymat oʻzgarmagan boʻlsa (eski notoʻgʻri boʻlsa ham) — oʻsha holicha; oʻzgargan boʻlsa — {@link #normalize}. */
    public static String normalizeChanged(String input, String old) {
        String n = input == null || input.isBlank() ? null : input.strip();
        String o = old == null || old.isBlank() ? null : old.strip();
        if (n != null && Objects.equals(n, o)) {
            return o;
        }
        return normalize(n);
    }

    /** Taqqoslash uchun: faqat raqamlar, Oʻzbekiston 9 raqami 998 bilan (eski «+998 90 …» va yangi «+99890…» bir xil). */
    public static String key(String phone) {
        if (phone == null) {
            return "";
        }
        String d = phone.replaceAll("\\D", "");
        return d.length() == 9 ? "998" + d : d;
    }
}
