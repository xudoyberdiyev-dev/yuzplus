package uz.yuzplus.shared.excel;

/**
 * Excel eksporti uchun foydalanuvchi kiritgan matn (nom, xona, izoh): «formula injection» himoyasi (CSV/Excel injection, OWASP).
 *
 * <p>Matn {@code =}, {@code +}, {@code -}, {@code @}, tab yoki qatorni qaytarish belgisi bilan boshlansa — oldiga {@code '} qoʻyiladi:
 * fayl boshqa dasturga (CSV, Google Sheets) koʻchirilganda ham formula sifatida bajarilmaydi. POI matn katakchasi oʻzi formula
 * emas, lekin foydalanuvchi uni tahrirlab Enter bossa yoki nusxalasa, Excel uni formula deb oladi.
 */
public final class ExcelText {

    private ExcelText() {}

    /** {@code null} — boʻsh satr; xavfli boshlanish — {@code '} bilan. */
    public static String safe(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        char c = value.charAt(0);
        return c == '=' || c == '+' || c == '-' || c == '@' || c == '\t' || c == '\r' ? "'" + value : value;
    }
}
