package uz.yuzplus.shared.telegram;

import java.util.regex.Pattern;

/** Bot API token qiymatini tozalash: chetdagi boʻsh joylar olinadi, koʻrinishi notoʻgʻri qiymat — boʻsh (bot oʻchiq). */
public final class BotToken {

    /** {@code <raqamli id>:<maxfiy qism>}. */
    private static final Pattern FORMAT = Pattern.compile("\\d{5,}:[A-Za-z0-9_-]{30,}");

    private BotToken() {}

    /** Yaroqli token yoki boʻsh satr (qiymatning oʻzi hech qachon logga yozilmasin). */
    public static String clean(String raw) {
        String t = raw == null ? "" : raw.strip();
        return FORMAT.matcher(t).matches() ? t : "";
    }
}
