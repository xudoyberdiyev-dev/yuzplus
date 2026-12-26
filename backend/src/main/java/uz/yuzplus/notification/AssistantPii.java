package uz.yuzplus.notification;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * YAI: savoldagi shaxsiy va tijorat raqamlarini AI’ga yuborishdan va bazaga yozishdan OLDIN yashiradi (PLAN → YAI: «savoldagi
 * STIR/telefon/karta raqamlari yuborishdan oldin yashiriladi»). Sof funksiya — Spring’siz.
 *
 * <ul>
 *   <li>e-pochta → {@code [email]}; hujjat raqami ({@code BY-TSH-000355}) → {@code [hujjat]};
 *   <li>raqamlar ketma-ketligi (oraliq: probel, U+00A0, «-», qavslar; boshida «+» boʻlishi mumkin) raqamlar soni boʻyicha:
 *       13–19 (14 dan tashqari) → {@code [karta]}, 14 → {@code [JShShIR]}, «+»/998 bilan 12 yoki guruhlab yozilgan 9 → {@code [telefon]},
 *       qoʻshib yozilgan 9 → {@code [STIR]}, boshqa ≥ 5 → {@code [son]} (summa va h.k., kasr qismi bilan);
 *   <li>4 va undan kam xonali sonlar («2-qator», «50 dona», «2026») qoladi.
 * </ul>
 */
final class AssistantPii {

    private static final Pattern EMAIL = Pattern.compile("[\\p{L}\\p{N}._%+\\-]+@[\\p{L}\\p{N}\\-]+(?:\\.[\\p{L}\\p{N}\\-]+)+");
    private static final Pattern DOCUMENT = Pattern.compile("(?<![\\p{L}\\p{N}])\\p{L}{2,4}-\\p{L}{2,4}-\\d{2,}(?!\\p{N})");
    /** Raqam, keyin (koʻpi bilan 2 ta ajratgich + raqam) takrori, ixtiyoriy kasr qismi. */
    private static final Pattern NUMBER = Pattern.compile("(?<![\\p{N}\\p{L}])\\+?\\(?\\d(?:[ \\u00A0\\u202F\\-()]{0,2}\\d)*(?:[.,]\\d{1,2})?(?![\\p{N}])");

    private AssistantPii() {}

    static String mask(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String s = EMAIL.matcher(raw).replaceAll("[email]");
        s = DOCUMENT.matcher(s).replaceAll("[hujjat]");
        Matcher m = NUMBER.matcher(s);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(out, Matcher.quoteReplacement(classify(m.group())));
        }
        m.appendTail(out);
        return out.toString();
    }

    private static String classify(String run) {
        String body = run;
        int dec = Math.max(body.lastIndexOf(','), body.lastIndexOf('.'));
        if (dec >= 0) {
            body = body.substring(0, dec);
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
