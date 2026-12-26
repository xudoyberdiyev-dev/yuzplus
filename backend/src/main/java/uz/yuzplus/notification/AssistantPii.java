package uz.yuzplus.notification;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * YAI: savoldagi shaxsiy va tijorat raqamlarini AI’ga yuborishdan va bazaga yozishdan OLDIN yashiradi (PLAN → YAI: «savoldagi
 * STIR/telefon/karta raqamlari yuborishdan oldin yashiriladi»). Sof funksiya — Spring’siz.
 *
 * <ul>
 *   <li>avval NFKC, birikadigan va koʻrinmas belgilar ({@code \p{M}}, {@code \p{Cf}}, U+034F, U+FE0F) oʻchiriladi, har qanday Unicode
 *       raqam → ASCII; matn {@value #MAX_INPUT} belgigacha kesiladi;
 *   <li>e-pochta → {@code [email]}; hujjat raqami ({@code BY-TSH-000355}) va pasport (2 katta lotin/kirill harf + 7 raqam) → {@code [hujjat]};
 *   <li>raqamlar ketma-ketligi regex’siz (chiziqli) ajratiladi: raqam guruhlari orasida probel/tab va {@code - – — − ( ) . / _ | ' ’ : * ~ +}
 *       (≤ 2 ta belgi), «,» faqat ortidan ≥ 3 raqam kelsa (aks holda oʻnlik kasr); boshida «+». Raqamlar soni boʻyicha: 13–19 (14 dan
 *       tashqari) → {@code [karta]}, 14 → {@code [JShShIR]}, «+»/998 bilan 12 yoki guruhlab yozilgan 9 → {@code [telefon]}, qoʻshib
 *       yozilgan 9 → {@code [STIR]}, boshqa ≥ 5 → {@code [son]};
 *   <li>harf-raqam aralash soʻzda (probelsiz) raqamlar jami ≥ 9 boʻlsa — butun soʻz {@code [son]};
 *   <li>ataylab qoladi: sanalar ({@code 04.10.2026}, {@code 04/10/2026}), vaqt ({@code 14:00}) va 4 va undan kam xonali sonlar.
 * </ul>
 */
final class AssistantPii {

    /** NFKC dan keyingi eng uzun matn ({@code Assistant.MAX_STORED_QUESTION} ning ikki baravari). */
    static final int MAX_INPUT = 2000;

    private static final Pattern INVISIBLE = Pattern.compile("[\\p{M}\\p{Cf}\\p{Co}\\u034F\\uFE0F]+");
    /** Guruh takrorisiz (faqat belgilar sinfi) — uzun matnda stek chuqurlashmaydi. */
    private static final Pattern EMAIL = Pattern.compile("[\\p{L}\\p{N}._%+\\-]+@[\\p{L}\\p{N}\\-]+\\.[\\p{L}\\p{N}.\\-]*[\\p{L}\\p{N}\\-]");
    private static final Pattern DOCUMENT = Pattern.compile("(?<![\\p{L}\\p{N}])\\p{L}{2,4}-\\p{L}{2,4}-\\d{2,}(?!\\p{N})");
    private static final Pattern PASSPORT = Pattern.compile("[\\p{Lu}&&[\\p{IsLatin}\\p{IsCyrillic}]]{2}[ \\u00A0]?\\d{7}(?!\\p{N})");
    /** Sana/vaqt oʻrnini vaqtincha egallaydigan belgi (kirishdagi xususiy belgilar oldindan oʻchirilgan). */
    private static final char KEPT = '\uE000';
    private static final int MAX_SPAN = 5;
    private static final int MIXED_DIGITS = 9;

    private AssistantPii() {}

    static String mask(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String s = Normalizer.normalize(cut(raw, MAX_INPUT), Normalizer.Form.NFKC);
        s = asciiDigits(INVISIBLE.matcher(s).replaceAll(""));
        s = cut(s, MAX_INPUT);
        if (s.indexOf('@') >= 0) {
            s = EMAIL.matcher(s).replaceAll("[email]");
        }
        s = DOCUMENT.matcher(s).replaceAll("[hujjat]");
        s = PASSPORT.matcher(s).replaceAll("[hujjat]");
        List<String> kept = new ArrayList<>();
        return mixed(numbers(s, kept), kept);
    }

    private static String cut(String s, int max) {
        if (s.length() <= max) {
            return s;
        }
        return s.substring(0, Character.isHighSurrogate(s.charAt(max - 1)) ? max - 1 : max);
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

    private static boolean digit(String s, int i) {
        return i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9';
    }

    private static int digitsAt(String s, int i) {
        int j = i;
        while (digit(s, j)) {
            j++;
        }
        return j - i;
    }

    private static boolean space(char c) {
        return c == '\t' || Character.isSpaceChar(c);
    }

    /** Raqam guruhlari orasidagi ajratgich (vergul alohida koʻriladi). */
    private static boolean sep(char c) {
        return space(c) || Character.getType(c) == Character.DASH_PUNCTUATION || "\u2212()./_|'\u2019\u2018:*~+\u00B7\u2022\u2044\u2215".indexOf(c) >= 0;
    }

    /** {@code p} dan sana (kk.oo.yyyy, kk/oo/yy, kk-oo-yyyy) yoki vaqt (ss:dd) boshlansa — uning oxiri, aks holda −1. */
    private static int dateOrTimeEnd(String s, int p) {
        int a = digitsAt(s, p);
        if (a < 1 || a > 2 || p + a >= s.length()) {
            return -1;
        }
        int q = p + a;
        char sp = s.charAt(q);
        int first = Integer.parseInt(s, p, q, 10);
        int end;
        if (sp == ':') {
            if (digitsAt(s, q + 1) != 2 || first > 23 || Integer.parseInt(s, q + 1, q + 3, 10) > 59) {
                return -1;
            }
            end = q + 3;
        } else if (sp == '.' || sp == '/' || sp == '-') {
            int b = digitsAt(s, q + 1);
            int r = q + 1 + b;
            if (b < 1 || b > 2 || r >= s.length() || s.charAt(r) != sp) {
                return -1;
            }
            int y = digitsAt(s, r + 1);
            int month = Integer.parseInt(s, q + 1, r, 10);
            if ((y != 4 && y != 2) || first < 1 || first > 31 || month < 1 || month > 12) {
                return -1;
            }
            end = r + 1 + y;
        } else {
            return -1;
        }
        if (end < s.length() && digit(s, end + 1) && (".,/:".indexOf(s.charAt(end)) >= 0 || s.charAt(end) == sp)) {
            return -1;
        }
        return end;
    }

    /** 1-bosqich: raqamlar ketma-ketligini topib tasniflaydi; sana/vaqt {@link #KEPT} bilan almashtirilib {@code kept} ga yoziladi. */
    private static String numbers(String s, List<String> kept) {
        StringBuilder out = new StringBuilder(s.length());
        int n = s.length();
        int i = 0;
        while (i < n) {
            char c = s.charAt(i);
            int start = -1;
            if (digit(s, i)) {
                start = i;
            } else if (c == '+' && digit(s, i + 1)) {
                start = i + 1;
            } else if (c == '+' && i + 1 < n && s.charAt(i + 1) == '(' && digit(s, i + 2)) {
                start = i + 2;
            } else if (c == '(' && digit(s, i + 1)) {
                start = i + 1;
            }
            if (start < 0) {
                out.append(c);
                i++;
                continue;
            }
            int special = dateOrTimeEnd(s, start);
            if (special > 0) {
                out.append(s, i, start).append(KEPT);
                kept.add(s.substring(start, special));
                i = special;
                continue;
            }
            int digits = 0;
            int spans = 0;
            int dots = 0;
            boolean lastSpanDot = false;
            int lastGroup = 0;
            int decimal = 0;
            int j = start;
            int end;
            while (true) {
                int len = digitsAt(s, j);
                j += len;
                digits += len;
                lastGroup = len;
                end = j;
                if (j >= n) {
                    break;
                }
                if (s.charAt(j) == ',' && digit(s, j + 1)) {
                    int g = digitsAt(s, j + 1);
                    if (g >= 3) {
                        spans++;
                        lastSpanDot = false;
                        j++;
                        continue;
                    }
                    decimal = g;
                    end = j + 1 + g;
                    break;
                }
                int k = j;
                int visible = 0;
                while (k < n && k - j < MAX_SPAN && sep(s.charAt(k))) {
                    if (!space(s.charAt(k))) {
                        visible++;
                    }
                    if (s.charAt(k) == '.') {
                        dots++;
                    }
                    k++;
                }
                if (k > j && visible <= 2 && digit(s, k) && dateOrTimeEnd(s, k) < 0) {
                    spans++;
                    lastSpanDot = k - j == 1 && s.charAt(j) == '.';
                    j = k;
                    continue;
                }
                break;
            }
            if (decimal == 0 && dots == 1 && lastSpanDot && lastGroup <= 2) {
                digits -= lastGroup;
                spans--;
            }
            String label = classify(digits, c == '+', spans > 0, s, start);
            out.append(label == null ? s.substring(i, end) : label);
            i = end;
        }
        return out.toString();
    }

    private static String classify(int n, boolean plus, boolean grouped, String s, int start) {
        if (n == 14) {
            return "[JShShIR]";
        }
        if (n >= 13 && n <= 19) {
            return "[karta]";
        }
        if ((n == 12 && (plus || s.startsWith("998", start))) || (n == 9 && (grouped || plus))) {
            return "[telefon]";
        }
        if (n == 9) {
            return "[STIR]";
        }
        if (n >= 5) {
            return "[son]";
        }
        return null;
    }

    private static boolean wordChar(char c) {
        return c == KEPT || Character.isLetterOrDigit(c) || c == ',' || (!space(c) && sep(c));
    }

    /** 2-bosqich: probelsiz soʻzda (harf-raqam aralash) qolgan raqamlar ≥ 9 boʻlsa — butun soʻz {@code [son]}; sanalar qaytariladi. */
    private static String mixed(String s, List<String> kept) {
        StringBuilder out = new StringBuilder(s.length());
        int n = s.length();
        int idx = 0;
        int i = 0;
        while (i < n) {
            if (Character.isHighSurrogate(s.charAt(i)) || !wordChar(s.charAt(i))) {
                out.append(s.charAt(i));
                i++;
                continue;
            }
            int j = i;
            int digits = 0;
            int marks = 0;
            while (j < n && wordChar(s.charAt(j))) {
                if (digit(s, j)) {
                    digits++;
                } else if (s.charAt(j) == KEPT) {
                    marks++;
                }
                j++;
            }
            if (digits >= MIXED_DIGITS) {
                out.append("[son]");
                idx += marks;
            } else {
                for (int k = i; k < j; k++) {
                    char c = s.charAt(k);
                    if (c == KEPT) {
                        out.append(kept.get(idx++));
                    } else {
                        out.append(c);
                    }
                }
            }
            i = j;
        }
        return out.toString();
    }
}
