package uz.yuzplus.notification;

import java.text.Normalizer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * YAI: savoldagi shaxsiy va tijorat raqamlarini AI’ga yuborishdan va bazaga yozishdan OLDIN yashiradi (PLAN → YAI: «savoldagi
 * STIR/telefon/karta raqamlari yuborishdan oldin yashiriladi»). Sof funksiya — Spring’siz.
 *
 * <ul>
 *   <li>avval NFKC va har qanday Unicode raqam (toʻliq kenglik, arab-hind …) → ASCII;
 *   <li>e-pochta → {@code [email]}; hujjat raqami ({@code BY-TSH-000355}) va pasport (2 katta lotin/kirill harf + 7 raqam) → {@code [hujjat]};
 *   <li>raqamlar ketma-ketligi (chegarasi faqat raqam boʻyicha — harfga yopishgani ham; oraliq: probel, U+00A0, «-» (atrofida
 *       probel boʻlishi mumkin), qavslar, {@code . / _ |}; boshida «+») raqamlar soni boʻyicha: 13–19 (14 dan tashqari) →
 *       {@code [karta]}, 14 → {@code [JShShIR]}, «+»/998 bilan 12 yoki guruhlab yozilgan 9 → {@code [telefon]}, qoʻshib yozilgan 9 →
 *       {@code [STIR]}, boshqa ≥ 5 → {@code [son]} (summa va h.k., kasr qismi bilan);
 *   <li>ataylab qoladi: sanalar ({@code 04.10.2026}, {@code 04/10/2026}) va 4 va undan kam xonali sonlar («2-qator», «50 dona», «2026»).
 * </ul>
 */
final class AssistantPii {

    private static final Pattern EMAIL = Pattern.compile("[\\p{L}\\p{N}._%+\\-]+@[\\p{L}\\p{N}\\-]+(?:\\.[\\p{L}\\p{N}\\-]+)+");
    private static final Pattern DOCUMENT = Pattern.compile("(?<![\\p{L}\\p{N}])\\p{L}{2,4}-\\p{L}{2,4}-\\d{2,}(?!\\p{N})");
    private static final Pattern PASSPORT = Pattern.compile("[\\p{Lu}&&[\\p{IsLatin}\\p{IsCyrillic}]]{2}[ \\u00A0]?\\d{7}(?!\\p{N})");
    /** Raqam, keyin (ajratgich + raqam) takrori, ixtiyoriy vergulli kasr qismi. Chegara — faqat raqam (harf emas). */
    private static final Pattern NUMBER = Pattern.compile(
            "(?<!\\p{N})\\+?\\(?\\d(?:(?:[ \\u00A0\\u202F]*-[ \\u00A0\\u202F]*|[ \\u00A0\\u202F()./_|]{0,2})\\d)*(?:,\\d{1,2})?(?!\\p{N})");
    private static final Pattern DATE = Pattern.compile("(\\d{1,2})([./])(\\d{1,2})\\2(\\d{4}|\\d{2})");
    /** Kasr qismi: oxirgi vergul yoki (yagona) nuqtadan keyin 1–2 raqam. */
    private static final Pattern DECIMAL = Pattern.compile("^(.*?)(?:,\\d{1,2}|(?<=\\d)\\.\\d{1,2})$");

    private AssistantPii() {}

    static String mask(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String s = asciiDigits(Normalizer.normalize(raw, Normalizer.Form.NFKC));
        s = EMAIL.matcher(s).replaceAll("[email]");
        s = DOCUMENT.matcher(s).replaceAll("[hujjat]");
        s = PASSPORT.matcher(s).replaceAll("[hujjat]");
        Matcher m = NUMBER.matcher(s);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(out, Matcher.quoteReplacement(classify(m.group())));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** Har qanday Unicode oʻnlik raqam ({@link Character#digit}) → ASCII «0–9». */
    static String asciiDigits(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            int d = Character.isDigit(cp) ? Character.digit(cp, 10) : -1;
            if (d >= 0) {
                b.append((char) ('0' + d));
            } else {
                b.appendCodePoint(cp);
            }
        }
        return b.toString();
    }

    private static boolean isDate(String run) {
        Matcher d = DATE.matcher(run);
        if (!d.matches()) {
            return false;
        }
        int day = Integer.parseInt(d.group(1));
        int month = Integer.parseInt(d.group(3));
        return day >= 1 && day <= 31 && month >= 1 && month <= 12;
    }

    private static String classify(String run) {
        if (isDate(run)) {
            return run;
        }
        String body = run;
        Matcher dec = DECIMAL.matcher(run);
        if (dec.matches() && (run.contains(",") || run.indexOf('.') == run.lastIndexOf('.'))) {
            body = dec.group(1);
        }
        String digits = body.replaceAll("\\D", "");
        int n = digits.length();
        boolean plus = run.startsWith("+");
        boolean grouped = !digits.equals(body.replace("(", "").replace(")", "").replace("+", ""));
        if (n == 14) {
            return "[JShShIR]";
        }
        if (n >= 13 && n <= 19) {
            return "[karta]";
        }
        if ((n == 12 && (plus || digits.startsWith("998"))) || (n == 9 && (grouped || plus))) {
            return "[telefon]";
        }
        if (n == 9) {
            return "[STIR]";
        }
        if (n >= 5) {
            return "[son]";
        }
        return run;
    }
}
