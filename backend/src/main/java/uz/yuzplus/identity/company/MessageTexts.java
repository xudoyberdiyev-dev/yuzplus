package uz.yuzplus.identity.company;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import uz.yuzplus.shared.text.UzTranslit;

/**
 * SA4-1: shablon matni — oʻzgaruvchilar ({@code {kompaniya_nomi}}), namuna bilan koʻrinish, lotin → kirill (oʻzgaruvchilar tegilmaydi),
 * SMS qismlari (dizayn: bitta xabar 70 belgi, koʻp qismlida har qism 67 — oʻ, gʻ, ʼ va kirill sababli UCS-2).
 */
final class MessageTexts {

    static final Pattern VARIABLE = Pattern.compile("\\{([a-z_]+)}");

    /** Kirillga oʻgirilmaydigan qismlar: oʻzgaruvchi, lotin qisqartmasi (ERP, SMS), havola. */
    private static final Pattern KEEP_LATIN = Pattern.compile("\\{[a-z_]+}|\\b[A-Z]{2,}\\b|https?://\\S+|\\b[a-z0-9-]+\\.uz\\S*");

    private MessageTexts() {}

    /** Matndagi ruxsat etilmagan oʻzgaruvchilar (birinchi uchrash tartibida, takrorsiz). */
    static List<String> unknownVariables(String text, Collection<String> allowed) {
        List<String> bad = new ArrayList<>();
        if (text == null) {
            return bad;
        }
        Matcher m = VARIABLE.matcher(text);
        while (m.find()) {
            String name = m.group(1);
            if (!allowed.contains(name) && !bad.contains(name)) {
                bad.add(name);
            }
        }
        return bad;
    }

    static boolean uses(String text, String variable) {
        return text != null && text.contains("{" + variable + "}");
    }

    /** Oʻzgaruvchilar qiymat bilan almashtiriladi; nomaʼlumi — oʻzgarishsiz qoladi. */
    static String render(String text, Map<String, String> values) {
        Matcher m = VARIABLE.matcher(text);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String v = values.get(m.group(1));
            m.appendReplacement(out, Matcher.quoteReplacement(v != null ? v : m.group()));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** Lotin → kirill; {@code {oʻzgaruvchi}} nomlari (aks holda yuborishda almashtirilmaydi), qisqartma va havolalar lotincha qoladi. */
    static String toCyrl(String text) {
        if (text == null) {
            return null;
        }
        Matcher m = KEEP_LATIN.matcher(text);
        StringBuilder out = new StringBuilder();
        int last = 0;
        while (m.find()) {
            out.append(UzTranslit.toCyrl(text.substring(last, m.start()))).append(m.group());
            last = m.end();
        }
        out.append(UzTranslit.toCyrl(text.substring(last)));
        return out.toString();
    }

    /** SA4-2: xabardagi summa — {@code 1 200 000,00} (minglar — uzilmaydigan boʻsh joy U+00A0, tiyin vergul, HALF_UP). */
    static String money(java.math.BigDecimal amount) {
        java.text.DecimalFormatSymbols s = new java.text.DecimalFormatSymbols(java.util.Locale.ROOT);
        s.setGroupingSeparator('\u00a0');
        s.setDecimalSeparator(',');
        java.text.DecimalFormat f = new java.text.DecimalFormat("#,##0.00", s);
        f.setRoundingMode(java.math.RoundingMode.HALF_UP);
        return f.format(amount);
    }

    /** SA4-2: xabardagi sana — {@code 04.10.2026}. */
    static String date(java.time.LocalDate day) {
        return day.format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy"));
    }

    /** SMS qismlari soni (UCS-2): ≤ 70 belgi — 1, aks holda 67 lik qismlar. */
    static int smsParts(String text) {
        int n = text.codePointCount(0, text.length());
        if (n == 0) {
            return 0;
        }
        return n <= 70 ? 1 : (n + 66) / 67;
    }
}
